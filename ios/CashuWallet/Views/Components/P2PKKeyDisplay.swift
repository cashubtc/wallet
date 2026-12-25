import Foundation

/// Formatting for P2PK keys so they read the same everywhere (this hub, the Send
/// lock chip, the receive token detail). P2PK keys are shown and shared as the
/// 33-byte compressed hex ("02…") — the form Cashu wallets expect; we never
/// re-encode them as npub.
enum P2PKKeyDisplay {
    /// The canonical public key for copy / QR: the stored compressed hex ("02…"),
    /// normalized for casing and whitespace.
    static func canonical(forPubkey pubkey: String) -> String {
        pubkey.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    /// A short, scannable label in the app's fixed 8…6 cut for opaque
    /// strings ("02e56288…91e00a"), the same as every other key and invoice.
    static func shortLabel(forPubkey pubkey: String) -> String {
        PaymentRequestDecoder.middleTruncated(canonical(forPubkey: pubkey))
    }

    /// nsec (bech32) for a 32-byte private-key hex — used only when backing up a key.
    static func nsec(forPrivateKeyHex hex: String) -> String? {
        guard let data = Data(hex: hex), data.count == 32 else { return nil }
        return try? Bech32.encode(hrp: "nsec", data: data)
    }
}
