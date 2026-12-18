package com.cashu.me.bitchat.crypto

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin Noise Protocol Framework (Rev. 34) implementation of
 * `Noise_XX_25519_ChaChaPoly_SHA256` with bitchat's wire transport framing:
 * - Handshake messages: msg1 (32B), msg2 (96B), msg3 (64B)
 * - Strict remote static key -> peerID binding before exposing transport ciphers
 * - Transport payloads: `<4-byte BE nonce><ChaCha20-Poly1305 ciphertext + 16B MAC>`
 * - 1024-bit sliding-window replay protection
 */
class NoiseXXSession(
    val peerId: String,
    val isInitiator: Boolean,
    private val localStaticPrivateKey: ByteArray,
    private val localStaticPublicKey: ByteArray,
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    enum class State { UNINITIALIZED, HANDSHAKING, ESTABLISHED, FAILED }

    private val lock = Any()
    private var state: State = State.UNINITIALIZED

    // SymmetricState
    private var ck: ByteArray = ByteArray(32)
    private var h: ByteArray = ByteArray(32)
    private var handshakeKey: ByteArray? = null
    private var handshakeNonce: Long = 0L

    // Ephemeral & remote keys during handshake
    private var localEphemeralPriv: ByteArray? = null
    private var localEphemeralPub: ByteArray? = null
    private var remoteEphemeralPub: ByteArray? = null
    private var remoteStaticPub: ByteArray? = null
    private var step: Int = 0

    // Transport keys after split()
    private var sendKey: ByteArray? = null
    private var receiveKey: ByteArray? = null
    private var handshakeHash: ByteArray? = null
    private var sendNonce: Long = 0L

    // Sliding window replay protection (matches bitchat iOS/Android)
    private var highestReceivedNonce: Long = -1L
    private val replayWindow = ByteArray(REPLAY_WINDOW_BYTES)

    val currentState: State get() = synchronized(lock) { state }
    val isEstablished: Boolean get() = synchronized(lock) { state == State.ESTABLISHED }
    val authenticatedRemoteStaticKey: ByteArray?
        get() = synchronized(lock) {
            if (state == State.ESTABLISHED) remoteStaticPub?.copyOf() else null
        }
    val sessionToken: ByteArray?
        get() = synchronized(lock) {
            if (state == State.ESTABLISHED) handshakeHash?.copyOf() else null
        }

    /**
     * Initiator produces XX message 1 (`-> e`, 32 bytes).
     */
    fun startHandshake(): ByteArray = synchronized(lock) {
        check(isInitiator) { "Only initiator can start handshake." }
        check(state == State.UNINITIALIZED) { "Handshake already started." }
        try {
            initSymmetricState()
            val (ePriv, ePub) = generateEphemeralKeypair()
            localEphemeralPriv = ePriv
            localEphemeralPub = ePub
            mixHash(ePub)
            val emptyEncrypted = encryptAndHash(ByteArray(0)) // no key yet -> empty
            step = 1
            state = State.HANDSHAKING
            ePub + emptyEncrypted
        } catch (e: Exception) {
            failLocked()
            throw e
        }
    }

    /**
     * Processes an inbound handshake message and returns the outbound reply message
     * (msg2 for responder, msg3 for initiator), or `null` when handshake completes on msg3.
     */
    fun processHandshakeMessage(message: ByteArray): ByteArray? = synchronized(lock) {
        // Never destroy an already-established session on duplicate/stale/spoofed handshake frames.
        if (state == State.ESTABLISHED) {
            return null
        }

        if (isInitiator && state == State.HANDSHAKING && step == 1) {
            // Snapshot initiator symmetric state so a spoofed or corrupted msg2 can never
            // poison or tear down an in-flight handshake waiting for the real responder.
            val savedCk = ck.copyOf()
            val savedH = h.copyOf()
            val savedKey = handshakeKey?.copyOf()
            val savedNonce = handshakeNonce
            return try {
                // Initiator receives msg 2: <- e, ee, s, es (32 + 48 + 16 = 96 bytes)
                if (message.size != 96) throw IllegalArgumentException("Invalid XX msg2 length: ${message.size}")
                val re = message.copyOfRange(0, 32)
                validateCurveKey(re)
                remoteEphemeralPub = re
                mixHash(re)
                val ePriv = localEphemeralPriv ?: error("Missing local ephemeral key")
                mixKey(dh(ePriv, re))

                val rs = decryptAndHash(message.copyOfRange(32, 80))
                validateCurveKey(rs)
                remoteStaticPub = rs
                mixKey(dh(ePriv, rs))
                decryptAndHash(message.copyOfRange(80, 96))

                // Bind remote static key to claimed peerId BEFORE producing msg3 or splitting
                verifyPeerIdBinding(rs)

                // Initiator writes msg 3: -> s, se (48 + 16 = 64 bytes)
                val encS = encryptAndHash(localStaticPublicKey)
                mixKey(dh(localStaticPrivateKey, re))
                val encPayload = encryptAndHash(ByteArray(0))

                splitLocked()
                step = 3
                encS + encPayload
            } catch (e: Exception) {
                ck.fill(0)
                handshakeKey?.fill(0)
                ck = savedCk.copyOf()
                h = savedH.copyOf()
                handshakeKey = savedKey?.copyOf()
                handshakeNonce = savedNonce
                remoteEphemeralPub = null
                remoteStaticPub = null
                throw e
            } finally {
                savedCk.fill(0)
                savedH.fill(0)
                savedKey?.fill(0)
            }
        }

        try {
            if (!isInitiator && state == State.UNINITIALIZED) {
                // Responder receives msg 1: -> e
                initSymmetricState()
                state = State.HANDSHAKING
                if (message.size != 32) throw IllegalArgumentException("Invalid XX msg1 length: ${message.size}")
                val re = message.copyOfRange(0, 32)
                validateCurveKey(re)
                remoteEphemeralPub = re
                mixHash(re)
                decryptAndHash(ByteArray(0))

                // Responder writes msg 2: <- e, ee, s, es
                val (ePriv, ePub) = generateEphemeralKeypair()
                localEphemeralPriv = ePriv
                localEphemeralPub = ePub
                mixHash(ePub)
                mixKey(dh(ePriv, re))
                val encS = encryptAndHash(localStaticPublicKey)
                mixKey(dh(localStaticPrivateKey, re))
                val encPayload = encryptAndHash(ByteArray(0))
                step = 2
                return ePub + encS + encPayload
            }

            check(state == State.HANDSHAKING) { "Unexpected handshake state: $state" }

            if (!isInitiator && step == 2) {
                // Responder receives msg 3: -> s, se (48 + 16 = 64 bytes)
                if (message.size != 64) throw IllegalArgumentException("Invalid XX msg3 length: ${message.size}")
                val rs = decryptAndHash(message.copyOfRange(0, 48))
                validateCurveKey(rs)
                remoteStaticPub = rs
                val ePriv = localEphemeralPriv ?: error("Missing local ephemeral key")
                mixKey(dh(ePriv, rs))
                decryptAndHash(message.copyOfRange(48, 64))

                // Bind remote static key to claimed peerId BEFORE splitting
                verifyPeerIdBinding(rs)

                splitLocked()
                step = 3
                return null
            }

            throw IllegalStateException("Unexpected handshake message in step=$step initiator=$isInitiator")
        } catch (e: Exception) {
            failLocked()
            throw e
        }
    }

    /**
     * Encrypts [plaintext] into `<4-byte BE nonce><ChaCha20-Poly1305 ciphertext + 16B MAC>`.
     */
    fun encrypt(plaintext: ByteArray): ByteArray = synchronized(lock) {
        check(state == State.ESTABLISHED) { "Noise session is not established." }
        val key = sendKey ?: error("Missing send cipher key.")
        check(sendNonce <= UInt.MAX_VALUE.toLong() - 1) { "Noise send nonce exhausted." }

        val nonce = sendNonce++
        val ct = aeadEncrypt(key, nonce, ByteArray(0), plaintext)
        val out = ByteArray(NONCE_SIZE_BYTES + ct.size)
        out[0] = ((nonce ushr 24) and 0xFF).toByte()
        out[1] = ((nonce ushr 16) and 0xFF).toByte()
        out[2] = ((nonce ushr 8) and 0xFF).toByte()
        out[3] = (nonce and 0xFF).toByte()
        ct.copyInto(out, NONCE_SIZE_BYTES)
        out
    }

    /**
     * Decrypts `<4-byte BE nonce><ChaCha20-Poly1305 ciphertext + 16B MAC>` with replay protection.
     */
    fun decrypt(combined: ByteArray): ByteArray = synchronized(lock) {
        check(state == State.ESTABLISHED) { "Noise session is not established." }
        val key = receiveKey ?: error("Missing receive cipher key.")
        if (combined.size < NONCE_SIZE_BYTES + MAC_SIZE_BYTES) {
            throw IllegalArgumentException("Ciphertext too short.")
        }
        val nonce = ((combined[0].toLong() and 0xFF) shl 24) or
            ((combined[1].toLong() and 0xFF) shl 16) or
            ((combined[2].toLong() and 0xFF) shl 8) or
            (combined[3].toLong() and 0xFF)

        if (!isValidNonce(nonce)) {
            throw SecurityException("Replayed or stale Noise nonce: $nonce")
        }
        val ct = combined.copyOfRange(NONCE_SIZE_BYTES, combined.size)
        val plaintext = aeadDecrypt(key, nonce, ByteArray(0), ct)
        markNonceSeen(nonce)
        plaintext
    }

    fun destroy() = synchronized(lock) {
        failLocked()
        sendKey?.fill(0)
        receiveKey?.fill(0)
        handshakeHash?.fill(0)
        sendKey = null
        receiveKey = null
        handshakeHash = null
    }

    private fun initSymmetricState() {
        val nameBytes = PROTOCOL_NAME.toByteArray(Charsets.US_ASCII)
        // PROTOCOL_NAME is exactly 32 bytes (== HASHLEN), so h = protocolName directly per Noise §5.2.
        h = if (nameBytes.size <= 32) {
            ByteArray(32).also { nameBytes.copyInto(it) }
        } else {
            sha256(nameBytes)
        }
        ck = h.copyOf()
        handshakeKey = null
        handshakeNonce = 0L
        // MixHash(empty prologue)
        mixHash(ByteArray(0))
    }

    private fun mixHash(data: ByteArray) {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(h)
        md.update(data)
        h = md.digest()
    }

    private fun mixKey(ikm: ByteArray) {
        val (newCk, tempK) = hkdf2(ck, ikm)
        ikm.fill(0)
        ck.fill(0)
        handshakeKey?.fill(0)
        ck = newCk
        handshakeKey = tempK
        handshakeNonce = 0L
    }

    private fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val k = handshakeKey
        val out = if (k != null) {
            aeadEncrypt(k, handshakeNonce++, h, plaintext)
        } else {
            plaintext
        }
        mixHash(out)
        return out
    }

    private fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val k = handshakeKey
        val pt = if (k != null) {
            aeadDecrypt(k, handshakeNonce++, h, ciphertext)
        } else {
            ciphertext
        }
        mixHash(ciphertext)
        return pt
    }

    private fun splitLocked() {
        val (k1, k2) = hkdf2(ck, ByteArray(0))
        if (isInitiator) {
            sendKey = k1
            receiveKey = k2
        } else {
            sendKey = k2
            receiveKey = k1
        }
        handshakeHash = h.copyOf()
        sendNonce = 0L
        highestReceivedNonce = -1L
        replayWindow.fill(0)
        zeroHandshakeSecrets()
        state = State.ESTABLISHED
    }

    private fun verifyPeerIdBinding(remoteKey: ByteArray) {
        if (!BitchatIdentity.matchesPeerId(peerId, remoteKey)) {
            val actual = BitchatIdentity.derivePeerId(remoteKey)
            throw SecurityException("Noise peerId mismatch: expected $peerId, authenticated $actual")
        }
    }

    private fun failLocked() {
        zeroHandshakeSecrets()
        state = State.FAILED
    }

    private fun zeroHandshakeSecrets() {
        ck.fill(0)
        handshakeKey?.fill(0)
        handshakeKey = null
        localEphemeralPriv?.fill(0)
        localEphemeralPriv = null
    }

    private fun generateEphemeralKeypair(): Pair<ByteArray, ByteArray> {
        val priv = X25519PrivateKeyParameters(secureRandom)
        return priv.encoded to priv.generatePublicKey().encoded
    }

    private fun dh(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        val shared = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(publicKey, 0), shared, 0)
        if (shared.all { it == 0.toByte() }) {
            throw SecurityException("Low-order X25519 public key rejected.")
        }
        return shared
    }

    private fun validateCurveKey(key: ByteArray) {
        if (key.size != 32 || key.all { it == 0.toByte() }) {
            throw SecurityException("Invalid X25519 key.")
        }
    }

    private fun isValidNonce(nonce: Long): Boolean {
        if (nonce < 0L) return false
        if (highestReceivedNonce < 0L) return true
        if (nonce + REPLAY_WINDOW_SIZE <= highestReceivedNonce) return false
        if (nonce > highestReceivedNonce) return true
        val offset = (highestReceivedNonce - nonce).toInt()
        val byteIdx = offset ushr 3
        val bitIdx = offset and 7
        return (replayWindow[byteIdx].toInt() and (1 shl bitIdx)) == 0
    }

    private fun markNonceSeen(nonce: Long) {
        if (highestReceivedNonce < 0L) {
            highestReceivedNonce = nonce
            replayWindow.fill(0)
            replayWindow[0] = 1
            return
        }
        if (nonce > highestReceivedNonce) {
            val shift = (nonce - highestReceivedNonce).toInt()
            if (shift >= REPLAY_WINDOW_SIZE) {
                replayWindow.fill(0)
            } else {
                val byteShift = shift ushr 3
                val bitShift = shift and 7
                for (i in (REPLAY_WINDOW_BYTES - 1) downTo 0) {
                    val src = i - byteShift
                    var b = 0
                    if (src >= 0) {
                        b = (replayWindow[src].toInt() and 0xFF) shl bitShift
                        if (src > 0 && bitShift != 0) {
                            b = b or ((replayWindow[src - 1].toInt() and 0xFF) ushr (8 - bitShift))
                        }
                    }
                    replayWindow[i] = (b and 0xFF).toByte()
                }
            }
            highestReceivedNonce = nonce
            replayWindow[0] = (replayWindow[0].toInt() or 1).toByte()
        } else {
            val offset = (highestReceivedNonce - nonce).toInt()
            val byteIdx = offset ushr 3
            val bitIdx = offset and 7
            replayWindow[byteIdx] = (replayWindow[byteIdx].toInt() or (1 shl bitIdx)).toByte()
        }
    }

    companion object {
        private const val PROTOCOL_NAME = "Noise_XX_25519_ChaChaPoly_SHA256"
        private const val NONCE_SIZE_BYTES = 4
        private const val MAC_SIZE_BYTES = 16
        private const val REPLAY_WINDOW_SIZE = 1024
        private const val REPLAY_WINDOW_BYTES = REPLAY_WINDOW_SIZE / 8

        private fun sha256(data: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(data)

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        private fun hkdf2(chainingKey: ByteArray, inputKeyMaterial: ByteArray): Pair<ByteArray, ByteArray> {
            val tempKey = hmacSha256(chainingKey, inputKeyMaterial)
            val out1 = hmacSha256(tempKey, byteArrayOf(0x01))
            val out2 = hmacSha256(tempKey, out1 + byteArrayOf(0x02))
            tempKey.fill(0)
            return out1 to out2
        }

        /** Noise ChaChaPoly nonce: 4 zero bytes + 8-byte little-endian counter. */
        private fun noiseNonce12(counter: Long): ByteArray {
            val iv = ByteArray(12)
            for (i in 0 until 8) {
                iv[4 + i] = ((counter ushr (i * 8)) and 0xFF).toByte()
            }
            return iv
        }

        private fun aeadEncrypt(key: ByteArray, nonce: Long, ad: ByteArray, plaintext: ByteArray): ByteArray {
            val cipher = ChaCha20Poly1305()
            cipher.init(true, AEADParameters(KeyParameter(key), 128, noiseNonce12(nonce), ad))
            val out = ByteArray(cipher.getOutputSize(plaintext.size))
            val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
            val finalLen = cipher.doFinal(out, len)
            return if (len + finalLen == out.size) out else out.copyOf(len + finalLen)
        }

        private fun aeadDecrypt(key: ByteArray, nonce: Long, ad: ByteArray, ciphertext: ByteArray): ByteArray {
            val cipher = ChaCha20Poly1305()
            cipher.init(false, AEADParameters(KeyParameter(key), 128, noiseNonce12(nonce), ad))
            val out = ByteArray(cipher.getOutputSize(ciphertext.size))
            val len = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
            val finalLen = cipher.doFinal(out, len)
            return if (len + finalLen == out.size) out else out.copyOf(len + finalLen)
        }
    }
}
