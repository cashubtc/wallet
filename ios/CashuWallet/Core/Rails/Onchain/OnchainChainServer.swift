import Foundation

/// The chain server the on-chain wallet syncs and broadcasts through.
enum OnchainChainServer: Codable, Hashable, Sendable {
    case esplora(String)
    case electrum(String)

    var url: String {
        switch self {
        case .esplora(let url), .electrum(let url): return url
        }
    }

    var kindName: String {
        switch self {
        case .esplora: return "Esplora"
        case .electrum: return "Electrum"
        }
    }

    /// The host the server lives on, for display.
    var host: String {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        if let host = URL(string: trimmed)?.host, !host.isEmpty { return host }
        return trimmed
    }

    /// Reads a server the user typed. `ssl://` and `tcp://` (or a bare
    /// `host:port`) are Electrum; `http(s)://` is Esplora. Scheme and host are
    /// lowercased (Rust's `electrum-client` checks `ssl://` case-sensitively)
    /// and trailing slashes are dropped from Esplora URLs.
    static func parse(_ raw: String) -> OnchainChainServer? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !trimmed.contains(where: \.isWhitespace) else { return nil }
        let lower = trimmed.lowercased()
        if lower.hasPrefix("ssl://") || lower.hasPrefix("tcp://") {
            let scheme = String(lower.prefix(6))
            let rest = String(trimmed.dropFirst(6))
            guard Self.isHostPort(rest) else { return nil }
            return .electrum(scheme + rest.lowercased())
        }
        if lower.hasPrefix("https://") || lower.hasPrefix("http://") {
            guard let components = URLComponents(string: trimmed),
                  let host = components.host, !host.isEmpty,
                  components.user == nil, components.password == nil else { return nil }
            var normalized = Self.normalizeSchemeAndHost(trimmed)
            while normalized.hasSuffix("/") { normalized.removeLast() }
            return .esplora(normalized)
        }
        if Self.isHostPort(trimmed) {
            return .electrum("ssl://\(trimmed.lowercased())")
        }
        return nil
    }

    /// Talks to the server over TLS (`https://` Esplora, `ssl://` Electrum).
    var isEncrypted: Bool {
        let lower = url.lowercased()
        return lower.hasPrefix("https://") || lower.hasPrefix("ssl://")
    }

    /// Cleartext servers are for testing: debug builds accept them anywhere.
    static var buildAllowsCleartext: Bool {
        #if DEBUG
        return true
        #else
        return false
        #endif
    }

    /// The server learns every address of the wallet, so it must be reached
    /// over TLS, except on regtest (a local test chain) or in a debug build.
    func isAllowed(on network: OnchainNetwork, allowCleartext: Bool = Self.buildAllowsCleartext) -> Bool {
        isEncrypted || network == .regtest || allowCleartext
    }

    static let cleartextRefusal =
        "Use an encrypted address: https:// for Esplora or ssl:// for Electrum. The server sees every address of this wallet."

    private static func isHostPort(_ value: String) -> Bool {
        guard !value.contains("@"), !value.contains("?"), !value.contains("#") else { return false }
        guard let colon = value.lastIndex(of: ":") else { return false }
        let host = value[..<colon]
        let port = value[value.index(after: colon)...]
        guard !host.isEmpty, let number = Int(port), (1...65_535).contains(number) else { return false }
        return !host.contains("/")
    }

    private static func normalizeSchemeAndHost(_ url: String) -> String {
        guard let sep = url.range(of: "://") else { return url }
        let scheme = url[..<sep.lowerBound].lowercased()
        let rest = url[sep.upperBound...]
        if let slash = rest.firstIndex(of: "/") {
            return "\(scheme)://\(rest[..<slash].lowercased())\(rest[slash...])"
        }
        return "\(scheme)://\(rest.lowercased())"
    }
}
