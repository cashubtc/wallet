import SwiftUI

struct CashuRequestAmountPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared

    /// Current value for the request: `nil` = Any amount, value = fixed amount in
    /// the request's own unit base units (sats for `sat`, cents for usd/eur,
    /// integer for a custom unit).
    let currentAmount: UInt64?
    /// The request's unit ("sat", "usd", "eur", or a custom unit string). Sats
    /// are typed in the wallet's display unit, any other unit in its own.
    let unit: String
    /// Called with the new amount on Done (`nil` = Any), in `unit`'s base units.
    /// Sheet dismisses afterwards.
    let onSelect: (UInt64?) -> Void

    @State private var typedAmount: AmountEntry

    init(currentAmount: UInt64?, unit: String, onSelect: @escaping (UInt64?) -> Void) {
        self.currentAmount = currentAmount
        self.unit = unit
        self.onSelect = onSelect
        let empty = AmountEntry(unit: unit, display: AmountDisplayContext(settings: .shared, price: .shared))
        self._typedAmount = State(initialValue: empty.filled(currentAmount ?? 0))
    }

    /// The typed amount in the request's unit, at the current price.
    private var amount: AmountEntry {
        typedAmount.reexpressed(
            unit: unit,
            display: AmountDisplayContext(settings: settings, price: priceService)
        )
    }

    var body: some View {
        // Mirrors the app's other amount-entry surfaces (ReceiveLightningView's
        // `amountHero`, SendView): amount centered between two flexible spacers,
        // full-width keypad, action button directly beneath the keypad.
        NavigationStack {
            VStack(spacing: 0) {
                Spacer(minLength: 0)

                CurrencyAmountDisplay(
                    entry: amount,
                    primary: $settings.amountDisplayPrimary,
                    accessibilityPrefix: "Request amount"
                )
                .padding(.horizontal)
                .frame(maxWidth: .infinity)

                Spacer(minLength: 0)

                NumberPadAmountInput(entry: Binding(get: { amount }, set: { typedAmount = $0 }))
                    .padding(.horizontal, NumberPadMetrics.gutter)

                Button(action: confirm) {
                    Text("Done")
                }
                .glassButton()
                .padding(.horizontal)
                .padding(.top, 16)
                .padding(.bottom, 16)
            }
            .navigationTitle("Amount")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton()
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .walletSheetSurface(fillsScreen: true)
        .keepsAmountEntry($typedAmount, as: amount)
    }

    private func confirm() {
        HapticFeedback.selection()
        onSelect(amount.isZero ? nil : amount.baseUnits)
        dismiss()
    }
}
