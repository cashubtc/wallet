import Foundation

/// Unknown TLV extension preserved for forward compatibility with bitchat peers.
struct BitchatUnknownAnnouncementTlv: Equatable, Sendable {
    let type: Int
    let value: Data
}

/// Wire-compatible bitchat `ANNOUNCE (0x01)` TLV payload.
struct BitchatIdentityAnnouncement: Equatable, Sendable {
    let nickname: String
    let noisePublicKey: Data
    let signingPublicKey: Data
    var unknownTlvs: [BitchatUnknownAnnouncementTlv] = []

    private enum TlvType: UInt8 {
        case nickname = 0x01
        case noisePublicKey = 0x02
        case signingPublicKey = 0x03
    }

    func encode() -> Data? {
        let nickBytes = Data(nickname.utf8)
        guard nickBytes.count <= 255,
              noisePublicKey.count == 32,
              signingPublicKey.count == 32,
              unknownTlvs.allSatisfy({ $0.value.count <= 255 && (0...255).contains($0.type) })
        else {
            return nil
        }

        var out = Data()
        func append(_ type: UInt8, _ bytes: Data) {
            out.append(type)
            out.append(UInt8(bytes.count))
            out.append(bytes)
        }
        append(TlvType.nickname.rawValue, nickBytes)
        append(TlvType.noisePublicKey.rawValue, noisePublicKey)
        append(TlvType.signingPublicKey.rawValue, signingPublicKey)
        for tlv in unknownTlvs {
            append(UInt8(tlv.type), tlv.value)
        }
        return out
    }

    static func decode(_ data: Data) -> BitchatIdentityAnnouncement? {
        let bytes = Array(data)
        var offset = 0
        var nickname: String?
        var noiseKey: Data?
        var signingKey: Data?
        var unknowns: [BitchatUnknownAnnouncementTlv] = []

        while offset + 2 <= bytes.count {
            let typeRaw = bytes[offset]; offset += 1
            let length = Int(bytes[offset]); offset += 1
            guard offset + length <= bytes.count else { return nil }
            let value = Data(bytes[offset..<(offset + length)])
            offset += length

            switch TlvType(rawValue: typeRaw) {
            case .nickname:
                nickname = sanitizeNickname(String(decoding: value, as: UTF8.self))
            case .noisePublicKey:
                noiseKey = value
            case .signingPublicKey:
                signingKey = value
            case nil:
                unknowns.append(BitchatUnknownAnnouncementTlv(type: Int(typeRaw), value: value))
            }
        }
        guard offset == bytes.count,
              let nickname,
              let noiseKey, noiseKey.count == 32,
              let signingKey, signingKey.count == 32
        else {
            return nil
        }
        return BitchatIdentityAnnouncement(
            nickname: nickname,
            noisePublicKey: noiseKey,
            signingPublicKey: signingKey,
            unknownTlvs: unknowns
        )
    }

    private static func sanitizeNickname(_ raw: String) -> String {
        let bidiControls: Set<UInt32> = [
            0x202A, 0x202B, 0x202C, 0x202D, 0x202E,
            0x2066, 0x2067, 0x2068, 0x2069
        ]
        let filteredScalars = raw.unicodeScalars.filter { scalar in
            let v = scalar.value
            let isIsoControl = v <= 0x1F || (0x7F...0x9F).contains(v)
            return !isIsoControl && !bidiControls.contains(v)
        }
        let cleaned = String(String.UnicodeScalarView(filteredScalars))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return String(cleaned.prefix(32))
    }
}
