import SwiftUI

/// The canonical card for a single key, used for both the primary key (on the
/// hub) and a device-only key (on its detail screen) so they read as one family:
/// a key glyph, a name, a backup-status line, the tap-to-copy npub, and up to two
/// action buttons. Also reused by the Nostr settings hub (`NostrKeysSettingsSection`)
/// so the two key surfaces stay identical.
struct KeyCard: View {
    enum Status {
        case seedBacked     // recoverable from the seed phrase
        case custom         // a custom key the user must back up themselves
        case deviceOnly     // a random device-only key, not in the seed backup
        case repairRequired // metadata exists but the matching secret is unavailable

        /// nil renders no status line — a custom key's backup burden is carried
        /// by the import confirmation, not a permanent orange badge on the card.
        var text: String? {
            switch self {
            case .seedBacked: return "Backed up by your seed phrase"
            case .custom:     return nil
            case .deviceOnly: return "On this device only — not in your seed backup"
            case .repairRequired: return "Repair required before this key can be used"
            }
        }
        var systemImage: String {
            switch self {
            case .seedBacked: return "checkmark.seal.fill"
            case .custom, .deviceOnly, .repairRequired: return "exclamationmark.triangle.fill"
            }
        }
        var tint: Color {
            switch self {
            case .seedBacked: return .secondary
            case .custom, .deviceOnly: return .orange
            case .repairRequired: return .red
            }
        }
    }

    struct Action: Identifiable {
        var id: String { title }
        let title: String
        let systemImage: String
        let perform: () -> Void
    }

    let title: String
    let pubkey: String
    let status: Status
    let onCopy: () -> Void
    let actions: [Action]
    var isCopyEnabled = true
    /// Overrides the displayed short value. The Nostr hub passes a pre-truncated
    /// npub so a bech32 key isn't routed through the P2PK compressed-hex formatter.
    var displayLabel: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                Image(systemName: "key.fill")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.primary)
                    .frame(width: 34, height: 34)
                    .background(.thinMaterial, in: Circle())

                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.body.weight(.semibold))
                        .lineLimit(1)
                        .truncationMode(.middle)
                    if let statusText = status.text {
                        Label(statusText, systemImage: status.systemImage)
                            .font(.caption)
                            .foregroundStyle(status.tint)
                            .labelStyle(.titleAndIcon)
                    }
                }
                Spacer(minLength: 0)
            }

            Button(action: onCopy) {
                HStack(spacing: 8) {
                    Text(displayLabel ?? P2PKKeyDisplay.shortLabel(forPubkey: pubkey))
                        .font(.system(.subheadline, design: .monospaced))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    // Only a value that copies wears the copy glyph.
                    if isCopyEnabled {
                        Image(systemName: "doc.on.doc")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Color.secondary)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!isCopyEnabled)
            .accessibilityLabel(
                isCopyEnabled
                    ? "Copy this key"
                    : "Key unavailable. Import its private key to repair it."
            )

            if !actions.isEmpty {
                HStack(spacing: 0) {
                    ForEach(actions) { action in
                        Button(action: { HapticFeedback.selection(); action.perform() }) {
                            VStack(spacing: 4) {
                                Image(systemName: action.systemImage)
                                    .font(.body.weight(.medium))
                                Text(action.title)
                                    .font(.caption.weight(.medium))
                            }
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 4)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .padding(14)
        .liquidGlass(in: RoundedRectangle(cornerRadius: 14))
    }
}
