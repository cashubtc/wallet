import Foundation

enum BitchatHex {
    private static let hexChars: [UInt8] = Array("0123456789abcdef".utf8)

    static func encode(_ data: Data) -> String {
        var out = [UInt8]()
        out.reserveCapacity(data.count * 2)
        for b in data {
            out.append(hexChars[Int(b >> 4)])
            out.append(hexChars[Int(b & 0x0F)])
        }
        return String(decoding: out, as: UTF8.self)
    }

    static func decode(_ hex: String) -> Data? {
        let clean = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        guard clean.count % 2 == 0 else { return nil }
        let utf8 = Array(clean.utf8)
        var out = Data(capacity: utf8.count / 2)
        var idx = 0
        while idx < utf8.count {
            guard let hi = nibble(utf8[idx]), let lo = nibble(utf8[idx + 1]) else {
                return nil
            }
            out.append((hi << 4) | lo)
            idx += 2
        }
        return out
    }

    static func peerIdToBytes(_ peerId: String) -> Data {
        var out = Data(repeating: 0, count: 8)
        let clean = peerId.trimmingCharacters(in: .whitespacesAndNewlines)
        let prefixHex = String(clean.prefix(16))
        if let decoded = decode(prefixHex) {
            let count = min(decoded.count, 8)
            if count > 0 {
                out.replaceSubrange(0..<count, with: decoded.prefix(count))
            }
        }
        return out
    }

    static func bytesToPeerId(_ bytes: Data) -> String {
        var padded = Data(repeating: 0, count: 8)
        let count = min(bytes.count, 8)
        if count > 0 {
            padded.replaceSubrange(0..<count, with: bytes.prefix(count))
        }
        return encode(padded)
    }

    private static func nibble(_ byte: UInt8) -> UInt8? {
        switch byte {
        case 48...57: return byte - 48           // '0'...'9'
        case 97...102: return byte - 97 + 10     // 'a'...'f'
        case 65...70: return byte - 65 + 10      // 'A'...'F'
        default: return nil
        }
    }
}
