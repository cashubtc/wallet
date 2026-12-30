import SwiftUI

/// The wallet calls asking for a payment makes. `WalletManager` in the app, a
/// fake in tests.
@MainActor
protocol ReceiveRequestFlowWallet: AnyObject {
    var mints: [MintInfo] { get }
    var activeMint: MintInfo? { get }
    func createMintQuote(
        amount: UInt64?,
        method: PaymentMethodKind,
        targetMintURL: String?,
        unit: String,
        description: String?
    ) async throws -> MintQuoteInfo
    func existingAmountlessOffer(
        mintURL: String,
        unit: String,
        description: String?
    ) async throws -> MintQuoteInfo?
    func existingOnchainMintQuote(mintURL: String?) async throws -> MintQuoteInfo?
    func watchMintQuote(
        quoteID: String,
        confirmationOwner: ReceiveConfirmationOwner?
    ) -> AsyncStream<WatchedMintQuote>
    func refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Bool
    ) async -> MintQuoteReconciliationResult?
    func mintQuoteRetryStatus(quoteID: String) -> MintQuoteRetryStatus
    func storedOnchainObservation(quoteId: String) -> OnchainPaymentObservation?
    func refreshOnchainConfirmations(mintURL: String) async
    func loadTransactions(includeRemoteObservations: Bool) async
}

extension WalletManager: ReceiveRequestFlowWallet {}

/// Why there is no request to show, and what Try Again asks for (Android
/// `ReceiveRequestFailure`).
struct ReceiveRequestFailure: Equatable {
    struct Retry: Equatable {
        let method: PaymentMethodKind
        let amountless: Bool
        let forceNew: Bool
        /// An amount given apart from the keypad. Without one, the typed amount
        /// is read again.
        var amount: UInt64?
        /// A reusable offer is asked for at one mint, in one unit.
        var mintURL: String?
        var unit: String?
    }

    let message: String
    let retry: Retry

    var title: String {
        retry.method == .onchain ? "Couldn't Create Address" : "Couldn't Create Invoice"
    }
}

/// What one payment brought in, as it was when its ecash was issued (Android
/// `ReceiveReceipt`).
struct ReceiveReceipt: Equatable {
    let amount: UInt64
    let unit: String
    let mintName: String?
    let method: PaymentMethodKind
}

/// Asking for a payment, from the first digit until its ecash is in the wallet:
/// the mint, unit, method and amount, the invoice, offer or address made for
/// them, and watching it be paid (Android `ReceiveRequestFlow`).
///
/// Closing the screen only stops the waiting. Making a request and issuing what
/// was paid are the wallet's work and finish without it.
@MainActor
@Observable
final class ReceiveRequestFlow {
    indirect enum Step: Equatable {
        /// The keypad, or the wait for a request that needs no amount.
        case input
        /// `quote` is up, to be paid.
        case request
        /// Paid. A reusable offer goes back to `request`.
        case received(ReceiveReceipt)
        /// No request could be made. Done goes back to the step `behind` this.
        case failed(ReceiveRequestFailure, behind: Step)
    }

    private(set) var step: Step

    /// The step under a failure.
    private var face: Step {
        get {
            if case .failed(_, let behind) = step { return behind }
            return step
        }
        // A receipt that comes in under a failure waits behind it.
        set {
            if case .failed(let failure, _) = step {
                step = .failed(failure, behind: newValue)
            } else {
                step = newValue
            }
        }
    }

    var failure: ReceiveRequestFailure? {
        if case .failed(let failure, _) = step { return failure }
        return nil
    }

    var receipt: ReceiveReceipt? {
        if case .received(let receipt) = face { return receipt }
        return nil
    }

    /// The request on screen, or the one a receipt or a failure covers. It
    /// follows what the wallet learns about it.
    private(set) var quote: MintQuoteInfo?

    /// A request is being made. One already on screen stays up until it lands.
    private(set) var isCreating = false
    @ObservationIgnored private var creationTask: Task<Void, Never>?

    @ObservationIgnored private let wallet: any ReceiveRequestFlowWallet
    @ObservationIgnored private let requestStore: CashuRequestStore
    @ObservationIgnored private let display: @MainActor () -> AmountDisplayContext
    @ObservationIgnored private let pause: (Duration) async throws -> Void

    init(
        wallet: any ReceiveRequestFlowWallet,
        requestStore: CashuRequestStore? = nil,
        quote: MintQuoteInfo? = nil,
        display: @escaping @MainActor () -> AmountDisplayContext = {
            AmountDisplayContext(settings: .shared, price: .shared)
        },
        pause: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        let requestStore = requestStore ?? .shared
        self.wallet = wallet
        self.requestStore = requestStore
        self.display = display
        self.pause = pause
        self.quote = quote
        step = quote == nil ? .input : .request
        method = quote?.paymentMethod ?? .bolt11
        isAmountless = quote?.isAmountless ?? false
        offerDescription = quote.flatMap {
            requestStore.intent(forQuoteId: $0.id)?.memo ?? $0.description
        }
        isOfferDescriptionLoaded = quote != nil
    }

    // MARK: - Mint, unit and method

    private(set) var method: PaymentMethodKind
    /// BOLT12 only: when true the offer is amountless (sender chooses).
    private(set) var isAmountless: Bool
    /// The mint picked on this screen, for this receive only: the wallet's
    /// default mint is left alone.
    private var pickedMintURL: String?
    /// The unit picked for this receive. Nil uses the mint's default.
    private var pickedUnit: String?

    /// The mint the next request is made at.
    var mint: MintInfo? {
        ReceiveMintSelection.mint(in: wallet.mints, pickedURL: pickedMintURL, defaultMint: wallet.activeMint)
    }

    var methods: [PaymentMethodKind] {
        let supported = mint?.supportedMintMethods ?? [.bolt11]
        let ordered = PaymentMethodKind.allCases.filter { supported.contains($0) }
        return ordered.isEmpty ? [.bolt11] : ordered
    }

    /// The unit this receive will mint into: the user's pick when the mint can
    /// mint it, otherwise the mint's default mintable unit.
    var unit: String {
        quote?.unit ?? mint?.resolvedMintUnit(pickedUnit) ?? "sat"
    }

    /// The keypad's text, in the unit and display it was last typed or shown
    /// in. Read `amount` for the amount.
    var typedAmount = AmountEntry()

    /// The typed amount in the active unit, at the current price.
    var amount: AmountEntry {
        typedAmount.reexpressed(unit: unit, display: display())
    }

    /// The one path that submits no amount: a BOLT12 offer with "Any amount" lit.
    /// Everything else (BOLT11, on-chain, a BOLT12 offer with a typed amount)
    /// requires a positive value.
    var isAmountlessOffer: Bool { method == .bolt12 && isAmountless }

    var canCreate: Bool { !isCreating && (isAmountlessOffer || !amount.isZero) }

    /// The screen came up.
    func start() {
        useMintsMethod()
        restoreOfferDescription()
    }

    /// Another mint: its unit and methods may differ, and its offers do.
    func mintChanged() {
        useMintsMethod()
        offerContextChanged()
    }

    private func useMintsMethod() {
        guard quote == nil else { return }
        let previousUnit = unit
        // A different mint may not mint the previously-picked unit.
        pickedUnit = nil
        if unit != previousUnit { typedAmount.raw = "" }
        guard !methods.contains(method) else { return }
        let fallback = methods.first ?? .bolt11
        use(fallback)
        // BOLT12 is exclusively amountless, so falling back to it must land on
        // the amountless path. Every other rail enters its amount.
        isAmountless = fallback == .bolt12
    }

    private func use(_ method: PaymentMethodKind) {
        guard self.method != method else { return }
        self.method = method
        dismissFailure()
        deposit = nil
    }

    func type(_ entry: AmountEntry) {
        typedAmount = entry
        // Typing a digit takes over from the amountless offer.
        if !entry.raw.isEmpty { isAmountless = false }
    }

    func selectMint(_ mint: MintInfo) {
        pickedMintURL = mint.url
    }

    func selectUnit(_ unit: String) {
        pickedUnit = unit
        typedAmount.raw = ""
        dismissFailure()
        HapticFeedback.selection()
    }

    /// An address and an offer for any amount skip the keypad and are made at
    /// once.
    func selectMethod(_ option: ReceiveMethodOption) {
        use(option.method)
        isAmountless = option.isAmountless
        if option.method == .onchain {
            typedAmount.raw = ""
            create(address())
        } else if option.autoCreates {
            typedAmount.raw = ""
            create(offer(for: nil))
        }
    }

    // MARK: - Receive to (onchain-wallet.md §1)

    /// On-chain into the wallet's own address (Savings): nothing is asked of
    /// a mint, and the screen makes the address itself.
    func useOwnAddress() {
        use(.onchain)
        isAmountless = false
        typedAmount.raw = ""
    }

    /// An on-chain address at `mintURL`, the Spending mint picked for it. An
    /// address from another mint that is on screen is still watched: a payment
    /// may already be on its way to it.
    func address(atMint mintURL: String?) {
        use(.onchain)
        isAmountless = false
        typedAmount.raw = ""
        if let quote, quote.paymentMethod == .onchain, quote.mintURL != mintURL { watchOldAddress() }
        var asked = address()
        asked.mintURL = mintURL
        create(asked)
    }

    // MARK: - The reusable offer's description

    /// What the next reusable offer says to its payer. It is read once per mint
    /// and unit from the last offer shown there, so opening this again reloads
    /// that offer instead of minting a duplicate: CDK never returns an offer's
    /// description, and the stored memo is the only record of it.
    @ObservationIgnored private var offerDescription: String?
    @ObservationIgnored private var isOfferDescriptionLoaded: Bool

    /// Fail closed: only mints that advertised NUT-04 bolt12 description=true
    /// get a Description row / description minting.
    var supportsOfferDescription: Bool {
        guard let quote else { return mint?.supportsBolt12MintDescription == true }
        return wallet.mints.first { $0.url == quote.mintURL }?.supportsBolt12MintDescription == true
    }

    /// The mint, its support for descriptions, or the unit changed.
    func offerContextChanged() {
        offerDescription = nil
        isOfferDescriptionLoaded = false
        restoreOfferDescription()
    }

    private func restoreOfferDescription() {
        guard !isOfferDescriptionLoaded, let mintURL = quote?.mintURL ?? mint?.url else { return }
        if !supportsOfferDescription {
            offerDescription = nil
        } else if let quote {
            offerDescription = requestStore.intent(forQuoteId: quote.id)?.memo ?? quote.description
        } else {
            offerDescription = requestStore.lastPresentedAmountlessOffer(mintURL: mintURL, unit: unit)?.memo
        }
        isOfferDescriptionLoaded = true
    }

    // MARK: - Making a request

    func createRequest() {
        create(.init(
            method: method,
            amountless: isAmountlessOffer || method == .onchain,
            // The keypad's button makes an offer of its own.
            forceNew: isAmountlessOffer
        ))
    }

    func tryAgain() {
        guard let retry = failure?.retry else { return }
        dismissFailure()
        create(retry)
    }

    /// Done on a failure: back to the request it left alone, or to the keypad.
    func dismissFailure() {
        if case .failed(_, let behind) = step { step = behind }
    }

    /// The prior offer stays valid.
    func newReusableOffer() {
        typedAmount.raw = ""
        isAmountless = true
        create(offer(for: nil, forceNew: true))
    }

    /// A payment may already be on its way to the old address, so it is still
    /// watched.
    func newAddress() {
        watchOldAddress()
        create(address(forceNew: true))
    }

    /// Re-mints the reusable offer at a new amount. Offers are immutable: a
    /// positive value mints a new one, and none goes back to the offer for any
    /// amount.
    func setOfferAmount(_ next: UInt64?) {
        let target = (next ?? 0) > 0 ? next : nil
        isAmountless = target == nil
        create(offer(for: target))
    }

    /// Re-mints the reusable offer with a new payer-facing description. None
    /// goes back to the plain offer. A fixed amount stays.
    func setOfferDescription(_ next: String?) {
        offerDescription = MintQuoteDomain.normalizedOfferDescription(next)
        isOfferDescriptionLoaded = true
        // Use the amountless flag, not `quote.amount`: CDK may fill amount
        // after a payment on an amountless offer, and reminting that as a
        // fixed offer would drop reuse.
        if let quote, quote.paymentMethod == .bolt12, !quote.isAmountless, let amount = quote.amount, amount > 0 {
            setOfferAmount(amount)
        } else {
            typedAmount.raw = ""
            setOfferAmount(nil)
        }
    }

    private func address(forceNew: Bool = false) -> ReceiveRequestFailure.Retry {
        .init(method: .onchain, amountless: true, forceNew: forceNew)
    }

    private func offer(for amount: UInt64?, forceNew: Bool = false) -> ReceiveRequestFailure.Retry {
        .init(
            method: .bolt12, amountless: amount == nil, forceNew: forceNew,
            amount: amount, mintURL: quote?.mintURL ?? mint?.url, unit: unit
        )
    }

    /// A new request replaces the one still being made, whose answer is
    /// dropped. One already on screen stays up until the new one is ready, so
    /// the keypad never flashes back in.
    private func create(_ asked: ReceiveRequestFailure.Retry) {
        let mintURL = asked.mintURL ?? quote?.mintURL ?? mint?.url
        let unit = asked.unit ?? unit
        let typed = amount
        let requested = asked.amountless ? nil : asked.amount ?? (typed.isZero ? nil : typed.baseUnits)
        guard asked.amountless || requested != nil else { return }
        // Threaded into the quote only when the mint advertises it.
        let description = asked.method == .bolt12 && supportsOfferDescription ? offerDescription : nil

        creationTask?.cancel()
        isCreating = true
        step = quote == nil ? .input : .request
        deposit = nil
        stopCountdown()
        stopWatching()

        creationTask = Task {
            do {
                guard let mintURL else { throw WalletError.notInitialized }
                var made = Self.uiTestDeposit(for: asked, at: mintURL)
                if made == nil, !asked.forceNew {
                    if asked.method == .onchain {
                        made = try await wallet.existingOnchainMintQuote(mintURL: mintURL)
                    } else if asked.method == .bolt12, asked.amountless {
                        made = try await wallet.existingAmountlessOffer(
                            mintURL: mintURL, unit: unit, description: description
                        )
                    }
                }
                if made == nil {
                    made = try await wallet.createMintQuote(
                        amount: requested,
                        method: asked.method,
                        targetMintURL: mintURL,
                        unit: unit,
                        description: description
                    )
                }
                guard !Task.isCancelled, let made else { return }
                // A request that is already on screen looks its payment up in
                // the history, which `createMintQuote` reloads right before it
                // returns. That redraws unanimated and would cut this swap in
                // the same run-loop pass, so the landing takes one of its own.
                try? await pause(.milliseconds(1))
                guard !Task.isCancelled else { return }
                land(made)
            } catch {
                guard !Task.isCancelled else { return }
                step = .failed(
                    ReceiveRequestFailure(message: error.userFacingWalletMessage, retry: asked), behind: face
                )
                isCreating = false
            }
        }
    }

    /// UI tests: the mint hands out this on-chain address without being
    /// asked, so Receive can show it next to the wallet's own.
    private static func uiTestDeposit(for asked: ReceiveRequestFailure.Retry, at mintURL: String) -> MintQuoteInfo? {
        #if DEBUG
        guard asked.method == .onchain, let address = AppRuntime.current.test.fakeMintDepositAddress else { return nil }
        return MintQuoteInfo(
            id: "uitest-deposit", request: address, amount: nil, isAmountless: true,
            paymentMethod: .onchain, state: .pending, expiry: nil, createdAt: nil,
            mintURL: mintURL
        )
        #else
        return nil
        #endif
    }

    private func land(_ made: MintQuoteInfo) {
        let isOnScreen = step == .request && quote?.id == made.id
        // The face swap carries `.transition(.opacity)`; it only plays when
        // every body-read change of the landing is inside one animation.
        withAnimation(CashuMotion.reflow) {
            quote = made
            isCreating = false
            // A receipt that came in meanwhile stays, over the new request.
            if receipt == nil { step = .request }
        }
        // The reused offer may be the one already up, whose watch ended when
        // this was asked for. No new request appears to start it again.
        if isOnScreen { present() }
    }

    // MARK: - The request on screen

    /// Reads the wallet's watch of the quote on screen.
    @ObservationIgnored private var watchTask: Task<Void, Never>?
    /// The payment's ecash is being issued, or a retry of that has been asked for.
    private(set) var isIssuing = false
    private(set) var retryStatus = MintQuoteRetryStatus()
    /// The latest block explorer sighting. The mint says nothing until it
    /// credits a deposit, so this is the only source of "in mempool" and
    /// confirmations (DESIGN.md → On-chain receive status).
    private(set) var deposit: OnchainPaymentObservation?
    @ObservationIgnored private var offerIssuance = ReusableMintPaymentObservation()

    private(set) var expiryTimeRemaining: TimeInterval = 0
    private(set) var isExpired = false
    @ObservationIgnored private var expiryTimer: Timer?

    /// Where an on-chain deposit to this address stands; nil for the other
    /// rails. The mint's counters outrank a sighting, and a sighting outranks
    /// the quote's expiry.
    var depositStatus: OnchainDepositStatus? {
        guard let quote, quote.paymentMethod == .onchain else { return nil }
        return OnchainDepositStatus.resolve(
            amountPaid: quote.amountPaid,
            amountIssued: quote.amountIssued,
            observation: deposit,
            retryState: isIssuing ? .none : retryStatus.state,
            isPastExpiry: isExpired
        )
    }

    /// The request came up, or another took its place.
    func present() {
        guard let quote else { return }
        offerIssuance.startObserving(quoteID: quote.id, amountIssued: quote.amountIssued)
        if quote.paymentMethod == .bolt12 { persistOffer(quote) }
        retryStatus = wallet.mintQuoteRetryStatus(quoteID: quote.id)
        // The last sighting, so a reopened sheet is current at once.
        if quote.paymentMethod == .onchain {
            deposit = wallet.storedOnchainObservation(quoteId: quote.id)
        }
        startWatching(quote)
        if quote.paymentMethod != .bolt12 { startCountdown(to: quote.expiry) }
    }

    /// Persist a receive-intent for the offer so it appears in History as a
    /// first-class, re-openable row, exactly like a Cashu Request. It
    /// aggregates its payments and keeps collecting. Deduped by `quoteId`, so
    /// re-opening the single reusable offer never spawns a second row.
    private func persistOffer(_ quote: MintQuoteInfo) {
        requestStore.upsertQuoteIntent(
            rail: .bolt12,
            quoteId: quote.id,
            encoded: quote.request,
            // A paid amountless offer reports a cumulative amount, but its QR
            // is still amountless. Preserve the original offer shape.
            amount: quote.isAmountless ? nil : quote.amount,
            unit: quote.unit,
            mints: quote.mintURL.map { [$0] } ?? [],
            memo: quote.description,
            reusable: true,
            expiry: quote.expiry.flatMap { $0 > 0 ? Date(timeIntervalSince1970: Double($0)) : nil }
        )
        requestStore.markQuotePresented(quote.id)
    }

    /// The history may hold this request's payment already.
    func loadHistory() async {
        await wallet.loadTransactions(includeRemoteObservations: false)
    }

    /// Once there is a deposit to measure, asks the mint how many confirmations
    /// it waits for.
    func depositSeen() async {
        guard let mintURL = quote?.mintURL else { return }
        await wallet.refreshOnchainConfirmations(mintURL: mintURL)
    }

    private func startWatching(_ quote: MintQuoteInfo) {
        watchTask?.cancel()
        watchTask = Task {
            for await update in wallet.watchMintQuote(quoteID: quote.id, confirmationOwner: .inFlow) {
                await show(update)
            }
        }
    }

    private func stopWatching() {
        watchTask?.cancel()
        watchTask = nil
        isIssuing = false
    }

    private func show(_ update: WatchedMintQuote) async {
        guard !Task.isCancelled, receipt == nil, quote?.id == update.quote.id else { return }
        if !update.isIssuing, let amount = receivedAmount(in: update.quote) {
            await showReceipt(for: update.quote, amount: amount)
            return
        }
        quote = update.quote
        isIssuing = update.isIssuing
        if !update.isIssuing { retryStatus = update.retryStatus }
        if let deposit = update.deposit { self.deposit = deposit }
    }

    /// What a quote's ecash adds to the wallet, once it is issued. A payment
    /// that still waits for its ecash is not received yet. A reusable offer
    /// counts only what was issued since its last receipt.
    private func receivedAmount(in quote: MintQuoteInfo) -> UInt64? {
        if quote.paymentMethod == .bolt12 {
            return offerIssuance.newlyIssuedAmount(quote.amountIssued)
        }
        return quote.hasSettledPayment ? quote.amountIssued : nil
    }

    /// Swap the request for its receipt, for ecash that has been issued.
    private func showReceipt(for quote: MintQuoteInfo, amount: UInt64) async {
        // The wallet may have attached this payment to its stored request right
        // before this, which redraws this screen unanimated. Every observed
        // change of the swap must sit inside one animation, or the QR face's
        // fast exit renders as a single-frame cut, so the swap first takes a
        // run-loop pass of its own.
        try? await pause(.milliseconds(1))
        guard !Task.isCancelled, receipt == nil else { return }
        expiryTimer?.invalidate()
        withAnimation(CashuMotion.reflow) {
            self.quote = quote
            retryStatus = MintQuoteRetryStatus()
            face = .received(ReceiveReceipt(
                amount: amount, unit: quote.unit, mintName: mintName(of: quote), method: quote.paymentMethod
            ))
            // Returning to a reusable QR starts a new watch with the same
            // issuance baseline, so the previous payment cannot replay success.
            stopWatching()
        }
        stopWatchingOldAddresses()
    }

    /// Done on the receipt of a reusable offer: the same offer, ready for its
    /// next payment.
    func returnToRequest() {
        if receipt != nil { face = .request }
    }

    /// Asks the mint again for ecash that was paid for and not issued. The
    /// watch shows what comes of it.
    func retryIssuing() {
        guard let quote, quote.mintableAmount > 0, !isIssuing else { return }
        // Shows at once, before the mint has answered the check that comes first.
        isIssuing = true
        Task {
            let result = await wallet.refreshPendingMintQuote(
                quoteId: quote.id, confirmationOwner: .inFlow, force: true
            )
            // Issued ecash is about to swap the request for its receipt, and
            // nothing may change before that does. A request that has taken this
            // one's place says for itself whether it is issuing.
            if result?.hasSettledPayment != true, self.quote?.id == quote.id { isIssuing = false }
        }
    }

    /// Friendly name of the quote's issuing mint. A quote remains bound to this
    /// mint even if the user changes the wallet's active mint later.
    func mintName(of quote: MintQuoteInfo) -> String? {
        guard let mintURL = quote.mintURL else { return nil }
        let name = wallet.mints.first { $0.url == mintURL }?.name ?? ""
        return name.isEmpty ? URL(string: mintURL)?.host ?? mintURL : name
    }

    // MARK: - Expiry

    private func startCountdown(to expiry: UInt64?) {
        stopCountdown()
        guard let expiry, expiry > 0 else { return }
        expiryTimeRemaining = Date(timeIntervalSince1970: Double(expiry)).timeIntervalSince(Date())
        guard expiryTimeRemaining > 0 else {
            isExpired = true
            return
        }
        expiryTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.countDown() }
        }
    }

    func countDown() {
        expiryTimeRemaining -= 1
        if expiryTimeRemaining <= 0 {
            isExpired = true
            expiryTimer?.invalidate()
        }
    }

    private func stopCountdown() {
        expiryTimer?.invalidate()
        expiryTimer = nil
        expiryTimeRemaining = 0
        isExpired = false
    }

    // MARK: - Addresses replaced by a new one

    /// Watches of the on-chain quotes replaced via "New address", by quote: a
    /// payment may already be racing toward the old address, so they go on for
    /// the life of the sheet (Android parity).
    @ObservationIgnored private var oldAddressTasks: [String: Task<Void, Never>] = [:]

    /// "New address" puts the replacement on screen; a payment already in
    /// flight to the old address still lands with the full success screen.
    /// Multiple presses accrue.
    private func watchOldAddress() {
        guard let quote, quote.paymentMethod == .onchain, quote.state != .issued,
              oldAddressTasks[quote.id] == nil else { return }
        oldAddressTasks[quote.id] = Task {
            for await update in wallet.watchMintQuote(quoteID: quote.id, confirmationOwner: .inFlow)
            where !update.isIssuing && update.quote.hasSettledPayment {
                await showReceipt(for: update.quote, amount: update.quote.amountIssued)
            }
        }
    }

    private func stopWatchingOldAddresses() {
        oldAddressTasks.values.forEach { $0.cancel() }
        oldAddressTasks = [:]
    }

    /// The screen closed: nothing here waits any longer.
    func close() {
        creationTask?.cancel()
        creationTask = nil
        isCreating = false
        expiryTimer?.invalidate()
        expiryTimer = nil
        stopWatching()
        stopWatchingOldAddresses()
    }
}
