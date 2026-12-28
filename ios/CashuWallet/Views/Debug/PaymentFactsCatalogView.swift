import SwiftUI

#if DEBUG
/// The screens that say a payment's facts in words, each the app's own view
/// over fixture data, for screenshots without a wallet or a second phone.
/// Debug-only, reached through `SHOW_COMPONENT_CATALOG=facts-<variant>`.
///
/// Variants: `nearby`, `nearby-memo`, `nearby-unit` and `nearby-mint` (a
/// request this wallet can't pay), `request`, `transfer`, `status`,
/// `status-failed`, `receipt-paid`, `receipt-failed`, `receipt-pending`,
/// `receipt-bitcoin`, `receipt-deposit`, `receipt-transfer`, `details`,
/// `receive-invoice`, `receive-offer` and `receive-bitcoin`.
/// `-worst` gives the longest names and amounts a wallet could hold, and
/// `-xxxl`, `-ax3` or `-ax5` after it pins the text size.
struct PaymentFactsCatalogView: View {
    let variant: String
    @EnvironmentObject private var walletManager: WalletManager
    @State private var staged = false
    @State private var step: NearbyPayStep = .confirm
    @State private var amount = ""
    @State private var mint: MintInfo?
    @State private var path: [String] = []

    private static let demo = "https://demo.example"
    private static let alpine = "https://alpine.example"
    private static let harbor = "https://harbor.example"
    private static let longMint = WorstCaseFixtures.familyMint
    private static let longName = "Aleksandra Wiśniewska-Kowalczyk"

    /// The variant without its text size.
    private var page: String {
        ["-xxxl", "-ax3", "-ax5"].reduce(variant) { $0.hasSuffix($1) ? String($0.dropLast($1.count)) : $0 }
    }
    private var worst: Bool { page.hasSuffix("-worst") }

    private var typeSize: DynamicTypeSize {
        if variant.hasSuffix("-ax5") { return .accessibility5 }
        if variant.hasSuffix("-ax3") { return .accessibility3 }
        if variant.hasSuffix("-xxxl") { return .xxxLarge }
        return .large
    }

    var body: some View {
        Group {
            if staged { content } else { Color.clear }
        }
        .dynamicTypeSize(typeSize)
        .task { stage() }
    }

    private func stage() {
        let settings = SettingsManager.shared
        settings.useBitcoinSymbol = true
        settings.hideBalances = false
        settings.amountDisplayPrimary = .sats
        settings.homeBalancePrimary = .sats
        settings.showFiatBalance = false
        settings.checkSentTokens = true
        walletManager.mints = [
            MintInfo(url: Self.demo, name: "Demo mint", isActive: !worst, balance: 200_000_000),
            MintInfo(url: Self.alpine, name: "Alpine Mint", isActive: false, balance: 12_345),
            MintInfo(url: Self.harbor, name: "Harbor Mint", isActive: false, balance: 2_100),
            MintInfo(url: Self.longMint, name: WorstCaseFixtures.familyMintName, isActive: worst,
                     balance: 200_000_000),
        ]
        if page.hasPrefix("receipt-") {
            path = [page.dropFirst("receipt-".count).replacingOccurrences(of: "-worst", with: "")]
        } else if page.hasPrefix("details") {
            path = ["paid", "details"]
        }
        MintTransferView.catalogPlan = MintTransferPlan(
            id: "plan", mode: .exact,
            sourceMintURL: worst ? Self.longMint : Self.alpine,
            destinationMintURL: worst ? WorstCaseFixtures.lnbitsMintA : Self.harbor,
            mintQuoteID: "mint", meltQuoteID: "melt", amount: worst ? 123_456_789 : 2_100,
            feeReserve: worst ? 1_234_567 : 2, inputFee: 0, selection: .automatic, expiresAt: nil
        )
        staged = true
    }

    @ViewBuilder
    private var content: some View {
        if page.hasPrefix("nearby") {
            sheet {
                NavigationStack {
                    NearbyPayView(offer: offer, step: $step, amountString: $amount,
                                  selectedMint: $mint, submitting: false, onPay: { _, _ in })
                        .navigationTitle(NearbyCopy.sheetTitle)
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbarBackground(.hidden, for: .navigationBar)
                        .toolbar {
                            ToolbarItem(placement: .topBarLeading) {
                                Image(systemName: "chevron.left").toolbarIconTapTarget()
                            }
                        }
                }
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                .walletSheetSurface(fillsScreen: true)
            }
        } else if page.hasPrefix("request") {
            sheet { CashuPaymentRequestPayView(request: request).walletSheetSurface(fillsScreen: true) }
        } else if page.hasPrefix("transfer") {
            sheet { MintTransferView() }
        } else if page.hasPrefix("status") {
            NavigationStack {
                status
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbarBackground(.hidden, for: .navigationBar)
            }
        } else if page.hasPrefix("receive") {
            sheet { ReceiveLightningView(quote: quote) }
        } else {
            // Receipts push as pages, as they do from Home and History.
            NavigationStack(path: $path) {
                Color(.systemBackground).ignoresSafeArea()
                    .navigationDestination(for: String.self) { id in
                        if id == "details", let paid = receipts["paid"] {
                            TransactionTechnicalDetailsView(transaction: paid)
                                .environment(\.isActivityPage, true)
                        } else if let receipt = receipts[id] {
                            TransactionDetailView(transaction: receipt)
                        }
                    }
            }
        }
    }

    private func sheet<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        let content = content()
        return Color(.systemBackground).ignoresSafeArea()
            .sheet(isPresented: .constant(true)) {
                content
                    .dynamicTypeSize(typeSize)
                    .environmentObject(walletManager)
            }
    }

    private var status: some View {
        PaymentStatusView(
            facts: .init(
                amount: worst ? "₿123,456,789" : "₿2,100",
                to: worst ? Self.longName : "Mia",
                from: worst ? WorstCaseFixtures.familyMintName : "Demo mint",
                fee: .amount(worst ? "₿12,345" : "₿2", isNetwork: true)
            ),
            phase: page.contains("failed")
                ? .failure(message: "The mint couldn't pay this invoice. Your ₿2,100 is back in your wallet.")
                : .success,
            successTitle: "Payment Sent",
            fundsReturned: page.contains("failed"),
            onDone: {},
            onRetry: {}
        )
    }

    // MARK: - Fixtures

    private var offer: NearbyPaymentRequest {
        NearbyPaymentRequest(
            requestId: "facts", encodedRequest: "creqA", peerId: "a1a1a1a1a1a1a1a1",
            noisePublicKeyHex: String(repeating: "a", count: 64),
            signingPublicKeyHex: String(repeating: "b", count: 64),
            advertisedNickname: worst ? Self.longName : "Mia",
            shortFingerprint: "aaaaaa…aaaaaa", amount: worst ? 123_456_789 : 2_100,
            unit: page.hasPrefix("nearby-unit") ? "usd" : "sat",
            mints: page.hasPrefix("nearby-mint")
                ? ["https://elsewhere.example"]
                : worst ? [Self.longMint, Self.demo] : [Self.demo],
            description: worst
                ? "Thanks for dinner on Saturday! My half of the wine and the taxi home."
                : page == "nearby-memo" ? "Flat white" : nil,
            trustState: .new, rssi: -50, hops: 0, lastSeenMs: 0
        )
    }

    private var request: CashuPaymentRequestSummary {
        CashuPaymentRequestSummary(
            encoded: "creqAfixture", amount: worst ? 123_456_789 : 2_100, unit: "sat",
            description: worst ? WorstCaseFixtures.emojiMemo : "Flat white",
            mints: [worst ? Self.longMint : Self.demo]
        )
    }

    /// A request already on show, as the Receive sheet has it.
    private var quote: MintQuoteInfo {
        let bitcoin = page.contains("bitcoin"), offer = page.contains("offer")
        return MintQuoteInfo(
            id: "facts-\(page)",
            request: bitcoin ? "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"
                : offer ? "lno1pg257enxv4ezqcneype82um50ynhxgrwdajx293pqglnyxw6q0hzngfdusg8umzuxe8kquuz7pjl90ldj8wadwgs0xlmc"
                : "lnbc21u1p5catalogfixtureinvoicek3v8",
            amount: bitcoin || offer ? nil : (worst ? 123_456_789 : 2_100),
            isAmountless: bitcoin || offer,
            paymentMethod: bitcoin ? .onchain : offer ? .bolt12 : .bolt11,
            state: .pending, expiry: nil, createdAt: Self.date, unit: "sat",
            mintURL: worst ? Self.longMint : Self.demo, updatedAt: Self.date,
            description: offer ? (worst ? WorstCaseFixtures.emojiMemo : "Coffee tips") : nil
        )
    }

    private static let date: Date = {
        var parts = DateComponents()
        parts.year = 2026; parts.month = 12; parts.day = 25; parts.hour = 18; parts.minute = 4
        return Calendar.current.date(from: parts) ?? Date()
    }()

    private var receipts: [String: WalletTransaction] {
        var deposit = WalletTransaction(
            id: "deposit", amount: worst ? 123_456_789 : 21_000, type: .incoming, kind: .onchain,
            date: Self.date, status: .pending,
            statusNote: OnchainDepositStatus.inMempool(amount: 21_000).historyText,
            mintUrl: worst ? Self.longMint : Self.demo,
            preimage: "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b",
            invoice: "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"
        )
        deposit.onchainDeposit = .inMempool(amount: deposit.amount)
        return [
            "paid": WalletTransaction(
                id: "c41f8a2e6b7d4e019a5c3f2d1b0e9f8a7c6d5e4f3a2b1c0d9e8f7a6b5c4d3e2f",
                amount: worst ? 123_456_789 : 2_100, type: .outgoing, kind: .lightning, date: Self.date,
                memo: worst ? WorstCaseFixtures.emojiMemo : "Flat white", status: .completed,
                mintUrl: worst ? Self.longMint : Self.demo,
                preimage: "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                invoice: "lnbc21u1p5catalogfixtureinvoicek3v8", fee: worst ? 12_345 : 2,
                sagaId: "6f2d3c4b-1a2b-4c3d-8e9f-0a1b2c3d4e5f", paymentMethod: .bolt11,
                quoteId: "9XkQm2v7TfLr4bYc8nWd1sZp6hJe3uGa"
            ),
            "failed": WalletTransaction(
                id: "failed", amount: 2_100, type: .outgoing, kind: .lightning, date: Self.date,
                status: .failed, mintUrl: Self.demo
            ),
            "pending": WalletTransaction(
                id: "pending", amount: 2_100, type: .outgoing, kind: .ecash, date: Self.date,
                status: .pending, mintUrl: Self.demo, token: "cashu-token", sagaId: "catalog-pending-send"
            ),
            "bitcoin": WalletTransaction(
                id: "bitcoin", amount: 21_000, type: .incoming, kind: .onchain, date: Self.date,
                status: .completed, mintUrl: Self.demo,
                preimage: "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b",
                invoice: "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"
            ),
            "deposit": deposit,
            "transfer": WalletTransaction(
                id: "transfer", amount: 2_100, type: .outgoing, kind: .lightning, date: Self.date,
                status: .completed, mintUrl: Self.alpine, fee: 2,
                transfer: MintTransferLeg(recordID: "transfer", sourceMintURL: Self.alpine,
                                          destinationMintURL: Self.harbor, destinationQuoteID: "transfer-quote")
            ),
        ]
    }
}
#endif
