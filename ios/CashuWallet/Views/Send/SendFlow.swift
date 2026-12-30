import SwiftUI

/// The wallet calls a payment makes. `WalletManager` in the app, a fake in
/// tests.
@MainActor
protocol SendFlowWallet: AnyObject {
    var mints: [MintInfo] { get }
    var activeMint: MintInfo? { get }
    func routeForCashuPaymentRequest(
        _ summary: CashuPaymentRequestSummary,
        rawContent: String
    ) -> CashuRequestRoute
    func createMeltQuote(
        request: String,
        amount: UInt64?,
        preferredMintURL: String?
    ) async throws -> MeltQuoteInfo
    func createHumanReadableMeltQuote(
        address: String,
        amount: UInt64,
        preferredMintURL: String?
    ) async throws -> MeltQuoteInfo
    func createOnchainMeltQuote(
        address: String,
        amount: UInt64,
        preferredMintURL: String?
    ) async throws -> MeltQuoteInfo
    func meltTokens(quoteId: String, mintUrl: String?) async throws -> MeltPaymentResult
    func awaitMeltFinalOutcome(quoteID: String) async -> MeltFinalOutcome?
    func mintInputFeePpk(mintURL: String) async -> UInt64?
    func estimateCashuPaymentFee(amountSats: UInt64, mintURL: String) async -> UInt64?
    func payCashuPaymentRequest(
        encoded: String,
        customAmountSats: UInt64?,
        preferredMintURL: String?
    ) async throws
    func addMintAndPayCashuRequest(
        _ summary: CashuPaymentRequestSummary,
        amount: UInt64,
        targetMintURL: String,
        onStage: (AddMintPayStage) -> Void
    ) async throws -> MeltPaymentResult?
    func watchMintQuote(
        quoteID: String,
        confirmationOwner: ReceiveConfirmationOwner?
    ) -> AsyncStream<WatchedMintQuote>
    func finishTopUpAndPayCashuRequest(
        _ summary: CashuPaymentRequestSummary,
        amount: UInt64,
        targetMintURL: String,
        targetQuoteId: String
    ) async throws
}

extension WalletManager: SendFlowWallet {
    func meltTokens(quoteId: String, mintUrl: String?) async throws -> MeltPaymentResult {
        try await meltTokens(quoteId: quoteId, mintUrl: mintUrl, selection: .automatic)
    }

    func awaitMeltFinalOutcome(quoteID: String) async -> MeltFinalOutcome? {
        await awaitMeltFinalOutcome(quoteID: quoteID, pollInterval: 5)
    }
}

/// Why a payment has no quote, or did not go through (Android `SendFailure`).
struct SendFailure: Equatable {
    let message: WalletMessage
    /// The mint fell short: another mint or amount fixes it, never asking again.
    var showsMintAction = false
    /// The melt the mint has not confirmed yet, so its outcome can be followed.
    var awaitedQuoteID: String? = nil
    /// The mint gave the funds back: the quote is spent and must never be paid again.
    var needsFreshQuote = false
    /// Ecash that left the wallet earlier has to be settled first.
    var recovery: PendingSendRecovery? = nil

    init(message: WalletMessage) {
        self.message = message
    }

    init(_ error: Error) {
        message = error.walletMessage
        showsMintAction = error.isInsufficientBalanceError
        needsFreshQuote = error.meltRetryRequiresFreshQuote
        recovery = error as? PendingSendRecovery
    }

    /// A rail's failure, in the review's and status screen's terms.
    init(_ failure: RailPaymentFailure) {
        var message = WalletMessage(text: failure.message, severity: failure.severity)
        if failure.isTerminal { message = message.terminal() }
        if failure.awaitsConfirmation { message = message.awaitingMintConfirmation() }
        if failure.error.walletMessage.fundsReturned { message = message.returnedFunds() }
        self.message = message
        showsMintAction = failure.isInsufficientBalance
        needsFreshQuote = failure.requiresFreshQuote
        recovery = failure.error as? PendingSendRecovery
        if failure.awaitsConfirmation {
            awaitedQuoteID = (failure.error as? MeltPaymentRecoveryError)?.unresolvedQuote?.id
        }
    }

    /// Nothing is lost: the top-up is paid and its mint is still issuing the ecash.
    static let mintSettling = SendFailure(message: .caution(MintSettling.message))
}

/// What a Cashu Request's status screen shows of the attempt, fixed at the tap:
/// balances and prices move with the payment, and the recommended mint with them.
struct CashuRequestReceipt {
    /// The mint paid from. Nil when the attempt was still to add its mint.
    var payingMint: MintInfo?
    /// A typed fiat amount is worth other sats at the next price.
    var amount: UInt64?
    /// The fee of the transfer that funded the target mint. Nil unless this
    /// attempt funded a mint first.
    var fundingFee: CashuRequestFundingFee?
    /// The top-up that paid the request, whose amount and mint the success face
    /// reads: the request's own route has moved on by then.
    var topUp: TopUpContext?
}

/// A payment to someone, from the destination field to the receipt: the rail the
/// destination names, the amount, the melt quote or the Cashu Request's route
/// and fee, the payment, and the top-up a request can need first (Android
/// `SendFlow`).
///
/// The compact Send sheet and the payment sheet it opens each hold one: the
/// first only resolves a destination and hands it on through `routePayment`.
///
/// A payment that has begun runs on when the screen closes. Everything asked
/// for on the screen's behalf stops with `stopPreparing`.
@MainActor
@Observable
final class SendFlow {
    enum Step: Equatable {
        case input
        case amount
        case confirm
        case sending
        /// Nil for a Cashu Request, which has no melt of its own.
        case sent(MeltPaymentResult?)
        case failed(SendFailure)
    }

    /// The form on screen, or under the status screen: every payment starts
    /// from the review.
    enum Face: Hashable { case input, amount, confirm }

    private(set) var step: Step

    var face: Face {
        switch step {
        case .input: .input
        case .amount: .amount
        case .confirm, .sending, .sent, .failed: .confirm
        }
    }

    // MARK: - Destination

    /// The field's text. The screen reports a change with `destinationChanged`.
    var destination: String
    private(set) var inputHint: String?
    private(set) var locked: SendAmountDestination?
    /// The destination left the amount open, so the review can go back to it.
    let canChangeAmount: Bool

    @ObservationIgnored private var autoAdvanceTask: Task<Void, Never>?
    /// A typed destination was still settling when the sheet started to close.
    @ObservationIgnored private var advanceHeldForClose = false
    /// Set when the user taps the pill to edit: auto-advance stays suppressed while
    /// the field text equals this value, so a still-valid recipient doesn't bounce
    /// straight back forward. Cleared the instant the text differs.
    @ObservationIgnored private var suppressedValue: String?
    /// Consumed once, on the first `start`.
    @ObservationIgnored private var initialDestination: String?
    @ObservationIgnored private let autoAdvancesInitialDestination: Bool
    /// The confirm-first open's quote or fee is asked for once: a re-appear (for
    /// example after a presented picker dismisses) can't refetch underneath a
    /// settled confirm screen.
    @ObservationIgnored private var didStartReview = false

    @ObservationIgnored private let wallet: any SendFlowWallet
    @ObservationIgnored private let routePayment: (SendAmountDestination, CashuRequestRouteExplanation?) -> Void
    @ObservationIgnored private let openReceiveToken: (String) -> Void
    @ObservationIgnored private let editDestination: () -> Void
    @ObservationIgnored private let display: @MainActor () -> AmountDisplayContext
    @ObservationIgnored private let pause: (Duration) async throws -> Void

    init(
        wallet: any SendFlowWallet,
        initialDestination: String? = nil,
        initialAmountDestination: SendAmountDestination? = nil,
        autoAdvancesInitialDestination: Bool = true,
        initialRouteExplanation: CashuRequestRouteExplanation? = nil,
        routePayment: @escaping (SendAmountDestination, CashuRequestRouteExplanation?) -> Void = { _, _ in },
        openReceiveToken: @escaping (String) -> Void = { _ in },
        editDestination: @escaping () -> Void = {},
        display: @escaping @MainActor () -> AmountDisplayContext = {
            AmountDisplayContext(settings: .shared, price: .shared)
        },
        pause: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        self.wallet = wallet
        self.initialDestination = initialDestination
        self.autoAdvancesInitialDestination = autoAdvancesInitialDestination
        self.routePayment = routePayment
        self.openReceiveToken = openReceiveToken
        self.editDestination = editDestination
        self.display = display
        self.pause = pause

        canChangeAmount = !(initialAmountDestination?.carriesAmount ?? false)
        step = initialAmountDestination == nil ? .input : (canChangeAmount ? .amount : .confirm)
        destination = initialAmountDestination?.rawInput ?? initialDestination ?? ""
        locked = initialAmountDestination
        activeRouteExplanation = initialRouteExplanation
    }

    /// The screen appeared.
    func start() {
        prefillBIP21Amount()
        // Confirm-first open (destination carries its amount): the quote/fee
        // preflight that Continue would have run.
        if !canChangeAmount, !didStartReview {
            didStartReview = true
            switch locked {
            case .melt: routesMelts ? startRoutePlan() : loadQuote()
            case .cashuRequest: loadFee()
            case nil: break
            }
        }

        guard let initialDestination,
              !initialDestination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        self.initialDestination = nil
        suppressedValue = initialDestination.trimmingCharacters(in: .whitespacesAndNewlines)
        destination = initialDestination
        if autoAdvancesInitialDestination {
            advance(raw: initialDestination)
        }
    }

    /// The screen is going. A payment that has begun is not the screen's to stop.
    func stopPreparing() {
        autoAdvanceTask?.cancel()
        feeTask?.cancel()
        maxTask?.cancel()
        cancelQuote()
        routing?.cancel()
    }

    func destinationChanged() {
        autoAdvanceTask?.cancel()
        autoAdvanceTask = nil
        let trimmed = destination.trimmingCharacters(in: .whitespacesAndNewlines)
        // Paste, scan, and pill-edit already advanced this exact value and may
        // have left a hint; this is only their echo, so keep it and don't bounce.
        if step == .input, let suppressed = suppressedValue, trimmed == suppressed { return }
        inputHint = nil
        guard step == .input else { return }
        suppressedValue = nil                      // text genuinely changed — resume
        guard !trimmed.isEmpty else { return }
        autoAdvanceTask = Task {
            try? await pause(.milliseconds(400))
            guard !Task.isCancelled, step == .input,
                  destination.trimmingCharacters(in: .whitespacesAndNewlines) == trimmed else { return }
            autoAdvanceTask = nil
            // A paused keystroke is not a submit. Continue auto-routing valid
            // destinations, but do not flash a generic error while typing.
            advance(Self.decode(trimmed), raw: trimmed, showUnrecognizedHint: false)
        }
    }

    /// A typed destination still settling waits on the close: a close that
    /// finishes drops it, so no payment sheet or claim page opens after the
    /// user has put Send away, and a swipe let go of routes it.
    func sheetClosing(_ closing: Bool) {
        if closing {
            guard autoAdvanceTask != nil else { return }
            autoAdvanceTask?.cancel()
            autoAdvanceTask = nil
            advanceHeldForClose = true
        } else if advanceHeldForClose {
            advanceHeldForClose = false
            destinationChanged()
        }
    }

    func scan(_ text: String) {
        submit(text.trimmingCharacters(in: .whitespacesAndNewlines))
    }

    func paste(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        HapticFeedback.selection()
        submit(trimmed)
    }

    /// Skips the typing debounce: a paste or a scan is a discrete,
    /// high-confidence event.
    private func submit(_ text: String) {
        guard !text.isEmpty else { return }
        suppressedValue = text
        destination = text
        advance(raw: text)
    }

    private func advance(raw: String) {
        autoAdvanceTask?.cancel()
        autoAdvanceTask = nil
        advance(Self.decode(raw), raw: raw)
    }

    private static func decode(_ raw: String) -> PaymentRequestDecodeResult {
        PaymentRequestDecoder.decode(raw, includeCashuPaymentRequests: true, preferCashuPaymentRequests: true)
    }

    /// Lock the destination and hand it on. The payment sheet replaces this
    /// one, so an in-flight debounce ends with it.
    private func advance(
        _ result: PaymentRequestDecodeResult,
        raw: String,
        showUnrecognizedHint: Bool = true
    ) {
        switch result {
        case .bolt11, .bolt12:
            // An amountless invoice no mint can pay as it stands still routes:
            // the payment sheet says why in place of the keypad, so this
            // compact sheet never grows a hint (its detent can't animate).
            let request = PaymentRequestDecoder.encodedLightningRequest(from: raw)
                ?? PaymentRequestParser.normalizeLightningRequest(raw)
            route(.melt(request: request, mode: .lightning, decoded: result))
        case .lightningAddress(let address):
            route(.melt(request: address, mode: .lightning, decoded: result))
        case .onchain:
            // Keeps a BIP21 amount for the keypad.
            route(.bitcoin(raw))
        case .cashuPaymentRequest(let summary):
            // Prefer ecash when a held mint can pay; otherwise fall back to a
            // bundled bolt11 (BIP-321) rather than dead-ending on an unheld mint.
            switch wallet.routeForCashuPaymentRequest(summary, rawContent: raw) {
            case .payWithEcash, .acquireThenPay:
                route(.cashuRequest(summary))
            case .payBolt11Fallback(let bolt11):
                route(
                    .melt(request: bolt11, mode: .lightning, decoded: PaymentRequestDecoder.decode(bolt11)),
                    explanation: CashuRequestRouteExplanation(state: .lightningFallback)
                )
            }
        case .unrecognized:
            if let token = TokenParser.normalizedToken(from: raw) {
                HapticFeedback.selection()
                openReceiveToken(token)
            } else if showUnrecognizedHint {
                inputHint = "Unrecognized — try a Lightning address, invoice, Bitcoin address, or Cashu Request"
            }
        }
    }

    /// Hand the locked destination to the routed payment sheet. Whether that
    /// sheet opens on the amount keypad or straight on confirm is the
    /// destination's call (`carriesAmount`); the compact input never grows a
    /// later step in place.
    private func route(_ destination: SendAmountDestination, explanation: CashuRequestRouteExplanation? = nil) {
        locked = destination
        activeRouteExplanation = explanation
        selectedMint = nil
        routing?.reset()
        paymentPreference = nil
        sendMaxRailID = nil
        committedQuote = nil
        HapticFeedback.selection()
        guard step == .input else { return }
        // The routed sheet holds a fresh flow: hand it the explanation too.
        routePayment(destination, explanation)
    }

    func editRecipient() {
        // The recipient can change before Pay, never under a payment.
        guard step == .amount || step == .confirm else { return }
        cancelQuote()
        cachedMaxMeltQuote = nil
        routing?.reset()
        sendMaxRailID = nil
        HapticFeedback.selection()
        editDestination()
    }

    // MARK: - Mints

    private(set) var selectedMint: MintInfo?

    /// The mint that pays: the chosen one, else a recommendation.
    var mint: MintInfo? {
        switch locked {
        case .melt: meltMint
        case .cashuRequest: requestMint
        case nil: nil
        }
    }

    /// One mint means nothing to choose between, so the row drops its chevron
    /// and stops opening a picker that would list a single row.
    var canChangeMint: Bool {
        if case .cashuRequest = locked { return requestMints.count > 1 }
        return heldMints.count > 1
    }

    private var heldMints: [MintInfo] {
        wallet.mints.isEmpty ? (wallet.activeMint.map { [$0] } ?? []) : wallet.mints
    }

    /// Picked in the mint picker, on the keypad or on the review.
    func selectMint(_ mint: MintInfo) {
        selectedMint = mint
        maxNotice = nil
        reviewFailure = nil
        guard case .melt = locked else { return }
        cachedMaxMeltQuote = nil
        guard step == .confirm else { return }
        if routesMelts {
            // The mint's own review chose another mint: price it there.
            updateRouteOptions { $0.mintURL = mint.url }
        } else {
            loadQuote()
        }
    }

    /// `mint` changed, by a pick, the typed amount or a balance.
    func mintChanged() {
        cancelMax()
        cachedMaxMeltQuote = nil
        maxNotice = nil
        repriceRequest()
    }

    // MARK: - Melt mints

    var meltPaymentMethod: PaymentMethodKind {
        guard case let .melt(_, mode, decoded) = locked else { return .bolt11 }
        if mode == .onchain { return .onchain }
        if case .bolt12 = decoded { return .bolt12 }
        return .bolt11
    }

    /// An amountless BOLT11 can only go to mints advertising NUT-05 `amountless`.
    var meltIsAmountlessBolt11: Bool {
        guard case let .melt(_, _, decoded) = locked else { return false }
        return decoded.isAmountlessBolt11
    }

    var meltMinimumAmount: UInt64? { amountSats > 0 ? amountSats : nil }

    /// Amount known before the mint quote returns — from the invoice (bolt11/bolt12) or,
    /// for a Lightning address / on-chain send, the amount entered on the amount step. Lets
    /// the confirm show its amount hero while the quote is still in flight.
    var knownMeltAmount: UInt64? {
        guard case let .melt(_, _, decoded) = locked else { return nil }
        switch decoded {
        case .bolt11(let amount, _), .bolt12(let amount, _):
            return amount ?? meltMinimumAmount
        default:
            return meltMinimumAmount
        }
    }

    /// The held mints that can pay the melt's rail.
    var meltMints: [MintInfo] {
        heldMints.filter { $0.canMelt(meltPaymentMethod, amountless: meltIsAmountlessBolt11) }
    }

    var meltMint: MintInfo? {
        if let selectedMint, let match = meltMints.first(where: { $0.id == selectedMint.id }) {
            return match
        }
        return recommendedMint(among: meltMints, minimumAmount: meltMinimumAmount)
    }

    /// Set when this amountless invoice can't be paid from the mints held.
    /// The amount step then says why instead of a keypad that can't quote;
    /// read live, so funding a mint that can pay brings the keypad back.
    var amountlessBlock: AmountlessMeltBlock? {
        guard case .melt(_, _, let decoded) = locked else { return nil }
        return decoded.amountlessMeltBlock(payableBy: heldMints)
    }

    private func recommendedMint(among mints: [MintInfo], minimumAmount: UInt64?) -> MintInfo? {
        guard !mints.isEmpty else { return nil }
        let affordable = mints.filter { $0.balance >= minimumAmount ?? 0 }
        let candidates = affordable.isEmpty ? mints : affordable
        if let active = wallet.activeMint, let match = candidates.first(where: { $0.id == active.id }) {
            return match
        }
        return MintSelection.sorted(candidates).first
    }

    // MARK: - Amount

    /// The keypad's text, in the display it was last typed or shown in. Read
    /// `amount` for the amount.
    var typedAmount = AmountEntry()

    /// The typed amount at the current price. Always sats: a mint's own unit
    /// can't pay an invoice, an address or a Cashu Request.
    var amount: AmountEntry { typedAmount.reexpressed(display: entryDisplay) }

    /// The display amounts are typed in. A BIP21 amount that fiat would round
    /// keeps sats for this payment, so what is shown is what is sent.
    private var entryDisplay: AmountDisplayContext {
        let display = display()
        guard keepsSatEntry else { return display }
        return AmountDisplayContext(
            preferredPrimary: .sats,
            useBitcoinSymbol: display.useBitcoinSymbol,
            btcPrice: display.btcPrice,
            currencyCode: display.currencyCode
        )
    }

    private(set) var keepsSatEntry = false
    @ObservationIgnored private var didPrefillBIP21Amount = false

    /// A BIP21 amount fills the keypad once; it stays editable.
    private func prefillBIP21Amount() {
        guard step == .amount, typedAmount.raw.isEmpty, !didPrefillBIP21Amount,
              let sats = locked?.bip21AmountSat else { return }
        didPrefillBIP21Amount = true
        let typed = amount.filled(sats)
        if typed.baseUnits != sats {
            keepsSatEntry = true
            typedAmount = amount.filled(sats)
        } else {
            typedAmount = typed
        }
    }

    var amountSats: UInt64 { amount.baseUnits }

    /// Live over-balance on a melt's keypad: dims the amount, says so in the
    /// conversion line and holds Continue (Send Ecash and Android parity). Fees
    /// are settled on confirm. A Cashu Request can top up the mint it pays
    /// from, so its keypad never blocks on balance.
    var amountExceedsBalance: Bool {
        guard case .melt = locked else { return false }
        if routesMelts {
            // Blocked only when no rail that can pay holds the amount (§7
            // Amount step); fees are settled on review.
            guard amountSats > 0, let amountRoute else { return false }
            return !amountRoute.canContinue
        }
        guard let mint else { return false }
        return amount.exceeds(mint.balance)
    }

    func type(_ entry: AmountEntry) {
        cancelMax()
        cachedMaxMeltQuote = nil
        maxNotice = nil
        // A typed amount is no longer Max.
        sendMaxRailID = nil
        typedAmount = entry
    }

    /// Amounts are shown in another currency, or its price arrived or went.
    func displayChanged() {
        cancelMax()
        maxNotice = nil
        // A melt without a quote has only its failure to show.
        if meltQuote != nil || request != nil { reviewFailure = nil }
    }

    // Fee-aware Max for melts quotes the mint before filling the keypad.
    @ObservationIgnored private var maxTask: Task<Void, Never>?
    private(set) var isFindingMax = false
    /// What Max did, or why it found no amount, said under the amount.
    private(set) var maxNotice: AmountNote?
    @ObservationIgnored private var cachedMaxMeltQuote: CachedMaxMeltQuote?

    private func cancelMax() {
        maxTask?.cancel()
        maxTask = nil
        isFindingMax = false
    }

    /// Lightning and on-chain payments also spend the mint's fee reserve, so
    /// Max asks the mint what fits instead of filling the gross balance (which
    /// the confirm step would then reject). Cashu requests pay ecash: gross.
    func useMax() {
        if routesMelts, case .melt = locked {
            useRoutedMax()
            return
        }
        guard let mint else { return }
        HapticFeedback.selection()
        maxTask?.cancel()
        cachedMaxMeltQuote = nil
        guard case let .melt(request, mode, decoded) = locked else {
            typedAmount = amount.filledMax(mint.balance)
            return
        }
        maxNotice = nil
        isFindingMax = true
        let entryBeforeMax = amount.raw
        maxTask = Task {
            // Cleared by whoever cancelled it: another Max may be running.
            defer { if !Task.isCancelled { isFindingMax = false } }
            // Typing or leaving the keypad meanwhile wins over a late result.
            var isCurrent: Bool {
                !Task.isCancelled && step == .amount && amount.raw == entryBeforeMax && self.mint?.id == mint.id
            }
            do {
                let payable = try await largestPayableMeltAmount(balance: mint.balance) { amount in
                    do {
                        return .quote(try await createQuote(
                            request: request, mode: mode, decoded: decoded, amount: amount, mintURL: mint.url
                        ))
                    } catch NFCPaymentError.insufficientBalance(let required, _) where required > mint.balance {
                        // The quote didn't fit; its required total is what we need.
                        return .insufficientBalance(requiredTotal: required)
                    }
                }
                guard isCurrent else { return }
                if let payable {
                    typedAmount = amount.filledMax(payable.amount)
                    cachedMaxMeltQuote = CachedMaxMeltQuote(
                        request: request,
                        amount: payable.amount,
                        mintURL: mint.url,
                        quote: payable.quote
                    )
                    if payable.amount < mint.balance {
                        maxNotice = AmountNote(text: "Amount adjusted for the network fee.", severity: .info)
                    }
                } else {
                    maxNotice = AmountNote(
                        text: "This mint's balance can't cover the network fee for this payment."
                            + (canChangeMint ? " Choose another mint." : ""),
                        severity: .caution
                    )
                }
            } catch {
                guard isCurrent else { return }
                let message = error.walletMessage
                maxNotice = AmountNote(text: message.text, severity: message.severity)
            }
        }
    }

    func continueToReview() {
        guard amountSats > 0, !amountExceedsBalance, !isFindingMax, !isRequestUnitUnsupported,
              let locked else { return }
        HapticFeedback.selection()
        // The preflight's first state changes ride in the step's animation: a
        // change made outside it in the same update turns the cross-fade into
        // a cut.
        withAnimation(CashuMotion.reflow) {
            step = .confirm
            // A Cashu Request's fee is already live: the keypad priced it as it
            // was typed.
            if case .melt = locked {
                if routesMelts { startRoutePlan() } else { loadQuote(reusingMax: true) }
            }
        }
    }

    // MARK: - Melt quote

    private(set) var meltQuote: MeltQuoteInfo?
    /// Why the review has no quote, or why the payment Try Again came back from
    /// did not go through.
    private(set) var reviewFailure: SendFailure?
    @ObservationIgnored private var quoteTask: Task<Void, Never>?

    /// The melt on the review is being quoted, or earlier ecash is being
    /// settled: the screen's buttons wait.
    private(set) var isWorking = false

    /// The review waits for its quote on the layout the payment itself uses.
    var isQuotePending: Bool {
        guard step == .confirm, case .melt = locked else { return false }
        if routesMelts {
            // A Bitcoin address's review shows pending values at its final
            // height instead of a waiting face.
            return !isBitcoinDestination && routing?.plan == nil && reviewFailure == nil
        }
        return meltQuote == nil && reviewFailure == nil
    }

    func retryQuote() { loadQuote() }

    private func loadQuote(reusingMax: Bool = false) {
        guard case let .melt(request, mode, decoded) = locked else {
            cancelQuote()
            return
        }
        guard let mint = meltMint else {
            cancelQuote()
            reviewFailure = SendFailure(message: .error("No mint supports \(meltPaymentMethod.displayName) payments."))
            return
        }
        let amount = amountSats
        if reusingMax,
           let cached = cachedMaxMeltQuote,
           cached.matches(request: request, amount: amount, mintURL: mint.url) {
            cancelQuote()
            reviewFailure = nil
            meltQuote = cached.quote
            if let resolved = heldMint(of: cached.quote) { selectedMint = resolved }
            return
        }
        cachedMaxMeltQuote = nil
        // Retry Quote swaps the face too, so these animate wherever they run.
        withAnimation(CashuMotion.reflow) {
            cancelQuote()
            isWorking = true
            reviewFailure = nil
            meltQuote = nil
        }
        quoteTask = Task {
            defer { if !Task.isCancelled { isWorking = false } }
            do {
                // Addresses have no amount of their own; invoices and offers may.
                let isAddress: Bool = {
                    if mode == .onchain { return true }
                    if case .lightningAddress = decoded { return true }
                    return false
                }()
                guard amount > 0 || !isAddress else { return }
                let quote = try await createQuote(
                    request: request, mode: mode, decoded: decoded, amount: amount, mintURL: mint.url
                )
                guard !Task.isCancelled, step == .confirm else { return }
                // The quote landing swaps the waiting face for confirm. The
                // working flag clears in the same animation; left to the
                // `defer` it would land outside it and cut the swap.
                withAnimation(CashuMotion.reflow) {
                    isWorking = false
                    meltQuote = quote
                    if let resolved = heldMint(of: quote) { selectedMint = resolved }
                }
            } catch {
                guard !Task.isCancelled else { return }
                // Quote creation is a preflight, not a payment. Keep its failure inline
                // on confirm so it can never be presented as a failed melt.
                withAnimation(CashuMotion.reflow) {
                    isWorking = false
                    reviewFailure = SendFailure(error)
                }
            }
        }
    }

    /// One melt quote for the locked destination at `amount` (0 lets an
    /// invoice or offer that carries its own amount use it).
    private func createQuote(
        request: String,
        mode: MeltMode,
        decoded: PaymentRequestDecodeResult,
        amount: UInt64,
        mintURL: String
    ) async throws -> MeltQuoteInfo {
        switch mode {
        case .onchain:
            return try await wallet.createOnchainMeltQuote(
                address: request, amount: amount, preferredMintURL: mintURL
            )
        case .lightning:
            if case .lightningAddress = decoded {
                return try await wallet.createHumanReadableMeltQuote(
                    address: request, amount: amount, preferredMintURL: mintURL
                )
            }
            return try await wallet.createMeltQuote(
                request: request, amount: amount > 0 ? amount : nil, preferredMintURL: mintURL
            )
        }
    }

    private func cancelQuote() {
        quoteTask?.cancel()
        quoteTask = nil
        isWorking = false
    }

    func heldMint(of quote: MeltQuoteInfo) -> MintInfo? {
        wallet.mints.first { $0.url == quote.mintUrl }
            ?? (wallet.activeMint?.url == quote.mintUrl ? wallet.activeMint : nil)
    }

    func hasSufficientBalance(for quote: MeltQuoteInfo) -> Bool {
        guard let balance = heldMint(of: quote)?.balance else { return true }
        return balance >= quote.totalAmount
    }

    /// The review's Back and Change Amount. The melt quote belongs to the
    /// review, so it is dropped on the way out — Continue re-runs it against
    /// whatever amount the user settles on. A Cashu Request's fee stays: the
    /// keypad shows it.
    func back() {
        HapticFeedback.selection()
        // Everything this tap changes rides in the one animation: a change made
        // outside it in the same update turns the cross-fade into a cut. The
        // quote is cleared once the confirm face has faded out as it was.
        withAnimation(CashuMotion.reflow) {
            cancelQuote()
            routing?.cancel()
            reviewFailure = nil
            maxNotice = nil
            step = .amount
        } completion: {
            self.reviewLeft()
        }
    }

    /// The review has faded out. Continue can have brought it back since.
    func reviewLeft() {
        guard step == .amount else { return }
        meltQuote = nil
        routing?.clearPlan()
    }

    // MARK: - Cashu Request

    var request: CashuPaymentRequestSummary? {
        if case .cashuRequest(let summary, _) = locked { return summary }
        return nil
    }

    /// A Cashu Request in a unit this wallet can't pay: nothing about it is in
    /// sats, so it shows no sat amount, mint or fee, only why it can't be paid.
    var isRequestUnitUnsupported: Bool {
        request.map { !$0.isSatUnit } ?? false
    }

    var requestAmount: UInt64? {
        guard let request else { return nil }
        return request.amount ?? (amountSats > 0 ? amountSats : nil)
    }

    var canPayRequest: Bool {
        guard let request, request.isSatUnit, !isWorking else { return false }
        guard let amount = requestAmount, amount > 0 else { return false }
        if needsAcquire { return true }
        guard let mint = requestMint else { return false }
        return mint.balance >= amount
    }

    /// The held mints the request accepts.
    var requestMints: [MintInfo] {
        guard let request else { return [] }
        return MintSelection.matching(wallet.mints, requestedURLs: request.mints)
    }

    /// The held mint that pays the request. Nil when none it accepts is held.
    var requestMint: MintInfo? {
        if let selectedMint, let match = requestMints.first(where: { $0.id == selectedMint.id }) {
            return match
        }
        return recommendedMint(among: requestMints, minimumAmount: requestAmount)
    }

    // MARK: - Cashu Request target mint

    /// The request names several mints and none is held: the one the user
    /// picked to add.
    private(set) var selectedTargetMintURL: String?
    private(set) var isChoosingTargetMint = false

    func closeTargetMints() {
        isChoosingTargetMint = false
    }

    /// The mint URL to acquire ecash at when the request can't be paid from current
    /// ecash: a held-but-underfunded required mint → that mint; nothing held → a
    /// requested mint to add. Nil when already payable or when there's nothing to
    /// target (any-mint request with nothing held).
    private var acquireTargetURL: String? {
        guard let request, request.isSatUnit,
              let amount = requestAmount, amount > 0 else { return nil }
        if let mint = requestMint {
            return mint.balance >= amount ? nil : mint.url
        }
        guard !request.mints.isEmpty else { return nil }
        if request.mints.count == 1 { return request.mints.first }
        return selectedTargetMintURL ?? request.mints.first
    }

    /// The target mint as the wallet names it: by its held name, so the pay
    /// button and the Mint row agree, and by its host only while the wallet
    /// doesn't hold it (a payment that adds the mint picks up its name).
    var acquireTargetName: String? {
        guard let url = acquireTargetURL else { return nil }
        let target = MintURLIdentity.normalized(url)
        if let mint = wallet.mints.first(where: { MintURLIdentity.normalized($0.url) == target }),
           !mint.name.isEmpty {
            return mint.name
        }
        return URL(string: url)?.host ?? url
    }

    /// The request needs a mint added or funded before it can be paid.
    var needsAcquire: Bool { acquireTargetURL != nil }
    var acquireAddsNewMint: Bool { requestMint == nil }

    /// The user still has to say which of the request's mints to add.
    var mustChooseTargetMint: Bool {
        guard acquireAddsNewMint, let request else { return false }
        return request.mints.count > 1 && selectedTargetMintURL == nil
    }

    /// How the request under review would be paid now.
    var requestRouteExplanation: CashuRequestRouteExplanation? {
        guard let request, request.isSatUnit, requestAmount != nil else {
            return CashuRequestRouteExplanation(state: .unavailable)
        }
        guard needsAcquire else {
            return CashuRequestRouteExplanation(state: .compatibleMint)
        }
        let state: CashuRequestRouteExplanation.State = acquireAddsNewMint
            ? .addRequestedMint(targetMintURL: acquireTargetURL)
            : .topUpTargetMint(targetMintURL: acquireTargetURL)
        return CashuRequestRouteExplanation(state: state)
    }

    // MARK: - Cashu Request fee

    private(set) var feeEstimate: CashuRequestFeeEstimate = .unrequested
    @ObservationIgnored private var inputFeePpk: [String: UInt64] = [:]
    @ObservationIgnored private var feeTask: Task<Void, Never>?

    /// The mint or amount changed, so the fee did too. A payment under way,
    /// done or failed keeps the fee it was confirmed with, and the compact
    /// input only hands the request on.
    func repriceRequest() {
        guard request != nil else { return }
        switch step {
        case .amount, .confirm: loadFee()
        case .input, .sending, .sent, .failed: break
        }
    }

    private func loadFee() {
        feeTask?.cancel()
        guard let request, request.isSatUnit,
              let mint = requestMint,
              let amount = requestAmount, amount > 0 else {
            feeEstimate = .unrequested
            return
        }
        let key = CashuRequestFeeEstimateKey(request: request.encoded, amountSats: amount, mintURL: mint.url)
        if inputFeePpk[key.mintURL] == 0 {
            feeEstimate = .noFee(key)
            return
        }
        feeEstimate = .loading(key)
        feeTask = Task {
            try? await pause(.milliseconds(250))
            if Task.isCancelled { return }
            let ppk: UInt64?
            if let cached = inputFeePpk[key.mintURL] {
                ppk = cached
            } else {
                ppk = await wallet.mintInputFeePpk(mintURL: key.mintURL)
                if let ppk { inputFeePpk[key.mintURL] = ppk }
            }
            if Task.isCancelled { return }
            var fee = ppk
            if let ppk, ppk > 0 {
                fee = await wallet.estimateCashuPaymentFee(amountSats: key.amountSats, mintURL: key.mintURL)
                if Task.isCancelled { return }
            }
            feeEstimate = feeEstimate.acceptIfCurrent(CashuRequestFeeEstimate(key: key, sats: fee))
        }
    }

    // MARK: - Payment

    /// Persisted across confirmation → processing/success/failure so a
    /// rail-changing or recovery route cannot disappear as wallet state updates.
    private(set) var activeRouteExplanation: CashuRequestRouteExplanation?
    private(set) var receipt = CashuRequestReceipt()

    /// Money is moving: the screen must stay.
    var isPaying: Bool { step == .sending || (recovery != nil && isWorking) }

    /// Why the last payment did not go through, while its status is up.
    var failure: SendFailure? {
        if case .failed(let failure) = step { return failure }
        return nil
    }

    /// Ecash an earlier attempt left out, settled on the failure face.
    var recovery: PendingSendRecovery? { failure?.recovery }

    func recoveryIsWorking(_ working: Bool) {
        isWorking = working
    }

    /// The melt's outcome, once it has one. Pending while the mint settles it.
    var meltResult: MeltPaymentResult? {
        if case .sent(let result) = step { return result }
        return nil
    }

    @discardableResult
    func pay() -> Task<Void, Never>? {
        switch locked {
        case .melt: routesMelts ? payRoute() : payMelt()
        case .cashuRequest: payRequest()
        case nil: nil
        }
    }

    private func payMelt() -> Task<Void, Never>? {
        // One payment at a time: a fast second tap before redraw must not start
        // a second payment over the first.
        guard step == .confirm, !isWorking, let quote = meltQuote else { return nil }
        HapticFeedback.impact(.medium)
        cachedMaxMeltQuote = nil
        withAnimation(CashuMotion.reflow) {
            reviewFailure = nil
            step = .sending
        }
        return Task {
            do {
                let result = try await wallet.meltTokens(quoteId: quote.id, mintUrl: quote.mintUrl)
                withAnimation(CashuMotion.reflow) { step = .sent(result) }
            } catch {
                var failure = SendFailure(error)
                if failure.message.awaitsMintConfirmation {
                    failure.awaitedQuoteID = (error as? MeltPaymentRecoveryError)?.unresolvedQuote?.id
                }
                withAnimation(CashuMotion.reflow) { step = .failed(failure) }
            }
        }
    }

    private func payRequest() -> Task<Void, Never>? {
        // One payment at a time: a fast second tap before redraw must not start
        // a second Cashu Request payment over the first.
        guard step == .confirm, let request else { return nil }
        // Can't pay from current ecash — add/fund the target mint, then pay.
        if let target = acquireTargetURL {
            if mustChooseTargetMint {
                isChoosingTargetMint = true
                return nil
            }
            return acquireAndPay(targetMintURL: target)
        }

        guard canPayRequest, let mint = requestMint, let amount = requestAmount else { return nil }
        activeRouteExplanation = requestRouteExplanation
        HapticFeedback.impact(.medium)
        withAnimation(CashuMotion.reflow) {
            reviewFailure = nil
            receipt = CashuRequestReceipt(payingMint: mint, amount: amount)
            step = .sending
        }
        return Task {
            do {
                try await wallet.payCashuPaymentRequest(
                    encoded: request.encoded,
                    customAmountSats: request.amount == nil ? amount : nil,
                    preferredMintURL: mint.url
                )
                withAnimation(CashuMotion.reflow) { step = .sent(nil) }
            } catch {
                withAnimation(CashuMotion.reflow) { step = .failed(SendFailure(error)) }
            }
        }
    }

    /// The chosen mint is added and funded, then pays the request.
    @discardableResult
    func payThrough(_ targetMintURL: String) -> Task<Void, Never>? {
        // A cheap guard: once a payment is under way, a pick cannot change the
        // mint the button and route name.
        guard step == .confirm else { return nil }
        selectedTargetMintURL = targetMintURL
        return acquireAndPay(targetMintURL: targetMintURL)
    }

    /// Add/fund the target mint over Lightning, then pay the request. Falls back
    /// to a top-up QR (`NeedsExternalTopUp`) when no held mint can bankroll it.
    private func acquireAndPay(targetMintURL: String) -> Task<Void, Never>? {
        // One payment at a time. Taps skip the closing chooser and land on the
        // pay screen beneath it, so a quick second Pay must not start a second
        // payment over the first.
        guard step == .confirm, let request, let amount = requestAmount, amount > 0 else { return nil }
        activeRouteExplanation = requestRouteExplanation
        HapticFeedback.impact(.medium)
        withAnimation(CashuMotion.reflow) {
            reviewFailure = nil
            receipt = CashuRequestReceipt(payingMint: requestMint, amount: amount, fundingFee: .awaiting)
            step = .sending
        }
        return Task {
            do {
                let funding = try await wallet.addMintAndPayCashuRequest(
                    request,
                    amount: amount,
                    targetMintURL: targetMintURL,
                    onStage: { _ in }
                )
                withAnimation(CashuMotion.reflow) {
                    receipt.fundingFee = .finished(funding)
                    step = .sent(nil)
                }
            } catch let needed as NeedsExternalTopUp {
                // No held mint can fund it — return to confirm, then show the top-up QR.
                withAnimation(CashuMotion.reflow) {
                    receipt.fundingFee = nil
                    returnToReview(after: nil)
                }
                try? await pause(.milliseconds(300))
                // A Back, close or second Pay in that beat has moved on from
                // this confirm face, so the top-up it led to is no longer wanted.
                guard step == .confirm else { return }
                topUpPhase = .awaitingPayment
                topUp = TopUpContext(
                    summary: request,
                    amount: amount,
                    targetMintURL: needed.targetMintURL,
                    quote: needed.targetQuote
                )
            } catch let settling as MintSettling {
                withAnimation(CashuMotion.reflow) {
                    receipt.fundingFee = .finished(settling.funding)
                    step = .failed(.mintSettling)
                }
            } catch {
                // Never track a funding melt's settlement as request success:
                // the funding melt only pays our target mint, not the recipient.
                withAnimation(CashuMotion.reflow) {
                    // A failure after the funding transfer loses its result.
                    receipt.fundingFee = .finished(nil)
                    step = .failed(SendFailure(error))
                }
            }
        }
    }

    // MARK: - After a payment

    /// Another mint can pay the melt that `failure`'s mint fell short for.
    func canSwitchMint(after failure: SendFailure) -> Bool {
        failure.showsMintAction && meltMints.count > 1
    }

    /// Trying again cannot change it: a permanent fact, or a melt whose only
    /// recovery — switching mints — isn't available.
    func isTerminal(_ failure: SendFailure) -> Bool {
        if failure.message.recoverability == .terminal { return true }
        guard case .melt = locked else { return false }
        return failure.showsMintAction && !canSwitchMint(after: failure)
    }

    /// The mint a balance refusal is about. After Try Again that is still the
    /// one that fell short, even when the request can now be paid from another.
    var shortMint: MintInfo? {
        let refused = request == nil ? nil : receipt.payingMint.flatMap { paying in
            wallet.mints.first { $0.id == paying.id }
        }
        return refused ?? mint
    }

    /// Try Again: back to the review with the failure said there, on a fresh
    /// quote when the last one is spent.
    func retryPayment() {
        guard let failure else { return }
        if committedQuote != nil {
            // Back on review: the rail chosen at Pay is priced again when its
            // quote is spent or stale; otherwise the quote stands.
            committedQuote = nil
            uncertainPayment = nil
            withAnimation(CashuMotion.reflow) { returnToReview(after: failure) }
            guard failure.needsFreshQuote, let router, let routing else { return }
            reviewFailure = nil
            routing.requote(router: router)
            return
        }
        withAnimation(CashuMotion.reflow) { returnToReview(after: failure) }
        guard failure.needsFreshQuote, case .melt = locked else { return }
        // CDK confirmed compensation, so the prior quote is no longer reused.
        // Fetching a new quote is part of retry.
        meltQuote = nil
        loadQuote()
    }

    /// Back to the review, after earlier ecash stopped the payment before it
    /// sent anything.
    func returnToReview() {
        guard failure != nil else { return }
        withAnimation(CashuMotion.reflow) { returnToReview(after: nil) }
    }

    private func returnToReview(after failure: SendFailure?) {
        reviewFailure = failure
        step = .confirm
        // The mint may have been added, or the balances moved, while the fee
        // was held for the receipt.
        repriceRequest()
    }

    /// The melt quote whose outcome the status screen is still waiting on: the
    /// Waiting for Mint face, or a payment the mint is settling. The face
    /// follows it until it is final, then shows success or failure.
    var awaitedQuoteID: String? {
        switch step {
        case .failed(let failure): failure.awaitedQuoteID
        case .sent(let result?) where result.settlement == .pending: meltQuote?.id
        case .sent(nil) where settlementPending: routedAwaitedQuoteID
        case .input, .amount, .confirm, .sending, .sent: nil
        }
    }

    /// Runs until `awaitedQuoteID` changes.
    func followSettlement() async {
        guard let quoteID = awaitedQuoteID,
              let outcome = await wallet.awaitMeltFinalOutcome(quoteID: quoteID),
              awaitedQuoteID == quoteID else { return }
        settle(outcome, quoteID: quoteID)
    }

    /// A payment the status screen waited on is now final. A failure takes the
    /// same face as one that fails at once, with Try Again on a fresh quote,
    /// since CDK has returned the held funds; a success takes the success face.
    private func settle(_ outcome: MeltFinalOutcome, quoteID: String) {
        if committedQuote != nil {
            settleRouted(outcome, quoteID: quoteID)
            return
        }
        withAnimation(CashuMotion.reflow) {
            switch outcome {
            case .paid(let amount, let fee):
                step = .sent(MeltPaymentResult(
                    preimage: meltResult?.preimage,
                    amount: amount > 0 ? amount : meltResult?.amount ?? meltQuote?.amount ?? 0,
                    feePaid: fee,
                    mintUrl: meltResult?.mintUrl ?? meltQuote?.mintUrl ?? "",
                    settlement: .settled
                ))
            case .failed:
                step = .failed(SendFailure(MeltPaymentRecoveryError.compensated(operationID: quoteID)))
            }
        }
    }

    // MARK: - Routing (docs/product/onchain-wallet.md §7)

    /// The payment rails, handed over by the screen. Melts go through their
    /// router; without them (tests of the mint path) a melt asks the mint
    /// directly.
    @ObservationIgnored private var rails: PaymentRailRegistry?
    /// The routed payment under review: its plan, quotes and the review's
    /// choices. The screen observes it.
    @ObservationIgnored private(set) var routing: RoutedPaymentSession?

    func attach(rails: PaymentRailRegistry, routing: RoutedPaymentSession) {
        self.rails = rails
        self.routing = routing
    }

    var routesMelts: Bool { rails != nil && routing != nil }
    private var router: PaymentRouter? { rails?.router }

    /// The source this payment prefers after a pick in the source list; nil
    /// starts at the remembered Send preference. Saved when it's submitted.
    private(set) var paymentPreference: PaymentPrivacy?
    /// The amount step's Max was filled from this rail.
    private(set) var sendMaxRailID: PaymentRailID?
    /// The quote a tapped Pay/Send committed to. Status, rows and Retry follow
    /// it, whatever the source list or the plan do afterwards.
    private(set) var committedQuote: RailQuote?
    /// What the payment came to once it left.
    private(set) var paymentReceipt: RailPaymentReceipt?
    /// A payment whose outcome isn't known: it may be out. Its rail checks it
    /// by reference; the screen never pays again.
    private(set) var uncertainPayment: RailPendingPayment?
    private(set) var isRecheckingPayment = false
    /// The payment was accepted and is still processing after the sheet
    /// returns (a NUT-05 async melt).
    private(set) var settlementPending = false
    /// The melt a routed payment the mint is settling waits on.
    private(set) var routedAwaitedQuoteID: String?

    /// A Bitcoin address or BIP21 URI: one review anatomy whichever rail pays
    /// it (onchain-wallet.md §8).
    var isBitcoinDestination: Bool {
        paymentDestination?.kind == .bitcoinAddress
    }

    /// The locked melt destination as the router sees it.
    var paymentDestination: PaymentDestination? {
        guard case let .melt(request, mode, decoded) = locked else { return nil }
        if mode == .onchain { return .bitcoinAddress(request) }
        switch decoded {
        case .bolt12: return .lightningOffer(request)
        case .lightningAddress: return .lightningAddress(request)
        default: return .lightningInvoice(request, isAmountless: decoded.isAmountlessBolt11)
        }
    }

    /// The privacy this payment prefers: the picked one, else the remembered.
    var currentPreference: PaymentPrivacy {
        paymentPreference ?? SettingsManager.shared.sendPrivacyPreference
    }

    /// What every rail is asked to price.
    var quoteRequest: RailQuoteRequest? {
        guard routesMelts, let destination = paymentDestination else { return nil }
        var options = routing?.options ?? RailQuoteOptions()
        options.mintURL = meltMint?.url
        return RailQuoteRequest(
            destination: destination,
            amountSat: amountSats,
            sendMaxRailID: sendMaxRailID,
            options: options
        )
    }

    /// The amount step's rail and balance, from balances alone.
    var amountRoute: AmountStepRoute? {
        guard let router else { return nil }
        return quoteRequest.map { router.amountStep($0, preference: currentPreference) }
    }

    /// What Savings can spend, for the note that points there.
    var savingsAvailableSat: UInt64 {
        guard let router else { return 0 }
        return quoteRequest.map { router.spendableSat(privacy: .standard, $0) } ?? 0
    }

    /// Whether Savings can pay the locked destination.
    var savingsCanPay: Bool {
        guard let router, let destination = paymentDestination else { return false }
        return router.canPay(destination, privacy: .standard)
    }

    /// Plans the payment: every rail that can pay is quoted and one is picked.
    private func startRoutePlan() {
        guard let router, let routing, let request = quoteRequest else { return }
        reviewFailure = nil
        routing.start(router: router, request: request, preference: currentPreference)
    }

    /// The plan's selected quote changed: the mint a landed melt quote came
    /// from becomes the one the review pays from, as it always did.
    func planChanged() {
        guard let result = routing?.plan?.selected?.result else { return }
        let payload = result.quote?.payload ?? result.shortfall?.detail?.payload
        if case .ecashMelt(let quote)? = payload, let mint = heldMint(of: quote) {
            selectedMint = mint
        }
    }

    /// A source was picked in the list: this payment prefers it and is
    /// planned again. The remembered preference changes only when it's paid.
    func pickSource(_ option: PaymentSourceOption) {
        cancelMax()
        maxNotice = nil
        reviewFailure = nil
        paymentPreference = option.privacy
        if let url = option.mintURL, let mint = meltMints.first(where: { $0.url == url }) {
            selectedMint = mint
        }
        guard step == .confirm, let router, let routing else { return }
        if routing.plan == nil {
            // Picked before the first plan landed: plan with the new source.
            startRoutePlan()
        } else {
            routing.choose(router: router, preference: option.privacy, mintURL: option.mintURL)
        }
    }

    /// The selected rail's own review changed an option (fee speed, coins).
    func updateRouteOptions(_ change: (inout RailQuoteOptions) -> Void) {
        guard let router, let routing else { return }
        reviewFailure = nil
        routing.update(router: router, change)
    }

    /// Prices the selected rail again (Retry Quote, Try Again), or plans
    /// again when nothing could be priced.
    func retryRouteQuote() {
        HapticFeedback.selection()
        reviewFailure = nil
        guard let router, let routing else { return }
        if routing.plan?.selected == nil {
            startRoutePlan()
        } else {
            routing.requote(router: router)
        }
    }

    /// Max asks the rail the amount step shows what fits, fee included.
    private func useRoutedMax() {
        guard let router, let request = quoteRequest, let railID = amountRoute?.selectedRailID else { return }
        HapticFeedback.selection()
        maxTask?.cancel()
        sendMaxRailID = nil
        maxNotice = nil
        isFindingMax = true
        let entryBeforeMax = amount.raw
        let sourceMint = mint?.id
        maxTask = Task {
            defer { if !Task.isCancelled { isFindingMax = false } }
            let result = await router.maxSendable(on: railID, request)
            // Typing or leaving the keypad meanwhile wins over a late result.
            guard !Task.isCancelled, step == .amount, amount.raw == entryBeforeMax,
                  mint?.id == sourceMint else { return }
            switch result {
            case .amount(let payable, let adjusted):
                typedAmount = amount.filledMax(payable)
                sendMaxRailID = railID
                if adjusted {
                    maxNotice = AmountNote(text: "Amount adjusted for the network fee.", severity: .info)
                }
            case .unaffordable(let message):
                maxNotice = AmountNote(text: message, severity: .caution)
            case .failed(let failure):
                maxNotice = AmountNote(text: failure.message, severity: failure.severity)
            case .unavailable:
                break
            }
        }
    }

    /// Pays the reviewed quote through the router. The rail is fixed here;
    /// with a choice of sources, the one paying becomes the remembered Send
    /// preference.
    private func payRoute() -> Task<Void, Never>? {
        // One payment at a time: a fast second tap before redraw must not start
        // a second payment over the first.
        guard step == .confirm, !isWorking, let router, let routing, !routing.isPlanning,
              let plan = routing.plan, let quote = plan.selectedQuote else { return nil }
        HapticFeedback.impact(.medium)
        if plan.showsSwitch {
            SettingsManager.shared.sendPrivacyPreference = plan.preference
        }
        committedQuote = quote
        paymentReceipt = nil
        uncertainPayment = nil
        settlementPending = false
        routedAwaitedQuoteID = nil
        isWorking = true
        withAnimation(CashuMotion.reflow) {
            reviewFailure = nil
            step = .sending
        }
        return Task {
            defer { isWorking = false }
            let result: RailPaymentResult
            do {
                result = try await router.pay(quote)
            } catch {
                result = .failed(RailPaymentFailure(error: error, message: error.walletMessage.text))
            }
            apply(result)
        }
    }

    private func apply(_ result: RailPaymentResult) {
        switch result {
        case .settled(let receipt):
            paymentReceipt = receipt
            uncertainPayment = nil
            settlementPending = false
            routedAwaitedQuoteID = nil
            withAnimation(CashuMotion.reflow) { step = .sent(nil) }
        case .pending(let pending):
            switch pending.kind {
            case .processing:
                // Accepted; the mint pays out in the background. The status
                // face follows the melt to its end.
                paymentReceipt = pending.receipt
                settlementPending = true
                routedAwaitedQuoteID = pending.receipt?.meltQuoteID
                withAnimation(CashuMotion.reflow) { step = .sent(nil) }
            case .possiblySent:
                // Not a failure: the payment may be out. Show that, and check
                // it by its reference instead of offering to pay again.
                uncertainPayment = pending
                withAnimation(CashuMotion.reflow) {
                    step = .failed(SendFailure(message: .caution(pending.message ?? "Payment failed")))
                }
                scheduleRecheck(pending)
            }
        case .failed(let failure):
            uncertainPayment = nil
            withAnimation(CashuMotion.reflow) { step = .failed(SendFailure(failure)) }
        }
    }

    /// Asks the rail about a payment whose outcome wasn't known; never pays again.
    func recheckPayment() {
        guard let pending = uncertainPayment, !isRecheckingPayment, let router else { return }
        isRecheckingPayment = true
        Task {
            defer { isRecheckingPayment = false }
            let result = await router.recheck(pending)
            guard uncertainPayment?.reference == pending.reference else { return }
            if case .pending(let still) = result, still.kind == .possiblySent {
                // Still can't tell: stay on the checking face.
                return
            }
            apply(result)
        }
    }

    private func scheduleRecheck(_ pending: RailPendingPayment) {
        Task {
            try? await pause(.seconds(3))
            guard uncertainPayment?.reference == pending.reference, failure != nil else { return }
            recheckPayment()
        }
    }

    /// A routed melt the status screen waited on is now final.
    private func settleRouted(_ outcome: MeltFinalOutcome, quoteID: String) {
        withAnimation(CashuMotion.reflow) {
            switch outcome {
            case .paid(let amount, let fee):
                settlementPending = false
                paymentReceipt = paymentReceipt.map { $0.settled(amount: amount, fee: fee) }
                step = .sent(nil)
            case .failed:
                settlementPending = false
                paymentReceipt = nil
                var failure = SendFailure(MeltPaymentRecoveryError.compensated(operationID: quoteID))
                failure.needsFreshQuote = true
                step = .failed(failure)
            }
        }
    }

    // MARK: - Top-up

    /// The invoice that funds a Cashu Request's mint from another wallet, while
    /// its sheet is up.
    private(set) var topUp: TopUpContext?
    /// How far `topUp` has come. It outlives the top-up, so the sheet slides
    /// away as it was.
    private(set) var topUpPhase: TopUpContext.Phase = .awaitingPayment

    func closeTopUp() {
        topUp = nil
    }

    /// Waits for the top-up's invoice, then mints it and pays the request. Runs
    /// while the top-up is on screen.
    func followTopUp(_ followed: TopUpContext) async {
        var isPaid = false
        // No one confirms this: it is the user's own money arriving at
        // another mint, not a payment received.
        for await update in wallet.watchMintQuote(quoteID: followed.quote.id, confirmationOwner: nil)
        where update.isPaid {
            isPaid = true
            break
        }
        guard !Task.isCancelled else { return }
        guard isPaid else {
            let message = "This top-up quote is no longer payable. Close it and try again."
            move(followed, to: .failed(SendFailure(message: .error(message))))
            return
        }

        move(followed, to: .payingRequest)
        do {
            try await wallet.finishTopUpAndPayCashuRequest(
                followed.summary,
                amount: followed.amount,
                targetMintURL: followed.targetMintURL,
                targetQuoteId: followed.quote.id
            )
            paid(by: followed)
        } catch is MintSettling {
            move(followed, to: .failed(.mintSettling))
        } catch {
            move(followed, to: .failed(SendFailure(error)))
        }
    }

    private func move(_ followed: TopUpContext, to phase: TopUpContext.Phase) {
        // A late answer for a sheet since closed is not the next sheet's.
        guard topUp?.id == followed.id else { return }
        withAnimation(CashuMotion.reflow) { topUpPhase = phase }
    }

    /// The top-up sheet paid the request: it slides down as the success face
    /// takes the confirm face's place, and Done closes Send as after any payment.
    private func paid(by context: TopUpContext) {
        // A payment started since (the sheet swiped away mid-pay, then Pay)
        // reports its own outcome.
        switch step {
        case .sending, .sent:
            topUp = nil
            return
        case .input, .amount, .confirm, .failed:
            break
        }
        // One transaction: a change made outside it in the same update would
        // turn the face swap into a cut.
        withAnimation(CashuMotion.reflow) {
            topUp = nil
            receipt.topUp = context
            receipt.fundingFee = nil
            activeRouteExplanation = context.routeExplanation
            step = .sent(nil)
        }
    }
}
