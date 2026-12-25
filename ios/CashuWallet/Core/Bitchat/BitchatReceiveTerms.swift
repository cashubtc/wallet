import Foundation

enum NearbySettlementRoute: Equatable, Sendable {
    case direct
    case foreign
}

enum NearbyReceiveValidationError: Error, LocalizedError, Equatable {
    case emptyValue
    case wrongUnit(expected: String, actual: String)
    case insufficientAmount(required: UInt64, unit: String)
    case mintNotAccepted
    case foreignConversionSatOnly
    case invalidForeignMintURL
    case unknownForeignMint

    var errorDescription: String? {
        switch self {
        case .emptyValue:
            return "The received token has no value."
        case .wrongUnit(let expected, let actual):
            return "Expected \(expected.uppercased()) but received \(actual.uppercased())."
        case .insufficientAmount(let required, let unit):
            return "Expected at least \(required) \(unit)."
        case .mintNotAccepted:
            return "This request only accepts ecash from the selected mint."
        case .foreignConversionSatOnly:
            return "Foreign-mint conversion is currently available for sat requests only."
        case .invalidForeignMintURL:
            return "Foreign mint URL is not allowed."
        case .unknownForeignMint:
            return "This wallet doesn't accept tokens from that mint automatically. Add the mint first or pay from an accepted mint."
        }
    }
}

extension CashuRequest {
    /// Mirrors Android `CashuRequest.shouldOfferBitchatReceive()`.
    var shouldOfferBitchatReceive: Bool {
        rail == .ecash || receivedPayments.isEmpty
    }
}

enum BitchatReceiveTerms {
    private static let localTestHosts: Set<String> = ["localhost", "127.0.0.1", "10.0.2.2", "::1"]

    static func normalizeMint(_ url: String) -> String {
        MintURLIdentity.normalized(url)
    }

    static func validate(
        request: CashuRequest,
        sourceMint: String,
        tokenUnit: String,
        grossAmount: UInt64,
        settlementMint: String,
        requireKnownForeignMint: Bool = false,
        isMintKnown: ((String) -> Bool)? = nil
    ) throws -> NearbySettlementRoute {
        guard grossAmount > 0 else {
            throw NearbyReceiveValidationError.emptyValue
        }
        guard tokenUnit.caseInsensitiveCompare(request.unit) == .orderedSame else {
            throw NearbyReceiveValidationError.wrongUnit(expected: request.unit, actual: tokenUnit)
        }
        if let required = request.amount, required > 0, grossAmount < required {
            throw NearbyReceiveValidationError.insufficientAmount(required: required, unit: request.unit)
        }
        let source = normalizeMint(sourceMint)
        let target = normalizeMint(settlementMint)
        let allowed = request.mints.map(normalizeMint)
        if !allowed.isEmpty {
            guard allowed.contains(source) else {
                throw NearbyReceiveValidationError.mintNotAccepted
            }
            return .direct
        }
        if source == target {
            return .direct
        }
        guard tokenUnit.caseInsensitiveCompare("sat") == .orderedSame else {
            throw NearbyReceiveValidationError.foreignConversionSatOnly
        }
        try validateForeignMintURL(source, allowLocalTestHost: isLocalTestMintURL(target))
        if requireKnownForeignMint {
            guard isMintKnown?(source) == true else {
                throw NearbyReceiveValidationError.unknownForeignMint
            }
        }
        return .foreign
    }

    static func isLocalTestMintURL(_ url: String) -> Bool {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let components = URLComponents(string: trimmed),
              let scheme = components.scheme?.lowercased(),
              let rawHost = components.host?.lowercased()
        else { return false }
        let host = stripBrackets(rawHost)
        return (scheme == "http" || scheme == "https") && localTestHosts.contains(host)
    }

    /// Validates that a foreign mint URL uses HTTPS and targets a public hostname/address
    /// rather than cleartext HTTP, loopback, link-local, or private network endpoints.
    static func validateForeignMintURL(
        _ url: String,
        allowLocalTestHost: Bool = false
    ) throws {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let components = URLComponents(string: trimmed) else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }
        guard components.user == nil,
              components.password == nil,
              components.percentEncodedUser == nil,
              components.percentEncodedPassword == nil
        else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }
        guard let scheme = components.scheme?.lowercased(),
              let rawHost = components.host?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !rawHost.isEmpty,
              !MintURLIdentity.isMistypedSchemeHost(rawHost)
        else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }

        let unbracketed = stripBrackets(rawHost)
        let host = unbracketed.hasSuffix(".") ? String(unbracketed.dropLast()) : unbracketed
        guard !host.isEmpty else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }

        if allowLocalTestHost && (scheme == "http" || scheme == "https") && localTestHosts.contains(host) {
            return
        }

        guard scheme == "https" else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }
        guard !isRestrictedHostName(host) else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }

        if host.contains(":") {
            guard isPublicIPv6Literal(host) else {
                throw NearbyReceiveValidationError.invalidForeignMintURL
            }
            return
        }

        let labels = host.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
        guard labels.count >= 2, !labels.contains(where: \.isEmpty) else {
            throw NearbyReceiveValidationError.invalidForeignMintURL
        }
        if labels.allSatisfy(looksNumericLabel) {
            guard isPublicIPv4Literal(labels) else {
                throw NearbyReceiveValidationError.invalidForeignMintURL
            }
        }
    }

    private static func stripBrackets(_ host: String) -> String {
        if host.hasPrefix("[") && host.hasSuffix("]") && host.count >= 2 {
            return String(host.dropFirst().dropLast())
        }
        return host
    }

    private static func isRestrictedHostName(_ host: String) -> Bool {
        host == "localhost" ||
            host.hasSuffix(".localhost") ||
            host.hasSuffix(".local") ||
            host.hasSuffix(".internal") ||
            host.hasSuffix(".localdomain") ||
            host.hasSuffix(".home.arpa")
    }

    private static func looksNumericLabel(_ label: String) -> Bool {
        guard !label.isEmpty else { return false }
        if label.hasPrefix("0x") {
            let rest = label.dropFirst(2)
            return !rest.isEmpty && rest.allSatisfy { $0.isHexDigit }
        }
        return label.allSatisfy { $0 >= "0" && $0 <= "9" }
    }

    private static func isPublicIPv4Literal(_ labels: [String]) -> Bool {
        guard let octets = parseStrictIPv4Octets(labels) else { return false }
        return isPublicIPv4Bytes(octets[0], octets[1], octets[2], octets[3])
    }

    private static func parseStrictIPv4Octets(_ labels: [String]) -> [UInt8]? {
        guard labels.count == 4 else { return nil }
        var octets: [UInt8] = []
        octets.reserveCapacity(4)
        for part in labels {
            guard !part.isEmpty else { return nil }
            // Reject octal/hex-prefixed forms (e.g. 0177.0.0.1, 0x7f.0.0.1).
            if part.count > 1 && part.first == "0" { return nil }
            guard part.allSatisfy({ $0 >= "0" && $0 <= "9" }),
                  let value = Int(part),
                  (0...255).contains(value)
            else { return nil }
            octets.append(UInt8(value))
        }
        return octets
    }

    private static func isPublicIPv4Bytes(_ a: UInt8, _ b: UInt8, _ c: UInt8, _ d: UInt8) -> Bool {
        if a == 0 { return false } // 0.0.0.0/8
        if a == 10 { return false } // 10.0.0.0/8
        if a == 100 && (64...127).contains(b) { return false } // 100.64.0.0/10 (CGNAT)
        if a == 127 { return false } // 127.0.0.0/8 (loopback)
        if a == 169 && b == 254 { return false } // 169.254.0.0/16 (link-local)
        if a == 172 && (16...31).contains(b) { return false } // 172.16.0.0/12
        if a == 192 && b == 0 && c == 0 { return false } // 192.0.0.0/24
        if a == 192 && b == 0 && c == 2 { return false } // 192.0.2.0/24
        if a == 192 && b == 168 { return false } // 192.168.0.0/16
        if a == 198 && (18...19).contains(b) { return false } // 198.18.0.0/15
        if a == 198 && b == 51 && c == 100 { return false } // 198.51.100.0/24
        if a == 203 && b == 0 && c == 113 { return false } // 203.0.113.0/24
        if a >= 224 { return false } // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved
        _ = d
        return true
    }

    private static func isPublicIPv6Literal(_ host: String) -> Bool {
        guard !host.contains("%"),
              let bytes = parseIPv6Bytes(host),
              bytes.count == 16
        else { return false }

        // Unspecified (::) and loopback (::1)
        let first15Zero = bytes.prefix(15).allSatisfy { $0 == 0 }
        if first15Zero && (bytes[15] == 0 || bytes[15] == 1) { return false }

        let b0 = bytes[0]
        let b1 = bytes[1]
        let b2 = bytes[2]
        let b3 = bytes[3]

        // Multicast (ff00::/8)
        if b0 == 0xFF { return false }
        // Link-local (fe80::/10) and site-local (fec0::/10)
        if b0 == 0xFE && ((b1 & 0xC0) == 0x80 || (b1 & 0xC0) == 0xC0) { return false }
        // Unique local (fc00::/7)
        if (b0 & 0xFE) == 0xFC { return false }
        // Documentation (2001:db8::/32)
        if b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8 { return false }

        // IPv4-mapped (::ffff:0:0/96) or IPv4-compatible (::/96)
        let prefixZero = bytes.prefix(10).allSatisfy { $0 == 0 }
        if prefixZero && ((bytes[10] == 0xFF && bytes[11] == 0xFF) || (bytes[10] == 0 && bytes[11] == 0)) {
            return isPublicIPv4Bytes(bytes[12], bytes[13], bytes[14], bytes[15])
        }

        // 6to4 (2002::/16) embedding an IPv4 address in bytes 2..5
        if b0 == 0x20 && b1 == 0x02 {
            return isPublicIPv4Bytes(b2, b3, bytes[4], bytes[5])
        }

        // Only allow global unicast (2000::/3)
        return (b0 & 0xE0) == 0x20
    }

    private static func parseIPv6Bytes(_ host: String) -> [UInt8]? {
        guard !host.isEmpty else { return nil }
        for ch in host {
            let valid = (ch >= "0" && ch <= "9") || (ch >= "a" && ch <= "f") || ch == ":" || ch == "."
            if !valid { return nil }
        }

        let halves = host.components(separatedBy: "::")
        guard halves.count == 1 || halves.count == 2 else { return nil }

        func parseHalf(_ part: String, allowTrailingIPv4: Bool) -> [UInt16]? {
            if part.isEmpty { return [] }
            let segments = part.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
            var groups: [UInt16] = []
            for (idx, seg) in segments.enumerated() {
                guard !seg.isEmpty else { return nil }
                if seg.contains(".") {
                    guard allowTrailingIPv4 && idx == segments.count - 1 else { return nil }
                    let ipv4Labels = seg.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
                    guard let octets = parseStrictIPv4Octets(ipv4Labels) else { return nil }
                    groups.append((UInt16(octets[0]) << 8) | UInt16(octets[1]))
                    groups.append((UInt16(octets[2]) << 8) | UInt16(octets[3]))
                } else {
                    guard (1...4).contains(seg.count), let value = UInt16(seg, radix: 16) else { return nil }
                    groups.append(value)
                }
            }
            return groups
        }

        let fullGroups: [UInt16]
        if halves.count == 1 {
            guard let parsed = parseHalf(halves[0], allowTrailingIPv4: true), parsed.count == 8 else { return nil }
            fullGroups = parsed
        } else {
            guard let left = parseHalf(halves[0], allowTrailingIPv4: false),
                  let right = parseHalf(halves[1], allowTrailingIPv4: true),
                  left.count + right.count < 8
            else { return nil }
            let missing = 8 - (left.count + right.count)
            fullGroups = left + Array(repeating: 0, count: missing) + right
        }

        var bytes: [UInt8] = []
        bytes.reserveCapacity(16)
        for group in fullGroups {
            bytes.append(UInt8((group >> 8) & 0xFF))
            bytes.append(UInt8(group & 0xFF))
        }
        return bytes
    }
}
