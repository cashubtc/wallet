import Foundation

enum MintURLIdentity {
    static func fromUserInput(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return normalized(trimmed.contains("://") ? trimmed : "https://" + trimmed)
    }

    /// True when a parsed host is really a mistyped scheme. "https:/mint.example"
    /// or "https//mint.example" has no "://", so it gets https:// put in front
    /// and its host reads as "https". No mint lives at such a host.
    static func isMistypedSchemeHost(_ host: String?) -> Bool {
        guard let host = host?.lowercased() else { return false }
        return host == "http" || host == "https"
    }

    /// Normalize only URL components that are case-insensitive. Preserve the
    /// scheme and path boundary so distinct mint endpoints cannot alias.
    static func normalized(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard var components = URLComponents(string: trimmed),
              components.scheme != nil, components.host != nil else { return trimmed }
        components.scheme = components.scheme?.lowercased()
        components.host = components.host?.lowercased()
        if (components.scheme == "https" && components.port == 443)
            || (components.scheme == "http" && components.port == 80) {
            components.port = nil
        }
        var path = components.percentEncodedPath
        while path.hasSuffix("/") { path.removeLast() }
        components.percentEncodedPath = path
        return components.string ?? trimmed
    }
}
