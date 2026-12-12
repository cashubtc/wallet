import SwiftUI

/// Shared ledger row; hosts retain navigation and pending-token removal actions.
struct TransactionRowView: View {
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    let transaction: WalletTransaction
    /// Names a transfer's destination mint in its title, as History does.
    var mints: [MintInfo] = []
    var horizontalPadding: CGFloat = 4
    var verticalPadding: CGFloat = 16
    var accessibilityHint: String = "Opens transaction details"
    let onSelect: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize
    /// A body line at the current text size, to sit the icon on the title's
    /// first line when the row stacks.
    @ScaledMetric(relativeTo: .body) private var bodyLineHeight: CGFloat = 22

    var body: some View {
        let title = transaction.displayTitle(mints: mints)
        let relativeDate = Self.formatRelativeDate(transaction.date)
        Button(action: onSelect) {
            Group {
                // At the accessibility sizes the amount moves under the time, at
                // the start, and the title takes the whole width (Android
                // `LedgerRowLayout`). Beside the title, the amount and the time
                // are never cut short: the title gives way first.
                if typeSize.isAccessibilitySize {
                    HStack(alignment: .top, spacing: 14) {
                        icon
                            .padding(.top, max(0, (bodyLineHeight - Self.iconSize) / 2))
                        VStack(alignment: .leading, spacing: 4) {
                            titleText(title, lineLimit: 2)
                            subtitleText(relativeDate)
                            TransactionAmountColumn(transaction: transaction, isStacked: true)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                } else {
                    HStack(spacing: 14) {
                        icon

                        VStack(alignment: .leading, spacing: 4) {
                            titleText(title, lineLimit: 1)
                            subtitleText(relativeDate)
                        }

                        Spacer(minLength: 8)

                        TransactionAmountColumn(transaction: transaction)
                            .fixedSize()
                            .layoutPriority(1)
                    }
                }
            }
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, verticalPadding)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(rowAccessibilityLabel(for: transaction, title: title, relativeDate: relativeDate))
        .accessibilityHint(accessibilityHint)
    }

    private static let iconSize: CGFloat = 36

    private var icon: some View {
        TransactionIcon(
            direction: transaction.type,
            isTransfer: transaction.transfer != nil,
            isFailed: transaction.status == .failed
        )
        .frame(width: Self.iconSize, height: Self.iconSize)
    }

    private func titleText(_ title: String, lineLimit: Int) -> some View {
        Text(title)
            .font(.body.weight(.medium))
            .lineLimit(lineLimit)
    }

    private func subtitleText(_ relativeDate: String) -> some View {
        // A deposit still on its way says so where the time sits:
        // the grey amount alone read as money already in the wallet.
        // The on-chain rail counts confirmations there until the third.
        Text(transaction.onchainConfirmationText
             ?? (transaction.isPendingOnchainDeposit ? transaction.displayStatusText : relativeDate))
            .cashuText(.metadata)
            .foregroundStyle(.secondary)
    }

    private func rowAccessibilityLabel(
        for transaction: WalletTransaction,
        title: String,
        relativeDate: String
    ) -> String {
        [
            title,
            transaction.isUnfundedAddress ? nil : formatAmount(transaction),
            transaction.onchainConfirmationText
                ?? (transaction.status == .completed ? "completed" : transaction.displayStatusText.lowercased()),
            relativeDate,
        ]
        .compactMap { $0 }
        .joined(separator: ", ")
    }

    private func formatAmount(_ transaction: WalletTransaction) -> String {
        if settings.hideBalances { return AmountFormatter.hiddenRowAmountAccessibility }
        let value = AmountFormatter.displayMintUnitAmount(
            amount: transaction.amount,
            unit: transaction.unit,
            preferredPrimary: settings.homeBalancePrimary,
            showFiat: settings.showFiatBalance,
            btcPrice: priceService.btcPriceUSD,
            currencyCode: settings.bitcoinPriceCurrency,
            useBitcoinSymbol: settings.useBitcoinSymbol
        ).primary
        guard !transaction.isUnsettled else { return value }
        return transaction.type == .incoming ? "+\(value)" : value
    }

    // MARK: - Relative date

    private static let shortTimeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateStyle = .none
        f.timeStyle = .short
        return f
    }()

    private static let sameYearDateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.setLocalizedDateFormatFromTemplate("MMMd")
        return f
    }()

    private static let otherYearDateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.setLocalizedDateFormatFromTemplate("MMMdyyyy")
        return f
    }()

    /// A date ahead of the phone's clock (a payment made on a phone whose
    /// clock was wrong) reads as the time or date it carries, never "Now"
    /// until it comes.
    static func formatRelativeDate(_ date: Date, now: Date = Date()) -> String {
        let delta = now.timeIntervalSince(date)
        if abs(delta) < 60 { return "Now" }

        let calendar = Calendar.current
        if calendar.isDate(date, inSameDayAs: now) {
            if delta > 0, delta < 3600 {
                let minutes = max(1, Int(delta / 60))
                return "\(minutes) min ago"
            }
            return Self.shortTimeFormatter.string(from: date)
        }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now),
           calendar.isDate(date, inSameDayAs: yesterday) {
            return "Yesterday \(Self.shortTimeFormatter.string(from: date))"
        }
        let sameYear = calendar.component(.year, from: date) == calendar.component(.year, from: now)
        return (sameYear ? Self.sameYearDateFormatter : Self.otherYearDateFormatter).string(from: date)
    }

}
