package com.cashu.me.bitchat.protocol

import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Wire-compatible bitchat `FRAGMENT (0x20)` payload (13-byte header + chunk data).
 */
data class FragmentPayload(
    val fragmentID: ByteArray,
    val index: Int,
    val total: Int,
    val originalType: UByte,
    val data: ByteArray,
) {
    fun encode(): ByteArray {
        require(fragmentID.size == FRAGMENT_ID_SIZE)
        require(index in 0..0xFFFF && total in 1..0xFFFF && index < total)
        val out = ByteArray(HEADER_SIZE + data.size)
        fragmentID.copyInto(out, 0, 0, FRAGMENT_ID_SIZE)
        out[8] = ((index ushr 8) and 0xFF).toByte()
        out[9] = (index and 0xFF).toByte()
        out[10] = ((total ushr 8) and 0xFF).toByte()
        out[11] = (total and 0xFF).toByte()
        out[12] = originalType.toByte()
        data.copyInto(out, HEADER_SIZE)
        return out
    }

    override fun equals(other: Any?): Boolean =
        other is FragmentPayload &&
            fragmentID.contentEquals(other.fragmentID) &&
            index == other.index &&
            total == other.total &&
            originalType == other.originalType &&
            data.contentEquals(other.data)

    override fun hashCode(): Int {
        var r = fragmentID.contentHashCode()
        r = 31 * r + index
        r = 31 * r + total
        r = 31 * r + originalType.hashCode()
        r = 31 * r + data.contentHashCode()
        return r
    }

    companion object {
        const val FRAGMENT_ID_SIZE = 8
        const val HEADER_SIZE = 13

        private val secureRandom = SecureRandom()

        fun generateFragmentId(): ByteArray = ByteArray(FRAGMENT_ID_SIZE).also(secureRandom::nextBytes)

        fun decode(raw: ByteArray): FragmentPayload? {
            if (raw.size <= HEADER_SIZE) return null
            val id = raw.copyOfRange(0, FRAGMENT_ID_SIZE)
            val index = ((raw[8].toInt() and 0xFF) shl 8) or (raw[9].toInt() and 0xFF)
            val total = ((raw[10].toInt() and 0xFF) shl 8) or (raw[11].toInt() and 0xFF)
            if (total <= 0 || index >= total) return null
            val originalType = raw[12].toUByte()
            val data = raw.copyOfRange(HEADER_SIZE, raw.size)
            return FragmentPayload(id, index, total, originalType, data)
        }
    }
}

/**
 * Splits oversized packets into `FRAGMENT (0x20)` packets and reassembles inbound fragments
 * with strict memory and timeout bounds.
 */
class FragmentReassembler(
    private val maxFragmentDataBytes: Int = DEFAULT_MAX_FRAGMENT_DATA_BYTES,
    private val maxFragmentsPerSet: Int = 256,
    private val maxActiveSets: Int = 64,
    private val maxTotalBytesPerSet: Int = 262_144,
    private val timeoutMs: Long = 30_000L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private class PendingSet(
        val total: Int,
        val originalType: UByte,
        val createdAtMs: Long,
        val chunks: MutableMap<Int, ByteArray> = mutableMapOf(),
        var totalBytes: Int = 0,
    )

    private val sets = LinkedHashMap<String, PendingSet>()

    /**
     * Fragments [packet] if its encoded unpadded wire representation exceeds [mtuThresholdBytes].
     * Automatically scales fragment payload size to fit within [mtuThresholdBytes] (e.g. 182B
     * ATT payload on iOS peers) so no fragment exceeds the link's negotiated MTU.
     */
    fun fragmentIfNeeded(
        packet: BitchatPacket,
        mtuThresholdBytes: Int = DEFAULT_FRAGMENT_THRESHOLD_BYTES,
    ): List<BitchatPacket> {
        val effectiveThreshold = mtuThresholdBytes.coerceAtLeast(MIN_FRAGMENT_WIRE_BYTES)
        val fullEncoded = BinaryProtocol.encode(packet, padding = false) ?: return listOf(packet)
        if (fullEncoded.size <= effectiveThreshold) return listOf(packet)

        val chunkDataLimit = minOf(
            maxFragmentDataBytes,
            (effectiveThreshold - FRAGMENT_WIRE_OVERHEAD_BYTES).coerceAtLeast(MIN_FRAGMENT_DATA_BYTES),
        )
        val fragId = FragmentPayload.generateFragmentId()
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < fullEncoded.size) {
            val end = minOf(offset + chunkDataLimit, fullEncoded.size)
            chunks += fullEncoded.copyOfRange(offset, end)
            offset = end
        }
        return chunks.mapIndexed { idx, chunk ->
            val payload = FragmentPayload(
                fragmentID = fragId,
                index = idx,
                total = chunks.size,
                originalType = packet.type,
                data = chunk,
            ).encode()
            BitchatPacket(
                version = 1u,
                type = MessageType.FRAGMENT.value,
                senderID = packet.senderID,
                recipientID = packet.recipientID,
                timestamp = packet.timestamp,
                payload = payload,
                signature = null,
                ttl = packet.ttl,
            )
        }
    }

    /**
     * Feeds an incoming `FRAGMENT (0x20)` packet. Returns the reassembled inner [BitchatPacket]
     * when all chunks have arrived, or `null` if still incomplete or invalid.
     */
    fun onFragment(packet: BitchatPacket): BitchatPacket? {
        if (packet.type != MessageType.FRAGMENT.value) return null
        val frag = FragmentPayload.decode(packet.payload) ?: return null
        if (frag.total > maxFragmentsPerSet || frag.total <= 1) return null
        if (frag.originalType == MessageType.FRAGMENT.value) return null

        val now = clockMs()
        val senderPrefix = "${packet.senderPeerId.lowercase()}:"
        val key = "$senderPrefix${BitchatHex.encode(frag.fragmentID)}"
        synchronized(sets) {
            pruneExpiredLocked(now)
            var set = sets[key]
            if (set == null) {
                val senderKeys = sets.keys.filter { it.startsWith(senderPrefix) }
                if (senderKeys.size >= MAX_ACTIVE_SETS_PER_SENDER) {
                    sets.remove(senderKeys.first())
                }
                while (sets.size >= maxActiveSets) {
                    val oldestKey = sets.keys.firstOrNull() ?: break
                    sets.remove(oldestKey)
                }
                set = PendingSet(frag.total, frag.originalType, now)
                sets[key] = set
            }
            if (set.total != frag.total || set.originalType != frag.originalType) {
                return null
            }
            if (!set.chunks.containsKey(frag.index)) {
                if (set.totalBytes + frag.data.size > maxTotalBytesPerSet) {
                    sets.remove(key)
                    return null
                }
                set.chunks[frag.index] = frag.data
                set.totalBytes += frag.data.size
            }
            if (set.chunks.size < set.total) return null
            sets.remove(key)

            val assembled = ByteArray(set.totalBytes)
            var offset = 0
            for (i in 0 until set.total) {
                val chunk = set.chunks[i] ?: return null
                chunk.copyInto(assembled, offset)
                offset += chunk.size
            }
            val decoded = BinaryProtocol.decode(assembled) ?: return null
            if (decoded.type != set.originalType || decoded.type == MessageType.FRAGMENT.value) return null
            if (!decoded.senderPeerId.equals(packet.senderPeerId, ignoreCase = true)) return null
            return decoded
        }
    }

    fun clear() {
        synchronized(sets) { sets.clear() }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val iter = sets.entries.iterator()
        while (iter.hasNext()) {
            if (nowMs - iter.next().value.createdAtMs > timeoutMs) {
                iter.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_FRAGMENT_THRESHOLD_BYTES = 450
        const val DEFAULT_MAX_FRAGMENT_DATA_BYTES = 380
        const val MIN_FRAGMENT_WIRE_BYTES = 96
        private const val FRAGMENT_WIRE_OVERHEAD_BYTES = 45
        private const val MIN_FRAGMENT_DATA_BYTES = 48
        private const val MAX_ACTIVE_SETS_PER_SENDER = 8
    }
}
