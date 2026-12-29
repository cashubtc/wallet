package com.cashu.me.bitchat.protocol

internal object BitchatHex {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun decode(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = clean[i * 2].digitToIntOrNull(16) ?: return null
            val lo = clean[i * 2 + 1].digitToIntOrNull(16) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun peerIdToBytes(peerIdHex: String): ByteArray {
        val decoded = decode(peerIdHex) ?: ByteArray(0)
        return when {
            decoded.size == 8 -> decoded
            decoded.size > 8 -> decoded.copyOf(8)
            else -> ByteArray(8).also { decoded.copyInto(it) }
        }
    }

    fun bytesToPeerId(bytes: ByteArray): String {
        val eight = when {
            bytes.size == 8 -> bytes
            bytes.size > 8 -> bytes.copyOf(8)
            else -> ByteArray(8).also { bytes.copyInto(it) }
        }
        return encode(eight)
    }
}
