import SwiftUI

/// Bottom-sheet unit chooser for the Send / Create-Ecash flow. Lists the units
/// a mint advertises; the current one is checkmarked. Mirrors `MintSelectorSheet`.
struct UnitSelectorSheet: View {
    @Environment(\.dismiss) private var dismiss
    let units: [String]
    let selectedUnit: String
    let onSelect: (String) -> Void
    var title = "Select Unit"
    /// Full height, with a close button: for a page in a full-screen cover, where
    /// iOS leaves a shorter sheet out of the accessibility tree.
    var fillsScreen = false

    /// Measured height of the rows, driving a content-fit detent so the sheet
    /// hugs its units instead of stretching to `.medium`. Mirrors `AddMintToPaySheet`.
    @State private var rowsHeight: CGFloat = 0

    var body: some View {
        NavigationStack {
            Group {
                if fillsScreen {
                    List(units, id: \.self) { unit in
                        Button(action: { select(unit) }) { unitRow(unit) }
                            .listRowSeparator(.hidden)
                            .listRowBackground(Color.clear)
                            .buttonStyle(.plain)
                    }
                    .listStyle(.plain)
                    .scrollContentBackground(.hidden)
                    .background(Color.clear)
                } else {
                    scrollRows
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if fillsScreen {
                    ToolbarItem(placement: .cancellationAction) {
                        SheetCloseButton()
                    }
                }
            }
        }
        .contentFitDetent(rowsHeight, enabled: !fillsScreen)
        .presentationDragIndicator(.visible)
        .walletSheetSurface(fillsScreen: fillsScreen)
    }

    private var scrollRows: some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(units, id: \.self) { unit in
                    Button(action: { select(unit) }) {
                        unitRow(unit)
                            .padding(.horizontal, 20)
                            .padding(.vertical, 12)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .onGeometryChange(for: CGFloat.self) { proxy in
                proxy.size.height
            } action: { newHeight in
                rowsHeight = newHeight
            }
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private func unitRow(_ unit: String) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(unit.uppercased())
                    .font(.body.weight(.medium))
                if let subtitle = unitSubtitle(unit) {
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()

            if unit == selectedUnit {
                Image(systemName: "checkmark")
                    .foregroundStyle(Color.accentColor)
            }
        }
        .contentShape(Rectangle())
    }

    private func select(_ unit: String) {
        HapticFeedback.selection()
        onSelect(unit)
        dismiss()
    }

    /// Full currency name (e.g. "Euro"), omitted for a custom unit whose name is
    /// just its own code to avoid a redundant second line.
    private func unitSubtitle(_ unit: String) -> String? {
        let name = CurrencyRegistry.currency(forMintUnit: unit).displayName
        return name.uppercased() == unit.uppercased() ? nil : name
    }
}
