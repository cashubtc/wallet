import Foundation
import Security

/// Wire-compatible bitchat `FRAGMENT (0x20)` payload (13-byte header + chunk data).
struct BitchatFragmentPayload: Equatable, Sendable {
    static let fragmentIDSize = 8
    static let headerSize = 13

    let fragmentID: Data
    let index: Int
    let total: Int
    let originalType: UInt8
    let data: Data

    func encode() -> Data {
        precondition(fragmentID.count == Self.fragmentIDSize)
        precondition((0...0xFFFF).contains(index) && (1...0xFFFF).contains(total) && index < total)
        var out = Data(capacity: Self.headerSize + data.count)
        out.append(fragmentID)
        out.append(UInt8((index >> 8) & 0xFF))
        out.append(UInt8(index & 0xFF))
        out.append(UInt8((total >> 8) & 0xFF))
        out.append(UInt8(total & 0xFF))
        out.append(originalType)
        out.append(data)
        return out
    }

    static func generateFragmentId() -> Data {
        var bytes = [UInt8](repeating: 0, count: fragmentIDSize)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        if status != errSecSuccess {
            for i in 0..<bytes.count {
                bytes[i] = UInt8.random(in: 0...255)
            }
        }
        return Data(bytes)
    }

    static func decode(_ raw: Data) -> BitchatFragmentPayload? {
        guard raw.count > headerSize else { return nil }
        let bytes = Array(raw)
        let id = Data(bytes[0..<fragmentIDSize])
        let index = (Int(bytes[8]) << 8) | Int(bytes[9])
        let total = (Int(bytes[10]) << 8) | Int(bytes[11])
        guard total > 0, index < total else { return nil }
        let originalType = bytes[12]
        let payloadData = Data(bytes[headerSize..<bytes.count])
        return BitchatFragmentPayload(
            fragmentID: id,
            index: index,
            total: total,
            originalType: originalType,
            data: payloadData
        )
    }
}

/// Splits oversized packets into `FRAGMENT (0x20)` packets and reassembles inbound fragments
/// with strict memory and timeout bounds.
final class BitchatFragmentReassembler: @unchecked Sendable {
    static let defaultFragmentThresholdBytes = 450
    static let defaultMaxFragmentDataBytes = 380
    static let minFragmentWireBytes = 96
    private static let fragmentWireOverheadBytes = 45
    private static let minFragmentDataBytes = 48
    private static let maxActiveSetsPerSender = 8

    private final class PendingSet {
        let total: Int
        let originalType: UInt8
        let createdAtMs: Int64
        var chunks: [Int: Data] = [:]
        var totalBytes: Int = 0

        init(total: Int, originalType: UInt8, createdAtMs: Int64) {
            self.total = total
            self.originalType = originalType
            self.createdAtMs = createdAtMs
        }
    }

    private let maxFragmentDataBytes: Int
    private let maxFragmentsPerSet: Int
    private let maxActiveSets: Int
    private let maxTotalBytesPerSet: Int
    private let timeoutMs: Int64
    private let clockMs: @Sendable () -> Int64

    private let lock = NSLock()
    private var sets: [String: PendingSet] = [:]
    private var setOrder: [String] = []

    init(
        maxFragmentDataBytes: Int = defaultMaxFragmentDataBytes,
        maxFragmentsPerSet: Int = 256,
        maxActiveSets: Int = 64,
        maxTotalBytesPerSet: Int = 262_144,
        timeoutMs: Int64 = 30_000,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.maxFragmentDataBytes = maxFragmentDataBytes
        self.maxFragmentsPerSet = maxFragmentsPerSet
        self.maxActiveSets = maxActiveSets
        self.maxTotalBytesPerSet = maxTotalBytesPerSet
        self.timeoutMs = timeoutMs
        self.clockMs = clockMs
    }

    /// Fragments `packet` if its encoded unpadded wire representation exceeds `mtuThresholdBytes`.
    /// Scales fragment payload size to fit within `mtuThresholdBytes` (e.g. 182B ATT payload
    /// on iOS peers) so no fragment exceeds the link's negotiated MTU.
    func fragmentIfNeeded(
        _ packet: BitchatPacket,
        mtuThresholdBytes: Int = defaultFragmentThresholdBytes
    ) -> [BitchatPacket] {
        let effectiveThreshold = max(mtuThresholdBytes, Self.minFragmentWireBytes)
        guard let fullEncoded = BitchatBinaryProtocol.encode(packet, padding: false) else {
            return [packet]
        }
        if fullEncoded.count <= effectiveThreshold {
            return [packet]
        }

        let chunkDataLimit = min(
            maxFragmentDataBytes,
            max(effectiveThreshold - Self.fragmentWireOverheadBytes, Self.minFragmentDataBytes)
        )
        let fragId = BitchatFragmentPayload.generateFragmentId()
        var chunks: [Data] = []
        var offset = 0
        while offset < fullEncoded.count {
            let end = min(offset + chunkDataLimit, fullEncoded.count)
            chunks.append(fullEncoded.subdata(in: offset..<end))
            offset = end
        }
        return chunks.enumerated().map { idx, chunk in
            let payload = BitchatFragmentPayload(
                fragmentID: fragId,
                index: idx,
                total: chunks.count,
                originalType: packet.type,
                data: chunk
            ).encode()
            return BitchatPacket(
                version: 1,
                type: BitchatMessageType.fragment.rawValue,
                senderID: packet.senderID,
                recipientID: packet.recipientID,
                timestamp: packet.timestamp,
                payload: payload,
                signature: nil,
                ttl: packet.ttl
            )
        }
    }

    /// Feeds an incoming `FRAGMENT (0x20)` packet. Returns the reassembled inner `BitchatPacket`
    /// when all chunks have arrived, or `nil` if still incomplete or invalid.
    func onFragment(_ packet: BitchatPacket) -> BitchatPacket? {
        guard packet.type == BitchatMessageType.fragment.rawValue else { return nil }
        guard let frag = BitchatFragmentPayload.decode(packet.payload) else { return nil }
        guard frag.total > 1, frag.total <= maxFragmentsPerSet else { return nil }
        guard frag.originalType != BitchatMessageType.fragment.rawValue else { return nil }

        let now = clockMs()
        let senderPrefix = "\(packet.senderPeerId.lowercased()):"
        let key = "\(senderPrefix)\(BitchatHex.encode(frag.fragmentID))"

        return lock.withLock {
            pruneExpiredLocked(nowMs: now)
            let set: PendingSet
            if let existing = sets[key] {
                set = existing
            } else {
                let senderKeys = setOrder.filter { $0.hasPrefix(senderPrefix) }
                if senderKeys.count >= Self.maxActiveSetsPerSender, let oldestSenderKey = senderKeys.first {
                    removeKeyLocked(oldestSenderKey)
                }
                while sets.count >= maxActiveSets, let oldest = setOrder.first {
                    removeKeyLocked(oldest)
                }
                let created = PendingSet(total: frag.total, originalType: frag.originalType, createdAtMs: now)
                sets[key] = created
                setOrder.append(key)
                set = created
            }

            guard set.total == frag.total, set.originalType == frag.originalType else {
                return nil
            }
            if set.chunks[frag.index] == nil {
                if set.totalBytes + frag.data.count > maxTotalBytesPerSet {
                    removeKeyLocked(key)
                    return nil
                }
                set.chunks[frag.index] = frag.data
                set.totalBytes += frag.data.count
            }
            guard set.chunks.count == set.total else { return nil }
            removeKeyLocked(key)

            var assembled = Data(capacity: set.totalBytes)
            for i in 0..<set.total {
                guard let chunk = set.chunks[i] else { return nil }
                assembled.append(chunk)
            }
            guard let decoded = BitchatBinaryProtocol.decode(assembled) else { return nil }
            guard decoded.type == set.originalType,
                  decoded.type != BitchatMessageType.fragment.rawValue else { return nil }
            guard decoded.senderPeerId.caseInsensitiveCompare(packet.senderPeerId) == .orderedSame else {
                return nil
            }
            return decoded
        }
    }

    func clear() {
        lock.withLock {
            sets.removeAll()
            setOrder.removeAll()
        }
    }

    private func removeKeyLocked(_ key: String) {
        sets.removeValue(forKey: key)
        if let idx = setOrder.firstIndex(of: key) {
            setOrder.remove(at: idx)
        }
    }

    private func pruneExpiredLocked(nowMs: Int64) {
        let expired = setOrder.filter { key in
            guard let set = sets[key] else { return true }
            return nowMs - set.createdAtMs > timeoutMs
        }
        for key in expired {
            removeKeyLocked(key)
        }
    }
}
