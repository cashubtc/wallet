import Foundation

struct Nut18BitchatTransport: Equatable, Sendable {
    let noisePublicKeyHex: String
    let signingPublicKeyHex: String?
}

struct DecodedNut18BitchatRequest: Equatable, Sendable {
    let id: String?
    let amount: Int64?
    let unit: String?
    let singleUse: Bool?
    let mints: [String]
    let description: String?
    let bitchatTransport: Nut18BitchatTransport?
}

/// Self-contained NUT-18 `creqA` CBOR encoder/decoder for bitchat transport requests.
///
/// Transport entry format:
/// ```json
/// {
///   "t": "bitchat",
///   "a": "<64-char hex Noise static pubkey>",
///   "g": [["s", "<64-char hex Ed25519 signing pubkey>"]]
/// }
/// ```
enum Nut18BitchatCodec {
    static let transportType = "bitchat"
    static let tagSigningKey = "s"
    private static let creqAPrefix = "creqA"

    static func buildRequest(
        id: String,
        amount: Int64?,
        unit: String?,
        singleUse: Bool? = nil,
        mints: [String] = [],
        description: String? = nil,
        noisePublicKeyHex: String,
        signingPublicKeyHex: String
    ) -> String {
        let cleanNoise = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let cleanSigning = signingPublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        precondition(isHex64(cleanNoise), "Bitchat Noise public key must be 32 hex-encoded bytes.")
        precondition(isHex64(cleanSigning), "Bitchat signing public key must be 32 hex-encoded bytes.")

        let transportMap = CborVal.map([
            (.text("t"), .text(transportType)),
            (.text("a"), .text(cleanNoise)),
            (.text("g"), .array([.array([.text(tagSigningKey), .text(cleanSigning)])])),
        ])

        var fields: [(CborVal, CborVal)] = [(.text("i"), .text(id))]
        if let amount, amount > 0 {
            fields.append((.text("a"), .uint(UInt64(amount))))
        }
        if let unit, !unit.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            fields.append((.text("u"), .text(unit)))
        }
        if let singleUse {
            fields.append((.text("s"), .bool(singleUse)))
        }
        if !mints.isEmpty {
            fields.append((.text("m"), .array(mints.map(CborVal.text))))
        }
        if let description, !description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            fields.append((.text("d"), .text(description)))
        }
        fields.append((.text("t"), .array([transportMap])))

        let cbor = encodeCbor(.map(fields))
        return creqAPrefix + encodeBase64URL(cbor)
    }

    static func decodeRequest(_ raw: String) -> DecodedNut18BitchatRequest? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let body: String
        if trimmed.lowercased().hasPrefix("cashu://") {
            body = String(trimmed.dropFirst(8))
        } else if trimmed.lowercased().hasPrefix("cashu:") {
            body = String(trimmed.dropFirst(6))
        } else {
            body = trimmed
        }
        guard body.lowercased().hasPrefix(creqAPrefix.lowercased()) else { return nil }
        let payloadB64 = String(body.dropFirst(creqAPrefix.count))
        guard let cborBytes = decodeBase64URL(payloadB64) else { return nil }

        var reader = CborReader(bytes: Array(cborBytes))
        guard let root = try? reader.read(), reader.isFullyConsumed,
              case .map(let rootEntries) = root
        else {
            return nil
        }

        var map: [String: CborVal] = [:]
        for (k, v) in rootEntries {
            if case .text(let key) = k {
                map[key] = v
            }
        }

        let id: String? = {
            if case .text(let s) = map["i"] { return s }
            return nil
        }()

        let amount: Int64?
        if let rawAmount = map["a"] {
            guard case .uint(let u) = rawAmount, u <= UInt64(Int64.max) else { return nil }
            amount = Int64(u)
        } else {
            amount = nil
        }

        let unit: String? = {
            if case .text(let s) = map["u"] { return s }
            return nil
        }()

        let singleUse: Bool? = {
            if case .bool(let b) = map["s"] { return b }
            return nil
        }()

        let description: String? = {
            if case .text(let s) = map["d"] { return sanitizeDescription(s) }
            return nil
        }()

        let mints: [String] = {
            guard case .array(let items) = map["m"] else { return [] }
            return items.compactMap { item in
                if case .text(let s) = item { return s }
                return nil
            }
        }()

        let bitchatTransport: Nut18BitchatTransport? = {
            guard case .array(let items) = map["t"] else { return nil }
            for item in items {
                guard case .map(let entries) = item else { continue }
                var tMap: [String: CborVal] = [:]
                for (k, v) in entries {
                    if case .text(let key) = k { tMap[key] = v }
                }
                guard case .text(let type) = tMap["t"],
                      type.caseInsensitiveCompare(transportType) == .orderedSame
                else { continue }
                guard case .text(let targetRaw) = tMap["a"] else { continue }
                let target = targetRaw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                guard isHex64(target) else { continue }

                var signingKey: String? = nil
                if case .array(let tagItems) = tMap["g"] {
                    for tagEntry in tagItems {
                        guard case .array(let pair) = tagEntry, pair.count >= 2,
                              case .text(let k) = pair[0], k == tagSigningKey,
                              case .text(let vRaw) = pair[1]
                        else { continue }
                        let v = vRaw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                        if isHex64(v) {
                            signingKey = v
                            break
                        }
                    }
                }
                return Nut18BitchatTransport(noisePublicKeyHex: target, signingPublicKeyHex: signingKey)
            }
            return nil
        }()

        return DecodedNut18BitchatRequest(
            id: id,
            amount: amount,
            unit: unit,
            singleUse: singleUse,
            mints: mints,
            description: description,
            bitchatTransport: bitchatTransport
        )
    }

    private static func isHex64(_ value: String) -> Bool {
        value.count == 64 && value.utf8.allSatisfy { b in
            (48...57).contains(b) || (97...102).contains(b) || (65...70).contains(b)
        }
    }

    private static func encodeBase64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func decodeBase64URL(_ string: String) -> Data? {
        var s = string
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = s.count % 4
        if rem == 1 { return nil }
        if rem > 0 {
            s.append(String(repeating: "=", count: 4 - rem))
        }
        return Data(base64Encoded: s)
    }

    private indirect enum CborVal {
        case uint(UInt64)
        case text(String)
        case bool(Bool)
        case array([CborVal])
        case map([(CborVal, CborVal)])
        case null
        case bytes(Data)
    }

    private static func encodeCbor(_ value: CborVal) -> Data {
        var out = Data()
        encodeInto(value, into: &out)
        return out
    }

    private static func encodeInto(_ value: CborVal, into out: inout Data) {
        switch value {
        case .uint(let n):
            writeHeader(major: 0, length: n, into: &out)
        case .bytes(let data):
            writeHeader(major: 2, length: UInt64(data.count), into: &out)
            out.append(data)
        case .text(let s):
            let bytes = Data(s.utf8)
            writeHeader(major: 3, length: UInt64(bytes.count), into: &out)
            out.append(bytes)
        case .array(let items):
            writeHeader(major: 4, length: UInt64(items.count), into: &out)
            for item in items { encodeInto(item, into: &out) }
        case .map(let entries):
            writeHeader(major: 5, length: UInt64(entries.count), into: &out)
            for (k, v) in entries {
                encodeInto(k, into: &out)
                encodeInto(v, into: &out)
            }
        case .bool(let b):
            out.append(b ? 0xF5 : 0xF4)
        case .null:
            out.append(0xF6)
        }
    }

    private static func writeHeader(major: UInt8, length: UInt64, into out: inout Data) {
        let m = major << 5
        if length < 24 {
            out.append(m | UInt8(length))
        } else if length < 0x100 {
            out.append(m | 24)
            out.append(UInt8(length))
        } else if length < 0x10000 {
            out.append(m | 25)
            out.append(UInt8((length >> 8) & 0xFF))
            out.append(UInt8(length & 0xFF))
        } else if length < 0x1_0000_0000 {
            out.append(m | 26)
            for shift in stride(from: 24, through: 0, by: -8) {
                out.append(UInt8((length >> UInt64(shift)) & 0xFF))
            }
        } else {
            out.append(m | 27)
            for shift in stride(from: 56, through: 0, by: -8) {
                out.append(UInt8((length >> UInt64(shift)) & 0xFF))
            }
        }
    }

    private struct CborReader {
        private static let maxDepth = 16
        private static let maxCollectionItems: UInt64 = 256

        private enum ReadError: Error {
            case malformed
        }

        let bytes: [UInt8]
        var pos: Int = 0

        var isFullyConsumed: Bool { pos == bytes.count }

        mutating func read(depth: Int = 0) throws -> CborVal {
            guard depth <= Self.maxDepth else { throw ReadError.malformed }
            let initial = try readByte()
            let major = initial >> 5
            let additional = initial & 0x1F
            switch major {
            case 0:
                let value = try readNonNegativeUInt64(additional)
                return .uint(value)
            case 2:
                let len = try readBoundedLength(additional)
                return .bytes(try readBytes(len))
            case 3:
                let len = try readBoundedLength(additional)
                let data = try readBytes(len)
                return .text(String(decoding: data, as: UTF8.self))
            case 4:
                let count = try readBoundedCollectionLength(additional, minBytesPerItem: 1)
                var items: [CborVal] = []
                items.reserveCapacity(count)
                for _ in 0..<count {
                    items.append(try read(depth: depth + 1))
                }
                return .array(items)
            case 5:
                let count = try readBoundedCollectionLength(additional, minBytesPerItem: 2)
                var entries: [(CborVal, CborVal)] = []
                entries.reserveCapacity(count)
                for _ in 0..<count {
                    let k = try read(depth: depth + 1)
                    let v = try read(depth: depth + 1)
                    entries.append((k, v))
                }
                return .map(entries)
            case 7:
                switch additional {
                case 20: return .bool(false)
                case 21: return .bool(true)
                case 22: return .null
                default: throw ReadError.malformed
                }
            default:
                throw ReadError.malformed
            }
        }

        private mutating func readNonNegativeUInt64(_ additional: UInt8) throws -> UInt64 {
            let value = try readRawLength(additional)
            guard value <= UInt64(Int64.max) else { throw ReadError.malformed }
            return value
        }

        private mutating func readBoundedLength(_ additional: UInt8) throws -> Int {
            let length = try readNonNegativeUInt64(additional)
            let remaining = UInt64(bytes.count - pos)
            guard length <= remaining, length <= UInt64(Int.max) else { throw ReadError.malformed }
            return Int(length)
        }

        private mutating func readBoundedCollectionLength(_ additional: UInt8, minBytesPerItem: UInt64) throws -> Int {
            let count = try readNonNegativeUInt64(additional)
            let remaining = UInt64(bytes.count - pos)
            guard count <= Self.maxCollectionItems,
                  count * minBytesPerItem <= remaining
            else { throw ReadError.malformed }
            return Int(count)
        }

        private mutating func readRawLength(_ additional: UInt8) throws -> UInt64 {
            if additional < 24 {
                return UInt64(additional)
            }
            switch additional {
            case 24:
                return UInt64(try readByte())
            case 25:
                let b0 = UInt64(try readByte())
                let b1 = UInt64(try readByte())
                return (b0 << 8) | b1
            case 26:
                var acc: UInt64 = 0
                for _ in 0..<4 { acc = (acc << 8) | UInt64(try readByte()) }
                return acc
            case 27:
                var acc: UInt64 = 0
                for _ in 0..<8 { acc = (acc << 8) | UInt64(try readByte()) }
                return acc
            default:
                throw ReadError.malformed
            }
        }

        private mutating func readBytes(_ len: Int) throws -> Data {
            guard len >= 0, pos + len <= bytes.count else { throw ReadError.malformed }
            let slice = Data(bytes[pos..<(pos + len)])
            pos += len
            return slice
        }

        private mutating func readByte() throws -> UInt8 {
            guard pos < bytes.count else { throw ReadError.malformed }
            let b = bytes[pos]
            pos += 1
            return b
        }
    }

    private static let maxDescriptionChars = 256

    private static func sanitizeDescription(_ raw: String) -> String? {
        var out = ""
        out.reserveCapacity(min(raw.count, maxDescriptionChars))
        var count = 0
        for scalar in raw.unicodeScalars {
            if count >= maxDescriptionChars { break }
            let v = scalar.value
            let isBidiControl = (0x202A...0x202E).contains(v) || (0x2066...0x2069).contains(v) || v == 0x200E || v == 0x200F
            let isIsoControl = v < 0x20 || (0x7F...0x9F).contains(v)
            if isBidiControl { continue }
            if isIsoControl {
                if v == 0x0A || v == 0x09 {
                    out.append(" ")
                    count += 1
                }
                continue
            }
            out.unicodeScalars.append(scalar)
            count += 1
        }
        let trimmed = out.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}
