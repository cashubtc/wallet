package com.cashu.me.bitchat.protocol

/**
 * Bitchat mesh wire message types.
 *
 * Values `0x01..0x29` match `bitchat` iOS and `bitchat-android` verbatim.
 * Values `0x30+` are dedicated Cashu payment extensions that existing bitchat
 * relay nodes forward transparently without surfacing chat UI artifacts.
 */
enum class MessageType(val value: UByte) {
    ANNOUNCE(0x01u),
    MESSAGE(0x02u),
    LEAVE(0x03u),
    NOISE_HANDSHAKE(0x10u),
    NOISE_ENCRYPTED(0x11u),
    FRAGMENT(0x20u),
    REQUEST_SYNC(0x21u),
    FILE_TRANSFER(0x22u),
    GROUP_MESSAGE(0x25u),
    VOICE_FRAME(0x29u),

    /** Ed25519-signed Cashu payment request broadcast (creqA with bitchat transport). */
    CASHU_PAYMENT_REQUEST(0x30u),

    /** Ed25519-signed cancellation/withdrawal of an active Cashu payment request. */
    CASHU_PAYMENT_CANCEL(0x31u);

    companion object {
        fun fromValue(value: UByte): MessageType? = entries.firstOrNull { it.value == value }
    }
}

object SpecialRecipients {
    val BROADCAST: ByteArray = ByteArray(8) { 0xFF.toByte() }
}

/**
 * Preserves the exact compressed/uncompressed payload bytes received on the wire so
 * Ed25519 signature verification and TTL-decremented relay re-encoding hash the exact
 * originator bytes (DEFLATE output varies between JVM and Apple compression encoders).
 */
class WirePayload(
    val bytes: ByteArray,
    val compressed: Boolean,
    val forPayload: ByteArray,
)

/**
 * Wire-compatible bitchat mesh packet (v1 and v2).
 */
data class BitchatPacket(
    val version: UByte = 1u,
    val type: UByte,
    val senderID: ByteArray,
    val recipientID: ByteArray? = null,
    val timestamp: ULong,
    val payload: ByteArray,
    val signature: ByteArray? = null,
    val ttl: UByte,
    val route: List<ByteArray>? = null,
    val wirePayload: WirePayload? = null,
) {
    val senderPeerId: String get() = BitchatHex.bytesToPeerId(senderID)

    val recipientPeerId: String? get() = recipientID?.let(BitchatHex::bytesToPeerId)

    fun isBroadcast(): Boolean =
        recipientID == null || recipientID.contentEquals(SpecialRecipients.BROADCAST)

    fun toBinaryData(padding: Boolean = true): ByteArray? =
        BinaryProtocol.encode(this, padding = padding)

    /**
     * Canonical binary representation for Ed25519 signing/verification:
     * signature cleared and TTL fixed to 0 so intermediate relays can decrement TTL
     * without invalidating the originator's signature.
     */
    fun toBinaryDataForSigning(): ByteArray? {
        val unsigned = copy(
            signature = null,
            ttl = 0u,
            wirePayload = wirePayload,
        )
        return BinaryProtocol.encode(unsigned, padding = true)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BitchatPacket) return false
        if (version != other.version) return false
        if (type != other.type) return false
        if (!senderID.contentEquals(other.senderID)) return false
        if (recipientID != null) {
            if (other.recipientID == null || !recipientID.contentEquals(other.recipientID)) return false
        } else if (other.recipientID != null) return false
        if (timestamp != other.timestamp) return false
        if (!payload.contentEquals(other.payload)) return false
        if (signature != null) {
            if (other.signature == null || !signature.contentEquals(other.signature)) return false
        } else if (other.signature != null) return false
        if (ttl != other.ttl) return false
        val routeA = route?.map { it.toList() } ?: emptyList()
        val routeB = other.route?.map { it.toList() } ?: emptyList()
        return routeA == routeB
    }

    override fun hashCode(): Int {
        var result = version.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + senderID.contentHashCode()
        result = 31 * result + (recipientID?.contentHashCode() ?: 0)
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + (signature?.contentHashCode() ?: 0)
        result = 31 * result + ttl.hashCode()
        result = 31 * result + (route?.fold(1) { acc, hop -> 31 * acc + hop.contentHashCode() } ?: 0)
        return result
    }
}
