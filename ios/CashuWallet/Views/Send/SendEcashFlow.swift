import SwiftUI

/// The wallet calls sending ecash makes. `WalletManager` in the app, a fake in
/// tests.
@MainActor
protocol SendEcashFlowWallet: AnyObject {
    var mints: [MintInfo] { get }
    var activeMint: MintInfo? { get }
    var balancesByUnit: [String: UInt64] { get }
    func unitBalance(mintURL: String, unit: String) async -> UInt64?
    func sendTokens(
        amount: UInt64,
        memo: String?,
        p2pkPubkey: String?,
        mintUrl: String?,
        unit: String
    ) async throws -> SendTokenResult
    func checkSentTokenClaim(token: String, mintUrl: String, unit: String) async throws -> Bool
}

extension WalletManager: SendEcashFlowWallet {
    func sendTokens(
        amount: UInt64,
        memo: String?,
        p2pkPubkey: String?,
        mintUrl: String?,
        unit: String
    ) async throws -> SendTokenResult {
        try await sendTokens(
            amount: amount, memo: memo, p2pkPubkey: p2pkPubkey, mintUrl: mintUrl, unit: unit, contactless: nil
        )
    }
}

/// Why no token was created (Android `SendEcashFailure`).
struct SendEcashFailure {
    let message: String
    /// Ecash that left the wallet earlier has to be settled first.
    var recovery: PendingSendRecovery? = nil
}

/// A token this flow created. Its unit and amount are the ones it was created
/// with, so its screen reads right even if the live selection later changes.
struct SentEcash: Equatable {
    let token: String
    let fee: UInt64
    let mintURL: String
    let unit: String
    let amount: UInt64
}

/// Ecash as a token to hand over, from the first digit until it is claimed: the
/// mint, unit and amount, the key it is locked to, creating it, and watching
/// for the claim (Android `SendEcashFlow`).
///
/// A send that has begun runs on when the screen closes. Watching for the claim
/// is for the screen, which stops it on the way out.
@MainActor
@Observable
final class SendEcashFlow {
    enum Step {
        case input
        /// The token is out and not claimed yet.
        case generated(SentEcash)
        case claimed(SentEcash)
        case failed(SendEcashFailure)

        /// The token on screen, claimed or not.
        var sentEcash: SentEcash? {
            switch self {
            case .generated(let sent), .claimed(let sent): sent
            case .input, .failed: nil
            }
        }

        var isClaimed: Bool {
            if case .claimed = self { return true }
            return false
        }
    }

    private(set) var step: Step = .input
    /// Ecash is being created or reclaimed: the screen must stay.
    private(set) var isSending = false
    /// Why the entered send cannot start, said under the amount.
    private(set) var inputError: String?

    /// The keypad's text, in the unit and display it was last typed or shown
    /// in. Read `amount` for the amount.
    var typedAmount = AmountEntry()
    private var selectedMint: MintInfo?
    /// The user's explicit unit choice for this flow. Nil uses the mint's.
    private var selectedUnit: String?
    /// The active non-sat unit's balance, loaded on demand. Sat uses the cached
    /// mint balance instead.
    private var unitBalance: UInt64?

    private(set) var isLocked = false
    private var lockInput = ""

    private(set) var isCheckingClaim = false
    private(set) var claimCheckResult: PendingTokenClaimCheckResult?
    @ObservationIgnored private var claimTask: Task<Void, Never>?

    @ObservationIgnored private let wallet: any SendEcashFlowWallet
    @ObservationIgnored private let display: @MainActor () -> AmountDisplayContext
    @ObservationIgnored private let pause: (Duration) async throws -> Void

    init(
        wallet: any SendEcashFlowWallet,
        display: @escaping @MainActor () -> AmountDisplayContext = {
            AmountDisplayContext(settings: .shared, price: .shared)
        },
        pause: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        self.wallet = wallet
        self.display = display
        self.pause = pause
    }

    // MARK: - Amount

    /// The typed amount in the active unit, at the current price.
    var amount: AmountEntry {
        typedAmount.reexpressed(unit: unit, display: display())
    }

    /// Satoshis typed. Zero outside sat mode (a non-sat amount has no sat
    /// value) — this keeps `mint`'s balance-minimum from filtering on a garbage
    /// value while the keypad holds a eur/usd amount.
    var amountSats: UInt64 { isSatUnit ? amount.baseUnits : 0 }

    // MARK: - Active unit

    /// The mint whose supported units drive the selector. Uses no sat-minimum,
    /// so resolving the active unit never (recursively) depends on the entered
    /// amount. Equals `mint` whenever a mint is explicitly chosen or the unit is
    /// non-sat.
    var unitContextMint: MintInfo? {
        resolvedSelectedMint ?? recommendedMint(minimumAmount: nil)
    }

    /// The unit this send is denominated in — the user's pick when the mint
    /// supports it, otherwise a unit the wallet can actually spend. Auto-resets
    /// when the mint changes to one lacking the selected unit.
    var unit: String {
        guard let mint = unitContextMint else { return "sat" }
        if let selectedUnit, mint.units.contains(selectedUnit) {
            return selectedUnit
        }
        return defaultSpendableUnit(for: mint)
    }

    /// The unit to default to when the user hasn't chosen one: the mint's
    /// preferred unit while it holds a balance, otherwise the first supported
    /// unit the wallet can spend — so a USD-only wallet lands on USD instead of
    /// an empty sat form.
    private func defaultSpendableUnit(for mint: MintInfo) -> String {
        let preferred = mint.defaultUnit
        if unitHasSpendableBalance(preferred, mint: mint) { return preferred }
        return mint.units.first { unitHasSpendableBalance($0, mint: mint) } ?? preferred
    }

    /// Whether `unit` currently holds a spendable balance. Sat reads the cached
    /// per-mint balance; other units use the wallet-wide per-unit totals (the
    /// same source as the home hero) since non-sat per-mint balances load async.
    private func unitHasSpendableBalance(_ unit: String, mint: MintInfo) -> Bool {
        if unit.lowercased() == "sat" { return mint.balance > 0 }
        return (wallet.balancesByUnit[unit] ?? 0) > 0
    }

    /// Which balance pays: the mint's own, or a unit account's.
    private var isSatUnit: Bool { unit.lowercased() == "sat" }

    /// The active unit's spendable balance: sat from the cached mint balance,
    /// other units from the async-loaded one.
    var balance: UInt64 { isSatUnit ? (mint?.balance ?? 0) : (unitBalance ?? 0) }

    var isBalanceLoading: Bool { !isSatUnit && unitBalance == nil }

    /// The balance is loaded again whenever the (mint, unit) pair changes.
    var unitBalanceKey: String { "\(mint?.url ?? "")|\(unit)" }

    func selectUnit(_ unit: String) {
        let previousUnit = self.unit
        selectedUnit = unit
        // Selecting the current unit does not restart the balance task. Keep
        // its loaded balance and amount instead of leaving Send disabled.
        guard unit != previousUnit else { return }
        // The typed amount clears itself with the unit; its balance is stale too.
        unitBalance = nil
        inputError = nil
        HapticFeedback.selection()
    }

    func loadUnitBalance() async {
        guard !isSatUnit, let mint else {
            unitBalance = nil
            return
        }
        let unit = unit
        let balance = await wallet.unitBalance(mintURL: mint.url, unit: unit)
        // Ignore a result that arrived after the user moved on to another unit/mint.
        guard self.unit == unit, self.mint?.url == mint.url else { return }
        unitBalance = balance
    }

    // MARK: - Mint

    private var availableMints: [MintInfo] {
        var mints = wallet.mints
        if let activeMint = wallet.activeMint,
           !mints.contains(where: { $0.id == activeMint.id }) {
            mints.insert(activeMint, at: 0)
        }
        return mints
    }

    private var resolvedSelectedMint: MintInfo? {
        guard let selectedMint else { return nil }
        return availableMints.first { $0.id == selectedMint.id } ?? selectedMint
    }

    /// The mint that pays: the chosen one, else one that can afford the amount.
    var mint: MintInfo? {
        resolvedSelectedMint ?? recommendedMint(minimumAmount: amountSats > 0 ? amountSats : nil)
    }

    private func recommendedMint(minimumAmount: UInt64?) -> MintInfo? {
        guard !availableMints.isEmpty else { return nil }

        let candidates: [MintInfo]
        if let minimumAmount, minimumAmount > 0 {
            let affordable = availableMints.filter { $0.balance >= minimumAmount }
            candidates = affordable.isEmpty ? availableMints : affordable
        } else {
            candidates = availableMints
        }

        if let activeMint = wallet.activeMint,
           let activeCandidate = candidates.first(where: { $0.id == activeMint.id }) {
            return activeCandidate
        }

        return MintSelection.sorted(candidates).first
    }

    func selectMint(_ mint: MintInfo) {
        selectedMint = mint
        inputError = nil
        HapticFeedback.selection()
    }

    func clearSelectedMint() {
        selectedMint = nil
    }

    // MARK: - Entry

    func useMax() {
        HapticFeedback.impact(.light)
        // The gross balance is always sendable: sends don't include fees
        // (TokenService includeFee: false), and a full-balance send matches
        // the proof set exactly — no swap, no fee, also on fee-charging mints.
        typedAmount = amount.filledMax(balance)
    }

    var canSend: Bool {
        guard !amount.isZero else { return false }
        guard mint != nil else { return false }
        if isLocked && lockKey == nil { return false }
        return !amount.exceeds(balance)
    }

    /// Live over-balance while typing — drives amount dimming + the caution
    /// notice above the keypad.
    var isOverBalance: Bool {
        // Non-sat balances load async; don't flash "insufficient" at 0 while pending.
        if isBalanceLoading { return false }
        return amount.exceeds(balance)
    }

    // MARK: - Lock

    /// The key the token will be locked to.
    var lockKey: String? { isLocked ? P2PKPublicKey.validatedCompressed(lockInput) : nil }

    /// A scanned or pasted public key arms P2PK locking for the next send;
    /// invalid input (junk, or an `npub`, which this scheme can't lock to) is
    /// rejected.
    func lock(to scanned: String) {
        guard let normalized = P2PKPublicKey.validatedCompressed(scanned) else {
            inputError = "That's not a valid public key."
            HapticFeedback.notification(.error)
            return
        }
        lockInput = normalized
        isLocked = true
        inputError = nil
        HapticFeedback.notification(.success)
    }

    func removeLock() {
        isLocked = false
        lockInput = ""
    }

    // MARK: - Send

    @discardableResult
    func send() -> Task<Void, Never>? {
        // One send per tap: a second one can arrive before Send is disabled.
        guard !isSending else { return nil }
        let amount = amount.baseUnits
        guard amount > 0 else { return nil }
        guard let mint else {
            inputError = "No mint available."
            return nil
        }
        let unit = unit
        let lockKey = lockKey
        guard !isLocked || lockKey != nil else {
            inputError = "Choose a valid key to lock to."
            return nil
        }

        isSending = true
        inputError = nil

        return Task {
            do {
                let result = try await wallet.sendTokens(
                    amount: amount,
                    // Send Ecash has no memo field.
                    memo: nil,
                    p2pkPubkey: lockKey,
                    mintUrl: mint.url,
                    unit: unit
                )
                // Every body-read change of the landing goes inside one
                // animation. `isSending` cleared after the do/catch landed
                // outside it in the same update and cut the swap as well.
                withAnimation(CashuMotion.reflow) {
                    step = .generated(SentEcash(
                        token: result.token, fee: result.fee, mintURL: mint.url, unit: unit, amount: amount
                    ))
                    isSending = false
                }
                HapticFeedback.notification(.success)
            } catch let recovery as PendingSendRecovery {
                withAnimation(CashuMotion.reflow) {
                    step = .failed(SendEcashFailure(message: recovery.userFacingWalletMessage, recovery: recovery))
                    isSending = false
                }
            } catch {
                let message: String
                if error.isInsufficientBalanceError, amount <= balance {
                    // The balance covers the amount, but the swap that makes
                    // change for it carries a fee the remainder can't absorb —
                    // the plain "Not enough balance." reads as a wallet bug when
                    // the user typed exactly what the screen says they hold.
                    message = "Not enough balance to cover the mint fee. Try Send Max."
                } else {
                    message = error.userFacingWalletMessage
                }
                withAnimation(CashuMotion.reflow) {
                    step = .failed(SendEcashFailure(message: message))
                    inputError = nil
                    isSending = false
                }
            }
        }
    }

    /// Back to the entered amount after a send that did not happen.
    func returnToInput() {
        step = .input
    }

    /// The recovery screen is checking or reclaiming the earlier ecash.
    func recoveryIsWorking(_ working: Bool) {
        isSending = working
    }

    // MARK: - Claim

    /// Polls the mint until the recipient redeems the token, 5 s apart at first
    /// and 15 s at most. Probe failures keep the spinner, and the watch goes on.
    @discardableResult
    func watchClaim() -> Task<Void, Never>? {
        guard case .generated(let sent) = step else { return nil }
        claimTask?.cancel()
        isCheckingClaim = true

        let task = Task {
            let maxInterval = 15
            var interval = 5

            while !Task.isCancelled, !step.isClaimed {
                do {
                    try await pause(.seconds(interval))
                } catch {
                    break
                }

                let outcome: PendingTokenClaimCheckResult
                do {
                    outcome = try await checkClaim(of: sent)
                } catch {
                    break
                }

                if case .claimed = outcome {
                    // Claiming swaps the body to the full-screen success (owns
                    // its own success haptic on appear, so don't buzz here). It
                    // stays until the user taps Done. Both change inside one
                    // animation, or the swap renders as a cut.
                    guard !Task.isCancelled else { break }
                    withAnimation(CashuMotion.reflow) {
                        step = .claimed(sent)
                        isCheckingClaim = false
                    }
                    break
                }

                interval = min(interval + 1, maxInterval)
            }

            if !Task.isCancelled {
                isCheckingClaim = false
            }
        }
        claimTask = task
        return task
    }

    /// Check Status, offered while the automatic watch is off.
    @discardableResult
    func checkClaimNow() -> Task<Void, Never>? {
        guard case .generated(let sent) = step else { return nil }
        claimTask?.cancel()
        let task = Task {
            isCheckingClaim = true
            claimCheckResult = nil

            do {
                let outcome = try await checkClaim(of: sent)
                guard !Task.isCancelled else {
                    isCheckingClaim = false
                    return
                }

                // The checking flag clears inside the same animation as the
                // claimed swap; a `defer` would clear it outside and cut the swap.
                withAnimation(CashuMotion.reflow) {
                    claimCheckResult = outcome
                    if case .claimed = outcome {
                        step = .claimed(sent)
                    }
                    isCheckingClaim = false
                }
                announceClaimCheckResult(outcome)
            } catch {
                isCheckingClaim = false
            }
        }
        claimTask = task
        return task
    }

    /// The token's screen is going: nothing watches for the claim any more.
    func stopCheckingClaim() {
        claimTask?.cancel()
        claimTask = nil
        isCheckingClaim = false
    }

    private func checkClaim(of sent: SentEcash) async throws -> PendingTokenClaimCheckResult {
        try await runPendingTokenClaimCheck {
            // CDK flips the send transaction to completed when the mint reports
            // the proofs spent; the token-string probe covers tokens this
            // install did not send itself.
            try await wallet.checkSentTokenClaim(token: sent.token, mintUrl: sent.mintURL, unit: "sat")
        }
    }

    private func announceClaimCheckResult(_ outcome: PendingTokenClaimCheckResult) {
        let announcement: String
        switch outcome {
        case .claimed:
            announcement = "Token claimed."
        case .notClaimed:
            announcement = "Status checked. This token has not been claimed yet."
        case .failed(let message):
            announcement = "Couldn't check status. \(message.text)"
        }
        AccessibilityNotification.Announcement(announcement).post()
    }
}
