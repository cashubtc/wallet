import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Every copy in the app goes through here, so every copy feels the same: one
/// light tick and the shared confirmation toast.
@MainActor
enum Clipboard {
    /// How long a copied seed phrase or private key stays on the clipboard.
    static let secretLifetime: TimeInterval = 120

    /// Copies a value and confirms it. Pass nil for `confirmation` only where
    /// the screen itself shows the copy happened.
    static func copy(_ value: String, confirmation: String?) {
        UIPasteboard.general.string = value
        confirm(confirmation)
    }

    /// Copies a seed phrase or private key. It stays on this phone (no
    /// Universal Clipboard to the owner's other devices) and is cleared after
    /// two minutes, so it doesn't sit on the clipboard for any app to read
    /// later.
    static func copySecret(_ value: String, confirmation: String) {
        UIPasteboard.general.setItems(
            [[UTType.utf8PlainText.identifier: value]],
            options: [
                .localOnly: true,
                .expirationDate: Date().addingTimeInterval(secretLifetime),
            ]
        )
        confirm(confirmation)
    }

    private static func confirm(_ confirmation: String?) {
        HapticFeedback.selection()
        if let confirmation { ConfirmationToast.show(confirmation) }
    }
}

/// The system's own Paste button for a field that takes a pasted string. A
/// tap on it counts as the person's consent, so iOS never shows its "Allow
/// Paste?" prompt, and the system dims it while the clipboard holds no text.
/// Its look is the system's; it is kept small so the field keeps its height.
struct SystemPasteButton: View {
    let onPaste: (String) -> Void

    var body: some View {
        PasteButton(payloadType: String.self) { strings in
            guard let first = strings.first else { return }
            Task { @MainActor in onPaste(first) }
        }
        .labelStyle(.titleOnly)
        .buttonBorderShape(.capsule)
        .controlSize(.small)
        // The capsule is taller than a line of the field's text. Taking it
        // back out of the layout keeps the field its one-line height, with
        // the capsule centred on that line.
        .padding(.vertical, -6)
    }
}
