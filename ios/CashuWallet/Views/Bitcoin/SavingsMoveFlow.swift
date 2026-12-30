import SwiftUI

/// One move between Savings and Spending, from the first digit to the status
/// screen (onchain-wallet.md §10, Android `SavingsMoveFlow`): the amount and
/// Max, the mint it goes through, the reviewed price, and the move itself.
/// The money is moved by `SavingsMoveService`; a move that has begun runs on
/// when the screen closes.
@MainActor
@Observable
final class SavingsMoveFlow {
    enum Step: Equatable {
        case entry
        case review
        /// The move runs, then reports (`outcome`).
        case status
    }

    let direction: SavingsMoveDirection
    private(set) var step: Step = .entry
    /// The keypad's text. Read `amount` for the amount.
    var typedAmount = AmountEntry()
    private(set) var mintURL: String?
    private(set) var options = RailQuoteOptions()
    /// Max filled the amount: the review moves everything the source can.
    private(set) var maxAmount: UInt64?
    private(set) var isFindingMax = false
    private(set) var entryNotice: AmountNote?

    private(set) var plan: SavingsMovePlan?
    private(set) var isPlanning = false
    private(set) var planFailure: SavingsMoveFailure?
    private(set) var isMoving = false
    private(set) var outcome: SavingsMoveOutcome?

    @ObservationIgnored let service: SavingsMoveService
    @ObservationIgnored private let display: @MainActor () -> AmountDisplayContext
    @ObservationIgnored private var maxTask: Task<Void, Never>?
    @ObservationIgnored private var planTask: Task<Void, Never>?
    @ObservationIgnored private var planRequest = 0

    init(
        direction: SavingsMoveDirection,
        service: SavingsMoveService,
        display: @escaping @MainActor () -> AmountDisplayContext = {
            AmountDisplayContext(settings: .shared, price: .shared)
        }
    ) {
        self.direction = direction
        self.service = service
        self.display = display
    }

    // MARK: - Mint

    /// Picks the mint the move starts with.
    func open() {
        guard mintURL == nil else { return }
        mintURL = service.defaultMint(for: direction)?.url
    }

    var mint: MintInfo? { mintURL.flatMap(service.mint) }

    var eligibleMints: [MintInfo] { service.mints(for: direction) }

    var canChooseMint: Bool { eligibleMints.count > 1 }

    /// Another mint for this move. A Max is sized for one source, so the
    /// amount stays and is priced again.
    func chooseMint(_ url: String) {
        guard !SavingsMoveService.sameMint(url, mintURL ?? "") else { return }
        mintURL = url
        if maxAmount != nil, direction == .toSavings {
            // The new mint's ecash is another balance: its own Max.
            maxAmount = nil
        }
        if step == .review { requestPlan() }
    }

    // MARK: - Amount

    var amount: AmountEntry {
        typedAmount.reexpressed(display: display(), amount: maxAmount)
    }

    /// A Max amount is the source's, exactly; fiat entry is too coarse to
    /// carry it through the keypad's text.
    var amountSats: UInt64 { maxAmount ?? amount.baseUnits }

    /// What the source can spend: Savings, or the chosen mint's ecash.
    var availableSat: UInt64 { service.availableSat(direction, mintURL: mintURL) }

    var exceedsAvailable: Bool { amountSats > availableSat }

    var canContinue: Bool {
        amountSats > 0 && !exceedsAvailable && !isFindingMax && mintURL != nil
    }

    /// "Not enough in Savings. N sat available", as Send says it (§5).
    var amountNote: AmountNote? {
        if exceedsAvailable {
            return AmountNote(text: PaymentSourceCopy.notEnoughIn(direction.source, availableSat: availableSat), severity: .caution)
        }
        return entryNotice
    }

    func type(_ entry: AmountEntry) {
        typedAmount = entry
        maxAmount = nil
        entryNotice = nil
    }

    @discardableResult
    func useMax() -> Task<Void, Never>? {
        guard let mintURL, !isFindingMax else { return nil }
        HapticFeedback.impact(.light)
        entryNotice = nil
        isFindingMax = true
        maxTask?.cancel()
        let task = Task {
            defer { isFindingMax = false }
            let result = await service.maxAmount(direction, mintURL: mintURL, options: options)
            guard !Task.isCancelled, self.mintURL == mintURL else { return }
            switch result {
            case .amount(let amount, _):
                maxAmount = amount
                typedAmount = self.amount.filled(amount)
            case .unaffordable(let message):
                entryNotice = AmountNote(text: message, severity: .caution)
            case .failed(let failure):
                entryNotice = AmountNote(text: failure.message, severity: failure.severity)
            case .unavailable:
                break
            }
        }
        maxTask = task
        return task
    }

    // MARK: - Review

    @discardableResult
    func continueToReview() -> Task<Void, Never>? {
        guard canContinue else { return nil }
        HapticFeedback.selection()
        withAnimation(CashuMotion.reflow) {
            plan = nil
            planFailure = nil
            step = .review
        }
        return requestPlan()
    }

    func backToEntry() {
        planTask?.cancel()
        planRequest += 1
        isPlanning = false
        withAnimation(CashuMotion.reflow) {
            step = .entry
            planFailure = nil
        }
    }

    /// A choice on the review (speed, a custom rate, coins, the mint's
    /// speed) prices the move again.
    func updateOptions(_ change: (inout RailQuoteOptions) -> Void) {
        var next = options
        change(&next)
        guard next != options else { return }
        options = next
        if step == .review { requestPlan() }
    }

    @discardableResult
    func requestPlan() -> Task<Void, Never>? {
        guard let mintURL else { return nil }
        planTask?.cancel()
        planRequest += 1
        let request = planRequest
        let amount = amountSats
        let sendMax = maxAmount != nil
        let options = options
        isPlanning = true
        planFailure = nil
        let task = Task {
            do {
                let next = try await service.plan(
                    direction, amountSat: amount, sendMax: sendMax, mintURL: mintURL, options: options
                )
                guard request == planRequest else { return }
                plan = next
            } catch is CancellationError {
                return
            } catch {
                guard request == planRequest else { return }
                plan = nil
                planFailure = (error as? SavingsMoveFailure)
                    ?? SavingsMoveFailure(message: SavingsMoveService.message(for: error))
            }
            if request == planRequest { isPlanning = false }
        }
        planTask = task
        return task
    }

    /// The amount the review moves: the priced one, else the typed one.
    var reviewAmount: UInt64 { plan?.quote?.amountSat ?? amountSats }

    /// The mint's limits, said on the review's note line.
    var limitProblem: String? {
        service.limits(direction, mintURL: mintURL).problem(for: reviewAmount) {
            AmountFormatter.sats($0, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol)
        }
    }

    var canMove: Bool {
        step == .review && plan?.quote != nil && !isPlanning && limitProblem == nil && !isMoving
    }

    // MARK: - Move

    @discardableResult
    func move() -> Task<Void, Never>? {
        guard canMove, let plan else { return nil }
        HapticFeedback.impact(.medium)
        withAnimation(CashuMotion.reflow) {
            isMoving = true
            outcome = nil
            step = .status
        }
        // Not tied to the screen: a move that has begun runs to its end.
        return Task {
            let result = await service.move(plan)
            withAnimation(CashuMotion.reflow) {
                outcome = result
                isMoving = false
            }
            switch result {
            case .moving: HapticFeedback.notification(.success)
            case .checking, .failed: HapticFeedback.notification(.warning)
            }
        }
    }

    /// Checks a Savings payment whose broadcast had no answer.
    @discardableResult
    func checkAgain() -> Task<Void, Never>? {
        guard case .checking(let recordID, _)? = outcome, !isMoving else { return nil }
        isMoving = true
        return Task {
            let result = await service.checkAgain(recordID: recordID)
            withAnimation(CashuMotion.reflow) {
                outcome = result
                isMoving = false
            }
        }
    }

    /// Try Again after a move that sent nothing: back to the review, priced
    /// again.
    func retry() {
        withAnimation(CashuMotion.reflow) {
            outcome = nil
            plan = nil
            step = .review
        }
        requestPlan()
    }

    /// The move's record, once it has one.
    var recordID: String? {
        switch outcome {
        case .moving(let id)?, .checking(let id, _)?: return id
        case .failed?, nil: return nil
        }
    }

    func abandon() {
        maxTask?.cancel()
        planTask?.cancel()
    }
}
