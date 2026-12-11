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

/// The Paste text link inside a field that takes a pasted string: the bold
/// label, with a 44 pt tap target that doesn't grow the field's row. It reads
/// the clipboard itself, so iOS asks "Allow Paste?" when the text came from
/// another app. With nothing on the clipboard it doesn't read at all: it
/// calls `onEmptyClipboard`, so the screen can answer the tap.
struct PasteTextLink: View {
    let onPaste: (String) -> Void
    var onEmptyClipboard: () -> Void = {}

    var body: some View {
        Button {
            guard UIPasteboard.general.hasStrings,
                  let content = UIPasteboard.general.string else {
                onEmptyClipboard()
                return
            }
            onPaste(content)
        } label: {
            Text("Paste")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                // Padding grows the tap target to 44 pt; the negative padding
                // outside the button takes it back out of the layout, so the
                // row keeps its one-line height.
                .padding(.vertical, 13)
                .padding(.horizontal, 8)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.vertical, -13)
        .padding(.horizontal, -8)
        .accessibilityLabel("Paste from clipboard")
    }
}
