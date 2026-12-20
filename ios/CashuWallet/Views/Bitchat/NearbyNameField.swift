import SwiftUI

/// Names are short labels on a row; the session caps them at 32 characters.
let nearbyNameMaxLength = 32

/// A name field that saves on Done or on its trailing Save button, which appears
/// only once the text differs. Used for your own name (Settings and the request's
/// pill) and for a remembered receiver's name.
struct NearbyNameField: View {
    let name: String
    var label: String = NearbyCopy.yourName
    var allowsBlank: Bool = true
    /// Raise the keyboard as the field appears: set where the field is all a
    /// sheet holds (the Nearby name sheet), not in Settings' list.
    var focusesOnAppear: Bool = false
    let onSave: (String) -> Void

    @State private var draft: String
    @FocusState private var isFocused: Bool

    init(
        name: String,
        label: String = NearbyCopy.yourName,
        allowsBlank: Bool = true,
        focusesOnAppear: Bool = false,
        onSave: @escaping (String) -> Void
    ) {
        self.name = name
        self.label = label
        self.allowsBlank = allowsBlank
        self.focusesOnAppear = focusesOnAppear
        self.onSave = onSave
        self._draft = State(initialValue: name)
    }

    private var trimmedDraft: String {
        draft.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var changed: Bool {
        trimmedDraft != name.trimmingCharacters(in: .whitespacesAndNewlines) &&
            (allowsBlank || !trimmedDraft.isEmpty)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label)
                .cashuText(.metadata)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 2)

            HStack(spacing: 10) {
                TextField(label, text: $draft)
                    .font(.body)
                    .textInputAutocapitalization(.words)
                    .autocorrectionDisabled(false)
                    .submitLabel(.done)
                    .focused($isFocused)
                    .onSubmit(save)
                    .onChange(of: draft) { _, newValue in
                        if newValue.count > nearbyNameMaxLength {
                            draft = String(newValue.prefix(nearbyNameMaxLength))
                        }
                    }
                    .onChange(of: name) { _, newName in
                        if !isFocused {
                            draft = newName
                        }
                    }
                    .accessibilityIdentifier("bitchatNicknameField")

                if changed {
                    Button(NearbyCopy.save, action: save)
                        .textLinkButton()
                        .transition(.opacity)
                }
            }
            .padding(14)
            .liquidGlassInput(in: RoundedRectangle(cornerRadius: 14))
            .animation(CashuMotion.flip, value: changed)
        }
        .onAppear {
            if focusesOnAppear { isFocused = true }
        }
    }

    private func save() {
        guard changed else { return }
        HapticFeedback.selection()
        isFocused = false
        onSave(trimmedDraft)
    }
}
