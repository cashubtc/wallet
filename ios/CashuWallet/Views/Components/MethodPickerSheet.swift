import SwiftUI

/// Content-fit picker for choosing a receive/send rail. Mirrors
/// `MintSelectorSheet`: plain rows with a friendly title + descriptor and a
/// trailing checkmark, dismiss-on-select. Sizes itself to its (2-4) rows
/// instead of stretching to `.medium` — same technique as `AddMintToPaySheet`.
struct MethodPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    /// The live option, for the trailing checkmark + VoiceOver `.isSelected`.
    /// Read-only: the parent owns the (method, isAmountless) state this maps
    /// to, so the parent can react to a pick with side effects (e.g.
    /// auto-create) race-free.
    let selectedOption: ReceiveMethodOption
    let options: [ReceiveMethodOption]
    var onSelect: (ReceiveMethodOption) -> Void

    /// Measured height of the option rows, driving a content-fit detent.
    @State private var rowsHeight: CGFloat = 0

    /// Fixed sheet chrome around the measured rows: drag indicator + inline nav
    /// bar + a little bottom breathing room.
    private static let navChrome: CGFloat = 96

    private var detentHeight: CGFloat {
        let rows = rowsHeight > 0 ? rowsHeight : CGFloat(options.count) * 68
        return rows + Self.navChrome
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(options) { option in
                        Button(action: { select(option) }) {
                            HStack(spacing: 12) {
                                optionIcon(for: option)

                                VStack(alignment: .leading, spacing: 2) {
                                    Text(option.friendlyTitle)
                                        .font(.body.weight(.medium))
                                    Text(option.friendlyDescriptor)
                                        .font(.subheadline)
                                        .foregroundStyle(.secondary)
                                }

                                Spacer()

                                if selectedOption == option {
                                    Image(systemName: "checkmark")
                                        .foregroundStyle(Color.accentColor)
                                }
                            }
                            .padding(.horizontal, 20)
                            .padding(.vertical, 12)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel("\(option.friendlyTitle). \(option.friendlyDescriptor)")
                        .accessibilityAddTraits(selectedOption == option ? .isSelected : [])
                    }
                }
                .onGeometryChange(for: CGFloat.self) { proxy in
                    proxy.size.height
                } action: { newHeight in
                    rowsHeight = newHeight
                }
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle("Receive with")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.height(detentHeight)])
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    private func select(_ option: ReceiveMethodOption) {
        if option != selectedOption {
            HapticFeedback.selection()
        }
        onSelect(option)   // parent mutates state + may auto-create
        dismiss()
    }

    private func optionIcon(for option: ReceiveMethodOption) -> some View {
        Image(systemName: option.navSymbol)
            .font(.title3.weight(.medium))
            .foregroundStyle(.secondary)
            .frame(width: 24)
            .accessibilityHidden(true)
    }
}
