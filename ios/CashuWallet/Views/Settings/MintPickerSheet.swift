import SwiftUI

struct MintPickerSheet: View {
    var title: String = "Select Mint"
    let mints: [MintInfo]
    @Binding var selectedMintUrl: String?
    let onSelect: (String) -> Void
    var mintSubtitle: ((MintInfo) -> String)? = nil

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(mints, id: \.url) { mint in
                Button {
                    // Selection is confirmed by the server round-trip in
                    // onSelect; writing it here would show a mint the server
                    // never accepted.
                    HapticFeedback.selection()
                    onSelect(mint.url)
                    dismiss()
                } label: {
                    MintPickerRow(mint: mint,
                                  subtitle: mintSubtitle?(mint) ?? (SettingsManager.shared.formatAmountBalance(mint.balance) + " sat"),
                                  isSelected: selectedMintUrl == mint.url,
                                  truncatesSubtitle: mintSubtitle != nil,
                                  usesMonogram: true,
                                  subtitleIsAmount: mintSubtitle == nil,
                                  // A subtitle that is already the address
                                  // isn't repeated under the name.
                                  address: mintSubtitle == nil
                                      ? MintInfo.distinguishingAddress(for: mint, among: mints) : nil)
                    .contentShape(Rectangle())
                }
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)
                .buttonStyle(.plain)
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(Color.clear)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
        }
        .compactBottomSheetSurface()
        .presentationDetents([.medium, .large])
    }
}
