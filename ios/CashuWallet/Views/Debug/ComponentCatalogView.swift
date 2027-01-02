import SwiftUI
import Cdk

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
        case matrix, variants, activity, history, onchainStatus, transfer, awaitingMint, paymentFailed, payReview
        case sendRecovery(SendRecoveryCatalog.Variant)
        case statusHost(StatusHostCatalog.Host, StatusHostCatalog.Face)
        case receiveEcash(CatalogData), receiveEcashRetry, transferAmount, historyRows(CatalogData), tabs(MainTabView.Tab), tabsWorst
        case app(MainTabView.Tab, CatalogData), mintDetail(CatalogData), mintPicker(CatalogData), notices(CatalogData)
        case nearby(String)
        case cashuRequest(String)

        init(rawValue: String?) {
            switch rawValue {
            case "receive-ecash": self = .receiveEcash(.demo)
            case "receive-ecash-worst": self = .receiveEcash(.worst)
            case "receive-ecash-retry": self = .receiveEcashRetry
            case "history-rows": self = .historyRows(.demo)
            case "history-rows-worst": self = .historyRows(.worst)
            case "tabs": self = .tabs(.wallet)
            case "tabs-history": self = .tabs(.history)
            case "tabs-worst": self = .tabsWorst
            case "transfer-amount": self = .transferAmount
            case "activity": self = .activity
            case "history": self = .history
            case "variants": self = .variants
            case "onchain-status": self = .onchainStatus
            case "transfer": self = .transfer
            case "awaiting-mint": self = .awaitingMint
            case "payment-failed": self = .paymentFailed
            case "pay-review": self = .payReview
            case "send-recovery": self = .sendRecovery(.pending)
            case "send-recovery-multiple": self = .sendRecovery(.multiple)
            case "send-recovery-no-token": self = .sendRecovery(.noToken)
            case "send-recovery-unconfirmed": self = .sendRecovery(.unconfirmed)
            case "send-recovery-claimed": self = .sendRecovery(.claimed)
            case "send-recovery-returned": self = .sendRecovery(.returned)
            case "send-recovery-sheet": self = .sendRecovery(.sheet)
            case "status-sheet": self = .statusHost(.sheet, .sent)
            case "status-sheet-processing": self = .statusHost(.sheet, .processing)
            case "status-sheet-failed": self = .statusHost(.sheet, .failed)
            case "status-full": self = .statusHost(.full, .received)
            case "mint-detail": self = .mintDetail(.demo)
            case "mint-detail-worst": self = .mintDetail(.worst)
            case "mint-picker": self = .mintPicker(.demo)
            case "mint-picker-worst": self = .mintPicker(.worst)
            case "notices": self = .notices(.demo)
            case "notices-worst": self = .notices(.worst)
            default:
                // `app-<tab>-<data>`, for example `app-mints-worst` or
                // `app-history-huge`: the whole app over one fixture.
                let parts = (rawValue ?? "").split(separator: "-").map(String.init)
                if parts.count >= 3, parts[0] == "cashu", parts[1] == "request" {
                    // `cashu-request-<variant>`, for example `cashu-request-any-nearby`.
                    self = .cashuRequest(parts.dropFirst(2).joined(separator: "-"))
                } else if parts.count >= 2, parts[0] == "nearby" {
                    // `nearby-<variant>`, for example `nearby-check-payer`.
                    self = .nearby(parts.dropFirst().joined(separator: "-"))
                } else if parts.count >= 2, parts[0] == "app" {
                    let tab: MainTabView.Tab = switch parts[1] {
                    case "history": .history
                    case "mints": .mints
                    default: .wallet
                    }
                    let data = parts.count > 2 ? CatalogData(rawValue: parts[2]) ?? .demo : .demo
                    self = .app(tab, data)
                } else {
                    self = .matrix
                }
            }
        }

        var fillsScreen: Bool {
            switch self {
            case .awaitingMint, .paymentFailed, .sendRecovery, .receiveEcash, .receiveEcashRetry, .tabs, .tabsWorst,
                 .app, .mintDetail, .mintPicker, .notices, .nearby, .cashuRequest, .statusHost: return true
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
            case .transferAmount:
                MintTransferCatalog(typedAmount: "30000")
            case .receiveEcash(let data):
                ReceiveEcashCatalog(data: data)
            case .receiveEcashRetry:
                ReceiveEcashCatalog(failsFirstCheck: true)
            case .historyRows(let data):
                HistoryRowsCatalog(data: data)
            case .tabs(let tab):
                TabsCatalog(tab: tab)
            case .tabsWorst:
                TabsCatalog(balance: 123_456_789)
            case .app(let tab, let data):
                AppFixtureCatalog(tab: tab, data: data)
            case .mintDetail(let data):
                MintDetailCatalog(data: data)
            case .mintPicker(let data):
                MintPickerCatalog(data: data)
            case .notices(let data):
                NoticesCatalog(data: data)
            case .matrix:
                noticeMatrix
                bannerSection
            case .variants:
                handRolledVariants
            case .awaitingMint:
                AwaitingMintCatalog()
            case .paymentFailed:
                AwaitingMintCatalog(error: .compensated(operationID: "catalog-operation"))
            case .payReview: PayReviewCatalog()
            case .sendRecovery(let variant):
                SendRecoveryCatalog(variant: variant)
            case .nearby(let variant):
                NearbyCatalogView(variant: variant)
            case .cashuRequest(let variant):
                CashuRequestCatalogView(variant: variant)
            case .statusHost(let host, let face):
                StatusHostCatalog(host: host, face: face)
            }
            // Nearby's page reaches the bottom edge, as in its sheet; the spacer
            // and the gap before it would lift it.
            if case .nearby = page {} else {
                Spacer(minLength: 0)
            }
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
            DetailRowGroup {
                OnchainDepositStatusRow(status: statuses[index], useBitcoinSymbol: true) { retries += 1 }
            }
            Button("Next status") { index = (index + 1) % statuses.count }
                .accessibilityIdentifier("next-onchain-status")
            Text("Retries: \(retries)")
                .accessibilityIdentifier("onchain-status-retries")
        }
    }
}

/// The transfer sheet over fixture mints. Choosing mints, entering an amount and
/// swapping direction need no wallet; only quoting does. `typedAmount` opens it
/// with that amount already typed, so its note under the amount shows without a
/// keypad tap (`transfer-amount`: more than the source holds).
private struct MintTransferCatalog: View {
    var typedAmount: String? = nil
    @EnvironmentObject private var walletManager: WalletManager
    @State private var showsTransfer = false

    var body: some View {
        Button("Transfer") { showsTransfer = true }
            .accessibilityIdentifier("transfer")
            .sheet(isPresented: $showsTransfer) {
                MintTransferView(walletManager: walletManager)
                    .wallet(walletManager)
            }
            .onAppear {
                walletManager.mints = [
                    MintInfo(url: "https://alpine.example", name: "Alpine Mint", isActive: true, balance: 12_345),
                    MintInfo(url: "https://harbor.example", name: "Harbor Mint", isActive: false, balance: 2_100),
                    MintInfo(url: "https://meadow.example", name: "Meadow Mint", isActive: false, balance: 0),
                ]
                MintTransferView.catalogAmount = typedAmount
                showsTransfer = true
            }
    }
}

/// The review of a payment, laid out like Send's: the button that changes the
/// mint is in the hero, and Pay is below the scaffold, which has no footer.
struct PayReviewCatalog: View {
    @State private var usesSecondMint = false

    var body: some View {
        VStack(spacing: 0) {
            PayFlowScaffold {
                AmountEntryMintSelector(
                    direction: .source,
                    mint: MintInfo(
                        url: "https://mint.example",
                        name: usesSecondMint ? "Harbor Mint" : "Alpine Mint",
                        isActive: true,
                        balance: 2_100
                    ),
                    onChooseMint: { usesSecondMint.toggle() }
                )
            } details: {
                DetailRowGroup { Text(verbatim: "Network fee") }
            } footer: {
                EmptyView()
            }
            Button(action: {}) { Text(verbatim: "Pay") }
                .flatSheetSecondaryButton()
        }
    }
}

/// The status screen in the two hosts it lives in: a sheet under a title bar,
/// and a full screen with only a close button. The icon and the amount should
/// sit on the same line in both (`PayFlowAnchor`).
struct StatusHostCatalog: View {
    enum Host { case sheet, full }
    enum Face { case sent, received, processing, failed }

    let host: Host
    let face: Face

    var body: some View {
        switch host {
        case .sheet:
            Color.clear
                .sheet(isPresented: .constant(true)) {
                    NavigationStack {
                        status
                            .navigationTitle("Send")
                            .navigationBarTitleDisplayMode(.inline)
                            .toolbarBackground(.hidden, for: .navigationBar)
                    }
                    .canvasSheetBackground()
                }
        case .full:
            Color.clear
                .fullScreenCover(isPresented: .constant(true)) {
                    NavigationStack {
                        status
                            .navigationBarTitleDisplayMode(.inline)
                            .toolbarBackground(.hidden, for: .navigationBar)
                            .toolbar {
                                ToolbarItem(placement: .topBarLeading) {
                                    SheetCloseButton(action: {})
                                }
                            }
                    }
                }
        }
    }

    private var status: some View {
        PaymentStatusView(
            details: face == .received
                ? [
                    .init(label: "Amount", isAmount: true, value: "2,100 sat"),
                    .init(label: "Mint", value: "Testnut mint"),
                ]
                : [
                    .init(label: "To", value: "Coffee Cart"),
                    .init(label: "Amount", isAmount: true, value: "2,100 sat"),
                    .init(label: "Mint", value: "Testnut mint"),
                    .init(label: "Network fee", value: "2 sat"),
                ],
            phase: {
                switch face {
                case .sent, .received: return .success
                case .processing: return .processing
                case .failed: return .failure(message: "The mint couldn't pay this invoice. Your 2,100 sat is back in your wallet.")
                }
            }(),
            successTitle: face == .received ? "Payment Received" : "Payment Sent",
            fundsReturned: face == .failed,
            onDone: {},
            onRetry: {}
        )
    }
}

/// The send status face for a payment the mint hasn't confirmed, driven by the
/// real unresolved-melt error, so a UI test can check it without a stuck mint.
/// Given the returned-funds error instead, it shows the Payment Failed face.
private struct AwaitingMintCatalog: View {
    @State private var viewedHistory = false
    @State private var lastAction: String?

    var error: MeltPaymentRecoveryError = .unresolved(
        quoteID: "catalog-quote",
        mintURL: "https://testnut.cashu.space",
        operationID: "catalog-operation"
    )

    private var message: WalletMessage { error.walletMessage }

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
            fundsReturned: message.fundsReturned,
            onViewHistory: { viewedHistory = true },
            onDone: { lastAction = "Done" },
            onRetry: { lastAction = "Try Again" }
        )
        .overlay(alignment: .top) {
            if viewedHistory {
                Text("Viewed history")
                    .accessibilityIdentifier("awaiting-mint-viewed-history")
            } else if let lastAction {
                Text("Tapped \(lastAction)")
                    .accessibilityIdentifier("payment-status-last-action")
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
                            .wallet(walletManager)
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
                  date: date, status: .pending, mintUrl: "https://mint.example", token: "cashu-token",
                  sagaId: "catalog-pending-send"),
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
        // Receipts push as pages, as they do from Home and History.
        NavigationStack {
            VStack(spacing: 16) {
                Text("Activity details").font(.title)
                if AppRuntime.current.test.showsDetailsUpdates {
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
                        Button(transaction.displayTitle(mints: walletManager.mintList.all)) { selectedTransaction = transaction }
                            .accessibilityIdentifier(transaction.id)
                    }
                }
                Button("Reusable Invoice") { openRequest(rail: .bolt12) }
                    .accessibilityIdentifier("reusable-invoice")
                Button("Cashu Request") { openRequest(rail: .ecash) }
                    .accessibilityIdentifier("cashu-request")
                Button("Cashu Request, received") { openRequest(rail: .ecash, paid: true) }
                    .accessibilityIdentifier("cashu-request-received")
                Button("Cashu Request, USD") { openRequest(rail: .ecash, paid: true, unit: "usd") }
                    .accessibilityIdentifier("cashu-request-usd")
            }
            .sheet(isPresented: $showUpdatingDetails) { TechnicalDetailsUpdateCatalog() }
            .navigationDestination(item: $selectedTransaction.pushed()) { pushed in
                let transaction = pushed.value
                if AppRuntime.current.test.showsReceiveQuote, transaction.isUnfundedAddress {
                    ReceiveLightningView(walletManager: walletManager, quote: MintQuoteInfo(
                        id: transaction.id, request: transaction.invoice ?? "", amount: nil, isAmountless: true,
                        paymentMethod: .onchain, state: .pending, expiry: nil, createdAt: date,
                        unit: "sat", mintURL: "https://mint.example", updatedAt: date
                    ), pushed: true)
                } else {
                    TransactionDetailView(transaction: transaction)
                }
            }
            .navigationDestination(item: $selectedRequest) { CashuRequestReceiptView(request: $0) }
            .onAppear {
                if AppRuntime.current.test.isEnabled {
                    SettingsManager.shared.useBitcoinSymbol = true
                    if AppRuntime.current.test.allowsRequestCurrencyEdits {
                        SettingsManager.shared.enablePaymentRequests = true
                        walletManager.initializeNostrKeypairLocally(mnemonic: AppRuntime.current.test.seedMnemonic)
                        walletManager.mints = [
                            MintInfo(url: "https://mint.example", name: "Multi-unit mint", isActive: true,
                                     balance: 0, units: ["sat", "usd"], mintUnits: ["sat", "usd"]),
                            MintInfo(url: "https://sat.example", name: "Sat mint", isActive: false, balance: 0),
                        ]
                    }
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

/// Which fixture a catalog page renders: the kind data a screen is usually
/// shown with, or the worst a real user could produce. The page opens on the
/// one its name asks for (`receive-ecash`, `receive-ecash-worst`), and the
/// switch at the bottom flips it in place.
enum CatalogData: String, CaseIterable, Identifiable {
    case demo, worst
    /// Nothing at all: no mints, no payments, a zero balance.
    case empty
    /// Exactly one of everything, and amounts of exactly 1, for plurals.
    case one
    /// The realistic upper bound for list length.
    case huge

    var id: Self { self }

    var label: String {
        switch self {
        case .demo: "Demo data"
        case .worst: "Worst case"
        case .empty: "Empty"
        case .one: "One"
        case .huge: "Huge"
        }
    }
}

/// The Demo data / Worst case switch, pinned under a catalog page. Plain
/// chrome, not part of the design under test.
private struct CatalogDataSwitch: ViewModifier {
    @Binding var data: CatalogData
    var options: [CatalogData] = [.demo, .worst]
    /// Top on pages whose own bar sits at the bottom, such as the tab bar.
    var edge: VerticalEdge = .bottom

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: edge, spacing: 0) {
            Picker("Data", selection: $data) {
                ForEach(options) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            // Chrome, not the design under test: it stays one size while
            // the page is checked at the largest text sizes.
            .dynamicTypeSize(...DynamicTypeSize.medium)
            // Two segments size to their words; five share the width.
            .fixedSize(horizontal: options.count <= 2, vertical: false)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
            .accessibilityIdentifier("catalog-data")
        }
    }
}

/// The Receive Ecash page for a plain token from a mint the wallet hasn't used,
/// so its "New mint" note shows, with the mint's fee preview answered from
/// fixture data: the page renders as it does in the app, with no wallet or
/// network. `SHOW_COMPONENT_CATALOG=receive-ecash`, or `receive-ecash-worst`
/// for a nine-digit amount, a long memo and a mint with a long host.
/// `receive-ecash-retry` opens on "Mint unreachable", as if offline, and answers
/// Retry: the way to see the warning give way to the amount.
struct ReceiveEcashCatalog: View {
    @EnvironmentObject private var walletManager: WalletManager
    @State private var staged = false
    @State private var data: CatalogData
    private let failsFirstCheck: Bool

    init(data: CatalogData = .demo, failsFirstCheck: Bool = false) {
        _data = State(initialValue: data)
        self.failsFirstCheck = failsFirstCheck
    }

    private static let knownMint = "https://testnut.cashu.space"
    private static let newMint = "https://mint.coinos.io"
    private static let longMint = "https://mint.northwind-industries-holdings.example.com/Bitcoin"
    private static let longMemo = "Thanks for dinner on Saturday, Aleksandra Wiśniewska-Kowalczyk! This covers my half of "
        + "the wine, the taxi home and the birthday present we chipped in for."
    private static let signature = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"

    private var tokenString: String {
        switch data {
        case .demo, .empty, .one, .huge: Self.token(amount: 2_100, mint: Self.newMint, memo: "Dinner")
        case .worst: Self.token(amount: 123_456_789, mint: Self.longMint, memo: Self.longMemo)
        }
    }

    var body: some View {
        Group {
            if staged {
                ReceiveTokenDetailView(tokenString: tokenString)
                    .id(data)
            } else {
                Color.clear
            }
        }
        .modifier(CatalogDataSwitch(data: $data))
        .task {
            walletManager.mints = [MintInfo(url: Self.knownMint, name: "Testnut", isActive: true, balance: 21_000)]
            var unanswered = failsFirstCheck ? 1 : 0
            WalletManager.catalogReceivePreview = { token in
                if unanswered > 0 {
                    unanswered -= 1
                    throw URLError(.notConnectedToInternet)
                }
                guard let info = TokenParser.tokenInfo(from: token) else { throw URLError(.cannotDecodeContentData) }
                return ReceiveTokenPreview(info: info, fee: info.amount > 1_000_000 ? 3 : 0)
            }
            staged = true
        }
    }

    /// A V3 token of plain (unlocked) proofs, one per power of two in `amount`.
    static func token(amount: UInt64, mint: String, memo: String?) -> String {
        let proofs: [[String: Any]] = (0..<63).compactMap { bit in
            let value = UInt64(1) << UInt64(bit)
            guard amount & value != 0 else { return nil }
            return ["amount": value, "id": "009a1f293253e41e", "secret": String(format: "%064x", bit + 1), "C": signature]
        }
        var json: [String: Any] = ["token": [["mint": mint, "proofs": proofs]], "unit": "sat"]
        if let memo { json["memo"] = memo }
        return "cashuA" + Base64URL.encode(try! JSONSerialization.data(withJSONObject: json, options: .sortedKeys))
    }
}

/// History's and Home's rows, demo data beside the worst realistic case: a
/// transfer titled with a mint that has no name (its host), a nine-digit amount
/// with its fiat line, yesterday at a time, a deposit still on its way and a
/// one-sat payment. `SHOW_COMPONENT_CATALOG=history-rows` or `history-rows-worst`.
private struct HistoryRowsCatalog: View {
    @State private var data: CatalogData

    init(data: CatalogData) {
        _data = State(initialValue: data)
    }

    private static let longMint = "https://mint.northwind-industries-holdings.example.com"

    private var rows: [WalletTransaction] {
        let now = Date()
        let yesterday = Calendar.current.date(byAdding: .day, value: -1, to: now) ?? now
        switch data {
        case .demo, .empty, .one, .huge:
            return [
                .init(id: "demo-received", amount: 2_500, type: .incoming, kind: .lightning,
                      date: now.addingTimeInterval(-2 * 3600), status: .completed, mintUrl: "https://testnut.cashu.space"),
                .init(id: "demo-sent", amount: 800, type: .outgoing, kind: .ecash,
                      date: yesterday, status: .completed, mintUrl: "https://testnut.cashu.space"),
                .init(id: "demo-older", amount: 21_000, type: .outgoing, kind: .lightning,
                      date: now.addingTimeInterval(-40 * 86_400), status: .completed, mintUrl: "https://testnut.cashu.space"),
            ]
        case .worst:
            var deposit = WalletTransaction(
                id: "worst-deposit", amount: 2_317, type: .incoming, kind: .onchain, date: now.addingTimeInterval(-20),
                status: .pending, statusNote: OnchainDepositStatus.inMempool(amount: 2_317).historyText,
                mintUrl: "https://testnut.cashu.space", invoice: "bc1qfixtureaddress"
            )
            deposit.onchainDeposit = .inMempool(amount: 2_317)
            return [
                .init(id: "worst-transfer", amount: 123_456_789, type: .outgoing, kind: .lightning,
                      date: yesterday, status: .completed, mintUrl: "https://testnut.cashu.space", fee: 2,
                      transfer: MintTransferLeg(
                        recordID: "transfer", sourceMintURL: "https://testnut.cashu.space",
                        destinationMintURL: Self.longMint, destinationQuoteID: "transfer-quote"
                      )),
                .init(id: "worst-received", amount: 123_456_789, type: .incoming, kind: .lightning,
                      date: now.addingTimeInterval(-400 * 86_400), status: .completed, mintUrl: "https://testnut.cashu.space"),
                deposit,
                .init(id: "worst-one", amount: 1, type: .outgoing, kind: .ecash,
                      date: now.addingTimeInterval(-61), status: .completed, mintUrl: "https://testnut.cashu.space"),
            ]
        }
    }

    var body: some View {
        ScrollView {
            // The row History and Home both list.
            VStack(alignment: .leading, spacing: 0) {
                ForEach(rows) { row in
                    TransactionRowView(transaction: row, onSelect: {})
                }
            }
        }
        .modifier(CatalogDataSwitch(data: $data))
        .onAppear {
            SettingsManager.shared.useBitcoinSymbol = true
            SettingsManager.shared.showFiatBalance = true
            SettingsManager.shared.hideBalances = false
            SettingsManager.shared.homeBalancePrimary = .sats
            PriceService.shared.btcPriceUSD = 68_859.23
        }
    }
}

/// The app's tabs over thirty fixture payments, enough for Home's and
/// History's rows to run under the tab bar: how they meet the bars at either
/// edge. `SHOW_COMPONENT_CATALOG=tabs`, or `tabs-history` to open on History.
/// `tabs-worst` gives Home a nine-digit balance, to see it shrink inside its
/// column rather than run to the screen's edges.
private struct TabsCatalog: View {
    var tab: MainTabView.Tab = .wallet
    var balance: UInt64 = 0
    @EnvironmentObject private var walletManager: WalletManager
    @StateObject private var navigationManager = NavigationManager()
    @State private var staged = false

    var body: some View {
        Group {
            if staged {
                MainTabView(initialTab: tab).environmentObject(navigationManager)
            } else {
                Color.clear
            }
        }
        .task {
            let now = Date()
            walletManager.mints = [MintInfo(url: "https://testnut.cashu.space", name: "Testnut", isActive: true, balance: 210_000)]
            if balance > 0 {
                walletManager.balance = balance
                walletManager.balancesByUnit = ["sat": balance]
            }
            walletManager.transactionService.transactions = (0..<30).map { index in
                WalletTransaction(
                    id: "tabs-\(index)", amount: UInt64(1_000 + index * 137),
                    type: index.isMultiple(of: 3) ? .incoming : .outgoing,
                    kind: index.isMultiple(of: 2) ? .lightning : .ecash,
                    date: now.addingTimeInterval(Double(-index) * 5_400), status: .completed,
                    mintUrl: "https://testnut.cashu.space"
                )
            }
            staged = true
        }
    }
}

/// The worst realistic values for what mints and payments put on screen. Each
/// is something a real mint or user can produce. NUT-06 sets no length on a
/// mint's name, description, long description or message of the day, and
/// neither CDK nor the app adds one, so long values are long but believable
/// rather than a schema maximum.
enum WorstCaseFixtures {
    /// LNbits serves each Cashu mint under a long path on one shared host,
    /// so two of its mints can differ only at the very end of their URLs.
    static let lnbitsMintA = "https://lnbits.northwind-holdings.example.com/cashu/api/v1/4gr9Xcmz3XEkUNwiBiQGoC"
    static let lnbitsMintB = "https://lnbits.northwind-holdings.example.com/cashu/api/v1/Z7kq2PpWbT9mNcY4vRfL8a"
    static let familyMint = "https://mint.wisniewska-kowalczyk.example.org"
    static let familyMintName = "Aleksandra Wiśniewska-Kowalczyk's Family Savings Mint"
    /// A mint that sent no name: the app names it by its host.
    static let namelessMint = "https://mint.example.com/Bitcoin"
    static let cjkMint = "https://8333.example.test"
    /// Every bitcoin there will ever be, in sats.
    static let maxSupplySats: UInt64 = 2_100_000_000_000_000
    static let emojiMemo = "🍕🍷 Thanks for Saturday! My half of Aleksandra's birthday dinner at Pierogarnia, "
        + "the wine, the taxi home and the present we all chipped in for 🎁🎂"
    static let npub = "npub1qe3e5wrvnsgpggtkytxteaqfprz0rgxr8c3l34kk3a9t7e2l3acslezefe"
    static let longEmail = "bartholomew.fitzgerald@northwind-industries-holdings.example.com"
    /// A longest-case NUT-06 message: real mints post maintenance notices
    /// and limits there, and nothing caps its length.
    static let motd = "Scheduled maintenance on Sunday 14 December from 02:00 to 06:00 UTC while we move to a new "
        + "Lightning node. Minting and melting will be paused; swaps and token checks keep working. Limits during "
        + "the move: 100,000 sat per deposit and 50,000 sat per withdrawal. Questions? Write to "
        + longEmail + " or find us on Nostr."

    static var mints: [MintInfo] {
        [
            // The five balances add up to every bitcoin there will ever be.
            MintInfo(url: lnbitsMintA, name: "Northwind Cashu", isActive: true,
                     balance: maxSupplySats - 123_456_789 - 1 - 21_000),
            MintInfo(url: lnbitsMintB, name: "Northwind Cashu", isActive: true, balance: 123_456_789),
            MintInfo(url: familyMint, name: familyMintName, isActive: true, balance: 1),
            // A logo that 404s: the row must keep its placeholder.
            MintInfo(url: namelessMint, name: "mint.example.com", isActive: true, balance: 0,
                     iconUrl: "https://mint.example.com/static/logo-missing.png"),
            MintInfo(url: cjkMint, name: "🥜 比特币社区坚果铸币厂", isActive: true, balance: 21_000),
        ]
    }

    static var demoMints: [MintInfo] {
        [
            MintInfo(url: "https://testnut.cashu.space", name: "Testnut", isActive: true, balance: 210_000),
            MintInfo(url: "https://mint.coinos.io", name: "Coinos", isActive: true, balance: 42_000),
        ]
    }

    static func transactions(_ data: CatalogData, now: Date = Date()) -> [WalletTransaction] {
        let yesterday = Calendar.current.date(byAdding: .day, value: -1, to: now) ?? now
        switch data {
        case .demo:
            return (0..<30).map { index in
                WalletTransaction(
                    id: "demo-\(index)", amount: UInt64(1_000 + index * 137),
                    type: index.isMultiple(of: 3) ? .incoming : .outgoing,
                    kind: index.isMultiple(of: 2) ? .lightning : .ecash,
                    date: now.addingTimeInterval(Double(-index) * 5_400), status: .completed,
                    mintUrl: "https://testnut.cashu.space"
                )
            }
        case .empty:
            return []
        case .one:
            return [
                WalletTransaction(id: "one", amount: 1, type: .incoming, kind: .ecash,
                                  date: now.addingTimeInterval(-90), memo: "1 sat",
                                  status: .completed, mintUrl: "https://testnut.cashu.space"),
            ]
        case .huge:
            // A wallet in daily use for three years. History is not paginated.
            // Each value is typed and built on its own line: as one
            // expression, older compilers gave up type-checking it.
            return (0..<1_000).map { (index: Int) -> WalletTransaction in
                let amount: UInt64 = UInt64(1 + (index * 7_919) % 250_000)
                let type: WalletTransaction.TransactionType = index.isMultiple(of: 3) ? .incoming : .outgoing
                let kind: WalletTransaction.TransactionKind = index.isMultiple(of: 2) ? .lightning : .ecash
                let age: TimeInterval = Double(index) * 97_000
                let mintUrl: String = index.isMultiple(of: 5) ? lnbitsMintA : "https://testnut.cashu.space"
                return WalletTransaction(
                    id: "huge-\(index)", amount: amount, type: type, kind: kind,
                    date: now.addingTimeInterval(-age), status: .completed, mintUrl: mintUrl
                )
            }
        case .worst:
            var deposit = WalletTransaction(
                id: "worst-deposit", amount: 2_317, type: .incoming, kind: .onchain,
                date: now.addingTimeInterval(-20), status: .pending,
                statusNote: OnchainDepositStatus.inMempool(amount: 2_317).historyText,
                mintUrl: cjkMint, invoice: "bc1qfixtureaddress"
            )
            deposit.onchainDeposit = .inMempool(amount: 2_317)
            return [
                deposit,
                WalletTransaction(id: "worst-memo", amount: 1, type: .incoming, kind: .ecash,
                                  date: now.addingTimeInterval(-61), memo: emojiMemo,
                                  status: .completed, mintUrl: familyMint),
                WalletTransaction(id: "worst-pending-send", amount: 21_000, type: .outgoing, kind: .ecash,
                                  date: now.addingTimeInterval(-3_600), status: .pending,
                                  mintUrl: lnbitsMintB),
                WalletTransaction(id: "worst-transfer", amount: 99_999_999, type: .outgoing, kind: .lightning,
                                  date: yesterday, status: .completed, mintUrl: lnbitsMintA, fee: 2,
                                  transfer: MintTransferLeg(
                                    recordID: "transfer", sourceMintURL: lnbitsMintA,
                                    destinationMintURL: familyMint, destinationQuoteID: "transfer-quote"
                                  )),
                WalletTransaction(id: "worst-failed", amount: 250_000, type: .outgoing, kind: .lightning,
                                  date: yesterday.addingTimeInterval(-600), status: .failed, mintUrl: namelessMint),
                WalletTransaction(id: "worst-huge", amount: 123_456_789, type: .incoming, kind: .lightning,
                                  date: now.addingTimeInterval(-400 * 86_400), memo: emojiMemo,
                                  status: .completed, mintUrl: lnbitsMintA),
            ]
        }
    }
}

/// The whole app over one fixture: Home, History and the Mints tab, with the
/// switch to flip between them live. `SHOW_COMPONENT_CATALOG=app-<tab>-<data>`,
/// for example `app-wallet-worst`, `app-history-huge` or `app-mints-empty`.
/// Worst case gives a balance of every bitcoin there will ever be, in sats,
/// priced in Korean won (the widest fiat figure the app offers).
private struct AppFixtureCatalog: View {
    let tab: MainTabView.Tab
    @State var data: CatalogData
    @EnvironmentObject private var walletManager: WalletManager
    @StateObject private var navigationManager = NavigationManager()
    @State private var staged = false

    init(tab: MainTabView.Tab, data: CatalogData) {
        self.tab = tab
        _data = State(initialValue: data)
    }

    var body: some View {
        Group {
            if staged {
                MainTabView(initialTab: tab).environmentObject(navigationManager)
            } else {
                Color.clear
            }
        }
        .modifier(CatalogDataSwitch(data: $data, options: CatalogData.allCases, edge: .top))
        .task(id: data) {
            apply(data)
            staged = true
        }
    }

    private func apply(_ data: CatalogData) {
        let mints: [MintInfo] = switch data {
        case .demo: WorstCaseFixtures.demoMints
        case .worst: WorstCaseFixtures.mints
        case .empty: []
        case .one: [MintInfo(url: "https://testnut.cashu.space", name: "Testnut", isActive: true, balance: 1)]
        case .huge: (0..<40).map { index in
            MintInfo(url: "https://mint\(index).example.com", name: "Mint \(index + 1)", isActive: true,
                     balance: UInt64(index * 10_000))
        }
        }
        walletManager.mints = mints
        let balance = mints.reduce(UInt64(0)) { $0 &+ $1.balance }
        walletManager.balance = balance
        walletManager.balancesByUnit = balance > 0 ? ["sat": balance] : [:]
        SettingsManager.shared.hideBalances = false
        SettingsManager.shared.showFiatBalance = true
        SettingsManager.shared.bitcoinPriceCurrency = data == .worst ? "KRW" : "USD"
        PriceService.shared.btcPriceUSD = data == .worst ? 142_315_880 : 68_859.23
        walletManager.transactionService.publishCatalogTransactions(WorstCaseFixtures.transactions(data))
        // Enables Receive and Send and shows the fiat line, as a started wallet does.
        walletManager.isRuntimeReady = true
    }
}

/// A mint's detail screen over fixture NUT-06 info, answered with no network.
/// Worst case: a long name, a logo that 404s, a long message of the day, a
/// short long-description over several lines, a long email, an npub and a
/// balance of every bitcoin there will ever be.
/// `SHOW_COMPONENT_CATALOG=mint-detail` or `mint-detail-worst`.
private struct MintDetailCatalog: View {
    @State var data: CatalogData
    @EnvironmentObject private var walletManager: WalletManager
    @State private var staged = false

    init(data: CatalogData) {
        _data = State(initialValue: data)
    }

    private var mint: MintInfo {
        switch data {
        case .worst:
            var mint = MintInfo(url: WorstCaseFixtures.familyMint, name: WorstCaseFixtures.familyMintName,
                                description: "Family savings, run on a Raspberry Pi in Kraków.",
                                isActive: true, balance: WorstCaseFixtures.maxSupplySats,
                                iconUrl: "https://mint.wisniewska-kowalczyk.example.org/logo-missing.png")
            mint.supportedMintMethods = [.bolt11, .bolt12, .onchain]
            mint.supportedMeltMethods = [.bolt11, .bolt12, .onchain]
            return mint
        default:
            // Two extra units, as Testnut has, so the per-unit balance rows show.
            var mint = MintInfo(url: "https://testnut.cashu.space", name: "Testnut mint",
                                description: "A test mint", isActive: true, balance: 21_000)
            mint.units = ["sat", "msat", "usd"]
            return mint
        }
    }

    var body: some View {
        Group {
            if staged {
                NavigationStack { MintDetailView(mint: mint) }
                    .id(data)
            } else {
                Color.clear
            }
        }
        .modifier(CatalogDataSwitch(data: $data))
        .task(id: data) {
            walletManager.mints = [mint]
            SettingsManager.shared.showFiatBalance = true
            SettingsManager.shared.hideBalances = false
            SettingsManager.shared.bitcoinPriceCurrency = "USD"
            PriceService.shared.btcPriceUSD = 68_859.23
            let worst = data == .worst
            WalletManager.catalogMintInfo = { _ in Self.info(worst: worst) }
            WalletManager.catalogUnitBalances = ["msat": 0, "usd": 0]
            staged = true
        }
    }

    static func info(worst: Bool) -> Cdk.MintInfo {
        let bolt11Mint = MintMethodSettings(method: .bolt11, unit: .sat, methodName: nil,
                                            minAmount: Amount(value: 1), maxAmount: Amount(value: 100_000),
                                            description: true)
        let bolt11Melt = MeltMethodSettings(method: .bolt11, unit: .sat, methodName: nil,
                                            minAmount: Amount(value: 1), maxAmount: Amount(value: 50_000),
                                            amountless: true)
        let nuts = Nuts(
            nut04: Nut04Settings(methods: [bolt11Mint], disabled: false),
            nut05: Nut05Settings(methods: [bolt11Melt], disabled: false),
            nut07Supported: true, nut08Supported: true, nut09Supported: true, nut10Supported: true,
            nut11Supported: true, nut12Supported: true, nut14Supported: worst, nut20Supported: true,
            nut21: nil, nut22: nil, nut29: Nut29Settings(maxBatchSize: nil, methods: nil),
            mintUnits: [.sat], meltUnits: [.sat]
        )
        guard worst else {
            return Cdk.MintInfo(
                name: "Testnut", pubkey: nil, version: MintVersion(name: "nutshell", version: "0.16.5"),
                description: "A test mint", descriptionLong: nil,
                contact: [ContactInfo(method: "email", info: "hello@example.com")],
                nuts: nuts, iconUrl: nil, urls: nil, motd: nil, time: nil, tosUrl: nil, maxArrayLength: nil
            )
        }
        return Cdk.MintInfo(
            name: WorstCaseFixtures.familyMintName, pubkey: nil,
            version: MintVersion(name: "cdk-mintd", version: "0.13.0-rc.2+git.4f9a1c2e"),
            description: "Family savings, run on a Raspberry Pi in Kraków.",
            // Under 160 characters, but five lines.
            descriptionLong: "House rules:\n1. Up to 100,000 sat each.\n2. Withdraw before 31 December.\n"
                + "3. Ask before large deposits.\n4. Be kind 🙂",
            contact: [
                ContactInfo(method: "email", info: WorstCaseFixtures.longEmail),
                ContactInfo(method: "nostr", info: WorstCaseFixtures.npub),
                ContactInfo(method: "telegram", info: "@wisniewska_kowalczyk_family_mint"),
            ],
            nuts: nuts, iconUrl: "https://mint.wisniewska-kowalczyk.example.org/logo-missing.png",
            urls: [WorstCaseFixtures.familyMint], motd: WorstCaseFixtures.motd, time: nil,
            tosUrl: "https://mint.wisniewska-kowalczyk.example.org/terms", maxArrayLength: nil
        )
    }
}

/// Send's mint picker over fixture mints. Worst case: two mints with the same
/// name on one host, a long name, a mint that 404s its logo, a CJK name with
/// an emoji, and one mint that can't pay, with its reason in place of the
/// balance. `SHOW_COMPONENT_CATALOG=mint-picker` or `mint-picker-worst`.
private struct MintPickerCatalog: View {
    @State var data: CatalogData
    @State private var selected: MintInfo?

    init(data: CatalogData) {
        _data = State(initialValue: data)
    }

    private var mints: [MintInfo] {
        data == .worst ? WorstCaseFixtures.mints : WorstCaseFixtures.demoMints
    }

    var body: some View {
        MintSelectorSheet(
            selectedMint: $selected,
            mints: mints,
            unavailableReason: { mint in
                mint.url == WorstCaseFixtures.namelessMint ? "This mint can't pay Lightning invoices" : nil
            }
        )
        .id(data)
        .modifier(CatalogDataSwitch(data: $data))
        .onAppear {
            SettingsManager.shared.hideBalances = false
            selected = mints.first
        }
        .onChange(of: data) { _, _ in selected = mints.first }
    }
}

/// The inline and floating error surfaces with what a mint can actually send
/// back: CDK passes a mint's own `detail` through when it reads as a sentence,
/// so a node's routing failure, with numbers and a channel ID, reaches the
/// screen as written. `SHOW_COMPONENT_CATALOG=notices` or `notices-worst`.
private struct NoticesCatalog: View {
    @State var data: CatalogData

    init(data: CatalogData) {
        _data = State(initialValue: data)
    }

    private var error: String {
        data == .worst
            ? "Lightning payment unsuccessful: unable to find a path to the destination after 14 attempts "
                + "(last failure TemporaryChannelFailure at channel 878412x1922x0, 48,210 sat outbound liquidity)."
            : "Couldn't reach the mint."
    }

    private var spent: String {
        data == .worst
            ? "Token already spent: 02a9acc1e48c25eeeb9289b5031cc57da9fe72f3fe2861d264bdc074209b107ba2"
            : "Token already spent."
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                InlineNotice(message: error, severity: .error)
                InlineNotice(message: spent, severity: .error)
                InlineNotice(
                    message: "Insufficient balance",
                    severity: .caution,
                    detail: data == .worst
                        ? "You have ₿2,100,000,000,000,000 in \(WorstCaseFixtures.familyMintName)."
                        : "You have 21,000 sat in Testnut mint."
                )
                ErrorBannerView(message: error, severity: .error, retry: {})
                ErrorBannerView(message: spent, severity: .error)
            }
            .padding(16)
        }
        .modifier(CatalogDataSwitch(data: $data))
    }
}

private extension ReceiveTokenPreview {
    init(info: TokenInfo, fee: UInt64) {
        self.info = info
        self.fee = fee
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
            NavigationStack { TransactionTechnicalDetailsView(transaction: transaction) }
        }
    }
}

#Preview("Inline error catalog — matrix") {
    ComponentCatalogView(page: .matrix)
}

#Preview("Inline error catalog — variants") {
    ComponentCatalogView(page: .variants)
}
#endif
