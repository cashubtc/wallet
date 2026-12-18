package com.cashu.me.bitchat.protocol

/**
 * Unknown TLV extension preserved for forward compatibility with bitchat peers.
 */
data class UnknownAnnouncementTlv(
    val type: Int,
    val value: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is UnknownAnnouncementTlv && type == other.type && value.contentEquals(other.value)

    override fun hashCode(): Int = 31 * type + value.contentHashCode()
}

/**
 * Wire-compatible bitchat `ANNOUNCE (0x01)` TLV payload.
 */
data class IdentityAnnouncement(
    val nickname: String,
    val noisePublicKey: ByteArray,
    val signingPublicKey: ByteArray,
    val unknownTlvs: List<UnknownAnnouncementTlv> = emptyList(),
) {
    private enum class TlvType(val value: UByte) {
        NICKNAME(0x01u),
        NOISE_PUBLIC_KEY(0x02u),
        SIGNING_PUBLIC_KEY(0x03u);

        companion object {
            fun fromValue(v: UByte): TlvType? = entries.firstOrNull { it.value == v }
        }
    }

    fun encode(): ByteArray? {
        val nickBytes = nickname.toByteArray(Charsets.UTF_8)
        if (nickBytes.size > 255 || noisePublicKey.size != 32 || signingPublicKey.size != 32) return null
        if (unknownTlvs.any { it.value.size > 255 }) return null

        val out = mutableListOf<Byte>()
        fun append(type: UByte, bytes: ByteArray) {
            out += type.toByte()
            out += bytes.size.toByte()
            bytes.forEach { out += it }
        }
        append(TlvType.NICKNAME.value, nickBytes)
        append(TlvType.NOISE_PUBLIC_KEY.value, noisePublicKey)
        append(TlvType.SIGNING_PUBLIC_KEY.value, signingPublicKey)
        unknownTlvs.forEach { append(it.type.toUByte(), it.value) }
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean =
        other is IdentityAnnouncement &&
            nickname == other.nickname &&
            noisePublicKey.contentEquals(other.noisePublicKey) &&
            signingPublicKey.contentEquals(other.signingPublicKey) &&
            unknownTlvs == other.unknownTlvs

    override fun hashCode(): Int {
        var r = nickname.hashCode()
        r = 31 * r + noisePublicKey.contentHashCode()
        r = 31 * r + signingPublicKey.contentHashCode()
        r = 31 * r + unknownTlvs.hashCode()
        return r
    }

    companion object {
        fun decode(data: ByteArray): IdentityAnnouncement? {
            var offset = 0
            var nickname: String? = null
            var noiseKey: ByteArray? = null
            var signingKey: ByteArray? = null
            val unknowns = mutableListOf<UnknownAnnouncementTlv>()

            while (offset + 2 <= data.size) {
                val typeRaw = data[offset++].toUByte()
                val length = data[offset++].toUByte().toInt()
                if (offset + length > data.size) return null
                val value = data.copyOfRange(offset, offset + length)
                offset += length

                when (TlvType.fromValue(typeRaw)) {
                    TlvType.NICKNAME -> nickname = sanitizeNickname(value.decodeToString())
                    TlvType.NOISE_PUBLIC_KEY -> noiseKey = value
                    TlvType.SIGNING_PUBLIC_KEY -> signingKey = value
                    null -> unknowns += UnknownAnnouncementTlv(typeRaw.toInt(), value)
                }
            }
            if (offset != data.size) return null
            if (nickname == null || noiseKey == null || signingKey == null) return null
            if (noiseKey.size != 32 || signingKey.size != 32) return null
            return IdentityAnnouncement(nickname, noiseKey, signingKey, unknowns)
        }

        private fun sanitizeNickname(raw: String): String =
            raw.filter { ch ->
                !ch.isISOControl() &&
                    ch != '\u202A' && ch != '\u202B' && ch != '\u202C' &&
                    ch != '\u202D' && ch != '\u202E' &&
                    ch != '\u2066' && ch != '\u2067' && ch != '\u2068' && ch != '\u2069'
            }.trim().take(32)
    }
}
