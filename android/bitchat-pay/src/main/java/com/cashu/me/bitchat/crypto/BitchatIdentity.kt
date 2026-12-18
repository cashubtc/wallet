package com.cashu.me.bitchat.crypto

import com.cashu.me.bitchat.protocol.BitchatHex
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Local bitchat mesh cryptographic identity:
 * - Curve25519 static keypair for Noise XX
 * - Ed25519 signing keypair for packet authentication
 * - 16-hex `peerId` deterministically bound to `SHA-256(noisePublicKey)[0..<8]`
 */
class BitchatIdentity private constructor(
    val noisePrivateKey: ByteArray,
    val noisePublicKey: ByteArray,
    val signingPrivateKey: ByteArray,
    val signingPublicKey: ByteArray,
) {
    val noisePublicKeyHex: String = BitchatHex.encode(noisePublicKey)
    val signingPublicKeyHex: String = BitchatHex.encode(signingPublicKey)
    val peerId: String = derivePeerId(noisePublicKey)
    val peerIdBytes: ByteArray = BitchatHex.peerIdToBytes(peerId)
    val safetyCode: String = computeSafetyCode(noisePublicKey)
    val shortFingerprint: String = formatShortFingerprint(noisePublicKeyHex)
    /** Two words from this key ("Quiet Otter"); see [BitchatDefaultNames] for the derivation. */
    val defaultNickname: String = BitchatDefaultNames.forNoiseKey(noisePublicKey)

    fun sign(data: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(signingPrivateKey, 0))
        signer.update(data, 0, data.size)
        return signer.generateSignature()
    }

    fun destroy() {
        noisePrivateKey.fill(0)
        signingPrivateKey.fill(0)
    }

    companion object {
        private const val NOISE_DOMAIN = "cashu-bitchat-noise-v1:"
        private const val ED25519_DOMAIN = "cashu-bitchat-ed25519-v1:"
        private const val SAFETY_DOMAIN = "cashu-bitchat-safety-v1:"

        fun fromMnemonic(mnemonic: String): BitchatIdentity {
            val normalized = mnemonic.trim()
            require(normalized.isNotEmpty()) { "Mnemonic cannot be empty." }
            val mnemonicBytes = normalized.toByteArray(Charsets.UTF_8)
            val noiseInput = NOISE_DOMAIN.toByteArray(Charsets.UTF_8) + mnemonicBytes
            val signingInput = ED25519_DOMAIN.toByteArray(Charsets.UTF_8) + mnemonicBytes
            val noiseSeed = sha256(noiseInput)
            val signingSeed = sha256(signingInput)
            return try {
                fromSeeds(noiseSeed, signingSeed)
            } finally {
                mnemonicBytes.fill(0)
                noiseInput.fill(0)
                signingInput.fill(0)
                noiseSeed.fill(0)
                signingSeed.fill(0)
            }
        }

        fun generateRandom(random: SecureRandom = SecureRandom()): BitchatIdentity {
            val noiseSeed = ByteArray(32).also(random::nextBytes)
            val signingSeed = ByteArray(32).also(random::nextBytes)
            return try {
                fromSeeds(noiseSeed, signingSeed)
            } finally {
                noiseSeed.fill(0)
                signingSeed.fill(0)
            }
        }

        fun fromSeeds(noisePrivateSeed: ByteArray, signingPrivateSeed: ByteArray): BitchatIdentity {
            require(noisePrivateSeed.size == 32 && signingPrivateSeed.size == 32) {
                "Key seeds must be 32 bytes."
            }
            val xPriv = X25519PrivateKeyParameters(noisePrivateSeed, 0)
            val xPub = xPriv.generatePublicKey().encoded

            val edPriv = Ed25519PrivateKeyParameters(signingPrivateSeed, 0)
            val edPub = edPriv.generatePublicKey().encoded

            return BitchatIdentity(
                noisePrivateKey = xPriv.encoded,
                noisePublicKey = xPub,
                signingPrivateKey = edPriv.encoded,
                signingPublicKey = edPub,
            )
        }

        /** Bitchat canonical peer ID: `hex(SHA-256(noiseStaticPublicKey)[0..<8])`. */
        fun derivePeerId(noiseStaticPublicKey: ByteArray): String {
            require(noiseStaticPublicKey.size == 32) { "Noise static public key must be 32 bytes." }
            val digest = sha256(noiseStaticPublicKey)
            return BitchatHex.encode(digest.copyOfRange(0, 8))
        }

        fun matchesPeerId(claimedPeerId: String, noiseStaticPublicKey: ByteArray): Boolean {
            if (noiseStaticPublicKey.size != 32) return false
            return derivePeerId(noiseStaticPublicKey).equals(claimedPeerId.trim(), ignoreCase = true)
        }

        /** Human-verifiable 6-digit visual code formatted as `"123 456"`. */
        fun computeSafetyCode(noiseStaticPublicKey: ByteArray): String {
            val digest = sha256(SAFETY_DOMAIN.toByteArray(Charsets.UTF_8) + noiseStaticPublicKey)
            val raw = ((digest[0].toLong() and 0xFF) shl 24) or
                ((digest[1].toLong() and 0xFF) shl 16) or
                ((digest[2].toLong() and 0xFF) shl 8) or
                (digest[3].toLong() and 0xFF)
            val six = ((raw and 0x7FFF_FFFFL) % 1_000_000L).toInt()
            val formatted = String.format(Locale.US, "%06d", six)
            return "${formatted.substring(0, 3)} ${formatted.substring(3, 6)}"
        }

        fun formatShortFingerprint(noisePublicKeyHex: String): String {
            val clean = noisePublicKeyHex.trim().lowercase()
            return if (clean.length >= 12) "${clean.take(6)}…${clean.takeLast(6)}" else clean
        }

        /** The default name for a peer known only by its ID; equals the key's [defaultNickname]. */
        fun defaultNicknameForPeerId(peerId: String): String = BitchatDefaultNames.forPeerId(peerId)

        fun verifyEd25519(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean {
            if (signature.size != 64 || publicKey.size != 32) return false
            return try {
                val verifier = Ed25519Signer()
                verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
                verifier.update(data, 0, data.size)
                verifier.verifySignature(signature)
            } catch (_: Exception) {
                false
            }
        }

        internal fun sha256(data: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(data)
    }
}
