package com.cashu.me.bitchat.protocol

import java.util.Base64

data class Nut18BitchatTransport(
    val noisePublicKeyHex: String,
    val signingPublicKeyHex: String?,
)

data class DecodedNut18Request(
    val id: String?,
    val amount: Long?,
    val unit: String?,
    val singleUse: Boolean?,
    val mints: List<String>,
    val description: String?,
    val bitchatTransport: Nut18BitchatTransport?,
)

/**
 * Self-contained NUT-18 `creqA` CBOR encoder/decoder for bitchat transport requests.
 *
 * Transport entry format:
 * ```json
 * {
 *   "t": "bitchat",
 *   "a": "<64-char hex Noise static pubkey>",
 *   "g": [["s", "<64-char hex Ed25519 signing pubkey>"]]
 * }
 * ```
 */
object Nut18BitchatCodec {
    const val TRANSPORT_TYPE = "bitchat"
    const val TAG_SIGNING_KEY = "s"
    private const val CREQ_A_PREFIX = "creqA"

    fun buildRequest(
        id: String,
        amount: Long?,
        unit: String?,
        singleUse: Boolean? = null,
        mints: List<String> = emptyList(),
        description: String? = null,
        noisePublicKeyHex: String,
        signingPublicKeyHex: String,
    ): String {
        val cleanNoise = noisePublicKeyHex.trim().lowercase()
        val cleanSigning = signingPublicKeyHex.trim().lowercase()
        require(cleanNoise.length == 64 && cleanNoise.all { it.digitToIntOrNull(16) != null }) {
            "Bitchat Noise public key must be 32 hex-encoded bytes."
        }
        require(cleanSigning.length == 64 && cleanSigning.all { it.digitToIntOrNull(16) != null }) {
            "Bitchat signing public key must be 32 hex-encoded bytes."
        }

        val transportMap = CborVal.Map(
            listOf(
                CborVal.Text("t") to CborVal.Text(TRANSPORT_TYPE),
                CborVal.Text("a") to CborVal.Text(cleanNoise),
                CborVal.Text("g") to CborVal.Array(
                    listOf(
                        CborVal.Array(
                            listOf(CborVal.Text(TAG_SIGNING_KEY), CborVal.Text(cleanSigning)),
                        ),
                    ),
                ),
            ),
        )

        val fields = buildList {
            add(CborVal.Text("i") to CborVal.Text(id))
            amount?.takeIf { it > 0L }?.let { add(CborVal.Text("a") to CborVal.UInt(it)) }
            unit?.takeIf { it.isNotBlank() }?.let { add(CborVal.Text("u") to CborVal.Text(it)) }
            singleUse?.let { add(CborVal.Text("s") to CborVal.Bool(it)) }
            if (mints.isNotEmpty()) {
                add(CborVal.Text("m") to CborVal.Array(mints.map(CborVal::Text)))
            }
            description?.takeIf { it.isNotBlank() }?.let { add(CborVal.Text("d") to CborVal.Text(it)) }
            add(CborVal.Text("t") to CborVal.Array(listOf(transportMap)))
        }
        val cbor = encodeCbor(CborVal.Map(fields))
        return CREQ_A_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(cbor)
    }

    fun decodeRequest(raw: String): DecodedNut18Request? {
        val trimmed = raw.trim()
        val body = when {
            trimmed.startsWith("cashu://", ignoreCase = true) -> trimmed.drop(8)
            trimmed.startsWith("cashu:", ignoreCase = true) -> trimmed.drop(6)
            else -> trimmed
        }
        if (!body.startsWith(CREQ_A_PREFIX, ignoreCase = true)) return null
        val payloadB64 = body.drop(CREQ_A_PREFIX.length)
        val cborBytes = runCatching { Base64.getUrlDecoder().decode(payloadB64) }.getOrNull() ?: return null
        val root = runCatching {
            val reader = CborReader(cborBytes)
            val parsed = reader.read()
            if (!reader.isFullyConsumed()) return null
            parsed
        }.getOrNull() as? CborVal.Map ?: return null

        val map = root.entries.mapNotNull { (k, v) ->
            (k as? CborVal.Text)?.value?.let { it to v }
        }.toMap()

        val id = (map["i"] as? CborVal.Text)?.value
        val amount = (map["a"] as? CborVal.UInt)?.value?.takeIf { it >= 0L }
        if (map.containsKey("a") && amount == null) return null
        val unit = (map["u"] as? CborVal.Text)?.value
        val singleUse = (map["s"] as? CborVal.Bool)?.value
        val description = (map["d"] as? CborVal.Text)?.value
            ?.let(::sanitizeDescription)
        val mints = (map["m"] as? CborVal.Array)?.items?.mapNotNull { (it as? CborVal.Text)?.value }.orEmpty()

        val bitchatTransport = (map["t"] as? CborVal.Array)?.items?.firstNotNullOfOrNull { item ->
            val tMap = (item as? CborVal.Map)?.entries?.mapNotNull { (k, v) ->
                (k as? CborVal.Text)?.value?.let { it to v }
            }?.toMap() ?: return@firstNotNullOfOrNull null

            val type = (tMap["t"] as? CborVal.Text)?.value ?: return@firstNotNullOfOrNull null
            if (!type.equals(TRANSPORT_TYPE, ignoreCase = true)) return@firstNotNullOfOrNull null
            val target = (tMap["a"] as? CborVal.Text)?.value?.trim()?.lowercase()
                ?.takeIf { it.length == 64 && it.all { c -> c.digitToIntOrNull(16) != null } }
                ?: return@firstNotNullOfOrNull null

            val signingKey = (tMap["g"] as? CborVal.Array)?.items?.firstNotNullOfOrNull { tagEntry ->
                val pair = (tagEntry as? CborVal.Array)?.items ?: return@firstNotNullOfOrNull null
                if (pair.size < 2) return@firstNotNullOfOrNull null
                val k = (pair[0] as? CborVal.Text)?.value
                val v = (pair[1] as? CborVal.Text)?.value?.trim()?.lowercase()
                if (k == TAG_SIGNING_KEY && v != null && v.length == 64 && v.all { c -> c.digitToIntOrNull(16) != null }) {
                    v
                } else {
                    null
                }
            }
            Nut18BitchatTransport(noisePublicKeyHex = target, signingPublicKeyHex = signingKey)
        }

        return DecodedNut18Request(
            id = id,
            amount = amount,
            unit = unit,
            singleUse = singleUse,
            mints = mints,
            description = description,
            bitchatTransport = bitchatTransport,
        )
    }

    private sealed interface CborVal {
        data class UInt(val value: Long) : CborVal
        data class Text(val value: String) : CborVal
        data class Bool(val value: Boolean) : CborVal
        data class Array(val items: List<CborVal>) : CborVal
        data class Map(val entries: List<Pair<CborVal, CborVal>>) : CborVal
        data object Null : CborVal
        data class Bytes(val value: ByteArray) : CborVal
    }

    private fun encodeCbor(value: CborVal): ByteArray {
        val out = mutableListOf<Byte>()
        encodeInto(value, out)
        return out.toByteArray()
    }

    private fun encodeInto(value: CborVal, out: MutableList<Byte>) {
        when (value) {
            is CborVal.UInt -> writeHeader(0, value.value, out)
            is CborVal.Bytes -> {
                writeHeader(2, value.value.size.toLong(), out)
                value.value.forEach(out::add)
            }
            is CborVal.Text -> {
                val bytes = value.value.toByteArray(Charsets.UTF_8)
                writeHeader(3, bytes.size.toLong(), out)
                bytes.forEach(out::add)
            }
            is CborVal.Array -> {
                writeHeader(4, value.items.size.toLong(), out)
                value.items.forEach { encodeInto(it, out) }
            }
            is CborVal.Map -> {
                writeHeader(5, value.entries.size.toLong(), out)
                value.entries.forEach { (k, v) ->
                    encodeInto(k, out)
                    encodeInto(v, out)
                }
            }
            is CborVal.Bool -> out += if (value.value) 0xF5.toByte() else 0xF4.toByte()
            CborVal.Null -> out += 0xF6.toByte()
        }
    }

    private fun writeHeader(major: Int, length: Long, out: MutableList<Byte>) {
        require(length >= 0L)
        val m = major shl 5
        when {
            length < 24 -> out += (m or length.toInt()).toByte()
            length < 0x100 -> {
                out += (m or 24).toByte()
                out += length.toByte()
            }
            length < 0x10000 -> {
                out += (m or 25).toByte()
                out += ((length ushr 8) and 0xFF).toByte()
                out += (length and 0xFF).toByte()
            }
            length < 0x1_0000_0000L -> {
                out += (m or 26).toByte()
                for (shift in 24 downTo 0 step 8) out += ((length ushr shift) and 0xFF).toByte()
            }
            else -> {
                out += (m or 27).toByte()
                for (shift in 56 downTo 0 step 8) out += ((length ushr shift) and 0xFF).toByte()
            }
        }
    }

    private class CborReader(private val bytes: ByteArray) {
        private var pos = 0

        fun isFullyConsumed(): Boolean = pos == bytes.size

        fun read(depth: Int = 0): CborVal {
            require(depth <= MAX_CBOR_DEPTH) { "CBOR nesting depth exceeded" }
            val initial = readByte()
            val major = initial ushr 5
            val additional = initial and 0x1F
            return when (major) {
                0 -> CborVal.UInt(readNonNegativeLong(additional))
                2 -> CborVal.Bytes(readBytes(readBoundedLength(additional)))
                3 -> CborVal.Text(readBytes(readBoundedLength(additional)).decodeToString())
                4 -> {
                    val count = readBoundedCollectionLength(additional, minBytesPerItem = 1)
                    CborVal.Array(List(count) { read(depth + 1) })
                }
                5 -> {
                    val count = readBoundedCollectionLength(additional, minBytesPerItem = 2)
                    CborVal.Map(List(count) { read(depth + 1) to read(depth + 1) })
                }
                7 -> when (additional) {
                    20 -> CborVal.Bool(false)
                    21 -> CborVal.Bool(true)
                    22 -> CborVal.Null
                    else -> error("Unsupported CBOR simple value: $additional")
                }
                else -> error("Unsupported CBOR major type: $major")
            }
        }

        private fun readNonNegativeLong(additional: Int): Long {
            val value = readRawLength(additional)
            require(value >= 0L) { "CBOR integer exceeds Long.MAX_VALUE" }
            return value
        }

        private fun readBoundedLength(additional: Int): Int {
            val length = readNonNegativeLong(additional)
            val remaining = (bytes.size - pos).toLong()
            require(length <= remaining && length <= Int.MAX_VALUE) { "CBOR length exceeds remaining bytes" }
            return length.toInt()
        }

        private fun readBoundedCollectionLength(additional: Int, minBytesPerItem: Int): Int {
            val count = readNonNegativeLong(additional)
            val remaining = (bytes.size - pos).toLong()
            require(
                count <= MAX_CBOR_COLLECTION_ITEMS &&
                    count * minBytesPerItem <= remaining,
            ) { "CBOR collection length exceeds limits" }
            return count.toInt()
        }

        private fun readRawLength(additional: Int): Long = when {
            additional < 24 -> additional.toLong()
            additional == 24 -> readByte().toLong()
            additional == 25 -> ((readByte() shl 8) or readByte()).toLong()
            additional == 26 -> (0 until 4).fold(0L) { acc, _ -> (acc shl 8) or readByte().toLong() }
            additional == 27 -> (0 until 8).fold(0L) { acc, _ -> (acc shl 8) or readByte().toLong() }
            else -> error("Unsupported CBOR length: $additional")
        }

        private fun readBytes(len: Int): ByteArray {
            require(len >= 0 && pos + len <= bytes.size)
            return bytes.copyOfRange(pos, pos + len).also { pos += len }
        }

        private fun readByte(): Int {
            require(pos < bytes.size)
            return bytes[pos++].toInt() and 0xFF
        }

        companion object {
            private const val MAX_CBOR_DEPTH = 16
            private const val MAX_CBOR_COLLECTION_ITEMS = 256L
        }
    }

    private const val MAX_DESCRIPTION_CHARS = 256

    private fun sanitizeDescription(raw: String): String? {
        val cleaned = buildString(minOf(raw.length, MAX_DESCRIPTION_CHARS)) {
            var count = 0
            for (ch in raw) {
                if (count >= MAX_DESCRIPTION_CHARS) break
                val code = ch.code
                val isBidiControl = code in 0x202A..0x202E || code in 0x2066..0x2069 || code == 0x200E || code == 0x200F
                if (Character.isISOControl(ch) && ch != '\n' && ch != '\t') continue
                if (isBidiControl) continue
                append(if (ch == '\n' || ch == '\t') ' ' else ch)
                count++
            }
        }.trim()
        return cleaned.ifEmpty { null }
    }
}
