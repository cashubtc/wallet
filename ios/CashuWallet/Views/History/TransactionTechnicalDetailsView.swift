import SwiftUI

/// The identifiers behind a receipt, for support and debugging. Opened from the
/// receipt's last row: pushed after a receipt page, or a nested `.large` sheet
/// over Receive's own request sheet.
struct TransactionTechnicalDetailsView: View {
    let transaction: WalletTransaction
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(WalletHistory.self) private var walletHistory
    @ObservedObject private var settings = SettingsManager.shared
    @State private var quote = TransactionTechnicalDetails.QuoteSnapshot()
    @State private var loadedQuoteID: String?

    private var current: WalletTransaction {
        walletHistory.transactions.first { $0.id == transaction.id } ?? transaction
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
    @Environment(WalletHistory.self) private var walletHistory
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var store = CashuRequestStore.shared
    @State private var quote: TransactionTechnicalDetails.MintQuoteSnapshot?
    @State private var loadedQuoteID: String?

    private var current: CashuRequest { store.request(withId: request.id) ?? request }
    private var payments: [TechnicalDetailsContent.Payment] {
        current.receivedPayments.enumerated().compactMap { index, payment in
            walletHistory.transactions.first { $0.id == payment.transactionId }.map {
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
                // One box per section, its header above it, as Settings
                // groups its rows.
                ForEach(details.sections) { section in
                    VStack(alignment: .leading, spacing: 0) {
                        sectionHeader(section.title)
                        DetailRowGroup {
                            ForEach(section.rows) { row in
                                TechnicalDetailRow(row: row)
                            }
                            if section.id == details.sections.last?.id, let explorerURL = details.explorerURL {
                                explorerLinkRow(url: explorerURL)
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
                                    HStack {
                                        Text("Payment \(payment.number)").foregroundStyle(.secondary)
                                        Spacer()
                                        Image(systemName: "chevron.right").foregroundStyle(.tertiary)
                                    }
                                    .paymentDetailRow(isInteractive: true)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.detailRow)
                                .accessibilityIdentifier("cashu.history.details.payment.\(payment.id)")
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

    /// A section's title over its box, lined up with the row text inside it.
    private func sectionHeader(_ title: String) -> some View {
        SectionHeader(title: title)
            .padding(.horizontal, PaymentDetailMetrics.horizontalPadding)
            .padding(.bottom, 8)
            .paymentDetailColumn()
            .accessibilityAddTraits(.isHeader)
    }

    /// The receipt's block explorer row, so Details reaches the same evidence.
    private func explorerLinkRow(url: URL) -> some View {
        Link(destination: url) {
            HStack {
                Text("View in block explorer")
                    .foregroundStyle(.secondary)
                Spacer()
                Image(systemName: "arrow.up.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.tertiary)
            }
            .paymentDetailRow(isInteractive: true)
            .contentShape(Rectangle())
        }
        .buttonStyle(.detailRow)
        .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
        .accessibilityHint("Opens the block explorer in your browser")
    }
}

/// A receipt row: label and value, tap-to-copy (the full value) when the value
/// is a reference. Stacks label over value at accessibility sizes.
private struct TechnicalDetailRow: View {
    let row: TransactionTechnicalDetails.Row
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        if row.isCopyable {
            Button {
                Clipboard.copy(
                    row.fullValue,
                    confirmation: TransactionTechnicalDetails.copyConfirmation(for: row.label)
                )
            } label: {
                content(trailingCopyGlyph: true)
                    .paymentDetailRow(isInteractive: true)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.detailRow)
            .accessibilityLabel(row.label)
            .accessibilityValue(row.value)
            .accessibilityHint("Copies the full \(row.label.lowercased()) to clipboard")
        } else {
            content(trailingCopyGlyph: false)
                .paymentDetailRow()
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(row.label)
                .accessibilityValue(row.value)
        }
    }

    private func content(trailingCopyGlyph: Bool) -> some View {
        let stacked = dynamicTypeSize.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 8))
        return layout {
            Text(row.label)
                .foregroundStyle(.secondary)
            if !stacked {
                Spacer()
            }
            HStack(spacing: 8) {
                Text(row.value)
                    .fontWeight(.regular)
                    .multilineTextAlignment(stacked ? .leading : .trailing)
                    .lineLimit(row.label == "Mint" ? 2 : nil)
                    .truncationMode(.middle)
                    .fixedSize(horizontal: false, vertical: true)
                if trailingCopyGlyph {
                    Image(systemName: "doc.on.doc")
                        .font(.footnote)
                        .foregroundStyle(.tertiary)
                }
            }
            .frame(maxWidth: .infinity, alignment: stacked ? .leading : .trailing)
        }
    }
}
