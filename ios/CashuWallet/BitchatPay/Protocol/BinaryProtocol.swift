import Compression
import Foundation

/// Privacy-preserving PKCS#7 padding identical to bitchat iOS and Android.
enum BitchatMessagePadding {
    private static let blockSizes = [256, 512, 1024, 2048]

    static func optimalBlockSize(for dataSize: Int) -> Int {
        let total = dataSize + 16
        for block in blockSizes where total <= block {
            return block
        }
        return dataSize
    }

    static func unpad(_ data: Data) -> Data {
        guard let last = data.last else { return data }
        let padLen = Int(last)
        guard padLen > 0, padLen <= data.count else { return data }
        let start = data.count - padLen
        for i in start..<data.count {
            if data[data.index(data.startIndex, offsetBy: i)] != last {
                return data
            }
        }
        return data.prefix(start)
    }
}

/// Raw DEFLATE compression (RFC 1951 via Apple's `COMPRESSION_ZLIB`),
/// wire-identical to bitchat iOS and Android `Deflater(DEFAULT_COMPRESSION, true)`.
enum BitchatCompressionCodec {
    private static let compressionThreshold = 100
    private static let maxDeflateRatio: Int64 = 50

    static func shouldCompress(_ data: Data) -> Bool {
        guard data.count >= compressionThreshold else { return false }
        var w0: UInt64 = 0
        var w1: UInt64 = 0
        var w2: UInt64 = 0
        var w3: UInt64 = 0
        var unique = 0
        let denom = Double(min(data.count, 256))
        for b in data {
            let v = Int(b)
            let bit: UInt64 = 1 << UInt64(v & 63)
            let added: Bool
            switch v >> 6 {
            case 0:
                if (w0 & bit) == 0 { w0 |= bit; added = true } else { added = false }
            case 1:
                if (w1 & bit) == 0 { w1 |= bit; added = true } else { added = false }
            case 2:
                if (w2 & bit) == 0 { w2 |= bit; added = true } else { added = false }
            default:
                if (w3 & bit) == 0 { w3 |= bit; added = true } else { added = false }
            }
            if added {
                unique += 1
                if Double(unique) / denom >= 0.9 { return false }
            }
        }
        return true
    }

    static func compress(_ data: Data) -> Data? {
        guard data.count >= compressionThreshold else { return nil }
        let destinationCapacity = data.count
        var destination = Data(count: destinationCapacity)
        let compressedSize: Int = destination.withUnsafeMutableBytes { dstRaw in
            guard let dstPtr = dstRaw.bindMemory(to: UInt8.self).baseAddress else { return 0 }
            return data.withUnsafeBytes { srcRaw in
                guard let srcPtr = srcRaw.bindMemory(to: UInt8.self).baseAddress else { return 0 }
                return compression_encode_buffer(
                    dstPtr,
                    destinationCapacity,
                    srcPtr,
                    data.count,
                    nil,
                    COMPRESSION_ZLIB
                )
            }
        }
        guard compressedSize > 0,
              compressedSize < data.count,
              Int64(data.count) <= Int64(compressedSize) * maxDeflateRatio
        else {
            return nil
        }
        destination.count = compressedSize
        return destination
    }

    static func decompress(_ compressed: Data, expectedSize: Int, maxAllowedSize: Int) -> Data? {
        guard expectedSize > 0,
              expectedSize <= maxAllowedSize,
              !compressed.isEmpty,
              Int64(expectedSize) <= Int64(compressed.count) * maxDeflateRatio
        else {
            return nil
        }

        // Allocate expectedSize + 1 so we can detect streams whose inflated length exceeds expectedSize.
        let probeCapacity = expectedSize + 1
        var destination = Data(count: probeCapacity)
        let decodedSize: Int = destination.withUnsafeMutableBytes { dstRaw in
            guard let dstPtr = dstRaw.bindMemory(to: UInt8.self).baseAddress else { return 0 }
            return compressed.withUnsafeBytes { srcRaw in
                guard let srcPtr = srcRaw.bindMemory(to: UInt8.self).baseAddress else { return 0 }
                return compression_decode_buffer(
                    dstPtr,
                    probeCapacity,
                    srcPtr,
                    compressed.count,
                    nil,
                    COMPRESSION_ZLIB
                )
            }
        }
        guard decodedSize == expectedSize else { return nil }
        destination.count = expectedSize
        return destination
    }
}

/// Wire-compatible binary encoder/decoder for `BitchatPacket` (v1 & v2).
enum BitchatBinaryProtocol {
    static let headerSizeV1 = 14
    static let headerSizeV2 = 16
    static let senderIDSize = 8
    static let recipientIDSize = 8
    static let signatureSize = 64
    private static let maxPayloadBytes = 1_048_576 // 1 MiB ceiling for payment payloads

    enum Flags {
        static let hasRecipient: UInt8 = 0x01
        static let hasSignature: UInt8 = 0x02
        static let isCompressed: UInt8 = 0x04
        static let hasRoute: UInt8 = 0x08
    }

    static func headerSize(for version: UInt8) -> Int? {
        switch version {
        case 1: return headerSizeV1
        case 2: return headerSizeV2
        default: return nil
        }
    }

    static func encode(_ packet: BitchatPacket, padding: Bool = true, maxPaddedBytes: Int? = nil) -> Data? {
        guard packet.payload.count <= maxPayloadBytes else { return nil }

        var payload = packet.payload
        var originalSize: Int? = nil
        var isCompressed = false

        if let wire = packet.wirePayload, wire.forPayload == packet.payload {
            if wire.compressed {
                payload = wire.bytes
                originalSize = packet.payload.count
                isCompressed = true
            }
        } else if BitchatCompressionCodec.shouldCompress(payload),
                  let compressed = BitchatCompressionCodec.compress(payload) {
            originalSize = payload.count
            payload = compressed
            isCompressed = true
        }

        let isV2 = packet.version >= 2
        let hdrSize = isV2 ? headerSizeV2 : headerSizeV1
        let recipientID = packet.recipientID
        let signature = packet.signature
        let routeList: [Data]? = isV2 ? packet.route.flatMap { $0.isEmpty ? nil : $0 } : nil
        let routeCount = min(routeList?.count ?? 0, 255)
        let recipientBytes = recipientID != nil ? recipientIDSize : 0
        let signatureBytes = signature.map { min($0.count, signatureSize) } ?? 0
        let sizeFieldBytes = isCompressed ? (isV2 ? 4 : 2) : 0
        let payloadDataSize = payload.count + sizeFieldBytes

        if !isV2 && (payloadDataSize > 0xFFFF || (originalSize ?? 0) > 0xFFFF) {
            return nil
        }

        let routeBytes = routeCount > 0 ? (1 + routeCount * senderIDSize) : 0
        let unpaddedSize = hdrSize + senderIDSize + recipientBytes + routeBytes + payloadDataSize + signatureBytes

        let finalSize: Int
        if padding {
            let optimal = BitchatMessagePadding.optimalBlockSize(for: unpaddedSize)
            let padNeeded = optimal - unpaddedSize
            let fitsLimit = maxPaddedBytes.map { optimal <= $0 } ?? true
            finalSize = ((1...255).contains(padNeeded) && fitsLimit) ? optimal : unpaddedSize
        } else {
            finalSize = unpaddedSize
        }

        var out = Data(capacity: finalSize)
        out.append(packet.version)
        out.append(packet.type)
        out.append(packet.ttl)

        let ts = packet.timestamp
        for shift in stride(from: 56, through: 0, by: -8) {
            out.append(UInt8((ts >> UInt64(shift)) & 0xFF))
        }

        var flags: UInt8 = 0
        if recipientID != nil { flags |= Flags.hasRecipient }
        if signature != nil { flags |= Flags.hasSignature }
        if isCompressed { flags |= Flags.isCompressed }
        if routeCount > 0 { flags |= Flags.hasRoute }
        out.append(flags)

        if isV2 {
            for shift in stride(from: 24, through: 0, by: -8) {
                out.append(UInt8((payloadDataSize >> shift) & 0xFF))
            }
        } else {
            out.append(UInt8((payloadDataSize >> 8) & 0xFF))
            out.append(UInt8(payloadDataSize & 0xFF))
        }

        appendFixed(packet.senderID, length: senderIDSize, to: &out)

        if let recipientID {
            appendFixed(recipientID, length: recipientIDSize, to: &out)
        }

        if routeCount > 0, let routeList {
            out.append(UInt8(routeCount))
            for i in 0..<routeCount {
                appendFixed(routeList[i], length: senderIDSize, to: &out)
            }
        }

        if isCompressed, let originalSize {
            if isV2 {
                for shift in stride(from: 24, through: 0, by: -8) {
                    out.append(UInt8((originalSize >> shift) & 0xFF))
                }
            } else {
                out.append(UInt8((originalSize >> 8) & 0xFF))
                out.append(UInt8(originalSize & 0xFF))
            }
        }
        out.append(payload)

        if let signature, signatureBytes > 0 {
            out.append(signature.prefix(signatureBytes))
        }

        if finalSize > out.count {
            let padByte = UInt8(finalSize - out.count)
            out.append(contentsOf: repeatElement(padByte, count: finalSize - out.count))
        }

        return out
    }

    static func decode(_ data: Data) -> BitchatPacket? {
        if let decoded = decodeCore(data) {
            return decoded
        }
        let unpadded = BitchatMessagePadding.unpad(data)
        if unpadded.count == data.count {
            return nil
        }
        return decodeCore(unpadded)
    }

    private static func decodeCore(_ raw: Data) -> BitchatPacket? {
        guard raw.count >= headerSizeV1 + senderIDSize else { return nil }
        let bytes = Array(raw)
        var pos = 0

        let version = bytes[pos]; pos += 1
        guard version == 1 || version == 2 else { return nil }
        let isV2 = version >= 2
        let hdrSize = isV2 ? headerSizeV2 : headerSizeV1
        guard bytes.count >= hdrSize + senderIDSize else { return nil }

        let type = bytes[pos]; pos += 1
        let ttl = bytes[pos]; pos += 1

        var timestamp: UInt64 = 0
        for _ in 0..<8 {
            timestamp = (timestamp << 8) | UInt64(bytes[pos])
            pos += 1
        }

        let flags = bytes[pos]; pos += 1
        let hasRecipient = (flags & Flags.hasRecipient) != 0
        let hasSignature = (flags & Flags.hasSignature) != 0
        let isCompressed = (flags & Flags.isCompressed) != 0
        let hasRoute = isV2 && (flags & Flags.hasRoute) != 0

        let payloadLength: UInt32
        if isV2 {
            payloadLength =
                (UInt32(bytes[pos]) << 24) |
                (UInt32(bytes[pos + 1]) << 16) |
                (UInt32(bytes[pos + 2]) << 8) |
                UInt32(bytes[pos + 3])
            pos += 4
        } else {
            payloadLength = (UInt32(bytes[pos]) << 8) | UInt32(bytes[pos + 1])
            pos += 2
        }
        guard payloadLength <= UInt32(maxPayloadBytes) else { return nil }

        guard bytes.count - pos >= senderIDSize else { return nil }
        let senderID = Data(bytes[pos..<(pos + senderIDSize)])
        pos += senderIDSize

        var recipientID: Data? = nil
        if hasRecipient {
            guard bytes.count - pos >= recipientIDSize else { return nil }
            recipientID = Data(bytes[pos..<(pos + recipientIDSize)])
            pos += recipientIDSize
        }

        var route: [Data]? = nil
        if hasRoute {
            guard bytes.count - pos >= 1 else { return nil }
            let count = Int(bytes[pos]); pos += 1
            guard bytes.count - pos >= count * senderIDSize else { return nil }
            var hops: [Data] = []
            hops.reserveCapacity(count)
            for _ in 0..<count {
                hops.append(Data(bytes[pos..<(pos + senderIDSize)]))
                pos += senderIDSize
            }
            route = hops
        }

        let payloadLenInt = Int(payloadLength)
        let expectedTrailing = payloadLenInt + (hasSignature ? signatureSize : 0)
        // Strict exact consumption BEFORE allocating or decompressing payload bytes.
        guard bytes.count - pos == expectedTrailing else { return nil }

        let payload: Data
        let wirePayload: BitchatWirePayload
        if isCompressed {
            let sizeBytes = isV2 ? 4 : 2
            guard payloadLenInt > sizeBytes else { return nil }
            let origSize: Int
            if isV2 {
                let rawOrig =
                    (UInt32(bytes[pos]) << 24) |
                    (UInt32(bytes[pos + 1]) << 16) |
                    (UInt32(bytes[pos + 2]) << 8) |
                    UInt32(bytes[pos + 3])
                guard rawOrig <= UInt32(maxPayloadBytes) else { return nil }
                origSize = Int(rawOrig)
                pos += 4
            } else {
                origSize = (Int(bytes[pos]) << 8) | Int(bytes[pos + 1])
                pos += 2
            }
            let compressedLen = payloadLenInt - sizeBytes
            let compressedBytes = Data(bytes[pos..<(pos + compressedLen)])
            pos += compressedLen
            guard let inflated = BitchatCompressionCodec.decompress(
                compressedBytes,
                expectedSize: origSize,
                maxAllowedSize: maxPayloadBytes
            ) else {
                return nil
            }
            payload = inflated
            wirePayload = BitchatWirePayload(bytes: compressedBytes, compressed: true, forPayload: inflated)
        } else {
            let rawPayload = Data(bytes[pos..<(pos + payloadLenInt)])
            pos += payloadLenInt
            payload = rawPayload
            wirePayload = BitchatWirePayload(bytes: rawPayload, compressed: false, forPayload: rawPayload)
        }

        var signature: Data? = nil
        if hasSignature {
            guard bytes.count - pos >= signatureSize else { return nil }
            signature = Data(bytes[pos..<(pos + signatureSize)])
            pos += signatureSize
        }

        guard pos == bytes.count else { return nil }

        return BitchatPacket(
            version: version,
            type: type,
            senderID: senderID,
            recipientID: recipientID,
            timestamp: timestamp,
            payload: payload,
            signature: signature,
            ttl: ttl,
            route: route,
            wirePayload: wirePayload
        )
    }

    private static func appendFixed(_ data: Data, length: Int, to out: inout Data) {
        let count = min(data.count, length)
        if count > 0 {
            out.append(data.prefix(count))
        }
        if count < length {
            out.append(contentsOf: repeatElement(0, count: length - count))
        }
    }
}
