import Foundation

/// Canonical x-only identity for comparing compressed and bare P2PK keys.
enum P2PKPublicKey {
    static func validatedCompressed(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard let data = Data(hexString: trimmed) else { return nil }
        if data.count == 32 { return "02" + trimmed }
        guard data.count == 33, data.first == 2 || data.first == 3 else { return nil }
        return trimmed
    }

    static func normalizedForComparison(_ publicKey: String) -> String {
        let normalized = publicKey.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if normalized.count == 66, normalized.hasPrefix("02") || normalized.hasPrefix("03") {
            return String(normalized.dropFirst(2))
        }
        return normalized
    }
}
