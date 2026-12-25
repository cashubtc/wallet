import SwiftUI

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
