import SwiftUI

/// Inline-error parity catalog. Debug-only, reachable exclusively via
/// `SHOW_COMPONENT_CATALOG=1`, and compiled out of Release entirely.
///
/// Mirrors the Android `InlineErrorCatalogTest` previews one section at a time
/// so the two platforms can be read side by side. Two things are being shown:
///
/// 1. The shared contract — `InlineNotice` in every severity, tinted and
///    untinted, plus `ErrorBannerView`, which is the *second* inline error
///    surface iOS ships and which Android has no counterpart for.
/// 2. Facsimiles of the hand-rolled inline errors that bypass both. The
///    originals are `private` members of their screens and cannot be called
///    from here, so each is REPRODUCED from its source and labelled with it.
///    They evidence the styling divergence; they are not the live views.
///
/// See docs/product/inline-error-audit.md.
#if DEBUG
struct ComponentCatalogView: View {
    /// Which page to render. Split in two so each fits one screenshot without
    /// scrolling, and so each pairs with its Android counterpart.
    enum Page {
        case matrix, variants, activity, history, onchainStatus, transfer, awaitingMint
        case sendRecovery(SendRecoveryCatalog.Variant)
        case timeLocked(TimeLockedCatalog.Surface)

        init(rawValue: String?) {
            switch rawValue {
            case "time-locked", "time-locked-receive": self = .timeLocked(.receive)
            case "time-locked-history": self = .timeLocked(.history)
            case "time-locked-detail": self = .timeLocked(.detail)
            case "activity": self = .activity
            case "history": self = .history
            case "variants": self = .variants
            case "onchain-status": self = .onchainStatus
            case "transfer": self = .transfer
            case "awaiting-mint": self = .awaitingMint
            case "send-recovery": self = .sendRecovery(.pending)
            case "send-recovery-multiple": self = .sendRecovery(.multiple)
            case "send-recovery-no-token": self = .sendRecovery(.noToken)
            case "send-recovery-unconfirmed": self = .sendRecovery(.unconfirmed)
            case "send-recovery-claimed": self = .sendRecovery(.claimed)
            case "send-recovery-returned": self = .sendRecovery(.returned)
            case "send-recovery-sheet": self = .sendRecovery(.sheet)
            default: self = .matrix
            }
        }

        var fillsScreen: Bool {
            switch self {
            case .awaitingMint, .sendRecovery, .timeLocked: return true
            default: return false
            }
        }
    }

    var page: Page = .matrix

    private let insufficient = "Insufficient balance"
    private let insufficientDetail = "You have 21,000 sat in Testnut mint."

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            switch page {
            case .activity:
                ActivityDetailCatalog()
            case .history:
                ActivityDetailCatalog(historyRows: true)
            case .onchainStatus:
                OnchainStatusCatalog()
            case .transfer:
                MintTransferCatalog()
            case .matrix:
                noticeMatrix
                bannerSection
            case .variants:
                handRolledVariants
            case .awaitingMint:
                AwaitingMintCatalog()
            case .sendRecovery(let variant):
                SendRecoveryCatalog(variant: variant)
            case .timeLocked(let surface):
                TimeLockedCatalog(surface: surface)
            }
            Spacer(minLength: 0)
        }
        // The status faces fill the screen; page padding would inset them.
        .padding(page.fillsScreen ? 0 : 16)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - Shared contract

    private var noticeMatrix: some View {
        Group {
            section("InlineNotice — the inline channel (never boxed)") {
                InlineNotice(message: "Couldn't reach the mint.", severity: .error)
                InlineNotice(
                    message: insufficient,
                    severity: .caution,
                    detail: insufficientDetail
                )
                InlineNotice(
                    message: "This request asks for a mint you have not added yet.",
                    severity: .info
                )
                InlineNotice(message: "Backed up to your relays.", severity: .success)
            }

            section("Titled variant") {
                InlineNotice(
                    message: "You haven't used testnut.cashu.space before. Receiving adds it to your wallet.",
                    title: "New mint",
                    severity: .caution
                )
            }
        }
    }

    private var bannerSection: some View {
        section("ErrorBannerView — the floating channel, on .regularMaterial") {
            ErrorBannerView(message: "Couldn't reach the mint.", severity: .error)
            ErrorBannerView(message: "Backup failed.", severity: .error, retry: {})
        }
    }

    // MARK: - Hand-rolled facsimiles

    private var handRolledVariants: some View {
        Group {
            section("H1 — FIXED: SendView now uses the shared component (SendView.swift:294)") {
                // Was a hand-rolled copy with .top/8 spacing that silently
                // dropped the VoiceOver "Caution. " prefix.
                InlineNotice(
                    message: insufficient,
                    severity: .caution,
                    detail: insufficientDetail
                )
            }

            section("H2 — FIXED: semantic red + the severity's own glyph (SendView.swift:3263)") {
                // Was Color.red paired with the unfilled *caution* circle.
                HStack(spacing: 6) {
                    Image(systemName: ErrorSeverity.error.icon)
                        .font(.caption.weight(.semibold))
                    Text("Unrecognized — try a Lightning address, invoice, or Cashu Request")
                        .font(.caption)
                }
                .foregroundStyle(ErrorSeverity.error.foreground)
            }

            section("H4 — FIXED: scanner overlay is the shared banner (ScannerWrapperView.swift:275)") {
                // Was a solid Color.red slab, no icon, radius 10. Then briefly a
                // hand-rolled copy of ErrorBannerView's body; now the component.
                ErrorBannerView(message: "No valid mint URL found in QR code.", severity: .error)
            }

            section("Severity glyphs — Apple's convention, deliberately not Material's") {
                ForEach(["error", "caution", "info", "success"], id: \.self) { name in
                    let sev: ErrorSeverity = name == "error" ? .error
                        : name == "caution" ? .caution
                        : name == "info" ? .info : .success
                    HStack(spacing: 8) {
                        Image(systemName: sev.icon)
                            .foregroundStyle(sev.foreground)
                        Text("\(name) — \(sev.icon)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    // MARK: - Layout

    @ViewBuilder
    private func section<Content: View>(
        _ label: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(label)
                .font(.caption2)
                .foregroundStyle(.secondary)
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Steps the on-chain Status row through every value so a UI test can check
/// the row never changes size (DESIGN.md → On-chain receive status).
private struct OnchainStatusCatalog: View {
    @State private var index = 0
    @State private var retries = 0
    private let statuses: [OnchainDepositStatus] = [
        .waiting,
        .inMempool(amount: 2_317),
        .confirming(amount: 2_317, confirmations: 1),
        .confirming(amount: 300_000, confirmations: 45),
        .adding(amount: 300_000),
        .retrying(amount: 300_000, needsAttention: false),
        .retrying(amount: 300_000, needsAttention: true),
        .expired,
    ]

    var body: some View {
        VStack(spacing: 16) {
            Text("On-chain status").font(.title)
            OnchainDepositStatusRow(status: statuses[index], useBitcoinSymbol: true) { retries += 1 }
            Button("Next status") { index = (index + 1) % statuses.count }
                .accessibilityIdentifier("next-onchain-status")
            Text("Retries: \(retries)")
                .accessibilityIdentifier("onchain-status-retries")
        }
    }
}

/// The transfer sheet over fixture mints. Choosing mints, entering an amount and
/// swapping direction need no wallet; only quoting does.
private struct MintTransferCatalog: View {
    @EnvironmentObject private var walletManager: WalletManager
    @State private var showsTransfer = false

    var body: some View {
        Button("Transfer") { showsTransfer = true }
            .accessibilityIdentifier("transfer")
            .sheet(isPresented: $showsTransfer) {
                MintTransferView()
                    .environmentObject(walletManager)
            }
            .onAppear {
                walletManager.mints = [
                    MintInfo(url: "https://alpine.example", name: "Alpine Mint", isActive: true, balance: 12_345),
                    MintInfo(url: "https://harbor.example", name: "Harbor Mint", isActive: false, balance: 2_100),
                    MintInfo(url: "https://meadow.example", name: "Meadow Mint", isActive: false, balance: 0),
                ]
                showsTransfer = true
            }
    }
}

/// The send status face for a payment the mint hasn't confirmed, driven by the
/// real unresolved-melt error, so a UI test can check it without a stuck mint.
private struct AwaitingMintCatalog: View {
    @State private var viewedHistory = false

    private let message = MeltPaymentRecoveryError.unresolved(
        quoteID: "catalog-quote",
        mintURL: "https://testnut.cashu.space",
        operationID: "catalog-operation"
    ).walletMessage

    var body: some View {
        PaymentStatusView(
            details: [
                .init(label: "Method", value: "BOLT11"),
                .init(label: "Amount", isAmount: true, value: "2,500 sat"),
                .init(label: "Network fee", value: "10 sat"),
                .init(label: "Mint", value: "Testnut"),
            ],
            phase: .failure(
                message: message.text,
                isCaution: message.severity == .caution,
                isTerminal: message.recoverability == .terminal
            ),
            awaitingMint: message.awaitsMintConfirmation,
            onViewHistory: { viewedHistory = true },
            onDone: {},
            onRetry: {}
        )
        .overlay(alignment: .top) {
            if viewedHistory {
                Text("Viewed history")
                    .accessibilityIdentifier("awaiting-mint-viewed-history")
            }
        }
    }
}

/// The screen for ecash that left the wallet and has not been claimed, from
/// fixed snapshots, so each face can be checked without a mint or a held token.
struct SendRecoveryCatalog: View {
    enum Variant { case pending, multiple, noToken, unconfirmed, claimed, returned, sheet }

    let variant: Variant
    @EnvironmentObject private var walletManager: WalletManager

    private static let mintURL = "https://mint.minibits.cash/Bitcoin"
    private static let token = "cashuBo2FteCJodHRwczovL21pbnQubWluaWJpdHMuY2FzaC9CaXRjb2luYXVjc2F0YXSBomFpSABQBVDwSUFGYXCEpGFhAWFzeEBjYXRhbG9nLXNlY3JldC0wMDAxLWNhdGFsb2ctc2VjcmV0LTAwMDEtY2F0YWxvZy1zZWNyZXQtMDAwMS1jYXRhbG9nYWNYIQJjYXRhbG9nLXNpZ25hdHVyZS0wMDAxLWNhdGFsb2ctc2lnbmF0dXJlYWSjYWVYIGNhdGFsb2ctZGxlcS1lLTAwMDEtY2F0YWxvZy1kbGVxLWVhc1ggY2F0YWxvZy1kbGVxLXMtMDAwMS1jYXRhbG9nLWRsZXEtc2FyWCBjYXRhbG9nLWRsZXEtci0wMDAxLWNhdGFsb2ctZGxlcS1y"

    private var recovery: PendingSendRecovery {
        let send = PendingSend(id: "catalog-send-1", amount: 16, token: Self.token)
        var recovery = PendingSendRecovery(mintURL: Self.mintURL, unit: "sat", operationIDs: [send.id])
        switch variant {
        case .pending, .sheet:
            recovery.sends = [send]
            recovery.outcome = .pending
        case .multiple:
            recovery.sends = [send, PendingSend(id: "catalog-send-2", amount: 2100, token: Self.token + "Mg")]
            recovery.operationIDs = recovery.sends.map(\.id)
            recovery.outcome = .pending
        case .noToken:
            recovery.sends = [PendingSend(id: send.id, amount: send.amount, token: nil)]
            recovery.outcome = .pending
        case .unconfirmed:
            recovery.outcome = .unverified
        case .claimed:
            recovery.outcome = .completed
        case .returned:
            recovery.outcome = .returned
        }
        return recovery
    }

    var body: some View {
        faces
            .onAppear {
                // History holds each send under its operation ID; the screen
                // reads the date from there.
                walletManager.transactionService.transactions = recovery.sends.map { send in
                    WalletTransaction(
                        id: "catalog-\(send.id)", amount: send.amount, type: .outgoing, kind: .ecash,
                        date: Date(timeIntervalSince1970: 1_795_554_600), status: .pending,
                        mintUrl: Self.mintURL, sagaId: send.id
                    )
                }
            }
    }

    @ViewBuilder
    private var faces: some View {
        if variant == .sheet {
            // History opens it as a sheet of its own, with Send's close button.
            Color.clear
                .sheet(isPresented: .constant(true)) {
                    NavigationStack {
                        PendingSendRecoveryView(recovery: recovery, onDone: {})
                            .environmentObject(walletManager)
                            .navigationBarTitleDisplayMode(.inline)
                            .toolbarBackground(.hidden, for: .navigationBar)
                            .toolbar {
                                ToolbarItem(placement: .topBarLeading) {
                                    SheetCloseButton(action: {})
                                }
                            }
                    }
                    .canvasSheetBackground()
                }
        } else {
            // The chrome of the Cashu Request pay sheet, one of the flows it
            // takes over.
            NavigationStack {
                PendingSendRecoveryView(recovery: recovery, onDone: {})
                    .navigationTitle("Pay Cashu Request")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbarBackground(.hidden, for: .navigationBar)
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            SheetCloseButton(action: {})
                        }
                    }
            }
            .walletSheetSurface(fillsScreen: true)
        }
    }
}

/// Deterministic receipts for native UI checks; no wallet initialization or mint is needed.
private struct ActivityDetailCatalog: View {
    var historyRows = false
    @EnvironmentObject private var walletManager: WalletManager
    @State private var selectedTransaction: WalletTransaction?
    @State private var selectedRequest: CashuRequest?
    @State private var showUpdatingDetails = false
    private let date = Date(timeIntervalSince1970: 1_788_768_000)
    private let transferLeg = MintTransferLeg(
        recordID: "transfer", sourceMintURL: "https://mint.example",
        destinationMintURL: "https://other.example", destinationQuoteID: "transfer-quote"
    )

    private var transactions: [WalletTransaction] {
        [
            .init(id: "pending-lightning", amount: 2100, type: .incoming, kind: .lightning,
                  date: date, memo: "Coffee payment", status: .pending,
                  mintUrl: "https://mint.example", invoice: "lnbc1test", isUnpaidInvoice: true),
            .init(id: "paid-lightning", amount: 2100, type: .incoming, kind: .lightning,
                  date: date, memo: "Coffee payment", status: .completed,
                  mintUrl: "https://mint.example", invoice: "lnbc1test"),
            .init(id: "sent-lightning", amount: 2100, type: .outgoing, kind: .lightning,
                  date: date, status: .completed, mintUrl: "https://mint.example",
                  preimage: "0123456789abcdef0123456789abcdef", invoice: "lnbc21u1pcatalogfixtureinvoice",
                  fee: 2, sagaId: "6f2d3c4b-1a2b-4c3d-8e9f-0a1b2c3d4e5f", paymentMethod: .bolt11,
                  quoteId: "melt-quote-catalog-fixture"),
            .init(id: "failed-lightning", amount: 2100, type: .outgoing, kind: .lightning,
                  date: date, status: .failed, mintUrl: "https://mint.example"),
            .init(id: "transfer", amount: 2100, type: .outgoing, kind: .lightning,
                  date: date, status: .completed, mintUrl: "https://mint.example", fee: 2,
                  transfer: transferLeg),
            .init(id: "arriving-transfer", amount: 2100, type: .outgoing, kind: .lightning,
                  date: date, status: .pending, statusNote: "Arriving at other.example",
                  mintUrl: "https://mint.example", fee: 2, transfer: transferLeg),
            .init(id: "pending-ecash", amount: 2100, type: .outgoing, kind: .ecash,
                  date: date, status: .pending, mintUrl: "https://mint.example", token: "cashu-token"),
            .init(id: "received-ecash", amount: 2100, type: .incoming, kind: .ecash,
                  date: date, status: .completed, mintUrl: "https://mint.example", token: "cashu-token"),
            .init(id: "received-bitcoin", amount: 2100, type: .incoming, kind: .onchain,
                  date: date, status: .completed, mintUrl: "https://mint.example",
                  preimage: "0123456789abcdef0123456789abcdef", invoice: "bc1qfixture"),
            onchainDeposit(id: "unfunded-bitcoin", amount: 0, stage: .waiting),
            onchainDeposit(id: "mempool-bitcoin", amount: 2317, stage: .inMempool(amount: 2317)),
        ]
    }

    private func onchainDeposit(id: String, amount: UInt64, stage: OnchainDepositStatus) -> WalletTransaction {
        let funded = stage.isSeen
        var deposit = WalletTransaction(
            id: id, amount: amount, type: .incoming, kind: .onchain, date: date, status: .pending,
            statusNote: stage.historyText, mintUrl: "https://mint.example",
            preimage: funded ? "0123456789abcdef0123456789abcdef" : nil, invoice: "bc1qfixtureaddress"
        )
        deposit.quoteId = id
        deposit.isUnfundedAddress = !funded
        deposit.onchainDeposit = stage
        return deposit
    }

    var body: some View {
        VStack(spacing: 16) {
            Text("Activity details").font(.title)
            if ProcessInfo.processInfo.environment["UITEST_DETAILS_UPDATES"] == "1" {
                Button("Updating payment") { showUpdatingDetails = true }
                    .accessibilityIdentifier("updating-payment")
            }
            ForEach(transactions.filter { !historyRows || ["sent-lightning", "failed-lightning"].contains($0.id) }) { transaction in
                if historyRows {
                    HistoryTransactionRow(transaction: transaction, timestamp: "Today", amountAccessibilityText: "2,100 sat") {
                        selectedTransaction = transaction
                    }
                    .accessibilityIdentifier(transaction.id)
                } else {
                    // Titled as History titles it, so a transfer names its mint.
                    Button(transaction.displayTitle(mints: walletManager.mints)) { selectedTransaction = transaction }
                        .accessibilityIdentifier(transaction.id)
                }
            }
            Button("Reusable Invoice") { openRequest(rail: .bolt12) }
                .accessibilityIdentifier("reusable-invoice")
            Button("Cashu Request") { openRequest(rail: .ecash) }
                .accessibilityIdentifier("cashu-request")
            Button("Cashu Request · received") { openRequest(rail: .ecash, paid: true) }
                .accessibilityIdentifier("cashu-request-received")
            Button("Cashu Request · USD") { openRequest(rail: .ecash, paid: true, unit: "usd") }
                .accessibilityIdentifier("cashu-request-usd")
        }
        .sheet(isPresented: $showUpdatingDetails) { TechnicalDetailsUpdateCatalog() }
        .sheet(item: $selectedTransaction) { transaction in
            if ProcessInfo.processInfo.environment["UITEST_RECEIVE_QUOTE"] == "1", transaction.isUnfundedAddress {
                ReceiveLightningView(quote: MintQuoteInfo(
                    id: transaction.id, request: transaction.invoice ?? "", amount: nil, isAmountless: true,
                    paymentMethod: .onchain, state: .pending, expiry: nil, createdAt: date,
                    unit: "sat", mintURL: "https://mint.example", updatedAt: date
                ))
            } else {
                TransactionDetailView(transaction: transaction)
            }
        }
        .sheet(item: $selectedRequest) { CashuRequestReceiptView(request: $0) }
        .onAppear {
            if IntegrationTestConfig.isEnabled {
                SettingsManager.shared.useBitcoinSymbol = true
                if ProcessInfo.processInfo.environment["UITEST_REQUEST_CURRENCY_EDITS"] == "1" {
                    SettingsManager.shared.enablePaymentRequests = true
                    walletManager.initializeNostrKeypairLocally(mnemonic: IntegrationTestConfig.seedMnemonic)
                    walletManager.mints = [
                        MintInfo(url: "https://mint.example", name: "Multi-unit mint", isActive: true,
                                 balance: 0, units: ["sat", "usd"], mintUnits: ["sat", "usd"]),
                        MintInfo(url: "https://sat.example", name: "Sat mint", isActive: false, balance: 0),
                    ]
                }
            }
        }
    }

    private func openRequest(rail: CashuRequest.Rail, paid: Bool = false, unit: String = "sat") {
        let store = CashuRequestStore.shared
        let id = rail == .ecash ? "catalog-request" : "catalog-offer"
        store.delete(id: id)
        let request = store.create(
            id: id, rail: rail, encoded: rail == .ecash ? "creqAfixture" : "lno1fixture",
            unit: unit, mints: ["https://mint.example"], memo: "Coffee tips",
            quoteId: rail == .bolt12 ? "catalog-offer-quote" : nil, reusable: true
        )
        if rail == .bolt12 {
            walletManager.transactionService.transactions = [
                .init(id: "fixture-payment", amount: 2100, type: .incoming, kind: .lightning,
                      date: date, status: .completed, mintUrl: "https://mint.example",
                      invoice: "lno1fixture", paymentMethod: .bolt12, quoteId: "catalog-offer-quote")
            ]
            store.attachPayment(requestId: id, transactionId: "fixture-payment", amount: 2100)
        } else if paid {
            store.attachPayment(requestId: id, transactionId: "fixture-payment-1", amount: 1200)
            store.attachPayment(requestId: id, transactionId: "fixture-payment-2", amount: 34)
        }
        selectedRequest = store.request(withId: id) ?? request
    }

}

/// Explicit UI-test-only scenario: the same receipt updates while Details stays open.
private struct TechnicalDetailsUpdateCatalog: View {
    @State private var transaction = WalletTransaction(
        id: "updating-payment", amount: 21, type: .outgoing, kind: .lightning,
        date: Date(timeIntervalSince1970: 1_788_768_000), status: .pending, mintUrl: "https://mint.example"
    )
    var body: some View {
        VStack {
            Button("Complete payment") {
                transaction.status = .completed
                transaction.fee = 2
                transaction.preimage = String(repeating: "b", count: 64)
            }
            TransactionTechnicalDetailsView(transaction: transaction)
        }
    }
}

/// Time-locked ecash from fixture tokens: the receive screen, the History rows and the History
/// receipt, each behind a Demo data / Worst case toggle. The data enters where the app's does:
/// an encoded token, the mint's fee preview, and the kept `PendingReceiveToken`s History is
/// built from. Launch variables: `CATALOG_DATA` picks the segment (demo, worst, new-mint, kept,
/// unlocked, offline), `CATALOG_WIDTH=320` narrows the screen to the smallest phones,
/// `CATALOG_SLOW_MINT=1` makes the fee preview take 2.5 seconds, as a slow mint does, and
/// `CATALOG_HIDE_TOGGLE=1` hides the toggle for screenshots.
struct TimeLockedCatalog: View {
    enum Surface { case receive, history, detail }

    enum Fixture: String, CaseIterable, Identifiable {
        case demo, worst, newMint = "new-mint", kept, unlocked, offline
        var id: String { rawValue }
        var label: String {
            switch self {
            case .demo: return "Demo data"
            case .worst: return "Worst case"
            case .newMint: return "New mint"
            case .kept: return "Kept"
            case .unlocked: return "Unlocked"
            case .offline: return "Offline"
            }
        }
    }

    /// One kept token, as the sender made it.
    struct Sample {
        var amount: UInt64
        var mint: String
        var memo: String?
        var unlocksAt: Date
        var unit = "sat"
        var fee: UInt64 = 0
    }

    let surface: Surface
    @EnvironmentObject private var walletManager: WalletManager
    @State private var fixture = Fixture(rawValue: ProcessInfo.processInfo.environment["CATALOG_DATA"] ?? "") ?? .demo
    @State private var staged: Fixture?
    @State private var selected: WalletTransaction?
    /// The receive screen is a full-screen cover, as the scanner and deep links present it.
    @State private var showsReceive = true

    private static let knownMint = "https://testnut.cashu.space"
    private static let unknownMint = "https://mint.northwind-industries-holdings.example.com/Bitcoin"
    /// hash_to_curve of a phrase: a key nobody holds, as a time-locking sender uses.
    private static let nobody = "02f0f27f710c79ade73873120146fe0b4c9a32dd34895f6571905470d59246c730"
    private static let signature = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"

    private var fixtures: [Fixture] {
        switch surface {
        case .receive: return Fixture.allCases
        case .history: return [.demo, .worst, .unlocked]
        case .detail: return [.demo, .worst]
        }
    }

    private var width: CGFloat? {
        ProcessInfo.processInfo.environment["CATALOG_WIDTH"].flatMap(Double.init).map { CGFloat($0) }
    }

    var body: some View {
        Group {
            if staged == fixture {
                content.id(fixture)
            } else {
                Color.clear
            }
        }
        .frame(maxWidth: width ?? .infinity, maxHeight: .infinity)
        .frame(maxWidth: .infinity)
        .safeAreaInset(edge: .bottom) {
            if ProcessInfo.processInfo.environment["CATALOG_HIDE_TOGGLE"] != "1" {
                Picker("Data", selection: $fixture) {
                    ForEach(fixtures) { Text($0.label).tag($0) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .accessibilityIdentifier("time-locked-fixture")
            }
        }
        .task(id: fixture) {
            stage(fixture)
            staged = fixture
        }
    }

    @ViewBuilder
    private var content: some View {
        switch surface {
        case .receive:
            Button("Show again") { showsReceive = true }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .fullScreenCover(isPresented: $showsReceive) {
                    ReceiveTokenDetailView(tokenString: Self.token(receiveSample))
                        .environmentObject(walletManager)
                }
        case .history:
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(walletManager.transactions) { transaction in
                        TransactionRowView(transaction: transaction, mints: walletManager.mints) {
                            selected = transaction
                        }
                        .accessibilityIdentifier(transaction.id)
                        Divider()
                    }
                }
                .padding(.horizontal, 16)
            }
            .sheet(item: $selected) { TransactionDetailView(transaction: $0) }
        case .detail:
            Color.clear
                .sheet(isPresented: .constant(true)) {
                    if let transaction = walletManager.transactions.first {
                        TransactionDetailView(transaction: transaction)
                    }
                }
        }
    }

    // MARK: Data

    private var receiveSample: Sample {
        switch fixture {
        case .worst: return Self.worstSample
        case .newMint: return Sample(amount: 2_100, mint: Self.unknownMint, memo: "Slot Money win", unlocksAt: Self.day(4, at: 14, 9))
        case .unlocked: return Sample(amount: 2_100, mint: Self.knownMint, memo: "Slot Money win", unlocksAt: Date().addingTimeInterval(-3_600))
        default: return Self.demoSample
        }
    }

    private static var demoSample: Sample {
        Sample(amount: 2_100, mint: knownMint, memo: "Slot Money win", unlocksAt: day(4, at: 14, 9))
    }

    /// A big win from a mint the recipient hasn't used, with a sender's long note, on the
    /// date that reads longest in this locale within the month a lock may run.
    private static var worstSample: Sample {
        Sample(
            amount: 123_456_789,
            mint: unknownMint,
            memo: "Slot Money payout for Aleksandra Wiśniewska-Kowalczyk: your fiat win settles in 3 to 5 business days. Thanks for playing at magical.cash!",
            unlocksAt: longestDate,
            fee: 3
        )
    }

    private static var longestDate: Date {
        (2...30).map { day($0, at: 14, 9) }.max {
            TimeLock.arrivalText($0).count < TimeLock.arrivalText($1).count
        } ?? day(30, at: 14, 9)
    }

    /// History's kept tokens: every row a different realistic break.
    private var historySamples: [Sample] {
        switch fixture {
        case .worst:
            let midnight = Calendar.current.startOfDay(for: Date())
            var samples = [
                Self.worstSample,
                // Just past midnight, and just before it.
                Sample(amount: 2_100, mint: Self.knownMint, unlocksAt: Self.day(1, at: 0, 5)),
                Sample(amount: 21, mint: Self.knownMint, unlocksAt: max(midnight.addingTimeInterval(23 * 3_600 + 58 * 60), Date().addingTimeInterval(300))),
                Sample(amount: 123_456, mint: Self.unknownMint, unlocksAt: Self.day(9, at: 9, 30), unit: "eur"),
            ]
            // Many at once: a week of daily wins.
            samples += (2...9).map { Sample(amount: UInt64(1_000 * $0), mint: Self.knownMint, unlocksAt: Self.day($0, at: 18, 45)) }
            return samples
        case .unlocked:
            return [
                Sample(amount: 2_100, mint: Self.knownMint, memo: "Slot Money win", unlocksAt: Date().addingTimeInterval(-600)),
                Self.demoSample,
            ]
        default:
            return [Self.demoSample]
        }
    }

    private func stage(_ fixture: Fixture) {
        walletManager.mints = [MintInfo(url: Self.knownMint, name: "Testnut", isActive: true, balance: 21_000)]
        let sample = surface == .receive ? receiveSample : (fixture == .worst ? Self.worstSample : Self.demoSample)
        let slow = ProcessInfo.processInfo.environment["CATALOG_SLOW_MINT"] == "1"
        WalletManager.catalogReceivePreview = { token in
            if slow { try await Task.sleep(nanoseconds: 2_500_000_000) }
            if fixture == .offline { throw URLError(.notConnectedToInternet) }
            guard let info = TokenParser.tokenInfo(from: token) else { throw URLError(.cannotDecodeContentData) }
            return ReceiveTokenPreview(info: info, fee: sample.fee)
        }
        let samples: [Sample]
        switch surface {
        case .receive: samples = fixture == .kept ? [sample] : []
        case .history: samples = historySamples
        case .detail: samples = [sample]
        }
        let kept = samples.enumerated().map { index, sample in
            PendingReceiveToken(
                tokenId: "catalog-time-locked-\(index)",
                token: Self.token(sample),
                amount: sample.amount,
                unit: sample.unit,
                date: Date().addingTimeInterval(TimeInterval(-90 * (index + 1))),
                mintUrl: sample.mint,
                memo: sample.memo,
                unlocksAt: sample.unlocksAt
            )
        }
        walletManager.transactionService.pendingReceiveTokens = kept
        var rows = kept.map { TransactionService.pendingReceiveTransaction($0) }
        if surface == .history, fixture == .demo {
            rows.append(.init(id: "catalog-received", amount: 2_100, type: .incoming, kind: .ecash,
                              date: Date().addingTimeInterval(-7_200), status: .completed,
                              mintUrl: Self.knownMint, token: "cashu-token"))
        }
        walletManager.transactionService.transactions = rows
    }

    private static func day(_ offset: Int, at hour: Int, _ minute: Int) -> Date {
        let calendar = Calendar.current
        let start = calendar.date(byAdding: .day, value: offset, to: calendar.startOfDay(for: Date()))!
        return calendar.date(bySettingHour: hour, minute: minute, second: 0, of: start)!
    }

    /// A V3 token whose proofs are locked to `nobody` until `unlocksAt`, less the mint's clock margin.
    static func token(_ sample: Sample) -> String {
        let locktime = Int(sample.unlocksAt.timeIntervalSince1970 - TimeLock.mintClockMargin)
        let proofs: [[String: Any]] = (0..<63).compactMap { bit in
            let amount = UInt64(1) << UInt64(bit)
            guard sample.amount & amount != 0 else { return nil }
            let body: [String: Any] = [
                "nonce": String(format: "%032x", bit + 1),
                "data": nobody,
                "tags": [["locktime", String(locktime)]],
            ]
            let secret = String(decoding: try! JSONSerialization.data(withJSONObject: ["P2PK", body], options: .sortedKeys), as: UTF8.self)
            return ["amount": amount, "id": "009a1f293253e41e", "secret": secret, "C": signature]
        }
        var json: [String: Any] = ["token": [["mint": sample.mint, "proofs": proofs]], "unit": sample.unit]
        if let memo = sample.memo { json["memo"] = memo }
        return "cashuA" + Base64URL.encode(try! JSONSerialization.data(withJSONObject: json, options: .sortedKeys))
    }
}

private extension ReceiveTokenPreview {
    init(info: TokenInfo, fee: UInt64) {
        self.info = info
        self.fee = fee
    }
}

#Preview("Inline error catalog — matrix") {
    ComponentCatalogView(page: .matrix)
}

#Preview("Inline error catalog — variants") {
    ComponentCatalogView(page: .variants)
}
#endif
