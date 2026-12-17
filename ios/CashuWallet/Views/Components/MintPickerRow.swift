import SwiftUI

struct MintPickerRow: View {
    let mint: MintInfo
    let subtitle: String
    let isSelected: Bool
    var showsSelectionBadge = false
    var truncatesSubtitle = false
    var usesMonogram = false
    /// The subtitle is the mint's balance rather than words (a reason it
    /// can't be picked), so it stays on one line, whole.
    var subtitleIsAmount = false
    /// The mint's address, shown only when another mint in the list has the
    /// same name (`MintInfo.distinguishingAddress`).
    var address: String? = nil

    var body: some View {
        HStack(spacing: 12) {
            MintAvatarView(iconUrl: mint.iconUrl, name: mint.name, size: 40,
                           fallbackSystemImage: usesMonogram ? nil : "bitcoinsign.bank.building",
                           showsBorder: usesMonogram)
                .overlay(alignment: .bottomTrailing) {
                    if showsSelectionBadge && isSelected {
                        Circle().fill(.green).frame(width: 12, height: 12)
                            .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 2))
                            .offset(x: 2, y: 2)
                    }
                }
            VStack(alignment: .leading, spacing: 2) {
                Text(mint.name).font(.body.weight(.medium))
                if let address {
                    // Cut in the middle, so the part that differs between
                    // two mints of the same name stays in view.
                    Text(address)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                if subtitleIsAmount {
                    // At the largest text sizes a nine-digit balance split
                    // across lines; it scales down instead.
                    Text(subtitle).font(.subheadline).foregroundStyle(.secondary)
                        .monospacedDigit()
                        .modifier(WholeAmountLine(fitted: true))
                } else {
                    Text(subtitle).font(.subheadline).foregroundStyle(.secondary)
                        .lineLimit(truncatesSubtitle ? 1 : nil)
                        .truncationMode(truncatesSubtitle ? .middle : .tail)
                }
            }
            Spacer()
            if isSelected {
                Image(systemName: "checkmark").foregroundStyle(Color.accentColor)
            }
        }
        .contentShape(Rectangle())
    }
}
