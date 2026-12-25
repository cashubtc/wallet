import SwiftUI

private enum NostrIdentityReplacementWarning {
    static let generate = "This replaces your current Nostr key with a newly generated key. Your Lightning address will change, Nostr apps and messages will use a different identity, and your old key will be replaced."
    static let importKey = "This replaces your current Nostr key with the imported key. Your Lightning address will change, Nostr apps and messages will use a different identity, and your old key will be replaced."
    static let reset = "This switches to the Nostr key derived from your wallet seed. Your Lightning address will change, Nostr apps and messages will use a different identity, and your old custom key will be deleted and replaced."
}

// MARK: - Nostr Keys Section

/// The Nostr key hub, built on the shared single-canvas settings recipe so it
/// reads as one family with the Locked Ecash hub: a `KeyCard` for the active key,
/// a house-styled key-source picker, and plain action rows. Self-contained — owns
/// its own sheets and alerts, mirroring `P2PKSettingsSection`.
struct NostrKeysSettingsSection: View {
    @ObservedObject var nostrService = NostrService.shared

    @State private var showImportNsec = false
    @State private var importNsecText = ""
    @State private var showGenerateKeyConfirm = false
    @State private var showResetKeyConfirm = false
    @State private var nostrKeyError: String?
    @State private var showNsecReveal = false
    @State private var showSwitchConfirm = false
    @State private var pendingSignerType: NostrSignerType?

    var body: some View {
        VStack(spacing: 0) {
            SettingsSectionGroup("Nostr key") {
                keyCard
            }
            SettingsSectionFooter {
                Text("Your Lightning address and npub.cash come from this key.")
            }

            SettingsSectionGroup("Key source") {
                ForEach(Array(NostrSignerType.allCases.enumerated()), id: \.element) { index, type in
                    keySourceRow(type)
                }
            }

            SettingsSectionGroup(nil) {
                Button(action: { HapticFeedback.selection(); nostrKeyError = nil; showGenerateKeyConfirm = true }) {
                    settingsActionRow("Generate new key", systemImage: "plus.circle")
                }
                .buttonStyle(.plain)

                Button(action: { nostrKeyError = nil; importNsecText = ""; showImportNsec = true }) {
                    settingsActionRow("Import key", systemImage: "square.and.arrow.down")
                }
                .buttonStyle(.plain)

                if nostrService.signerType == .privateKey {
                    Button(action: { HapticFeedback.selection(); showResetKeyConfirm = true }) {
                        settingsActionRow("Reset to wallet seed", systemImage: "arrow.counterclockwise")
                    }
                    .buttonStyle(.plain)
                }
            }

            if let nostrKeyError {
                InlineNotice(message: nostrKeyError, severity: .error)
                    .padding(.horizontal, 6)
                    .padding(.top, 4)
                    .transition(.opacity)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .animation(CashuMotion.crossFade, value: nostrService.signerType)
        .animation(CashuMotion.crossFade, value: nostrKeyError)
        .backdropSheet(isPresented: $showGenerateKeyConfirm) {
            ActionConfirmationSheet(
                title: "Generate new key?",
                message: NostrIdentityReplacementWarning.generate,
                actionLabel: "Generate",
                action: generateNewKey
            )
        }
        .backdropSheet(isPresented: $showResetKeyConfirm) {
            ActionConfirmationSheet(
                title: "Reset to wallet seed?",
                message: NostrIdentityReplacementWarning.reset,
                actionLabel: "Reset",
                // Deletes the custom key — the commit wears destructive red.
                destructive: true,
                action: resetToSeedKey
            )
        }
        // A row tapped again while the sheet slides away asks for it once more;
        // clearing the key it names then would bring that one up empty.
        .backdropSheet(isPresented: $showSwitchConfirm, onDismiss: {
            if !showSwitchConfirm { pendingSignerType = nil }
        }) {
            if let type = pendingSignerType {
                ActionConfirmationSheet(
                    title: "Switch Nostr key?",
                    message: "This switches to \(type.displayName). Your Lightning address will change, and Nostr apps and messages will use a different identity.",
                    actionLabel: "Switch",
                    destructive: true
                ) {
                    do {
                        try nostrService.switchSignerType(to: type)
                    } catch {
                        nostrKeyError = ActionErrorMessages.message(for: error, context: .keyUpdate)
                    }
                }
            }
        }
        .backdropSheet(isPresented: $showImportNsec) {
            ImportNsecSheet(
                nsecText: $importNsecText,
                replacementWarning: NostrIdentityReplacementWarning.importKey,
                onImport: importNsec
            )
        }
        .backdropSheet(isPresented: $showNsecReveal) {
            PrivateKeyRevealSheet(
                title: "Nostr Private Key",
                nsec: nostrService.getNsec(),
                warning: "Anyone with this key can control your Lightning address. Never share it."
            )
        }
    }

    // MARK: Key card

    @ViewBuilder
    private var keyCard: some View {
        if nostrService.isInitialized && !nostrService.npub.isEmpty {
            KeyCard(
                title: "Nostr key",
                pubkey: nostrService.npub,
                status: nostrService.signerType == .seed ? .seedBacked : .custom,
                onCopy: { copyNpub() },
                actions: [
                    .init(title: "Reveal nsec", systemImage: "eye") {
                        showNsecReveal = true
                    }
                ],
                displayLabel: PaymentRequestDecoder.middleTruncated(nostrService.npub)
            )
        } else {
            HStack(spacing: 12) {
                Image(systemName: "key")
                    .foregroundStyle(.secondary)
                    .frame(width: 34, height: 34)
                    .background(.thinMaterial, in: Circle())
                Text("Your Nostr key appears once your wallet finishes setting up.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
            }
            .padding(14)
            .liquidGlass(in: RoundedRectangle(cornerRadius: 14))
        }
    }

    private func keySourceRow(_ type: NostrSignerType) -> some View {
        Button(action: { switchSignerType(to: type) }) {
            HStack(spacing: 14) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(type.displayName)
                        .font(.body)
                        .foregroundStyle(.primary)
                    Text(type.description)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                if nostrService.signerType == type {
                    Image(systemName: "checkmark")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(.primary)
                }
            }
            .padding(.horizontal, 4)
            .padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    // MARK: - Actions

    private func copyNpub() {
        Clipboard.copy(nostrService.npub, confirmation: "Copied Nostr public key")
    }

    private func generateNewKey() {
        nostrKeyError = nil
        do {
            try nostrService.generateRandomKeypair()
        } catch {
            nostrKeyError = ActionErrorMessages.message(for: error, context: .keyGenerate)
        }
    }

    /// Returns nil on success, or a message for the sheet to render. Reporting
    /// back to the sheet keeps a decode failure visible — writing it to
    /// `nostrKeyError` put the message on the screen *behind* the open sheet.
    private func importNsec() -> String? {
        nostrKeyError = nil
        let nsec = importNsecText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !nsec.isEmpty else { return "Please enter an nsec" }
        do {
            try nostrService.importNsec(nsec)
            importNsecText = ""
            // Don't dismiss here — the sheet morphs to its success face and
            // dismisses itself from Done.
            return nil
        } catch {
            return ActionErrorMessages.message(for: error, context: .keyImport)
        }
    }

    private func resetToSeedKey() {
        nostrKeyError = nil
        do {
            try nostrService.resetToSeedKey()
        } catch {
            nostrKeyError = ActionErrorMessages.message(for: error, context: .keyUpdate)
        }
    }

    private func switchSignerType(to type: NostrSignerType) {
        guard nostrService.signerType != type else { return }
        HapticFeedback.selection()
        nostrKeyError = nil
        if type == .privateKey && !nostrService.hasCustomPrivateKey() {
            showGenerateKeyConfirm = true
            return
        }
        if type == .seed {
            showResetKeyConfirm = true
            return
        }
        pendingSignerType = type
        showSwitchConfirm = true
    }
}
