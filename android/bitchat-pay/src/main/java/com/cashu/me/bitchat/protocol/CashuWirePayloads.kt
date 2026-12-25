package com.cashu.me.bitchat.protocol

import java.io.ByteArrayOutputStream

/**
 * Payload type prefixes carried inside `NOISE_ENCRYPTED (0x11)`.
 *
 * Values `0x01..0x20` are reserved by bitchat chat/media/verification.
 * Values `0x30..0x34` are dedicated Cashu payment payloads.
 */
enum class NoisePayloadType(val value: UByte) {
    /** Authenticated peer state carrying the peer's Ed25519 signing key (wire-compatible with bitchat 0x21). */
    PEER_STATE(0x21u),
    CASHU_PAYMENT_OFFER(0x30u),
    CASHU_PAYMENT_TOKEN(0x31u),
    CASHU_PAYMENT_RECEIPT(0x32u),
    CASHU_PAYMENT_SELECT(0x33u),
    CASHU_PAYMENT_VERIFY(0x34u);

    companion object {
        fun fromValue(v: UByte): NoisePayloadType? = entries.firstOrNull { it.value == v }
    }
}

/**
 * Authenticated peer state carried inside `NoisePayloadType.PEER_STATE (0x21)`.
 *
 * Wire format (matches bitchat-android `AuthenticatedPeerState`):
 * `[version=0x01][0x01][len=1..8][minimal LE capabilities][0x02][len=32][Ed25519 public key]`
 */
data class AuthenticatedPeerStatePayload(
    val signingPublicKey: ByteArray,
    val capabilities: ByteArray = byteArrayOf(0x00),
) {
    fun encode(): ByteArray? {
        if (signingPublicKey.size != SIGNING_KEY_SIZE || capabilities.size !in 1..8) return null
        val out = ByteArrayOutputStream(1 + 2 + capabilities.size + 2 + SIGNING_KEY_SIZE)
        out.write(VERSION)
        TlvCodec.writeTlv1(out, TLV_CAPABILITIES, capabilities)
        TlvCodec.writeTlv1(out, TLV_SIGNING_PUBLIC_KEY, signingPublicKey)
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean =
        other is AuthenticatedPeerStatePayload &&
            signingPublicKey.contentEquals(other.signingPublicKey) &&
            capabilities.contentEquals(other.capabilities)

    override fun hashCode(): Int =
        31 * signingPublicKey.contentHashCode() + capabilities.contentHashCode()

    companion object {
        private const val VERSION = 0x01
        private const val TLV_CAPABILITIES: Byte = 0x01
        private const val TLV_SIGNING_PUBLIC_KEY: Byte = 0x02
        private const val SIGNING_KEY_SIZE = 32

        fun decode(data: ByteArray): AuthenticatedPeerStatePayload? {
            if (data.isEmpty() || (data[0].toInt() and 0xFF) != VERSION) return null
            var pos = 1
            var capabilities: ByteArray? = null
            var signingKey: ByteArray? = null
            while (pos < data.size) {
                val type = data[pos++]
                val v = TlvCodec.readTlv1(data, pos) ?: return null
                pos = v.second
                when (type) {
                    TLV_CAPABILITIES -> {
                        if (capabilities != null || v.first.size !in 1..8) return null
                        capabilities = v.first
                    }
                    TLV_SIGNING_PUBLIC_KEY -> {
                        if (signingKey != null || v.first.size != SIGNING_KEY_SIZE) return null
                        signingKey = v.first
                    }
                    else -> Unit
                }
            }
            val caps = capabilities ?: return null
            val key = signingKey ?: return null
            return AuthenticatedPeerStatePayload(signingPublicKey = key, capabilities = caps)
        }
    }
}

/**
 * Wire envelope inside `NOISE_ENCRYPTED`: `[type_byte][body]`.
 */
data class NoisePayload(
    val type: NoisePayloadType,
    val body: ByteArray,
) {
    fun encode(): ByteArray = ByteArray(1 + body.size).also {
        it[0] = type.value.toByte()
        body.copyInto(it, 1)
    }

    override fun equals(other: Any?): Boolean =
        other is NoisePayload && type == other.type && body.contentEquals(other.body)

    override fun hashCode(): Int = 31 * type.hashCode() + body.contentHashCode()

    companion object {
        fun decode(raw: ByteArray): NoisePayload? {
            if (raw.isEmpty()) return null
            val type = NoisePayloadType.fromValue(raw[0].toUByte()) ?: return null
            return NoisePayload(type, raw.copyOfRange(1, raw.size))
        }
    }
}

/**
 * Broadcast payload for `MessageType.CASHU_PAYMENT_REQUEST (0x30)`.
 */
data class CashuPaymentRequestBroadcast(
    val requestId: String,
    val encodedRequest: String,
    val expiresAtEpochSec: Long? = null,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        val reqBytes = encodedRequest.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        if (reqBytes.isEmpty() || reqBytes.size > 65_535) return null

        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        TlvCodec.writeTlv2(out, TLV_CREQ, reqBytes)
        expiresAtEpochSec?.let { exp ->
            TlvCodec.writeTlv1(out, TLV_EXPIRES_AT, TlvCodec.longToBytes(exp))
        }
        return out.toByteArray()
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01
        private const val TLV_CREQ: Byte = 0x02
        private const val TLV_EXPIRES_AT: Byte = 0x03

        fun decode(data: ByteArray): CashuPaymentRequestBroadcast? {
            var requestId: String? = null
            var creq: String? = null
            var expiresAt: Long? = null
            var pos = 0
            while (pos < data.size) {
                val type = data[pos++]
                when (type) {
                    TLV_REQUEST_ID -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        requestId = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_CREQ -> {
                        val v = TlvCodec.readTlv2(data, pos) ?: return null
                        creq = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_EXPIRES_AT -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (v.first.size != 8) return null
                        expiresAt = TlvCodec.bytesToLong(v.first)
                        pos = v.second
                    }
                    else -> return null
                }
            }
            if (requestId.isNullOrBlank() || creq.isNullOrBlank()) return null
            return CashuPaymentRequestBroadcast(requestId, creq, expiresAt)
        }
    }
}

/**
 * Broadcast payload for `MessageType.CASHU_PAYMENT_CANCEL (0x31)`.
 */
data class CashuPaymentCancelBroadcast(
    val requestId: String,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        return out.toByteArray()
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01

        fun decode(data: ByteArray): CashuPaymentCancelBroadcast? {
            var requestId: String? = null
            var pos = 0
            while (pos < data.size) {
                val type = data[pos++]
                if (type != TLV_REQUEST_ID) return null
                val v = TlvCodec.readTlv1(data, pos) ?: return null
                requestId = v.first.decodeToString()
                pos = v.second
            }
            return requestId?.takeIf { it.isNotBlank() }?.let(::CashuPaymentCancelBroadcast)
        }
    }
}

/**
 * Noise payload `CASHU_PAYMENT_SELECT (0x33)` — sent by sender right after Noise XX completes
 * to ask the receiver to confirm the selected payment request over the authenticated channel,
 * optionally carrying the payer's 32-byte SAS commitment for the emoji check.
 */
data class CashuPaymentSelectPayload(
    val requestId: String,
    val sasCommit: ByteArray? = null,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        if (sasCommit != null && sasCommit.size != SAS_COMMIT_SIZE) return null
        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        sasCommit?.let { commit ->
            TlvCodec.writeTlv1(out, TLV_SAS_COMMIT, commit)
        }
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean =
        other is CashuPaymentSelectPayload &&
            requestId == other.requestId &&
            ((sasCommit == null && other.sasCommit == null) ||
                (sasCommit != null && other.sasCommit != null && sasCommit.contentEquals(other.sasCommit)))

    override fun hashCode(): Int {
        var r = requestId.hashCode()
        r = 31 * r + (sasCommit?.contentHashCode() ?: 0)
        return r
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01
        private const val TLV_SAS_COMMIT: Byte = 0x02
        private const val SAS_COMMIT_SIZE = 32

        fun decode(data: ByteArray): CashuPaymentSelectPayload? {
            var requestId: String? = null
            var sasCommit: ByteArray? = null
            var pos = 0
            while (pos < data.size) {
                when (data[pos++]) {
                    TLV_REQUEST_ID -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        requestId = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_SAS_COMMIT -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (sasCommit != null || v.first.size != SAS_COMMIT_SIZE) return null
                        sasCommit = v.first
                        pos = v.second
                    }
                    else -> return null
                }
            }
            if (requestId.isNullOrBlank()) return null
            return CashuPaymentSelectPayload(requestId, sasCommit)
        }
    }
}

/**
 * Noise payload `CASHU_PAYMENT_OFFER (0x30)` — receiver's Noise-authenticated confirmation
 * of the active `creqA...`, optionally carrying a fresh 32-byte receiver nonce for the emoji check.
 */
data class CashuPaymentOfferPayload(
    val requestId: String,
    val encodedRequest: String,
    val receiverNonce: ByteArray? = null,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        val reqBytes = encodedRequest.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        if (reqBytes.isEmpty() || reqBytes.size > 65_535) return null
        if (receiverNonce != null && receiverNonce.size != RECEIVER_NONCE_SIZE) return null
        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        TlvCodec.writeTlv2(out, TLV_CREQ, reqBytes)
        receiverNonce?.let { nonce ->
            TlvCodec.writeTlv1(out, TLV_RECEIVER_NONCE, nonce)
        }
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean =
        other is CashuPaymentOfferPayload &&
            requestId == other.requestId &&
            encodedRequest == other.encodedRequest &&
            ((receiverNonce == null && other.receiverNonce == null) ||
                (receiverNonce != null && other.receiverNonce != null && receiverNonce.contentEquals(other.receiverNonce)))

    override fun hashCode(): Int {
        var r = requestId.hashCode()
        r = 31 * r + encodedRequest.hashCode()
        r = 31 * r + (receiverNonce?.contentHashCode() ?: 0)
        return r
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01
        private const val TLV_CREQ: Byte = 0x02
        private const val TLV_RECEIVER_NONCE: Byte = 0x03
        private const val RECEIVER_NONCE_SIZE = 32

        fun decode(data: ByteArray): CashuPaymentOfferPayload? {
            var requestId: String? = null
            var creq: String? = null
            var receiverNonce: ByteArray? = null
            var pos = 0
            while (pos < data.size) {
                when (data[pos++]) {
                    TLV_REQUEST_ID -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        requestId = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_CREQ -> {
                        val v = TlvCodec.readTlv2(data, pos) ?: return null
                        creq = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_RECEIVER_NONCE -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (receiverNonce != null || v.first.size != RECEIVER_NONCE_SIZE) return null
                        receiverNonce = v.first
                        pos = v.second
                    }
                    else -> return null
                }
            }
            if (requestId.isNullOrBlank() || creq.isNullOrBlank()) return null
            return CashuPaymentOfferPayload(requestId, creq, receiverNonce)
        }
    }
}

/**
 * Noise payload `CASHU_PAYMENT_TOKEN (0x31)` — sender's ecash token bound to `requestId`.
 */
data class CashuPaymentTokenPayload(
    val requestId: String,
    val token: String,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        val tokBytes = token.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        if (tokBytes.isEmpty() || tokBytes.size > 65_535) return null
        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        TlvCodec.writeTlv2(out, TLV_TOKEN, tokBytes)
        return out.toByteArray()
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01
        private const val TLV_TOKEN: Byte = 0x02

        fun decode(data: ByteArray): CashuPaymentTokenPayload? {
            var requestId: String? = null
            var token: String? = null
            var pos = 0
            while (pos < data.size) {
                when (data[pos++]) {
                    TLV_REQUEST_ID -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        requestId = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_TOKEN -> {
                        val v = TlvCodec.readTlv2(data, pos) ?: return null
                        token = v.first.decodeToString()
                        pos = v.second
                    }
                    else -> return null
                }
            }
            if (requestId.isNullOrBlank() || token.isNullOrBlank()) return null
            return CashuPaymentTokenPayload(requestId, token)
        }
    }
}

/** Where the emoji check stands, as one side tells the other. */
enum class PaymentVerifyStatus(val code: Byte) {
    /** The payer is showing the emojis and reveals its committed 32-byte nonce; re-sent while it waits. */
    STARTED(0x01),
    /** The payer confirmed the emojis match. */
    MATCHED(0x02),
    /** Either side said the emojis don't match. */
    STOPPED(0x03);

    companion object {
        /** Unknown codes are invalid: a newer status must not be read as an older one. */
        fun fromCode(code: Byte): PaymentVerifyStatus? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Noise payload `CASHU_PAYMENT_VERIFY (0x34)`: the emoji check's progress for
 * `requestId` (docs/product/nearby-pairing.md, "Wire"). Only a status code and
 * (for STARTED) a 32-byte payer nonce travel, never text. Unknown TLVs or
 * statuses make the payload invalid.
 */
data class CashuPaymentVerifyPayload(
    val requestId: String,
    val status: PaymentVerifyStatus,
    val nonce: ByteArray? = null,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        if (nonce != null) {
            if (nonce.size != NONCE_SIZE) return null
            if (status != PaymentVerifyStatus.STARTED) return null
        }
        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        TlvCodec.writeTlv1(out, TLV_STATUS, byteArrayOf(status.code))
        nonce?.let { n ->
            TlvCodec.writeTlv1(out, TLV_NONCE, n)
        }
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean =
        other is CashuPaymentVerifyPayload &&
            requestId == other.requestId &&
            status == other.status &&
            ((nonce == null && other.nonce == null) ||
                (nonce != null && other.nonce != null && nonce.contentEquals(other.nonce)))

    override fun hashCode(): Int {
        var r = requestId.hashCode()
        r = 31 * r + status.hashCode()
        r = 31 * r + (nonce?.contentHashCode() ?: 0)
        return r
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01
        private const val TLV_STATUS: Byte = 0x02
        private const val TLV_NONCE: Byte = 0x03
        private const val NONCE_SIZE = 32

        fun decode(data: ByteArray): CashuPaymentVerifyPayload? {
            var requestId: String? = null
            var status: PaymentVerifyStatus? = null
            var nonce: ByteArray? = null
            var pos = 0
            while (pos < data.size) {
                when (data[pos++]) {
                    TLV_REQUEST_ID -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        requestId = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_STATUS -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (v.first.size != 1) return null
                        status = PaymentVerifyStatus.fromCode(v.first[0]) ?: return null
                        pos = v.second
                    }
                    TLV_NONCE -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (nonce != null || v.first.size != NONCE_SIZE) return null
                        nonce = v.first
                        pos = v.second
                    }
                    else -> return null
                }
            }
            if (requestId.isNullOrBlank() || status == null) return null
            if (nonce != null && status != PaymentVerifyStatus.STARTED) {
                return null
            }
            return CashuPaymentVerifyPayload(requestId, status, nonce)
        }
    }
}

enum class PaymentReceiptStatus(val code: Byte) {
    ACCEPTED(0x01),
    REJECTED(0x02);

    companion object {
        fun fromCode(code: Byte): PaymentReceiptStatus? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Why a receiver rejected a payment. Only the code travels: each device renders
 * its own words, so a peer can never put text on the other person's screen.
 * Unknown codes from newer peers read as [UNSPECIFIED].
 */
enum class PaymentReceiptReason(val code: Byte) {
    UNSPECIFIED(0x00),
    /** The request was closed, replaced, or is not the one being paid. */
    REQUEST_INACTIVE(0x01),
    /** The receiver is already settling another payment. */
    RECEIVER_BUSY(0x02),
    /** The payload was not a readable Cashu token. */
    INVALID_TOKEN(0x03),
    /** Wrong mint, wrong unit, or less than the request asked for. */
    TERMS_NOT_MET(0x04),
    /** The token was valid but the mint would not redeem it. */
    NOT_CLAIMED(0x05);

    companion object {
        fun fromCode(code: Byte): PaymentReceiptReason = entries.firstOrNull { it.code == code } ?: UNSPECIFIED
    }
}

/**
 * Noise payload `CASHU_PAYMENT_RECEIPT (0x32)` — receiver's encrypted settlement result.
 */
data class CashuPaymentReceiptPayload(
    val requestId: String,
    val status: PaymentReceiptStatus,
    val amountReceived: Long? = null,
    val reason: PaymentReceiptReason? = null,
) {
    fun encode(): ByteArray? {
        val idBytes = requestId.toByteArray(Charsets.UTF_8)
        if (idBytes.isEmpty() || idBytes.size > 255) return null
        val out = ByteArrayOutputStream()
        TlvCodec.writeTlv1(out, TLV_REQUEST_ID, idBytes)
        TlvCodec.writeTlv1(out, TLV_STATUS, byteArrayOf(status.code))
        amountReceived?.let { amt ->
            TlvCodec.writeTlv1(out, TLV_AMOUNT, TlvCodec.longToBytes(amt))
        }
        reason?.let { r ->
            TlvCodec.writeTlv1(out, TLV_REASON, byteArrayOf(r.code))
        }
        return out.toByteArray()
    }

    companion object {
        private const val TLV_REQUEST_ID: Byte = 0x01
        private const val TLV_STATUS: Byte = 0x02
        private const val TLV_AMOUNT: Byte = 0x03
        // 0x04 carried free text in early builds; retired so peers send codes only.
        private const val TLV_REASON: Byte = 0x05

        fun decode(data: ByteArray): CashuPaymentReceiptPayload? {
            var requestId: String? = null
            var status: PaymentReceiptStatus? = null
            var amount: Long? = null
            var reason: PaymentReceiptReason? = null
            var pos = 0
            while (pos < data.size) {
                when (data[pos++]) {
                    TLV_REQUEST_ID -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        requestId = v.first.decodeToString()
                        pos = v.second
                    }
                    TLV_STATUS -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (v.first.size != 1) return null
                        status = PaymentReceiptStatus.fromCode(v.first[0]) ?: return null
                        pos = v.second
                    }
                    TLV_AMOUNT -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (v.first.size != 8) return null
                        val parsed = TlvCodec.bytesToLong(v.first)
                        if (parsed <= 0L) return null
                        amount = parsed
                        pos = v.second
                    }
                    TLV_REASON -> {
                        val v = TlvCodec.readTlv1(data, pos) ?: return null
                        if (v.first.size != 1) return null
                        reason = PaymentReceiptReason.fromCode(v.first[0])
                        pos = v.second
                    }
                    else -> return null
                }
            }
            if (requestId.isNullOrBlank() || status == null) return null
            return CashuPaymentReceiptPayload(requestId, status, amount, reason)
        }
    }
}

private object TlvCodec {
    fun writeTlv1(out: ByteArrayOutputStream, type: Byte, value: ByteArray) {
        out.write(type.toInt())
        out.write(value.size and 0xFF)
        out.write(value)
    }

    fun writeTlv2(out: ByteArrayOutputStream, type: Byte, value: ByteArray) {
        out.write(type.toInt())
        out.write((value.size ushr 8) and 0xFF)
        out.write(value.size and 0xFF)
        out.write(value)
    }

    fun readTlv1(data: ByteArray, offset: Int): Pair<ByteArray, Int>? {
        if (offset >= data.size) return null
        val len = data[offset].toInt() and 0xFF
        val start = offset + 1
        if (start + len > data.size) return null
        return data.copyOfRange(start, start + len) to (start + len)
    }

    fun readTlv2(data: ByteArray, offset: Int): Pair<ByteArray, Int>? {
        if (offset + 2 > data.size) return null
        val len = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        val start = offset + 2
        if (start + len > data.size) return null
        return data.copyOfRange(start, start + len) to (start + len)
    }

    fun longToBytes(v: Long): ByteArray = ByteArray(8) { i -> (v ushr (56 - i * 8)).toByte() }

    fun bytesToLong(bytes: ByteArray): Long {
        var r = 0L
        for (i in 0 until 8) r = (r shl 8) or (bytes[i].toLong() and 0xFF)
        return r
    }
}
