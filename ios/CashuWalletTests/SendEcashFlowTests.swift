import XCTest
@testable import CashuWallet

/// Sending ecash driven without its screen: what is sent, what a late answer
/// may touch, and the claim.
@MainActor
final class SendEcashFlowTests: XCTestCase {
    private var wallet: FakeEcashWallet!
    private var pauses: [Int] = []
    private var pause: () async throws -> Void = {}

    private let key = "02" + String(repeating: "a", count: 64)

    override func setUp() async throws {
        wallet = FakeEcashWallet()
        pauses = []
        pause = {}
    }

    private func makeFlow() -> SendEcashFlow {
        SendEcashFlow(
            wallet: wallet,
            display: { AmountDisplayContext() },
            pause: { [unowned self] duration in
                pauses.append(Int(duration.components.seconds))
                try await pause()
            }
        )
    }

    private func type(_ raw: String, in flow: SendEcashFlow) {
        flow.typedAmount = flow.amount.withRaw(raw)
    }

    private func generated(_ token: String = "token-1", _ amount: UInt64 = 21) -> SentEcash {
        SentEcash(token: token, fee: 0, mintURL: FakeEcashWallet.alpha.url, unit: "sat", amount: amount)
    }

    private func sentFlow() async -> SendEcashFlow {
        let flow = makeFlow()
        type("21", in: flow)
        await flow.send()?.value
        return flow
    }

    private func failure(of flow: SendEcashFlow) -> SendEcashFailure? {
        guard case .failed(let failure) = flow.step else { return nil }
        return failure
    }

    // MARK: - Send

    func testSendingCreatesTheEnteredAmountAndTheReceiptKeepsIt() async {
        let flow = await sentFlow()
        XCTAssertEqual(wallet.sent, ["21 sat alpha -"])
        XCTAssertEqual(flow.step.sentEcash, generated())
        XCTAssertFalse(flow.step.isClaimed)
        XCTAssertFalse(flow.isSending)

        flow.selectUnit("usd")
        XCTAssertEqual(flow.step.sentEcash, generated())
    }

    func testASecondTapDoesNotSendTwice() async {
        let pending = DeferredAnswer<SendTokenResult>()
        wallet.send = { try await pending.value() }
        let flow = makeFlow()
        type("21", in: flow)
        let send = flow.send()
        XCTAssertNil(flow.send())
        XCTAssertTrue(flow.isSending)

        pending.resolve(SendTokenResult(token: "token-1", fee: 0))
        await send?.value
        XCTAssertEqual(wallet.sent.count, 1)
        XCTAssertEqual(flow.step.sentEcash, generated())
    }

    func testNothingTypedSendsNothing() async {
        let flow = makeFlow()
        XCTAssertFalse(flow.canSend)
        XCTAssertNil(flow.send())

        type("1", in: flow)
        XCTAssertTrue(flow.canSend)
        wallet.mints = []
        XCTAssertFalse(flow.canSend)
        XCTAssertNil(flow.send())
        XCTAssertEqual(flow.inputError, "No mint available.")
        XCTAssertEqual(wallet.sent, [])
    }

    func testAFailureReturnsToTheEnteredAmount() async {
        wallet.send = { throw WalletError.notInitialized }
        let flow = await sentFlow()
        XCTAssertEqual(failure(of: flow)?.message, WalletError.notInitialized.userFacingWalletMessage)
        XCTAssertNil(failure(of: flow)?.recovery)
        XCTAssertFalse(flow.isSending)

        flow.returnToInput()
        guard case .input = flow.step else { return XCTFail("Expected the entry") }
        XCTAssertEqual(flow.amount.raw, "21")
    }

    func testABalanceThatCoversTheAmountButNotTheSwapFeeSuggestsMax() async {
        wallet.send = { throw WalletError.insufficientBalance }
        let flow = makeFlow()
        type("1000", in: flow)
        await flow.send()?.value
        XCTAssertEqual(failure(of: flow)?.message, "Not enough balance to cover the mint fee. Try Send Max.")

        flow.returnToInput()
        type("1001", in: flow)
        XCTAssertTrue(flow.isOverBalance)
        await flow.send()?.value
        XCTAssertEqual(failure(of: flow)?.message.contains("Try Send Max"), false)
    }

    func testEcashStillOutKeepsItsRecovery() async {
        wallet.send = {
            throw PendingSendRecovery(
                mintURL: FakeEcashWallet.alpha.url, unit: "sat", operationIDs: ["op"], preventedNewSend: true
            )
        }
        let flow = await sentFlow()
        XCTAssertEqual(failure(of: flow)?.recovery?.operationIDs, ["op"])

        flow.recoveryIsWorking(true)
        XCTAssertTrue(flow.isSending, "The sheet stays while ecash is reclaimed")
        flow.recoveryIsWorking(false)
        flow.returnToInput()
        XCTAssertFalse(flow.isSending)
        XCTAssertEqual(flow.amount.raw, "21")
    }

    // MARK: - Mint and unit

    func testAWalletWithOnlyDollarsOpensOnDollars() async {
        wallet.mints = [FakeEcashWallet.mint("alpha", balance: 0, units: ["sat", "usd"])]
        wallet.balancesByUnit = ["usd": 500]
        wallet.unitBalance = { _ in 500 }
        let flow = makeFlow()
        XCTAssertEqual(flow.unit, "usd")
        XCTAssertEqual(flow.amount.unit, "usd")
        XCTAssertTrue(flow.isBalanceLoading)
        await flow.loadUnitBalance()
        XCTAssertEqual(flow.balance, 500)

        flow.useMax()
        await flow.send()?.value
        XCTAssertEqual(wallet.sent, ["500 usd alpha -"])
    }

    func testTheBalanceOfAUnitLeftBehindDoesNotLand() async {
        let dollars = DeferredAnswer<UInt64?>()
        wallet.unitBalance = { _ in try? await dollars.value() }
        let flow = makeFlow()
        flow.selectUnit("usd")
        let load = Task { await flow.loadUnitBalance() }
        await settle()

        flow.selectUnit("sat")
        dollars.resolve(500)
        await load.value
        XCTAssertEqual(flow.balance, 1_000)

        flow.selectUnit("usd")
        XCTAssertTrue(flow.isBalanceLoading)
    }

    func testAnotherUnitStartsTheAmountOverAndAnotherMintKeepsIt() {
        let flow = makeFlow()
        type("21", in: flow)
        flow.selectUnit("sat")
        XCTAssertEqual(flow.amount.raw, "21", "The same unit keeps the amount")

        flow.selectMint(FakeEcashWallet.beta)
        XCTAssertEqual(flow.mint?.name, "Beta")
        XCTAssertEqual(flow.amount.raw, "21")
        XCTAssertEqual(flow.balance, 50)

        flow.selectMint(FakeEcashWallet.alpha)
        flow.selectUnit("usd")
        XCTAssertEqual(flow.amount.raw, "")
    }

    func testAnAmountPicksAMintThatCanAffordIt() {
        wallet.mints = [
            FakeEcashWallet.mint("alpha", balance: 10),
            FakeEcashWallet.mint("beta", balance: 50, isActive: false),
        ]
        let flow = makeFlow()
        type("5", in: flow)
        XCTAssertEqual(flow.mint?.name, "Alpha")
        type("20", in: flow)
        XCTAssertEqual(flow.mint?.name, "Beta")
    }

    // MARK: - Lock

    func testAKeyLocksTheTokenAndAnythingElseIsRefused() async {
        let flow = makeFlow()
        flow.lock(to: "npub1nonsense")
        XCTAssertEqual(flow.inputError, "That's not a valid public key.")
        XCTAssertNil(flow.lockKey)

        flow.lock(to: String(repeating: "a", count: 64))
        XCTAssertEqual(flow.lockKey, key, "Bare keys get their prefix")
        XCTAssertNil(flow.inputError)

        type("21", in: flow)
        await flow.send()?.value
        XCTAssertEqual(wallet.sent, ["21 sat alpha \(key)"])
    }

    func testARemovedLockSendsAnOpenToken() async {
        let flow = makeFlow()
        flow.lock(to: key)
        flow.removeLock()
        XCTAssertFalse(flow.isLocked)
        type("21", in: flow)
        await flow.send()?.value
        XCTAssertEqual(wallet.sent, ["21 sat alpha -"])
    }

    // MARK: - Claim

    func testTheWatchBacksOffFromFiveToFifteenSecondsUntilTheClaim() async {
        let flow = await sentFlow()
        wallet.claimed = { [wallet] in
            if wallet!.claimChecks == 2 { throw URLError(.notConnectedToInternet) }
            return wallet!.claimChecks == 13
        }
        await flow.watchClaim()?.value

        XCTAssertEqual(pauses, [5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 15, 15])
        XCTAssertTrue(flow.step.isClaimed)
        XCTAssertEqual(flow.step.sentEcash, generated())
        XCTAssertFalse(flow.isCheckingClaim)
    }

    func testLeavingStopsTheWatch() async {
        let elapsed = DeferredAnswer<Void>()
        pause = {
            try await elapsed.value()
            try Task.checkCancellation()
        }
        let flow = await sentFlow()
        let watch = flow.watchClaim()
        await settle()
        XCTAssertTrue(flow.isCheckingClaim)

        flow.stopCheckingClaim()
        elapsed.resolve(())
        await watch?.value
        XCTAssertFalse(flow.isCheckingClaim)
        XCTAssertEqual(wallet.claimChecks, 0, "Nothing asks any more")
        XCTAssertFalse(flow.step.isClaimed)
    }

    func testAnAnswerAfterLeavingDoesNotClaim() async {
        let late = DeferredAnswer<Bool>()
        wallet.claimed = { try await late.value() }
        let flow = await sentFlow()
        let watch = flow.watchClaim()
        await settle(until: { wallet.claimChecks == 1 })

        flow.stopCheckingClaim()
        late.resolve(true)
        await watch?.value
        XCTAssertFalse(flow.step.isClaimed)
    }

    func testCheckStatusReportsWhatTheMintSays() async {
        let flow = await sentFlow()
        await flow.checkClaimNow()?.value
        guard case .notClaimed = flow.claimCheckResult else { return XCTFail("Expected not claimed") }
        XCTAssertFalse(flow.isCheckingClaim)

        wallet.claimed = { throw URLError(.notConnectedToInternet) }
        await flow.checkClaimNow()?.value
        guard case .failed = flow.claimCheckResult else { return XCTFail("Expected a failure") }

        wallet.claimed = { true }
        await flow.checkClaimNow()?.value
        XCTAssertTrue(flow.step.isClaimed)
    }

    func testANewerCheckReplacesTheOneBefore() async {
        let late = DeferredAnswer<Bool>()
        wallet.claimed = { try await late.value() }
        let flow = await sentFlow()
        let first = flow.checkClaimNow()
        await settle(until: { wallet.claimChecks == 1 })

        wallet.claimed = { false }
        await flow.checkClaimNow()?.value
        late.resolve(true)
        await first?.value
        XCTAssertFalse(flow.step.isClaimed)
        guard case .notClaimed = flow.claimCheckResult else { return XCTFail("Expected not claimed") }
    }
}

@MainActor
private final class FakeEcashWallet: SendEcashFlowWallet {
    static let alpha = mint("alpha", balance: 1_000, units: ["sat", "usd"])
    static let beta = mint("beta", balance: 50, isActive: false)

    static func mint(
        _ name: String, balance: UInt64, units: [String] = ["sat"], isActive: Bool = true
    ) -> MintInfo {
        MintInfo(
            url: "https://\(name).example", name: name.capitalized, isActive: isActive, balance: balance, units: units
        )
    }

    var mints = [alpha, beta]
    var activeMint: MintInfo? { mints.first(where: \.isActive) }
    var balancesByUnit: [String: UInt64] = [:]

    var sent: [String] = []
    var claimChecks = 0
    var unitBalance: (String) async -> UInt64? = { _ in nil }
    var send: () async throws -> SendTokenResult = { SendTokenResult(token: "token-1", fee: 0) }
    var claimed: () async throws -> Bool = { false }

    func unitBalance(mintURL: String, unit: String) async -> UInt64? { await unitBalance(unit) }

    func sendTokens(
        amount: UInt64,
        memo: String?,
        p2pkPubkey: String?,
        mintUrl: String?,
        unit: String
    ) async throws -> SendTokenResult {
        XCTAssertNil(memo)
        let mint = mintUrl?
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: ".example", with: "")
        sent.append("\(amount) \(unit) \(mint ?? "-") \(p2pkPubkey ?? "-")")
        return try await send()
    }

    func checkSentTokenClaim(token: String, mintUrl: String, unit: String) async throws -> Bool {
        claimChecks += 1
        return try await claimed()
    }
}
