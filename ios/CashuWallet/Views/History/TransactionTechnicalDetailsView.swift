import SwiftUI

/// The identifiers behind a receipt, for support and debugging. Opened from the
/// receipt's Details chip: pushed after a receipt page, or a nested `.large`
/// sheet over Receive's own request sheet.
struct TransactionTechnicalDetailsView: View {
    let transaction: WalletTransaction
    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared
    @State private var quote = TransactionTechnicalDetails.QuoteSnapshot()
    @State private var loadedQuoteID: String?

    private var current: WalletTransaction {
        walletManager.transactions.first { $0.id == transaction.id } ?? transaction
    }

    var body: some View {
        TechnicalDetailsContent(details: (loadedQuoteID == current.quoteId ? quote : .init()).details(for: current, useBitcoinSymbol: settings.useBitcoinSymbol))
            .task(id: TransactionTechnicalDetails(transaction: current)) {
                let snapshot = await walletManager.transactionQuoteSnapshot(for: current)
                guard !Task.isCancelled else { return }
                quote = snapshot
                loadedQuoteID = current.quoteId
            }
    }
}

struct RequestTechnicalDetailsView: View {
    let request: CashuRequest
    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var store = CashuRequestStore.shared
    @State private var quote: TransactionTechnicalDetails.MintQuoteSnapshot?
    @State private var loadedQuoteID: String?

    private var current: CashuRequest { store.request(withId: request.id) ?? request }
    private var payments: [TechnicalDetailsContent.Payment] {
        current.receivedPayments.enumerated().compactMap { index, payment in
            walletManager.transactions.first { $0.id == payment.transactionId }.map {
                TechnicalDetailsContent.Payment(number: index + 1, transaction: $0)
            }
        }
    }

    var body: some View {
        TechnicalDetailsContent(details: TransactionTechnicalDetails(
            request: current,
            mintQuote: loadedQuoteID == current.quoteId ? quote : nil,
            useBitcoinSymbol: settings.useBitcoinSymbol
        ), payments: payments)
            .task(id: current) {
                let snapshot = await walletManager.requestQuoteSnapshot(for: current)
                guard !Task.isCancelled else { return }
                quote = snapshot
                loadedQuoteID = current.quoteId
            }
    }
}

private struct TechnicalDetailsContent: View {
    let details: TransactionTechnicalDetails
    struct Payment: Identifiable {
        let number: Int
        let transaction: WalletTransaction
        var id: String { transaction.id }
    }
    var payments: [Payment] = []
    @Environment(\.dismiss) private var dismiss
    @Environment(\.isActivityPage) private var isActivityPage
    @State private var selectedPayment: WalletTransaction?

    var body: some View {
        if isActivityPage {
            // Pushed from a receipt page: Back is the way out, and a request's
            // payments push on after it.
            sections
                .activityPageChrome(title: "Details")
                .navigationDestination(item: $selectedPayment.pushed()) { payment in
                    TransactionTechnicalDetailsView(transaction: payment.value)
                        .environment(\.isActivityPage, true)
                }
        } else {
            NavigationStack {
                sections
                    .navigationTitle("Details")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { dismiss() }
                        }
                    }
            }
            .sheet(item: $selectedPayment) { payment in
                TransactionTechnicalDetailsView(transaction: payment)
                    .presentationDetents([.large])
            }
        }
    }

    private var sections: some View {
        ScrollView {
            VStack(spacing: 24) {
                ForEach(details.sections) { section in
                    VStack(alignment: .leading, spacing: 0) {
                        sectionHeader(section.title)
                        DetailRowGroup {
                            ForEach(section.rows) { row in
                                TechnicalDetailRow(row: row)
                            }
                            // The receipt's explorer page, so Details reaches
                            // the same evidence.
                            if section.id == details.sections.last?.id, let explorerURL = details.explorerURL {
                                DetailExplorerRow(url: explorerURL)
                            }
                        }
                    }
                }

                if !payments.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        sectionHeader("Payment details")
                        DetailRowGroup {
                            ForEach(payments) { payment in
                                Button { selectedPayment = payment.transaction } label: {
                                    DetailOpenRow(label: "Payment \(payment.number)")
                                }
                                .buttonStyle(.detailRow)
                                .accessibilityIdentifier("cashu.history.details.payment.\(payment.id)")
                                .layoutValue(key: DetailFactTakesLine.self, value: true)
                            }
                        }
                    }
                }

                Button("Copy all") {
                    Clipboard.copy(details.copyAllText, confirmation: "Copied details")
                }
                .flatSheetSecondaryButton()
                .accessibilityHint("Copies every detail as text, for a support request")
                .accessibilityIdentifier("cashu.history.details.copy-all")
            }
            .padding(.horizontal)
            .padding(.vertical, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    /// A section's title over its rows, lined up with their text.
    private func sectionHeader(_ title: String) -> some View {
        SectionHeader(title: title)
            .padding(.bottom, 2)
            .detailRowColumn()
            .accessibilityAddTraits(.isHeader)
    }
}

/// One identifier or fact; a reference copies its full value.
private struct TechnicalDetailRow: View {
    let row: TransactionTechnicalDetails.Row

    var body: some View {
        DetailFactRow(
            label: row.label,
            value: row.value,
            hint: "Copies the full \(row.label.lowercased()) to clipboard",
            valueLineLimit: row.label == "Mint" ? 2 : nil,
            action: row.isCopyable ? copy : nil
        )
    }

    private func copy() {
        Clipboard.copy(
            row.fullValue,
            confirmation: TransactionTechnicalDetails.copyConfirmation(for: row.label)
        )
    }
}
