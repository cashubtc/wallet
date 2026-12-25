import SwiftUI

/// Imports a custom Nostr key on the same content-fit sheet recipe as
/// `BackupView` and `PrivateKeyRevealSheet`: in-content title, secondary copy,
/// one primary CTA, dismissed by drag. Two faces on one sheet — entry and the
/// replace-key confirmation — cross-fade while the sheet resizes between them,
/// instead of stacking an alert on top of the sheet.
struct ImportNsecSheet: View {
    @Binding var nsecText: String
    let replacementWarning: String
    /// Returns nil on success, or a message to render here. Reporting back keeps
    /// a decode failure visible instead of leaving it on the screen behind us.
    let onImport: () -> String?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dismiss) private var dismiss
    @State private var errorMessage: String?
    @State private var step: Step = .entry
    @State private var contentHeight: CGFloat = 0
    @FocusState private var fieldFocused: Bool

    private enum Step: Hashable { case entry, confirm, success }

    private var canImport: Bool {
        !nsecText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        VStack(spacing: 24) {
            switch step {
            case .entry: entryFace
            case .confirm: confirmFace
            case .success: successFace
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 20)
        .contentFitMeasured { contentHeight = $0 }
        .contentFitDetent(
            contentHeight,
            estimate: 300,
            navigationBar: false,
            step: [AnyHashable(step), AnyHashable(errorMessage)],
            stepResize: .milliseconds(300)
        )
        .presentationDragIndicator(.visible)
        .flatBottomSheetSurface()
        // The faces swap on the same staged fade as the other sheets that
        // change face, and the sheet resizes on the same beat.
        .animation(SharedAxis.animation(reduceMotion: reduceMotion), value: step)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: errorMessage)
    }

    /// The outgoing face is gone before the next one fades in, so the two are
    /// never legible at once. It stops taking touches as it leaves, so a
    /// second tap on Import cannot run the import again on the field it just
    /// cleared. Nothing moves, so Reduce Motion keeps it.
    private var faceTransition: AnyTransition {
        SharedAxis.fadeThrough
    }

    @ViewBuilder private var entryFace: some View {
        Group {
            Text("Import Key")
                .font(.title2.weight(.semibold))

            Text("Enter your nsec (Nostr private key) to use it for your Lightning address.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            VStack(spacing: 12) {
                // Field and action row copy the Add Mint form: a clear affordance
                // in the field, Paste as the secondary button beside the CTA.
                HStack(spacing: 10) {
                    TextField("nsec1…", text: $nsecText)
                        .font(.system(.body, design: .monospaced))
                        .accessibilityLabel("Nostr private key")
                        // ASCII keyboard, and nothing the keyboard can learn
                        // the key from or offer it back later.
                        .privateKeyEntry()
                        .focused($fieldFocused)
                        .onSubmit(review)
                        .onChange(of: nsecText) {
                            if errorMessage != nil { errorMessage = nil }
                        }

                    if !nsecText.isEmpty {
                        Button {
                            nsecText = ""
                            errorMessage = nil
                        } label: {
                            // Padding expands the hit area to 44pt; the negative
                            // padding outside the button keeps the row's height.
                            Image(systemName: "xmark.circle.fill")
                                .font(.body)
                                .foregroundStyle(.secondary)
                                .padding(12)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.borderless)
                        .padding(-12)
                        .accessibilityLabel("Clear")
                    }
                }
                .animation(.smooth(duration: 0.2), value: nsecText.isEmpty)
                .padding(.horizontal, 16)
                .padding(.vertical, 14)
                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 12))
            }

            HStack(spacing: 12) {
                Button("Paste", action: pasteFromClipboard)
                    .flatSheetSecondaryButton()
                    .accessibilityHint("Pastes an nsec key from the clipboard")

                Button("Review Import", action: review)
                    .glassButton()
                    .disabled(!canImport)
            }
            // Back from the confirm face, Paste and Review Import land where
            // Cancel and Import were, so they wait out the swap.
            .settlesBeforeTaps()

            // Under the buttons: the error answers a tap on Paste or Review
            // Import, and arriving here it moves neither.
            if let errorMessage {
                InlineNotice(message: errorMessage, severity: .error)
                    .transition(.opacity)
            }
        }
        .transition(faceTransition)
    }

    @ViewBuilder private var confirmFace: some View {
        Group {
            Text("Replace Nostr Key?")
                .font(.title2.weight(.semibold))

            Text(replacementWarning)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            HStack(spacing: 12) {
                Button("Cancel") { step = .entry }
                    .flatSheetSecondaryButton()

                Button("Import", action: confirmImport)
                    .glassButton()
            }
            // Import sits where Review Import was: the second tap of a double
            // tap must not replace the key.
            .settlesBeforeTaps()
        }
        .transition(faceTransition)
    }

    @ViewBuilder private var successFace: some View {
        Group {
            Text("Key Imported")
                .font(.title2.weight(.semibold))

            Image(systemName: "checkmark.circle.fill")
                .font(.statusGlyph)
                .foregroundStyle(ErrorSeverity.success.foreground)
                .accessibilityLabel("Success")

            Text("Your Nostr key was replaced with the imported key. Your Lightning address and npub.cash now come from this key.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            Button("Done") { dismiss() }
                .flatSheetSecondaryButton()
                // Arrives under the finger that pressed Import.
                .settlesBeforeTaps()
        }
        .transition(faceTransition)
    }

    private func pasteFromClipboard() {
        guard let text = UIPasteboard.general.string,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            errorMessage = "Clipboard is empty."
            return
        }
        nsecText = text.trimmingCharacters(in: .whitespacesAndNewlines)
        errorMessage = nil
    }

    private func review() {
        guard canImport, validateNsec() else { return }
        // Resign concurrently with the face swap — sequencing behind the
        // keyboard leaves the morph waiting on keyboard-blind geometry.
        fieldFocused = false
        step = .confirm
    }

    private func confirmImport() {
        // The key is imported once; the confirm face is gone after that.
        guard step == .confirm else { return }
        if let failure = onImport() {
            // Import failed: morph back to the entry face with the error
            // inline, where the field is available to fix it.
            errorMessage = failure
            step = .entry
        } else {
            step = .success
        }
    }

    private func validateNsec() -> Bool {
        errorMessage = nil
        let trimmed = nsecText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard trimmed.hasPrefix("nsec1") else {
            errorMessage = "Invalid format. nsec must start with 'nsec1'"
            return false
        }
        guard trimmed.count >= 59 else {
            errorMessage = "That doesn't look like a complete nsec. Check you copied the whole key and try again."
            return false
        }
        return true
    }
}
