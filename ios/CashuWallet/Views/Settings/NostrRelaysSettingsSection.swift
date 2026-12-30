import SwiftUI

/// The Nostr relay list, on the same single-canvas recipe: a glass input field
/// (matching `ImportP2PKSheet`) over a list of relay rows.
/// Self-contained — owns its own input/error state.
struct NostrRelaysSettingsSection: View {
    @ObservedObject var settings = SettingsManager.shared

    @State private var relayInput = ""
    @State private var relayError: String?
    @State private var showRelayResetConfirm = false

    private var canAdd: Bool {
        !relayInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        VStack(spacing: 0) {
            SettingsSectionGroup("Relays") {
                HStack(spacing: 10) {
                    TextField("wss://relay.example.com", text: $relayInput)
                        .font(.system(.body, design: .monospaced))
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        // A relay is an address: the URL keyboard puts the
                        // slash and the dot on the first layer.
                        .keyboardType(.URL)
                        .submitLabel(.done)
                        .onSubmit(addRelay)

                    Button(action: addRelay) {
                        Image(systemName: "arrow.up.circle.fill")
                            .font(.title3)
                            .foregroundStyle(canAdd ? Color.primary : Color.secondary)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(!canAdd)
                    .accessibilityLabel("Add relay")
                }
                .padding(14)
                .liquidGlass(in: RoundedRectangle(cornerRadius: 14))

                if !settings.nostrRelays.isEmpty {
                    Color.clear.frame(height: 10)
                    ForEach(Array(settings.nostrRelays.enumerated()), id: \.element) { index, relay in
                        relayRow(relay)
                    }
                }
            }

            if let relayError {
                InlineNotice(message: relayError, severity: .error)
                    .padding(.horizontal, 6)
                    .padding(.top, 4)
                    .transition(.opacity)
            }

            SettingsSectionFooter {
                Text("Relays sync your Nostr data for compatible features like npub.cash and backups.")
            }

            SettingsSectionGroup(nil) {
                Button(action: {
                    HapticFeedback.selection()
                    relayError = nil
                    if settings.nostrRelays.contains(where: { relay in
                        !SettingsStore.defaultNostrRelays.contains { $0.caseInsensitiveCompare(relay) == .orderedSame }
                    }) {
                        showRelayResetConfirm = true
                    } else {
                        settings.resetNostrRelaysToDefault()
                    }
                }) {
                    settingsActionRow("Reset to default relays", systemImage: "arrow.counterclockwise")
                }
                .buttonStyle(.plain)
            }
        }
        .backdropSheet(isPresented: $showRelayResetConfirm) {
            ActionConfirmationSheet(
                title: "Reset to default relays?",
                message: "This replaces your relay list with " + SettingsStore.defaultNostrRelays.joined(separator: ", ") + ".",
                actionLabel: "Reset",
                destructive: true
            ) {
                settings.resetNostrRelaysToDefault()
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .animation(CashuMotion.crossFade, value: settings.nostrRelays)
        .animation(CashuMotion.crossFade, value: relayError)
    }

    private func relayRow(_ relay: String) -> some View {
        HStack(spacing: 14) {
            SettingsRowIcon(systemName: "antenna.radiowaves.left.and.right")
            Text(relay)
                .font(.system(.subheadline, design: .monospaced))
                .foregroundStyle(.primary)
                .lineLimit(1)
                .truncationMode(.middle)
            Spacer(minLength: 8)
            HStack(spacing: 0) {
                Button(action: { copyRelay(relay) }) {
                    Image(systemName: "doc.on.doc")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Color.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Copy relay URL")

                Button(action: { HapticFeedback.selection(); settings.removeNostrRelay(relay) }) {
                    Image(systemName: "trash")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.red)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Remove relay")
            }
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 14)
        .contentShape(Rectangle())
    }

    // MARK: - Actions

    private func addRelay() {
        relayError = nil
        let trimmed = relayInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let lowercased = trimmed.lowercased()
        guard lowercased.hasPrefix("wss://") || lowercased.hasPrefix("ws://") else {
            relayError = "Relay URL must start with ws:// or wss://"
            return
        }
        guard settings.addNostrRelay(trimmed) else {
            relayError = "Relay already added"
            return
        }
        relayInput = ""
    }

    private func copyRelay(_ relay: String) {
        Clipboard.copy(relay, confirmation: "Copied relay URL")
    }
}
