import SwiftUI

/// Receipt for a move between Savings and Spending: one page for both legs
/// (onchain-wallet.md §10). Amount, From and To, the fees that were paid
/// (each only when above zero), the status with confirmations, the Savings
/// transaction's ID and its block explorer.
struct SavingsMoveDetailView: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(WalletHistory.self) private var walletHistory
    @ObservedObject private var settings = SettingsManager.shared
    private let priceService = PriceService.shared

    private let seed: WalletTransaction

    init(transaction: WalletTransaction) {
        seed = transaction
    }

    /// The live row, followed by its id as its legs arrive.
    private var transaction: WalletTransaction {
        rails.mergedTransactions(walletHistory.transactions).first { $0.id == seed.id } ?? seed
    }

    private var details: SavingsMoveDetails? { transaction.savingsMove }

    var body: some View {
        ActivityDetailPage(title: transaction.displayTitle) {
            ScrollView {
                VStack(spacing: 16) {
                    hero
                    receiptDetails
                }
                .padding(.horizontal)
                .padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .accessibilityIdentifier("cashu.history.move-detail")
        // While the money is on its way, keep its status current.
        .task(id: transaction.status == .pending) {
            guard transaction.status == .pending else { return }
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(for: .seconds(30))
            }
        }
    }

    private func refresh() async {
        await rails.refreshOnchain()
        if details?.direction == .toSpending, let quoteID = details?.quoteID {
            _ = await walletManager.refreshPendingMintQuote(quoteId: quoteID, confirmationOwner: nil)
        }
    }

    @ViewBuilder
    private var hero: some View {
        VStack(spacing: 4) {
            if transaction.status == .completed {
                Image(systemName: "checkmark.circle.fill")
                    .font(.statusGlyph)
                    .foregroundStyle(.green)
                    .padding(.top, 16)
                    .padding(.bottom, 8)
                    .accessibilityLabel("Done")
            }
            TransactionReceiptAmountPair(
                transaction: transaction,
                role: .amountConfirm,
                display: AmountDisplayContext(
                    settings: settings, price: priceService, preferredPrimary: settings.homeBalancePrimary
                )
            )
            .padding(.top, transaction.status == .completed ? 0 : 16)
        }
    }

    private var receiptDetails: some View {
        DetailRowGroup {
            ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                if let copyValue = row.copyValue {
                    PaymentMetadataRow(
                        label: row.label,
                        value: row.value,
                        symbol: "doc.on.doc",
                        hint: "Copies the transaction ID to clipboard"
                    ) {
                        Clipboard.copy(copyValue, confirmation: "Copied transaction ID")
                    }
                } else {
                    PaymentMetadataRow(label: row.label, value: row.value)
                }
            }
            if let url = details?.explorerURL {
                PaymentExplorerLink(label: "View in block explorer", url: url)
            }
        }
    }

    private var rows: [BitcoinReceiptRows.Row] {
        guard let details else { return [] }
        let mintName = details.mintURL.map { MintInfo.displayName(for: $0, in: walletManager.mints) }
        return SavingsMoveReceiptRows.rows(
            details: details,
            amount: transaction.amount,
            status: transaction.status,
            date: transaction.date,
            mintName: mintName,
            useBitcoinSymbol: settings.useBitcoinSymbol
        )
    }
}

/// The rows of a move's receipt, in order: Amount, From, To, Network fee and
/// Mint fee (each only above zero), Status, Date, Transaction ID.
enum SavingsMoveReceiptRows {
    static func rows(
        details: SavingsMoveDetails,
        amount: UInt64,
        status: WalletTransaction.TransactionStatus,
        date: Date,
        mintName: String?,
        useBitcoinSymbol: Bool
    ) -> [BitcoinReceiptRows.Row] {
        let sats = { AmountFormatter.sats($0, useBitcoinSymbol: useBitcoinSymbol) }
        let spending = PaymentSourceCopy.spendingTitle(mintName)
        let toSpending = details.direction == .toSpending
        var rows: [BitcoinReceiptRows.Row] = [
            .init(label: "Amount", value: sats(amount)),
            .init(label: "From", value: toSpending ? PaymentSourceCopy.savings : spending),
            .init(label: "To", value: toSpending ? spending : PaymentSourceCopy.savings),
        ]
        if details.networkFee > 0 {
            rows.append(.init(label: "Network fee", value: sats(details.networkFee)))
        }
        if details.mintFee > 0 {
            rows.append(.init(label: "Mint fee", value: sats(details.mintFee)))
        }
        rows.append(.init(label: "Status", value: statusText(details: details, status: status)))
        rows.append(.init(label: "Date", value: date.formatted(date: .abbreviated, time: .shortened)))
        if let txid = details.txid {
            rows.append(.init(
                label: "Transaction ID",
                value: PaymentRequestDecoder.middleTruncated(txid),
                copyValue: txid
            ))
        }
        return rows
    }

    /// "Pending, 1 of 3 confirmations", "Completed, 4 confirmations".
    static func statusText(details: SavingsMoveDetails, status: WalletTransaction.TransactionStatus) -> String {
        let confirmations = details.confirmations
        let counted = confirmations == 1 ? "1 confirmation" : "\(confirmations.formatted()) confirmations"
        switch status {
        case .failed, .expired:
            return "Failed"
        case .completed:
            return details.isTransactionKnown ? "Completed, \(counted)" : "Completed"
        case .pending:
            guard details.isTransactionKnown else {
                return details.direction == .toSavings ? "Pending, the mint is paying it out" : "Pending"
            }
            let required = details.requiredConfirmations ?? OnchainActivityProjection.settledConfirmations
            return "Pending, \(confirmations) of \(required) confirmations"
        }
    }
}
