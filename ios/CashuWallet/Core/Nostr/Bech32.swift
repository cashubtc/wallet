import Foundation

/// Simple Bech32 encoder/decoder for npub/nsec format
enum Bech32 {
    private static let charset = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    
    static func encode(hrp: String, data: Data) throws -> String {
        // Convert 8-bit data to 5-bit groups
        let converted = try convertBits(data: Array(data), fromBits: 8, toBits: 5, pad: true)
        
        // Calculate checksum
        let checksum = createChecksum(hrp: hrp, data: converted)
        
        // Encode data + checksum
        var result = hrp + "1"
        for value in converted + checksum {
            let index = charset.index(charset.startIndex, offsetBy: Int(value))
            result.append(charset[index])
        }
        
        return result
    }
    
    /// Decode a bech32 string to raw bytes
    static func decode(hrp expectedHrp: String, bech32: String) throws -> [UInt8] {
        // Nostr key import historically accepts mixed case; Bitcoin framing stays strict.
        let decoded = try decodeWords(bech32.lowercased())
        guard decoded.hrp == expectedHrp, decoded.checksum == 1 else { throw NostrError.bech32DecodingFailed }
        return try convertBits(data: decoded.words, fromBits: 5, toBits: 8, pad: false)
    }

    /// Validates Bech32/Bech32m framing while preserving the five-bit payload
    /// for protocols such as SegWit that include a version word.
    static func decodeWords(_ encoded: String) throws -> (hrp: String, words: [UInt8], checksum: UInt32) {
        let scalars = encoded.unicodeScalars
        guard scalars.allSatisfy({ (33...126).contains($0.value) }),
              encoded == encoded.lowercased() || encoded == encoded.uppercased() else { throw NostrError.bech32DecodingFailed }
        let lowered = encoded.lowercased()
        guard let separator = lowered.lastIndex(of: "1"), separator != lowered.startIndex else { throw NostrError.bech32DecodingFailed }
        let hrp = String(lowered[..<separator])
        let payload = lowered[lowered.index(after: separator)...]
        guard payload.count >= 6 else { throw NostrError.bech32DecodingFailed }
        var words: [UInt8] = []
        for character in payload {
            guard let index = charset.firstIndex(of: character) else { throw NostrError.bech32DecodingFailed }
            words.append(UInt8(charset.distance(from: charset.startIndex, to: index)))
        }
        let checksum = polymod(hrpExpand(hrp) + words)
        guard checksum == 1 || checksum == 0x2bc830a3 else { throw NostrError.bech32DecodingFailed }
        return (hrp, Array(words.dropLast(6)), checksum)
    }

    static func convertBits(data: [UInt8], fromBits: Int, toBits: Int, pad: Bool) throws -> [UInt8] {
        var acc = 0
        var bits = 0
        var result: [UInt8] = []
        let maxv = (1 << toBits) - 1
        let maxAccumulator = (1 << (fromBits + toBits - 1)) - 1
        
        for value in data {
            guard (Int(value) >> fromBits) == 0 else { throw NostrError.bech32DecodingFailed }
            acc = ((acc << fromBits) | Int(value)) & maxAccumulator
            bits += fromBits
            while bits >= toBits {
                bits -= toBits
                result.append(UInt8((acc >> bits) & maxv))
            }
        }
        
        if pad {
            if bits > 0 {
                result.append(UInt8((acc << (toBits - bits)) & maxv))
            }
        } else if bits >= fromBits || ((acc << (toBits - bits)) & maxv) != 0 {
            throw NSError(domain: "Bech32", code: 1, userInfo: [NSLocalizedDescriptionKey: "Invalid padding"])
        }
        
        return result
    }
    
    private static func polymod(_ values: [UInt8]) -> UInt32 {
        let generator: [UInt32] = [0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3]
        var chk: UInt32 = 1
        
        for value in values {
            let top = chk >> 25
            chk = ((chk & 0x1ffffff) << 5) ^ UInt32(value)
            for i in 0..<5 {
                if ((top >> i) & 1) == 1 {
                    chk ^= generator[i]
                }
            }
        }
        
        return chk
    }
    
    private static func hrpExpand(_ hrp: String) -> [UInt8] {
        var result: [UInt8] = []
        for char in hrp {
            guard let ascii = char.asciiValue else { return [] }
            result.append(UInt8(ascii >> 5))
        }
        result.append(0)
        for char in hrp {
            guard let ascii = char.asciiValue else { return [] }
            result.append(UInt8(ascii & 31))
        }
        return result
    }
    
    private static func createChecksum(hrp: String, data: [UInt8]) -> [UInt8] {
        let values = hrpExpand(hrp) + data + [0, 0, 0, 0, 0, 0]
        let polymod = polymod(values) ^ 1
        var result: [UInt8] = []
        for i in 0..<6 {
            result.append(UInt8((polymod >> (5 * (5 - i))) & 31))
        }
        return result
    }
}
