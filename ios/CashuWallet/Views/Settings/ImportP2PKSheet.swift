import SwiftUI

struct ImportP2PKSheet: View {
    let onImport: (String) throws -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var nsecText = ""
    @State private var validationError: String?
    @State private var submitted = false

    private var trimmed: String {
        nsecText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Text("Paste a private key (nsec) to add it. You'll be able to claim ecash locked to it.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 4)
                    .padding(.top, 8)

                HStack(spacing: 10) {
                    TextField("nsec1…", text: $nsecText)
                        .font(.system(.body, design: .monospaced))
                        // ASCII keyboard, and nothing the keyboard can learn
                        // the key from or offer it back later.
                        .privateKeyEntry()
                        // Return imports, as Import Nostr Key's return submits.
                        .onSubmit { if !trimmed.isEmpty { importKey() } }

                    Button(action: { nsecText.isEmpty ? paste() : clear() }) {
                        // Padding expands the hit area; the negative outer
                        // padding cancels the layout growth so the field row
                        // keeps its height.
                        Image(systemName: nsecText.isEmpty ? "doc.on.clipboard" : "xmark.circle.fill")
                            .font(.body.weight(.medium))
                            .foregroundStyle(.secondary)
                            .padding(10)
                            .contentShape(Rectangle())
                            .padding(-10)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(nsecText.isEmpty ? "Paste" : "Clear")
                }
                .padding(14)
                .liquidGlass(in: RoundedRectangle(cornerRadius: 12))

                if let validationError {
                    InlineNotice(message: validationError, severity: .error)
                        .padding(.horizontal, 4)
                        .transition(.opacity)
                }

                Spacer(minLength: 0)

                Button(action: importKey) {
                    Text("Import key")
                }
                .glassButton()
                .disabled(trimmed.isEmpty)
            }
            .padding(.horizontal)
            .padding(.bottom, 16)
            .animation(CashuMotion.crossFade, value: validationError)
            .navigationTitle("Import a key")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .flatBottomSheetSurface()
    }

    private func paste() {
        if let clip = UIPasteboard.general.string {
            HapticFeedback.selection()
            nsecText = clip.trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }

    private func clear() {
        HapticFeedback.selection()
        nsecText = ""
        validationError = nil
    }

    private func importKey() {
        // One import per sheet: a cheap guard against a second submit
        // importing the key again and failing as a duplicate.
        guard !submitted, validate() else { return }
        do {
            try onImport(trimmed)
            submitted = true
            dismiss()
        } catch {
            validationError = ActionErrorMessages.message(for: error, context: .keyImport)
        }
    }

    private func validate() -> Bool {
        validationError = nil
        guard trimmed.lowercased().hasPrefix("nsec1") else {
            validationError = "That doesn't look like an nsec key. It should start with “nsec1”."
            return false
        }
        return true
    }
}
