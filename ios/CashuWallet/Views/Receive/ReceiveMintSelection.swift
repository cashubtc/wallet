import Foundation

/// The mint a Receive Bitcoin request uses. Picking a mint on that screen
/// applies to this receive only, so the pick lives on the screen and the
/// wallet's default mint is never changed by it. With no pick, or once the
/// picked mint has been removed, the receive falls back to the default mint,
/// and then to the first mint.
enum ReceiveMintSelection {
    static func mint(in mints: [MintInfo], pickedURL: String?, defaultMint: MintInfo?) -> MintInfo? {
        if let pickedURL, let picked = mints.first(where: { $0.url == pickedURL }) {
            return picked
        }
        return defaultMint ?? mints.first
    }
}
