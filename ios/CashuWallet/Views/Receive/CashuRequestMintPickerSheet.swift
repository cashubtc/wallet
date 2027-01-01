import SwiftUI

/// Mint chooser for a Cashu request. Full height: the request page is a
/// full-screen cover, and on a device iOS leaves a shorter sheet over one out
/// of the accessibility tree.
struct CashuRequestMintPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(WalletMints.self) private var walletMints

    /// The currently-selected mint URL for the request, or `nil` for "Any mint".
    let currentMintUrl: String?
    /// Called with the new mint URL on selection (`nil` = Any mint). Sheet dismisses afterwards.
    let onSelect: (String?) -> Void

    var body: some View {
        NavigationStack {
            List {
                Button(action: { select(nil) }) {
                    HStack(spacing: 12) {
                        anyMintIcon
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Any mint")
                                .font(.body.weight(.medium))
                            Text("Sender chooses the mint")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if currentMintUrl == nil {
                            Image(systemName: "checkmark")
                                .foregroundStyle(Color.accentColor)
                        }
                    }
                }
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)
                .buttonStyle(.plain)

                ForEach(walletMints.all) { mint in
                    Button(action: { select(mint.url) }) {
                        MintPickerRow(mint: mint, subtitle: SettingsManager.shared.formatAmountBalance(mint.balance) + " sat", isSelected: currentMintUrl == mint.url,
                                      subtitleIsAmount: true,
                                      address: MintInfo.distinguishingAddress(for: mint, among: walletMints.all))
                    }
                    .listRowSeparator(.hidden)
                    .listRowBackground(Color.clear)
                    .buttonStyle(.plain)
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(Color.clear)
            .navigationTitle("Mint")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton()
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .walletSheetSurface(fillsScreen: true)
    }

    private func select(_ mintUrl: String?) {
        HapticFeedback.selection()
        onSelect(mintUrl)
        dismiss()
    }

    // MARK: - Icons

    private var anyMintIcon: some View {
        Circle()
            .fill(.quaternary)
            .frame(width: 40, height: 40)
            .overlay(
                Image(systemName: "infinity")
                    .font(.callout.weight(.semibold))
                    .foregroundStyle(.secondary)
            )
    }
}
