import SwiftUI

extension View {
    /// For a field that grows to several lines only to show a long machine
    /// string (a token, an invoice): Return closes the keyboard instead of
    /// typing a line break, which such a string never holds. A paste that
    /// carries line breaks is left as it is; the routing trims it.
    func returnClosesKeyboard(_ text: Binding<String>) -> some View {
        modifier(ReturnClosesKeyboard(text: text))
    }
}

/// Return in a multi-line machine-string field: see `returnClosesKeyboard(_:)`.
struct ReturnClosesKeyboard: ViewModifier {
    @Binding var text: String
    @FocusState private var isFocused: Bool

    /// True when `new` is `old` with one line break typed into it, which is
    /// what pressing Return does. A paste inserts more than one character.
    nonisolated static func isTypedReturn(old: String, new: String) -> Bool {
        new.count == old.count + 1
            && new.filter { $0 == "\n" }.count == old.filter { $0 == "\n" }.count + 1
            && new.replacingOccurrences(of: "\n", with: "") == old.replacingOccurrences(of: "\n", with: "")
    }

    func body(content: Content) -> some View {
        content
            .focused($isFocused)
            .submitLabel(.done)
            .onChange(of: text) { old, new in
                guard Self.isTypedReturn(old: old, new: new) else { return }
                text = old
                isFocused = false
            }
    }
}
