import SwiftUI

/// The wallet calls a mint transfer makes. `WalletManager` in the app, a fake
/// in tests.
@MainActor
protocol MintTransferFlowWallet: AnyObject {
    var mints: [MintInfo] { get }
    var activeMint: MintInfo? { get }
    func prepareMintTransfer(
        from sourceMintURL: String,
        to destinationMintURL: String,
        amount: UInt64
    ) async throws -> MintTransferPlan
    func prepareMaxMintTransfer(
        from sourceMintURL: String,
        to destinationMintURL: String
    ) async throws -> MintTransferPlan
    func executeMintTransfer(
        _ plan: MintTransferPlan,
        onStage: (MintTransferStage) -> Void
    ) async throws -> MintTransferOutcome
    func discardMintTransferPlan(_ plan: MintTransferPlan) async
}

extension WalletManager: MintTransferFlowWallet {}

/// Why a transfer has no quote, or did not go through (Android
/// `MintTransferFailure`).
struct MintTransferFailure: Equatable {
    let message: String
    var detail: String? = nil
    /// Fixed by a smaller amount, never by asking again.
    var isShortfall = false
    /// Trying again cannot change it.
    var isTerminal = false
    /// Nothing was spent and the user only needs to look again.
    var isCaution = false
}

/// A transfer between two held mints, from the first digit to the receipt: the
/// route, the amount, the quotes and the payment (Android `MintTransferFlow`).
///
/// A transfer that has begun runs on when the screen closes. Quotes are only
/// asked for on the screen's behalf, so `abandonQuotes` stops those.
@MainActor
@Observable
final class MintTransferFlow {
    enum Step: Equatable {
        case entry
        case review
        case transferring
        case done(MintTransferOutcome)
        case failed(MintTransferFailure)
    }

    private struct FeeShortfall: Equatable {
        let mintURL: String
        let balance: UInt64
    }

    static let requotedNotice = "The fee was updated. Check it and transfer again."
    private static let feeShortfallText = "too little to cover the fee"

    private(set) var step: Step = .entry
    private(set) var route: MintTransferRoute?
    /// The keypad's text, in the display it was last typed or shown in. Read
    /// `amount` for the amount.
    var typedAmount = AmountEntry()

    /// The quote pair a Max tap produced. While it is held the amount field
    /// shows its amount, and review reuses it rather than quoting again.
    private(set) var maxPlan: MintTransferPlan?
    private(set) var isFindingMax = false
    @ObservationIgnored private var maxTask: Task<Void, Never>?
    /// Identifies the latest Max request, so a superseded one that returns late
    /// cannot clear the spinner of the one that replaced it.
    @ObservationIgnored private var maxRequest = 0
    private(set) var entryNotice: AmountNote?
    /// A source Max found too small to pay any fee, at the balance it held
    /// then. It stays said on that mint's line until its balance changes.
    private var feeShortfall: FeeShortfall?

    private(set) var plan: MintTransferPlan?
    /// A plan whose quotes lapsed on the review screen, held on screen while
    /// its replacement is quoted: the amount and mints stay put and only the
    /// fee and total wait. Its quotes are already discarded; it is never sent.
    private(set) var lapsedPlan: MintTransferPlan?
    private(set) var reviewFailure: MintTransferFailure?
    @ObservationIgnored private var quoteTask: Task<Void, Never>?
    /// The quotes lapsed on the review screen and were replaced, so the fee
    /// on screen is not the one the user last read.
    private(set) var requoted = false

    /// The leg in flight while the transfer runs.
    private(set) var stage: MintTransferStage?

    @ObservationIgnored private let wallet: any MintTransferFlowWallet
    @ObservationIgnored private let display: @MainActor () -> AmountDisplayContext

    init(
        wallet: any MintTransferFlowWallet,
        display: @escaping @MainActor () -> AmountDisplayContext = {
            AmountDisplayContext(settings: .shared, price: .shared)
        }
    ) {
        self.wallet = wallet
        self.display = display
    }

    // MARK: - Mints

    var sourceMint: MintInfo? { route.flatMap { mint($0.sourceMintURL) } }
    var destinationMint: MintInfo? { route.flatMap { mint($0.destinationMintURL) } }

    /// Read live so balances follow the wallet while the sheet is up.
    func mint(_ url: String) -> MintInfo? {
        let identity = MintURLIdentity.normalized(url)
        return wallet.mints.first { MintURLIdentity.normalized($0.url) == identity }
    }

    /// The route the screen opens on, once the wallet holds two mints.
    func openRoute(from openedFromMintURL: String?) {
        guard route == nil else { return }
        route = MintTransferRoute.initial(
            mints: wallet.mints,
            activeMintURL: wallet.activeMint?.url,
            openedFromMintURL: openedFromMintURL
        )
    }

    /// With only two mints there is nothing to pick: the arrow is the control.
    var canChooseMint: Bool { wallet.mints.count > 2 }

    var canSwap: Bool {
        guard let sourceMint, let destinationMint else { return false }
        return MintTransferEligibility.eligible(source: destinationMint, destination: sourceMint)
    }

    // MARK: - Amount

    /// The typed amount at the current price. Only sats move between mints.
    var amount: AmountEntry {
        typedAmount.reexpressed(display: display(), amount: maxPlan?.amount)
    }

    /// A Max amount is the quote's, exactly. Fiat entry is too coarse to carry
    /// it through the keypad string.
    var amountSats: UInt64 { maxPlan?.amount ?? amount.baseUnits }

    var entryState: MintTransferEntry {
        guard let sourceMint, let destinationMint else { return .empty }
        return MintTransferEntry.validation(amount: amountSats, source: sourceMint, destination: destinationMint)
    }

    var isWholeBalance: Bool {
        guard entryState == .ready, maxPlan == nil, sourceProblem == nil, let sourceMint else { return false }
        return amountSats == sourceMint.balance
    }

    /// A problem with a mint is said on that mint's line in the route; the
    /// notice under the amount is kept for the amount.
    var sourceProblem: String? {
        if entryState == .blocked(.sourceCannotSend) { return "can't send over Lightning" }
        guard let sourceMint, let feeShortfall,
              MintURLIdentity.normalized(feeShortfall.mintURL) == MintURLIdentity.normalized(sourceMint.url),
              feeShortfall.balance == sourceMint.balance
        else { return nil }
        return Self.feeShortfallText
    }

    var destinationProblem: String? {
        entryState == .blocked(.destinationCannotReceive) ? "can't receive over Lightning" : nil
    }

    // MARK: - Entry actions

    /// A keystroke. After Max it means the amount is no longer the quoted
    /// maximum.
    func type(_ entry: AmountEntry) {
        typedAmount = entry
        dropMaxPlan()
        entryNotice = nil
    }

    func swap() {
        guard let route else { return }
        HapticFeedback.selection()
        changeRoute(to: route.swapped)
        if let sourceMint, let destinationMint {
            AccessibilityNotification.Announcement(
                "From \(sourceMint.name) to \(destinationMint.name)"
            ).post()
        }
    }

    func choose(_ mintURL: String, as direction: MintSelectorDirection) {
        guard let route else { return }
        changeRoute(to: route.choosing(mintURL, as: direction))
    }

    /// Moving either end invalidates a Max quote, which was sized for the old
    /// pair. A typed amount means the same thing on any pair and is kept.
    private func changeRoute(to newRoute: MintTransferRoute) {
        guard newRoute != route else { return }
        maxTask?.cancel()
        maxRequest += 1
        isFindingMax = false
        if maxPlan != nil {
            dropMaxPlan()
            typedAmount.raw = ""
        }
        entryNotice = nil
        // The route's slots morph to their new mints themselves.
        route = newRoute
    }

    private func dropMaxPlan() {
        guard let abandoned = maxPlan else { return }
        maxPlan = nil
        discard(abandoned)
    }

    /// Quotes that were never executed exist at both mints; the wallet is told
    /// to forget them. A discard does not touch a committed plan.
    private func discard(_ abandoned: MintTransferPlan) {
        Task { await wallet.discardMintTransferPlan(abandoned) }
    }

    @discardableResult
    func useMax(reduceMotion: Bool) -> Task<Void, Never>? {
        guard let route, !isFindingMax else { return nil }
        HapticFeedback.impact(.light)
        dropMaxPlan()
        entryNotice = nil
        isFindingMax = true
        maxRequest += 1
        let request = maxRequest
        let task = Task {
            defer { if maxRequest == request { isFindingMax = false } }
            do {
                let quoted = try await wallet.prepareMaxMintTransfer(
                    from: route.sourceMintURL,
                    to: route.destinationMintURL
                )
                // The native quote cannot be cancelled. If the mints changed
                // or the sheet closed while it ran, the result is not wanted.
                guard !Task.isCancelled, self.route == route else {
                    await wallet.discardMintTransferPlan(quoted)
                    return
                }
                // Max then reads "Using Max" until the amount changes, which
                // says why it came out under the balance.
                maxPlan = quoted
                typedAmount = amount.filled(quoted.amount)
            } catch is CancellationError {
                return
            } catch MintTransferError.nothingToTransfer {
                guard !Task.isCancelled, let source = mint(route.sourceMintURL) else { return }
                // The fee alone outweighs this mint's balance: a fact about the
                // mint, said on its line, where the balance stops offering a
                // maximum.
                withAnimation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip) {
                    feeShortfall = FeeShortfall(mintURL: source.url, balance: source.balance)
                }
                HapticFeedback.notification(.warning)
                AccessibilityNotification.Announcement(
                    "\(source.name): \(Self.feeShortfallText)"
                ).post()
            } catch {
                guard !Task.isCancelled else { return }
                let message = error.walletMessage
                // The note under the amount holds one line: what broke. Tapping
                // Max again is the retry, so the advice goes unsaid (VoiceOver
                // still hears it).
                entryNotice = AmountNote(text: message.headline, severity: message.severity, spoken: message.text)
            }
        }
        maxTask = task
        return task
    }

    // MARK: - Review

    @discardableResult
    func review() -> Task<Void, Never>? {
        guard entryState == .ready, let route else { return nil }
        // A step within the sheet, as Send's amount → confirm.
        HapticFeedback.selection()
        // A review opened from the amount is a fresh quote, never a re-quote:
        // a Continue inside Back's fade finds the last review's notice still
        // set, since Back clears it only once that face has gone.
        if let maxPlan, !maxPlan.isExpired() {
            // Already quoted: nothing to wait for.
            withAnimation(CashuMotion.reflow) {
                reviewFailure = nil
                requoted = false
                plan = maxPlan
                step = .review
            }
            return nil
        }
        // Read before the Max quote is dropped: the amount is its amount.
        let amount = amountSats
        return withAnimation(CashuMotion.reflow) {
            reviewFailure = nil
            requoted = false
            dropMaxPlan()
            plan = nil
            step = .review
            return requestQuote(route: route, amount: amount)
        }
    }

    /// Quotes `amount` on `route`. Passing `lapsed` keeps that plan's amount
    /// and mints on screen while the new quote is fetched; without it the
    /// hero spinner owns the wait.
    private func requestQuote(
        route: MintTransferRoute,
        amount: UInt64,
        replacing lapsed: MintTransferPlan? = nil
    ) -> Task<Void, Never> {
        quoteTask?.cancel()
        plan = nil
        lapsedPlan = lapsed
        reviewFailure = nil
        let task = Task {
            do {
                let quoted = try await wallet.prepareMintTransfer(
                    from: route.sourceMintURL,
                    to: route.destinationMintURL,
                    amount: amount
                )
                guard !Task.isCancelled, step == .review else {
                    await wallet.discardMintTransferPlan(quoted)
                    return
                }
                plan = quoted
                lapsedPlan = nil
                if requoted {
                    HapticFeedback.notification(.warning)
                    AccessibilityNotification.Announcement(Self.requotedNotice).post()
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                requoted = false
                lapsedPlan = nil
                reviewFailure = quoteFailure(for: error)
            }
        }
        quoteTask = task
        return task
    }

    private func quoteFailure(for error: Error) -> MintTransferFailure {
        if case MintTransferError.insufficientBalance(let required, let available) = error {
            return MintTransferFailure(
                message: "Not enough balance.",
                detail: "This mint holds \(formatSats(available)); the transfer reserves up to \(formatSats(required)).",
                isShortfall: true
            )
        }
        return MintTransferFailure(
            message: error.userFacingWalletMessage,
            isShortfall: error.isInsufficientBalanceError
        )
    }

    private func formatSats(_ sats: UInt64) -> String {
        AmountFormatter.sats(sats, useBitcoinSymbol: display().useBitcoinSymbol)
    }

    func backToEntry() {
        HapticFeedback.selection()
        quoteTask?.cancel()
        // A Max quote stays held so Continue is instant again; a typed one is
        // specific to this visit.
        if let plan, plan.id != maxPlan?.id { discard(plan) }
        // The review fades out as it was and is cleared once it has gone, so
        // it shows no spinner on the way out.
        withAnimation(CashuMotion.reflow) {
            step = .entry
        } completion: { [self] in
            reviewHasGone()
        }
    }

    /// Clears the review that has faded out. A Continue in the meantime has
    /// already set up the next one, so it is left alone then.
    func reviewHasGone() {
        guard step == .entry else { return }
        plan = nil
        lapsedPlan = nil
        reviewFailure = nil
        requoted = false
    }

    @discardableResult
    func retryQuote() -> Task<Void, Never>? {
        guard let route else { return nil }
        HapticFeedback.selection()
        return requestQuote(route: route, amount: amountSats)
    }

    // MARK: - Transfer

    @discardableResult
    func transfer() -> Task<Void, Never>? {
        // A second tap can arrive before the review face has gone inert.
        // Running the same plan twice made the second run fail while the
        // first was still moving the money, so only the review commits.
        guard step == .review, let plan, let route else { return nil }
        guard !plan.isExpired() else {
            // The quotes lapsed while the review was open. Quote again and
            // show the fee that now applies instead of failing the commit,
            // and say so: the button did not simply fail to respond.
            if maxPlan?.id == plan.id { maxPlan = nil }
            discard(plan)
            requoted = true
            // The review stays as it is, its fee and total waiting, rather
            // than blinking back to the spinner.
            return requestQuote(route: route, amount: plan.amount, replacing: plan)
        }
        HapticFeedback.impact(.medium)
        withAnimation(CashuMotion.reflow) {
            // The plan is spent whatever happens next.
            if maxPlan?.id == plan.id { maxPlan = nil }
            requoted = false
            stage = nil
            step = .transferring
        }
        return Task {
            do {
                let outcome = try await wallet.executeMintTransfer(plan) { leg in
                    // Reported from the engine's executor.
                    Task { @MainActor in self.stage = leg }
                }
                // The outcome changes the rows (Total leaves, the fee paid
                // replaces the reserve), so it lands with the step, as Send's
                // `step = .sent` does.
                withAnimation(CashuMotion.reflow) { step = .done(outcome) }
            } catch {
                let message = error.walletMessage
                withAnimation(CashuMotion.reflow) {
                    step = .failed(MintTransferFailure(
                        message: message.text,
                        isTerminal: message.recoverability == .terminal,
                        isCaution: message.severity == .caution
                    ))
                }
            }
        }
    }

    /// The failed plan's quotes are gone or spoken for, so trying again means
    /// quoting again. A typed amount can be re-quoted as it stands; a maximum
    /// has to be found afresh.
    @discardableResult
    func retryTransfer() -> Task<Void, Never>? {
        guard let failed = plan, let route else { return nil }
        return withAnimation(CashuMotion.reflow) {
            plan = nil
            if failed.mode == .max {
                typedAmount.raw = ""
                step = .entry
                return nil
            } else {
                step = .review
                return requestQuote(route: route, amount: failed.amount)
            }
        }
    }

    // MARK: - Leaving

    /// The screen closed: the wallet forgets every quote that was not executed.
    func abandonQuotes() {
        maxTask?.cancel()
        quoteTask?.cancel()
        let abandoned = [plan, maxPlan].compactMap { $0 }
        guard !abandoned.isEmpty else { return }
        Task {
            for plan in abandoned {
                await wallet.discardMintTransferPlan(plan)
            }
        }
    }
}
