import Foundation

// MARK: - Plan

/// One candidate rail's answer for a payment, in registration order.
struct RouteCandidate: Equatable {
    let railID: PaymentRailID
    let privacy: PaymentPrivacy
    let result: RailQuoteResult
}

/// How a payment will be made: every candidate rail's quote, the one
/// selected, and what the route row's source list offers. Built by `PaymentRouter.plan`;
/// the decision itself is `RoutePlan.decide`, pure so the shared vectors
/// (CI/fixtures/payment-routing-vectors.json) drive it directly.
/// See docs/product/onchain-wallet.md §7.
struct RoutePlan: Equatable {
    enum SwitchState: String, Equatable {
        /// Fewer than two privacies can take the payment: no dead control.
        case hidden
        case enabled
        /// Shown, not hidden: the selected rail pays and the other privacy can't.
        case disabled
    }

    enum Note: String, Equatable {
        case none
        /// Private preferred and no private rail can pay; privacy is never
        /// lowered automatically, so Send stays disabled.
        case keepPrivateCannotPay
        /// Standard preferred but can't pay; a private rail can and is selected.
        case fellBackToPrivate
        /// The switch is disabled because the other privacy can't pay.
        case otherSideCannotPay
        /// Candidates exist and none can pay.
        case nothingCanPay
    }

    let request: RailQuoteRequest
    /// The privacy this payment starts with (the remembered preference, or
    /// the flipped one).
    let preference: PaymentPrivacy
    /// Every candidate's answer, in registration order.
    let candidates: [RouteCandidate]
    let selectedIndex: Int?
    /// Send is enabled with the selected quote.
    let payable: Bool
    let switchState: SwitchState
    let note: Note

    var destination: PaymentDestination { request.destination }

    var selected: RouteCandidate? { selectedIndex.map { candidates[$0] } }

    /// The quote Send pays, when it can.
    var selectedQuote: RailQuote? { payable ? selected?.result.quote : nil }

    /// The selected rail was judged by its balance; its quote is still to come.
    var selectedIsEstimate: Bool { selected?.result.quote?.isEstimate == true }

    /// No rail can take this destination at all.
    var hasNoCandidates: Bool { candidates.isEmpty }

    var showsSwitch: Bool { switchState != .hidden }

    /// The switch's position: on while the selected rail is private.
    var isPrivate: Bool { (selected?.privacy ?? preference) == .private }

    /// Where a flip of the switch goes.
    var flippedPreference: PaymentPrivacy { isPrivate ? .standard : .private }

    /// The best answer from the privacy that isn't selected: what the
    /// disabled switch and the notes talk about.
    var otherSide: RouteCandidate? {
        guard let selected else { return nil }
        return Self.ordered(candidates.filter { $0.privacy != selected.privacy }).first
    }

    /// The candidate for `railID` with a new answer, the selection kept on
    /// `railID` (an option changed on that rail's own review: a fee speed,
    /// coins, a mint). Automatic moves happen only on a new plan.
    func replacing(_ railID: PaymentRailID, with result: RailQuoteResult, request: RailQuoteRequest) -> RoutePlan {
        let updated = candidates.map {
            $0.railID == railID ? RouteCandidate(railID: $0.railID, privacy: $0.privacy, result: result) : $0
        }
        return Self.decide(request: request, preference: preference, candidates: updated, pinnedRailID: railID)
    }

    /// The same quotes with another preference: what a flip shows at once,
    /// while fresh quotes are on their way.
    func withPreference(_ preference: PaymentPrivacy) -> RoutePlan {
        Self.decide(request: request, preference: preference, candidates: candidates)
    }

    // MARK: Decision

    /// §7 Plan steps 3–5. `candidates` are the available rails that can pay
    /// this destination, in registration order, with their quotes.
    /// `pinnedRailID` keeps the selection on one rail (see `replacing`).
    static func decide(
        request: RailQuoteRequest,
        preference: PaymentPrivacy,
        candidates: [RouteCandidate],
        pinnedRailID: PaymentRailID? = nil
    ) -> RoutePlan {
        func plan(_ selected: RouteCandidate?, _ switchState: SwitchState, _ note: Note) -> RoutePlan {
            let index = selected.flatMap { pick in candidates.firstIndex { $0.railID == pick.railID } }
            return RoutePlan(
                request: request,
                preference: preference,
                candidates: candidates,
                selectedIndex: index,
                // A balance estimate can't be paid as is.
                payable: selected?.result.quote.map { !$0.isEstimate } ?? false,
                switchState: switchState,
                note: note
            )
        }

        guard !candidates.isEmpty else { return plan(nil, .hidden, .none) }
        let ordered = ordered(candidates, preferring: preference)
        let privacies = Set(candidates.map(\.privacy))

        // One privacy (one candidate, or several of the same kind): nothing
        // to switch. The cheapest that can pay, else the first.
        guard privacies.count > 1 else {
            let selected = pinned(pinnedRailID, in: candidates)
                ?? ordered.first { $0.result.isAffordable }
                ?? ordered[0]
            return plan(selected, .hidden, selected.result.isAffordable ? .none : .nothingCanPay)
        }

        let anyAffordable = ordered.contains { $0.result.isAffordable }
        let selected: RouteCandidate
        var note: Note
        if let pinned = pinned(pinnedRailID, in: candidates) {
            selected = pinned
            if pinned.result.isAffordable {
                note = .none
            } else if !anyAffordable {
                note = .nothingCanPay
            } else {
                // Its own review says why; the switch moves to a rail that can.
                note = pinned.privacy == .private ? .keepPrivateCannotPay : .none
            }
        } else {
            let preferred = ordered.filter { $0.privacy == preference }
            if let affordable = preferred.first(where: { $0.result.isAffordable }) {
                selected = affordable
                note = .none
            } else if preference == .private {
                // Privacy is never lowered automatically.
                selected = preferred.first ?? ordered[0]
                note = anyAffordable ? .keepPrivateCannotPay : .nothingCanPay
            } else if let morePrivate = ordered.first(where: { $0.privacy == .private && $0.result.isAffordable }) {
                // Toward more privacy is automatic.
                selected = morePrivate
                note = .fellBackToPrivate
            } else if let other = ordered.first(where: { $0.result.isAffordable }) {
                selected = other
                note = .none
            } else {
                selected = preferred.first ?? ordered[0]
                note = .nothingCanPay
            }
        }

        let otherSideCanPay = candidates.contains { $0.privacy != selected.privacy && $0.result.isAffordable }
        let switchState: SwitchState = selected.result.isAffordable && !otherSideCanPay ? .disabled : .enabled
        if switchState == .disabled, note == .none { note = .otherSideCannotPay }
        return plan(selected, switchState, note)
    }

    private static func pinned(_ railID: PaymentRailID?, in candidates: [RouteCandidate]) -> RouteCandidate? {
        railID.flatMap { id in candidates.first { $0.railID == id } }
    }

    /// Preferred privacy first, then by total cost: priced quotes from
    /// cheapest, then short rails, then failed ones. Ties keep registration order.
    static func ordered(_ candidates: [RouteCandidate], preferring preference: PaymentPrivacy? = nil) -> [RouteCandidate] {
        func rank(_ result: RailQuoteResult) -> Int {
            switch result {
            case .quoted: return 0
            case .unaffordable: return 1
            case .failed: return 2
            }
        }
        return candidates.enumerated().sorted { lhs, rhs in
            let (l, r) = (lhs.element, rhs.element)
            if let preference, (l.privacy == preference) != (r.privacy == preference) {
                return l.privacy == preference
            }
            if rank(l.result) != rank(r.result) { return rank(l.result) < rank(r.result) }
            if let lq = l.result.quote, let rq = r.result.quote, lq.totalSat != rq.totalSat {
                return lq.totalSat < rq.totalSat
            }
            return lhs.offset < rhs.offset
        }.map(\.element)
    }
}

/// The amount step's view of a payment: which rail's balance it shows and
/// whether Continue can go on (§7 Amount step). No quotes: balances only.
struct AmountStepRoute: Equatable {
    /// The rail the amount step talks about; nil when no rail can pay.
    let selectedRailID: PaymentRailID?
    /// What the selected rail can spend.
    let spendableSat: UInt64
    /// Continue is blocked only when no candidate rail can afford the amount.
    let canContinue: Bool
}

// MARK: - Router

/// Decides how a payment is made. The screen only shows and runs the quote
/// it gets back (docs/product/onchain-wallet.md §7).
@MainActor
struct PaymentRouter {
    let rails: [any PaymentRail]

    /// Rails that can pay this destination now, in registration order.
    func capableRails(for destination: PaymentDestination) -> [any PaymentRail] {
        rails.filter { $0.isAvailable && $0.canPay(destination) }
    }

    /// §7 Plan step 1: the available rails that can pay, and can quote.
    func candidates(for destination: PaymentDestination) -> [any SendingRail] {
        capableRails(for: destination).compactMap { $0 as? any SendingRail }
    }

    private func sendingRail(_ id: PaymentRailID) -> (any SendingRail)? {
        rails.first { $0.id == id } as? any SendingRail
    }

    // MARK: Plan

    /// Quotes every candidate concurrently and picks one (§7 Plan).
    func plan(
        destination: PaymentDestination,
        amount: UInt64,
        preference: PaymentPrivacy,
        sendMaxRailID: PaymentRailID? = nil,
        options: RailQuoteOptions = RailQuoteOptions()
    ) async -> RoutePlan {
        let request = RailQuoteRequest(
            destination: destination,
            amountSat: amount,
            sendMaxRailID: sendMaxRailID,
            options: options
        )
        return await plan(request, preference: preference)
    }

    /// §7 step 2: a rail that would show the destination to a third party
    /// (the mint) is judged by its balance unless it's the only candidate or
    /// its privacy is the preferred one; whichever rail ends up selected is
    /// then asked for its real quote. Everyone else is quoted at once.
    func plan(_ request: RailQuoteRequest, preference: PaymentPrivacy) async -> RoutePlan {
        let rails = candidates(for: request.destination)
        let asked = rails.map { rail in
            !rail.revealsDestination || rails.count == 1 || rail.privacy == preference
        }
        let quoted = await Self.quoteConcurrently(
            zip(rails, asked).filter(\.1).map(\.0),
            request: request
        )
        var answers = quoted.makeIterator()
        var candidates = zip(rails, asked).map { rail, isAsked in
            RouteCandidate(
                railID: rail.id,
                privacy: rail.privacy,
                result: isAsked ? answers.next()! : Self.estimate(rail, request: request)
            )
        }
        var plan = RoutePlan.decide(request: request, preference: preference, candidates: candidates)
        // Ask the selected rail if it was only judged by its balance; its
        // real price decides. Each rail is asked at most once.
        var askedNow = Set(zip(rails, asked).filter(\.1).map { $0.0.id })
        while plan.selectedIsEstimate, let selected = plan.selected,
              !askedNow.contains(selected.railID), let rail = sendingRail(selected.railID) {
            askedNow.insert(selected.railID)
            let result = await rail.quote(request)
            candidates = candidates.map {
                $0.railID == selected.railID ? RouteCandidate(railID: $0.railID, privacy: $0.privacy, result: result) : $0
            }
            plan = RoutePlan.decide(request: request, preference: preference, candidates: candidates)
        }
        return plan
    }

    /// A rail judged by its balance: the amount fits (fee unknown) or not.
    private static func estimate(_ rail: any SendingRail, request: RailQuoteRequest) -> RailQuoteResult {
        let spendable = rail.spendableSat(for: request.destination, options: request.options)
        guard request.amountSat <= spendable else {
            return .unaffordable(availableSat: spendable, neededSat: request.amountSat)
        }
        return .quoted(RailQuote(
            railID: rail.id, privacy: rail.privacy, request: request,
            amountSat: request.amountSat, feeSat: 0, feeKind: .unknown, payload: .balanceEstimate
        ))
    }

    /// Prices the selected rail again with new options (its own review
    /// changed: a fee speed, coins, a mint) and keeps it selected.
    func requote(_ plan: RoutePlan, options: RailQuoteOptions) async -> RoutePlan {
        var request = plan.request
        request.options = options
        guard let selected = plan.selected, let rail = sendingRail(selected.railID) else {
            return await self.plan(request, preference: plan.preference)
        }
        let result = await rail.quote(request)
        return plan.replacing(selected.railID, with: result, request: request)
    }

    private static func quoteConcurrently(
        _ rails: [any SendingRail],
        request: RailQuoteRequest
    ) async -> [RailQuoteResult] {
        guard rails.count > 1 else {
            guard let rail = rails.first else { return [] }
            return [await rail.quote(request)]
        }
        // Rails live on the main actor but wait on the network, so these run
        // side by side. Each keeps its slot in registration order.
        return await withTaskGroup(of: (Int, RailQuoteResult).self) { group in
            for (index, rail) in rails.enumerated() {
                group.addTask { @MainActor in (index, await rail.quote(request)) }
            }
            var results = [RailQuoteResult](repeating: .failed(message: ""), count: rails.count)
            for await (index, result) in group { results[index] = result }
            return results
        }
    }

    // MARK: Amount step

    /// Which rail the amount step shows, from balances alone: the same
    /// decision as `plan`, with each candidate "affordable" when its
    /// spendable balance covers the amount.
    func amountStep(_ request: RailQuoteRequest, preference: PaymentPrivacy) -> AmountStepRoute {
        let rails = candidates(for: request.destination)
        guard !rails.isEmpty else {
            // No rail at all: the review says why ("No mint supports …").
            return AmountStepRoute(selectedRailID: nil, spendableSat: 0, canContinue: true)
        }
        let spendable = rails.map { $0.spendableSat(for: request.destination, options: request.options) }
        let candidates = zip(rails, spendable).map { rail, balance -> RouteCandidate in
            let affordable = request.amountSat == 0 || balance >= request.amountSat
            return RouteCandidate(
                railID: rail.id,
                privacy: rail.privacy,
                result: affordable
                    ? .quoted(RailQuote(
                        railID: rail.id, privacy: rail.privacy, request: request,
                        amountSat: request.amountSat, feeSat: 0, feeKind: .unknown,
                        payload: .balanceEstimate
                    ))
                    : .unaffordable(availableSat: balance, neededSat: request.amountSat)
            )
        }
        let plan = RoutePlan.decide(request: request, preference: preference, candidates: candidates)
        let index = plan.selectedIndex ?? 0
        return AmountStepRoute(
            selectedRailID: rails[index].id,
            spendableSat: spendable[index],
            canContinue: request.amountSat == 0 || candidates.contains { $0.result.isAffordable }
        )
    }

    /// Whether a rail of this privacy can take the destination now (the
    /// source list's rows before the first plan lands).
    func canPay(_ destination: PaymentDestination, privacy: PaymentPrivacy) -> Bool {
        capableRails(for: destination).contains { $0.privacy == privacy }
    }

    /// What the rails of one privacy can spend on this payment: the source
    /// list's "N available" and the note that points to the other source.
    func spendableSat(privacy: PaymentPrivacy, _ request: RailQuoteRequest) -> UInt64 {
        candidates(for: request.destination)
            .filter { $0.privacy == privacy }
            .map { $0.spendableSat(for: request.destination, options: request.options) }
            .max() ?? 0
    }

    /// The amount step's Max on one rail.
    func maxSendable(on railID: PaymentRailID, _ request: RailQuoteRequest) async -> RailMaxResult {
        guard let rail = sendingRail(railID) else { return .unavailable }
        return await rail.maxSendable(request)
    }

    // MARK: Pay

    /// Pays exactly the reviewed quote on the rail that gave it.
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult {
        guard let rail = sendingRail(quote.railID) else {
            let error = WalletError.networkError("This payment method is no longer available.")
            return .failed(RailPaymentFailure(error: error, message: error.walletMessage.text))
        }
        return try await rail.pay(quote)
    }

    /// Checks a payment whose outcome wasn't known.
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult {
        guard let rail = sendingRail(pending.railID) else { return .pending(pending) }
        return await rail.recheck(pending)
    }

    // MARK: Receive

    /// Which privacies this payment can take. Only sat payments to a Bitcoin
    /// address can ever choose; everything else has at most one rail.
    func privacyChoice(for destination: PaymentDestination) -> PrivacyChoice {
        Self.choice(from: Set(capableRails(for: destination).map(\.privacy)))
    }

    /// Which privacies a receive can take.
    func receivePrivacyChoice(for kind: ReceiveKind) -> PrivacyChoice {
        Self.choice(from: Set(rails.filter { $0.isAvailable && $0.canReceive(kind) }.map(\.privacy)))
    }

    nonisolated static func choice(from privacies: Set<PaymentPrivacy>) -> PrivacyChoice {
        switch privacies.count {
        case 0: return .unavailable
        case 1: return .fixed(privacies.first!)
        default: return .choosable
        }
    }
}

// MARK: - Session

/// The routed payment on screen: its plan, re-planned when the switch flips
/// and re-quoted when the selected rail's own options change. Send keeps one
/// per payment; it only ever goes through `PaymentRouter`.
@MainActor
final class RoutedPaymentSession: ObservableObject {
    /// The current plan; nil until the first one lands.
    @Published private(set) var plan: RoutePlan?
    /// A plan or quote is on its way. While it is, the shown plan may be a
    /// stand-in (a flip shows the old quotes at once) and Send waits.
    @Published private(set) var isPlanning = false
    /// The options every quote is asked with; the review's choices.
    @Published private(set) var options = RailQuoteOptions()

    private var task: Task<Void, Never>?
    private var generation = 0

    /// Plans from scratch.
    func start(router: PaymentRouter, request: RailQuoteRequest, preference: PaymentPrivacy) {
        var request = request
        request.options = merged(request.options)
        options = request.options
        plan = nil
        run { await router.plan(request, preference: preference) }
    }

    /// Another privacy is preferred for this payment.
    /// The old quotes show at once; fresh ones follow.
    func flip(router: PaymentRouter, to preference: PaymentPrivacy) {
        choose(router: router, preference: preference)
    }

    /// A source was picked in the source list: its privacy is preferred for
    /// this payment and, for a Spending source, its mint pays. The plan is
    /// made again; the old quotes show at once (pending) while fresh ones
    /// come. The remembered preference is the screen's to save on commit.
    func choose(router: PaymentRouter, preference: PaymentPrivacy, mintURL: String? = nil) {
        guard let current = plan else { return }
        var next = options
        if let mintURL { next.mintURL = mintURL }
        options = next
        var request = current.request
        request.options = next
        plan = current.withPreference(preference)
        run { await router.plan(request, preference: preference) }
    }

    /// The selected rail's own review changed an option (a fee speed, coins,
    /// a mint): price that rail again, keeping it selected.
    func update(router: PaymentRouter, _ change: (inout RailQuoteOptions) -> Void) {
        var next = options
        change(&next)
        options = next
        guard let current = plan else { return }
        run { await router.requote(current, options: next) }
    }

    /// Prices the selected rail again as it stands (Retry, Try Again).
    func requote(router: PaymentRouter) {
        guard let current = plan else { return }
        let options = options
        if current.selected == nil {
            var request = current.request
            request.options = options
            plan = nil
            run { await router.plan(request, preference: current.preference) }
            return
        }
        run { await router.requote(current, options: options) }
    }

    func cancel() {
        generation += 1
        task?.cancel()
        task = nil
        isPlanning = false
    }

    /// Forgets the plan; the review's choices stay (back to the amount step).
    func clearPlan() {
        cancel()
        plan = nil
    }

    /// A new destination: everything goes.
    func reset() {
        clearPlan()
        options = RailQuoteOptions()
    }

    /// A screen-supplied mint stays; the review's own choices win otherwise.
    private func merged(_ incoming: RailQuoteOptions) -> RailQuoteOptions {
        var merged = options
        merged.mintURL = incoming.mintURL
        return merged
    }

    private func run(_ work: @escaping @MainActor () async -> RoutePlan) {
        task?.cancel()
        generation += 1
        let current = generation
        isPlanning = true
        task = Task { @MainActor [weak self] in
            let next = await work()
            guard let self, !Task.isCancelled, self.generation == current else { return }
            self.plan = next
            self.isPlanning = false
            self.task = nil
        }
    }
}
