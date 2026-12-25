package com.cashu.me.bitchat.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Privacy-preserving PKCS#7 padding identical to bitchat iOS and Android.
 */
object MessagePadding {
    private val BLOCK_SIZES = intArrayOf(256, 512, 1024, 2048)

    fun optimalBlockSize(dataSize: Int): Int {
        val total = dataSize + 16
        for (block in BLOCK_SIZES) {
            if (total <= block) return block
        }
        return dataSize
    }

    fun unpad(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val last = data[data.size - 1]
        val padLen = last.toInt() and 0xFF
        if (padLen <= 0 || padLen > data.size) return data
        val start = data.size - padLen
        for (i in start until data.size) {
            if (data[i] != last) return data
        }
        return data.copyOfRange(0, start)
    }
}

/**
 * Raw DEFLATE compression identical to bitchat iOS COMPRESSION_ZLIB / Android CompressionUtil.
 */
object CompressionCodec {
    private const val COMPRESSION_THRESHOLD = 100
    private const val MAX_DEFLATE_RATIO = 50L

    fun shouldCompress(data: ByteArray): Boolean {
        if (data.size < COMPRESSION_THRESHOLD) return false
        var w0 = 0L
        var w1 = 0L
        var w2 = 0L
        var w3 = 0L
        var unique = 0
        val denom = minOf(data.size, 256).toDouble()
        for (b in data) {
            val v = b.toInt() and 0xFF
            val bit = 1L shl (v and 63)
            val added = when (v ushr 6) {
                0 -> if ((w0 and bit) == 0L) { w0 = w0 or bit; true } else false
                1 -> if ((w1 and bit) == 0L) { w1 = w1 or bit; true } else false
                2 -> if ((w2 and bit) == 0L) { w2 = w2 or bit; true } else false
                else -> if ((w3 and bit) == 0L) { w3 = w3 or bit; true } else false
            }
            if (added) {
                unique++
                if (unique.toDouble() / denom >= 0.9) return false
            }
        }
        return true
    }

    fun compress(data: ByteArray): ByteArray? {
        if (data.size < COMPRESSION_THRESHOLD) return null
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        return try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream(data.size)
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buf)
                if (count > 0) out.write(buf, 0, count) else break
            }
            val compressed = out.toByteArray()
            if (compressed.isNotEmpty() && compressed.size < data.size &&
                data.size.toLong() <= compressed.size.toLong() * MAX_DEFLATE_RATIO
            ) {
                compressed
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            deflater.end()
        }
    }

    fun decompress(compressed: ByteArray, expectedSize: Int, maxAllowedSize: Int): ByteArray? {
        if (expectedSize <= 0 || expectedSize > maxAllowedSize) return null
        if (compressed.isEmpty()) return null
        if (expectedSize.toLong() > compressed.size.toLong() * MAX_DEFLATE_RATIO) return null
        val inflater = Inflater(true)
        return try {
            inflater.setInput(compressed)
            val result = ByteArray(expectedSize)
            var total = 0
            while (!inflater.finished() && total < expectedSize) {
                val count = inflater.inflate(result, total, expectedSize - total)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary() || inflater.finished()) break
                    return null
                }
                total += count
            }
            if (!inflater.finished() && total == expectedSize) {
                val probe = ByteArray(1)
                val extra = inflater.inflate(probe)
                if (extra != 0 || !inflater.finished()) return null
            }
            if (total != expectedSize || !inflater.finished()) null else result
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }
}

/**
 * Wire-compatible binary encoder/decoder for `BitchatPacket` (v1 & v2).
 */
object BinaryProtocol {
    private const val HEADER_SIZE_V1 = 14
    private const val HEADER_SIZE_V2 = 16
    private const val SENDER_ID_SIZE = 8
    private const val RECIPIENT_ID_SIZE = 8
    private const val SIGNATURE_SIZE = 64
    private const val MAX_PAYLOAD_BYTES = 1_048_576 // 1 MiB ceiling for payment payloads

    object Flags {
        const val HAS_RECIPIENT: UByte = 0x01u
        const val HAS_SIGNATURE: UByte = 0x02u
        const val IS_COMPRESSED: UByte = 0x04u
        const val HAS_ROUTE: UByte = 0x08u
    }

    private fun headerSize(version: UByte): Int =
        if (version == 1u.toUByte()) HEADER_SIZE_V1 else HEADER_SIZE_V2

    fun encode(
        packet: BitchatPacket,
        padding: Boolean = true,
        maxPaddedBytes: Int? = null,
    ): ByteArray? {
        if (packet.payload.size > MAX_PAYLOAD_BYTES) return null

        var payload = packet.payload
        var originalSize: Int? = null
        var isCompressed = false

        val wire = packet.wirePayload
        if (wire != null && wire.forPayload.contentEquals(packet.payload)) {
            if (wire.compressed) {
                payload = wire.bytes
                originalSize = packet.payload.size
                isCompressed = true
            }
        } else if (CompressionCodec.shouldCompress(payload)) {
            CompressionCodec.compress(payload)?.let { compressed ->
                originalSize = payload.size
                payload = compressed
                isCompressed = true
            }
        }

        val isV2 = packet.version >= 2u.toUByte()
        val hdrSize = headerSize(packet.version)
        val recipientID = packet.recipientID
        val signature = packet.signature
        val routeList = if (isV2) packet.route?.takeIf { it.isNotEmpty() } else null
        val routeCount = routeList?.size?.coerceAtMost(255) ?: 0
        val recipientBytes = if (recipientID != null) RECIPIENT_ID_SIZE else 0
        val signatureBytes = if (signature != null) minOf(signature.size, SIGNATURE_SIZE) else 0
        val sizeFieldBytes = if (isCompressed) (if (isV2) 4 else 2) else 0
        val payloadDataSize = payload.size + sizeFieldBytes
        if (!isV2 && (payloadDataSize > 0xFFFF || (originalSize ?: 0) > 0xFFFF)) return null

        val routeBytes = if (routeCount > 0) 1 + (routeCount * SENDER_ID_SIZE) else 0
        val unpaddedSize = hdrSize + SENDER_ID_SIZE + recipientBytes + routeBytes + payloadDataSize + signatureBytes

        val finalSize = if (padding) {
            val optimal = MessagePadding.optimalBlockSize(unpaddedSize)
            val padNeeded = optimal - unpaddedSize
            val fitsLimit = maxPaddedBytes == null || optimal <= maxPaddedBytes
            if (padNeeded in 1..255 && fitsLimit) optimal else unpaddedSize
        } else {
            unpaddedSize
        }

        val out = ByteArray(finalSize)
        var pos = 0

        out[pos++] = packet.version.toByte()
        out[pos++] = packet.type.toByte()
        out[pos++] = packet.ttl.toByte()

        val ts = packet.timestamp.toLong()
        for (shift in 56 downTo 0 step 8) {
            out[pos++] = (ts ushr shift).toByte()
        }

        var flags: UByte = 0u
        if (recipientID != null) flags = flags or Flags.HAS_RECIPIENT
        if (signature != null) flags = flags or Flags.HAS_SIGNATURE
        if (isCompressed) flags = flags or Flags.IS_COMPRESSED
        if (routeCount > 0) flags = flags or Flags.HAS_ROUTE
        out[pos++] = flags.toByte()

        if (isV2) {
            for (shift in 24 downTo 0 step 8) out[pos++] = (payloadDataSize ushr shift).toByte()
        } else {
            out[pos++] = (payloadDataSize ushr 8).toByte()
            out[pos++] = payloadDataSize.toByte()
        }

        System.arraycopy(packet.senderID, 0, out, pos, minOf(packet.senderID.size, SENDER_ID_SIZE))
        pos += SENDER_ID_SIZE

        if (recipientID != null) {
            System.arraycopy(recipientID, 0, out, pos, minOf(recipientID.size, RECIPIENT_ID_SIZE))
            pos += RECIPIENT_ID_SIZE
        }

        if (routeCount > 0 && routeList != null) {
            out[pos++] = routeCount.toByte()
            for (i in 0 until routeCount) {
                val hop = routeList[i]
                System.arraycopy(hop, 0, out, pos, minOf(hop.size, SENDER_ID_SIZE))
                pos += SENDER_ID_SIZE
            }
        }

        if (isCompressed && originalSize != null) {
            if (isV2) {
                for (shift in 24 downTo 0 step 8) out[pos++] = (originalSize ushr shift).toByte()
            } else {
                out[pos++] = (originalSize ushr 8).toByte()
                out[pos++] = originalSize.toByte()
            }
        }
        System.arraycopy(payload, 0, out, pos, payload.size)
        pos += payload.size

        if (signature != null && signatureBytes > 0) {
            System.arraycopy(signature, 0, out, pos, signatureBytes)
            pos += signatureBytes
        }

        if (finalSize > pos) {
            out.fill((finalSize - pos).toByte(), pos, finalSize)
        }
        return out
    }

    fun decode(data: ByteArray): BitchatPacket? {
        decodeCore(data)?.let { return it }
        val unpadded = MessagePadding.unpad(data)
        if (unpadded === data) return null
        return decodeCore(unpadded)
    }

    private fun decodeCore(raw: ByteArray): BitchatPacket? {
        if (raw.size < HEADER_SIZE_V1 + SENDER_ID_SIZE) return null
        return try {
            val buffer = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
            val version = buffer.get().toUByte()
            if (version != 1u.toUByte() && version != 2u.toUByte()) return null
            val isV2 = version >= 2u.toUByte()
            val hdrSize = headerSize(version)
            if (raw.size < hdrSize + SENDER_ID_SIZE) return null

            val type = buffer.get().toUByte()
            val ttl = buffer.get().toUByte()
            val timestamp = buffer.getLong().toULong()
            val flags = buffer.get().toUByte()

            val hasRecipient = (flags and Flags.HAS_RECIPIENT) != 0u.toUByte()
            val hasSignature = (flags and Flags.HAS_SIGNATURE) != 0u.toUByte()
            val isCompressed = (flags and Flags.IS_COMPRESSED) != 0u.toUByte()
            val hasRoute = isV2 && (flags and Flags.HAS_ROUTE) != 0u.toUByte()

            val payloadLength = if (isV2) {
                buffer.getInt().toUInt()
            } else {
                buffer.getShort().toUShort().toUInt()
            }
            if (payloadLength > MAX_PAYLOAD_BYTES.toUInt()) return null

            val senderID = ByteArray(SENDER_ID_SIZE)
            if (buffer.remaining() < SENDER_ID_SIZE) return null
            buffer.get(senderID)

            val recipientID = if (hasRecipient) {
                if (buffer.remaining() < RECIPIENT_ID_SIZE) return null
                ByteArray(RECIPIENT_ID_SIZE).also(buffer::get)
            } else null

            val route = if (hasRoute) {
                if (buffer.remaining() < 1) return null
                val count = buffer.get().toInt() and 0xFF
                if (buffer.remaining() < count * SENDER_ID_SIZE) return null
                List(count) { ByteArray(SENDER_ID_SIZE).also(buffer::get) }
            } else null

            val payloadLenInt = payloadLength.toInt()
            val expectedTrailingBytes = payloadLenInt + if (hasSignature) SIGNATURE_SIZE else 0
            // Strict exact consumption BEFORE allocating or decompressing payload bytes.
            if (buffer.remaining() != expectedTrailingBytes) return null

            val payload: ByteArray
            val wirePayload: WirePayload
            if (isCompressed) {
                val sizeBytes = if (isV2) 4 else 2
                if (payloadLenInt <= sizeBytes) return null
                val origSize = if (isV2) {
                    buffer.getInt()
                } else {
                    buffer.getShort().toInt() and 0xFFFF
                }
                val compressedBytes = ByteArray(payloadLenInt - sizeBytes)
                buffer.get(compressedBytes)
                val inflated = CompressionCodec.decompress(compressedBytes, origSize, MAX_PAYLOAD_BYTES)
                    ?: return null
                payload = inflated
                wirePayload = WirePayload(bytes = compressedBytes, compressed = true, forPayload = inflated)
            } else {
                val rawPayload = ByteArray(payloadLenInt)
                buffer.get(rawPayload)
                payload = rawPayload
                wirePayload = WirePayload(bytes = rawPayload, compressed = false, forPayload = rawPayload)
            }

            val signature = if (hasSignature) {
                if (buffer.remaining() < SIGNATURE_SIZE) return null
                ByteArray(SIGNATURE_SIZE).also(buffer::get)
            } else null

            // Strict exact consumption — prevents treating unstripped padding as valid trailing bytes.
            if (buffer.remaining() != 0) return null

            BitchatPacket(
                version = version,
                type = type,
                senderID = senderID,
                recipientID = recipientID,
                timestamp = timestamp,
                payload = payload,
                signature = signature,
                ttl = ttl,
                route = route,
                wirePayload = wirePayload,
            )
        } catch (_: Exception) {
            null
        }
    }
}
