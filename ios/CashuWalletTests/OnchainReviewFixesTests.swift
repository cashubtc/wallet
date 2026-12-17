import Network
import SwiftUI
import XCTest
@testable import CashuWallet

// Regression tests for the on-chain rail fixes from manual mutinynet testing
// and code review: review interactivity, BIP21 prefill, speed-up rates, fee
// estimates, broadcast safety, coin pinning and selection, activation,
// server encryption and frozen coins.

// MARK: - Send review and Send step

final class OnchainSendReviewFixTests: XCTestCase {
    /// An empty `safeAreaBar` on iOS 26 swallowed every touch in the review's
    /// scroll view. Reviews that draw their commit outside the scaffold pass
    /// an empty footer and must get no bar.
    func testScaffoldTreatsAnEmptyFooterAsNoBar() {
        XCTAssertFalse(PayFlowScaffold<EmptyView, EmptyView, EmptyView, EmptyView>.hasFooter)
        XCTAssertTrue(PayFlowScaffold<EmptyView, EmptyView, EmptyView, Text>.hasFooter)
    }

    func testBIP21AmountPrefillsAndTheAddressIsWhatGetsPaid() {
        let destination = SendAmountDestination.bitcoin("bitcoin:tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx?amount=0.002")
        guard case .melt(let request, let mode, _) = destination else { return XCTFail("expected a melt") }
        XCTAssertEqual(request, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")
        XCTAssertEqual(mode, .onchain)
        XCTAssertEqual(destination.bip21AmountSat, 200_000)
        XCTAssertFalse(destination.carriesAmount, "the amount stays editable on the keypad")
    }

    func testBIP21WithoutAnAmountFillsNothing() {
        XCTAssertNil(SendAmountDestination.bitcoin("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx").bip21AmountSat)
        XCTAssertNil(SendAmountDestination.bitcoin("bitcoin:tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx?label=x").bip21AmountSat)
        let lightning = SendAmountDestination.melt(request: "lnbc1", mode: .lightning, decoded: .bolt11(amountSats: nil, description: nil))
        XCTAssertNil(lightning.bip21AmountSat)
    }

    func testScannedBIP21KeepsItsAmount() {
        let destination = SendAmountDestination.bitcoin("  BITCOIN:tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx?amount=1.5  ")
        XCTAssertEqual(destination.bip21AmountSat, 150_000_000)
    }
}

// MARK: - Speed up

final class OnchainSpeedUpRateTests: XCTestCase {
    /// mutinynet: estimates ~1.2 sat/vB, the payment went out at 2 sat/vB.
    func testFlatEstimatesStillBeatTheOriginalRate() throws {
        let flat = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 1.2, 6: 1.2, 144: 1.2]))
        let rates = OnchainSpeedUpRates(originalRate: 2, estimates: flat)
        XCTAssertEqual(rates.minimum, 3, "original + 1 sat/vB relay increment")
        XCTAssertEqual(rates.normal, 3)
        XCTAssertEqual(rates.fast, 4, "two options never cost the same")
        XCTAssertGreaterThan(Double(rates.rate(for: .normal)), 2)
    }

    func testAFractionalOriginalRoundsUp() {
        let rates = OnchainSpeedUpRates(originalRate: 2.04, estimates: nil)
        XCTAssertEqual(rates.minimum, 4, "3.04 needs 4")
    }

    func testHigherEstimatesAreUsed() throws {
        let busy = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 40, 6: 20, 144: 5]))
        let rates = OnchainSpeedUpRates(originalRate: 2, estimates: busy)
        XCTAssertEqual(rates.normal, 20)
        XCTAssertEqual(rates.fast, 40)
    }

    func testCustomRatesMustBeatTheOriginal() {
        let rates = OnchainSpeedUpRates(originalRate: 2, estimates: nil)
        XCTAssertFalse(rates.accepts(2))
        XCTAssertTrue(rates.accepts(3))
        XCTAssertFalse(rates.accepts(OnchainFeeEstimates.maximumRateSatPerVb + 1))
    }

    func testFeeTooLowHasItsOwnCopy() {
        let message = OnchainWalletError.feeTooLow.errorDescription ?? ""
        XCTAssertFalse(message.contains("updated"), "not the review's 'fee was updated' copy")
        XCTAssertTrue(message.contains("too low"), message)
    }
}

// MARK: - Fee estimates

final class OnchainFeeEstimateSafetyTests: XCTestCase {
    func testHugeOrNonFiniteEstimatesNeverTrap() throws {
        let estimates = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 1e300, 6: .infinity, 144: .nan, 504: 3]))
        XCTAssertEqual(estimates.fast, OnchainFeeEstimates.maximumRateSatPerVb, "capped")
        XCTAssertEqual(estimates.slow, 3, "the infinite and NaN entries are dropped")
        XCTAssertEqual(estimates.rate(for: .custom(satPerVb: .max)), OnchainFeeEstimates.maximumRateSatPerVb)
    }
}

// MARK: - Broadcast outcome

final class OnchainBroadcastFailureTests: XCTestCase {
    func testOnlyADefiniteRefusalIsARejection() {
        XCTAssertEqual(OnchainBroadcastFailure.classify(rejection: nil), .unknown, "timeouts and 5xx may have gone out")
        XCTAssertEqual(
            OnchainBroadcastFailure.classify(rejection: "sendrawtransaction RPC error: {\"code\":-26,\"message\":\"bad-txns-inputs-missingorspent\"}"),
            .rejected(.broadcastRejected)
        )
    }

    func testAlreadyKnownMeansSent() {
        for message in ["txn-already-in-mempool", "txn-already-known", "Transaction already in block chain", "Transaction outputs already in utxo set"] {
            XCTAssertEqual(OnchainBroadcastFailure.classify(rejection: message), .alreadyKnown, message)
        }
    }

    func testFeeRefusalsSayTheFeeIsTooLow() {
        for message in ["insufficient fee, rejecting replacement", "min relay fee not met, 100 < 141", "mempool min fee not met"] {
            XCTAssertEqual(OnchainBroadcastFailure.classify(rejection: message), .rejected(.feeTooLow), message)
        }
    }

    func testPossiblySentCopyDoesNotInviteASecondPayment() {
        let message = OnchainWalletError.possiblySent(txid: "ab").errorDescription ?? ""
        XCTAssertFalse(message.lowercased().contains("try again"), message)
        XCTAssertFalse(message.lowercased().contains("nothing was sent"), message)
    }
}

// MARK: - Activation

final class OnchainActivationFundsTests: XCTestCase {
    private func input(
        mints: [String] = [],
        override: OnchainNetwork? = nil,
        retained: Set<OnchainNetwork> = [],
        funded: Set<OnchainNetwork> = []
    ) -> OnchainRailActivation.Input {
        OnchainRailActivation.Input(
            isWalletReady: true,
            onchainMintURLs: mints,
            // What each test mint's deposit address says (detected).
            mintNetworks: Dictionary(uniqueKeysWithValues: mints.map {
                (MintURLIdentity.normalized($0), OnchainNetwork.forMintURL($0))
            }),
            networkOverride: override,
            retainedNetworks: retained,
            debugForcedNetwork: nil,
            fundedNetworks: funded
        )
    }

    func testAMintOnAnotherNetworkNeverHidesFunds() {
        // Mainnet money, then a mutinynet mint is added.
        let decision = OnchainRailActivation.resolve(input(
            mints: ["https://onchain.cashudevkit.org"], retained: [.bitcoin], funded: [.bitcoin]
        ))
        XCTAssertEqual(decision, .init(network: .bitcoin, reason: .retainedFunds))
    }

    func testTheMintsNetworkWinsOnceTheOtherIsEmpty() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://onchain.cashudevkit.org"], retained: [.bitcoin]))?.network,
            .signet,
            "history alone doesn't hold the rail"
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://onchain.cashudevkit.org"], retained: [.signet, .bitcoin], funded: [.signet, .bitcoin]))?.network,
            .signet,
            "the mint's network holds money too"
        )
    }

    func testTheUsersOverrideWinsOverFundsElsewhere() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com"], override: .testnet, retained: [.bitcoin], funded: [.bitcoin]))?.network,
            .testnet
        )
    }

    func testFundedBeatsHistoryWithoutAMint() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(retained: [.bitcoin, .signet], funded: [.signet]))?.network,
            .signet
        )
    }
}

// MARK: - Chain server

final class OnchainChainServerSecurityTests: XCTestCase {
    func testCleartextServersAreRefusedOutsideRegtestInRelease() {
        let http = OnchainChainServer.esplora("http://example.com/api")
        let tcp = OnchainChainServer.electrum("tcp://example.com:50001")
        for server in [http, tcp] {
            XCTAssertFalse(server.isAllowed(on: .bitcoin, allowCleartext: false))
            XCTAssertFalse(server.isAllowed(on: .signet, allowCleartext: false))
            XCTAssertTrue(server.isAllowed(on: .regtest, allowCleartext: false))
            XCTAssertTrue(server.isAllowed(on: .bitcoin, allowCleartext: true), "debug builds")
        }
        XCTAssertTrue(OnchainChainServer.esplora("https://mempool.space/api").isAllowed(on: .bitcoin, allowCleartext: false))
        XCTAssertTrue(OnchainChainServer.electrum("ssl://electrum.example:50002").isAllowed(on: .bitcoin, allowCleartext: false))
    }
}

// MARK: - Wallet-scoped markers

final class OnchainRailSettingsBoundaryTests: XCTestCase {
    /// A failed seed replacement rolls back the `wallet.` defaults from its
    /// journal; every on-chain marker must be one of them, or retained funds
    /// would stay hidden after the rollback.
    func testEveryWalletMarkerIsJournaled() {
        let keys = [
            OnchainRailSettings.Keys.retainedNetworks,
            OnchainRailSettings.Keys.fullScanCompleted,
            OnchainRailSettings.Keys.fundedNetworks,
            OnchainRailSettings.Keys.pendingBroadcasts,
            OnchainRailSettings.Keys.frozenCoins,
            OnchainRailSettings.Keys.mintNetworks,
            OnchainRailSettings.Keys.networkProbeQuotes,
        ]
        for key in keys {
            XCTAssertTrue(key.hasPrefix(StorageKeys.walletDataPrefix), key)
        }
    }

    func testPerNetworkListsAreKeptApart() {
        let settings = OnchainRailSettings(storage: InMemoryStorage(), launchArguments: UserDefaults(suiteName: "onchain-\(UUID().uuidString)")!)
        settings.setFrozenCoin(true, outpoint: "aa:0", network: .signet)
        settings.setFrozenCoin(true, outpoint: "bb:1", network: .bitcoin)
        settings.setPendingBroadcast(true, txid: "cc", network: .signet)
        XCTAssertEqual(settings.frozenCoins(network: .signet), ["aa:0"])
        XCTAssertEqual(settings.frozenCoins(network: .bitcoin), ["bb:1"])
        XCTAssertEqual(settings.pendingBroadcasts(network: .signet), ["cc"])
        settings.setFrozenCoin(false, outpoint: "aa:0", network: .signet)
        XCTAssertEqual(settings.frozenCoins(network: .signet), [])
        settings.clearWalletScopedData()
        XCTAssertEqual(settings.frozenCoins(network: .bitcoin), [])
        XCTAssertEqual(settings.pendingBroadcasts(network: .signet), [])
    }
}

// MARK: - Rail over a fake wallet

@MainActor
final class OnchainRailSafetyTests: XCTestCase {
    private var settings: OnchainRailSettings!

    override func setUp() {
        super.setUp()
        settings = OnchainRailSettings(
            storage: InMemoryStorage(),
            launchArguments: UserDefaults(suiteName: "onchain-safety-\(UUID().uuidString)")!
        )
    }

    private func funded(_ sats: UInt64 = 100_000) -> OnchainWalletSnapshot {
        OnchainWalletSnapshot(
            balance: OnchainBalance(confirmed: sats, trustedPending: 0, untrustedPending: 0, immature: 0, total: sats),
            transactions: [], tipHeight: 1
        )
    }

    private func loadedRail(_ service: FakeOnchainWalletService) async -> OnchainPaymentRail {
        let rail = OnchainPaymentRail(
            service: service,
            settings: settings,
            notificationCenter: NotificationCenter(),
            mnemonicProvider: { "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about" }
        )
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()
        return rail
    }

    private let request = RailSendRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 50_000, fee: .tier(.normal))

    func testSendSignsTheReviewedInputsAndReportsWhatWentOut() async throws {
        let service = FakeOnchainWalletService()
        await service.configure(snapshot: funded())
        let rail = await loadedRail(service)

        let quote = try await rail.prepareSend(request)
        XCTAssertFalse(quote.inputs.isEmpty, "the quote records the coins it priced")
        let result = try await rail.send(quote)

        let reviewed = await service.reviewedPreviews.last
        XCTAssertEqual(reviewed?.inputs, quote.inputs, "the same coins are signed")
        XCTAssertEqual(reviewed?.fee, quote.feeSat)
        XCTAssertEqual(result.amountSat, quote.amountSat)
        XCTAssertEqual(result.feeSat, quote.feeSat)
    }

    func testAPossiblySentPaymentIsCheckedNotPaidAgain() async throws {
        let service = FakeOnchainWalletService()
        await service.configure(snapshot: funded())
        await service.configureOutcomes(sendFailure: .possiblySent(txid: "tx1"), confirmFailure: .possiblySent(txid: "tx1"))
        let rail = await loadedRail(service)
        let quote = try await rail.prepareSend(request)

        do {
            _ = try await rail.send(quote)
            XCTFail("the outcome is unknown")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .possiblySent(txid: "tx1"))
        }
        XCTAssertEqual(rail.pendingBroadcastTxids, ["tx1"], "remembered until the network answers")

        // A sync first asks about it (and sends the same transaction again).
        await rail.syncNow()
        var checks = await service.confirmCalls
        XCTAssertEqual(checks, ["tx1"])
        XCTAssertEqual(rail.pendingBroadcastTxids, ["tx1"], "still unknown")

        await service.configureOutcomes(confirmFailure: .some(nil))
        let result = try await rail.confirmBroadcast(txid: "tx1")
        XCTAssertEqual(result.reference, "tx1")
        XCTAssertEqual(rail.pendingBroadcastTxids, [])
        checks = await service.confirmCalls
        XCTAssertEqual(checks, ["tx1", "tx1"])
        let sends = await service.sentDrafts
        XCTAssertEqual(sends.count, 1, "never a second payment")
    }

    func testADefiniteRejectionForgetsThePayment() async throws {
        let service = FakeOnchainWalletService()
        await service.configure(snapshot: funded())
        await service.configureOutcomes(sendFailure: .possiblySent(txid: "tx2"), confirmFailure: .broadcastRejected)
        let rail = await loadedRail(service)
        let quote = try await rail.prepareSend(request)
        _ = try? await rail.send(quote)

        do {
            _ = try await rail.confirmBroadcast(txid: "tx2")
            XCTFail("rejected")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .broadcastRejected)
        }
        XCTAssertEqual(rail.pendingBroadcastTxids, [])
    }

    func testUnavailableEstimatesStillAllowACustomRate() async throws {
        let service = FakeOnchainWalletService()
        await service.configure(snapshot: funded())
        await service.configureOutcomes(feeFailure: .serverUnreachable)
        let rail = await loadedRail(service)

        do {
            _ = try await rail.currentFeeEstimates(forceRefresh: true)
            XCTFail("no estimates")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .feeRatesUnavailable)
        }
        var custom = request
        custom.fee = .custom(satPerVb: 3)
        let quote = try await rail.prepareSend(custom)
        XCTAssertEqual(quote.feeRateSatPerVb, 3)
    }

    func testEmptyEstimateTablesAreUnavailableNotInvented() async {
        let service = FakeOnchainWalletService(feeTable: [:])
        await service.configure(snapshot: funded())
        let rail = await loadedRail(service)
        do {
            _ = try await rail.currentFeeEstimates(forceRefresh: true)
            XCTFail("no estimates")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .feeRatesUnavailable)
        } catch {
            XCTFail("\(error)")
        }
    }

    func testRescanKeepsFrozenCoinsFrozen() async throws {
        let coin = OnchainCoin(outpoint: "\(String(repeating: "ee", count: 32)):1", amount: 5_000, address: nil,
                               confirmationHeight: 1, isFrozen: false, isChange: false)
        let service = FakeOnchainWalletService(coins: [coin], loadReturnsNew: true)
        let rail = await loadedRail(service)
        try await rail.setFrozen(true, coin: coin)

        try await rail.rescan()

        let calls = await service.frozenCalls
        XCTAssertEqual(calls, ["freeze:\(coin.outpoint)", "freeze:\(coin.outpoint)"], "frozen again in the rebuilt database")
    }

    func testTheFundedMarkerFollowsTheBalance() async {
        let service = FakeOnchainWalletService(loadReturnsNew: true)
        await service.configure(snapshot: funded(1_000))
        let rail = await loadedRail(service)
        XCTAssertTrue(settings.fundedNetworks.contains(.signet))
        await service.configure(snapshot: funded(0))
        await rail.syncNow()
        XCTAssertFalse(settings.fundedNetworks.contains(.signet), "spent: no longer holds the rail")
    }
}

// MARK: - BDK: coin selection and broadcast safety (in memory, no chain server)

final class BdkOnchainSendSafetyTests: XCTestCase {
    private let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    /// Nothing listens here: a broadcast gets no answer.
    private let silentServer = OnchainChainServer.esplora("http://127.0.0.1:9")

    private func service() async throws -> BdkOnchainWalletService {
        let service = BdkOnchainWalletService(storage: .inMemory)
        _ = try await service.load(network: .signet, mnemonic: mnemonic)
        await service.setServer(silentServer)
        return service
    }

    private func recipient(_ service: BdkOnchainWalletService) async throws -> String {
        // An address of another wallet would do; the wallet's own far receive
        // address keeps the test offline and valid.
        try await service.peekAddress(.receive, index: 15)
    }

    func testUnconfirmedCoinsFromOthersCanNotFundAPayment() async throws {
        let service = try await service()
        let coin = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .receive, index: 0, seed: 0x31)
        let to = try await recipient(service)

        let coins = try await service.coins()
        XCTAssertEqual(coins.first { $0.outpoint == coin }?.isPendingIncoming, true)
        XCTAssertEqual(coins.first { $0.outpoint == coin }?.isSpendable, false)

        for draft in [
            OnchainSendDraft(address: to, amount: 10_000, sendMax: false, feeRateSatPerVb: 1, coins: nil),
            OnchainSendDraft(address: to, amount: 0, sendMax: true, feeRateSatPerVb: 1, coins: nil),
            OnchainSendDraft(address: to, amount: 10_000, sendMax: false, feeRateSatPerVb: 1, coins: [coin]),
        ] {
            do {
                _ = try await service.previewSend(draft)
                XCTFail("an untrusted coin funded a payment (sendMax: \(draft.sendMax))")
            } catch let error as OnchainWalletError {
                guard case .insufficientFunds = error else { return XCTFail("\(error)") }
            }
        }
    }

    func testOwnUnconfirmedChangeStaysSpendable() async throws {
        let service = try await service()
        _ = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .change, index: 0, seed: 0x32)
        let to = try await recipient(service)
        let preview = try await service.previewSend(
            OnchainSendDraft(address: to, amount: 10_000, sendMax: false, feeRateSatPerVb: 1, coins: nil)
        )
        XCTAssertEqual(preview.amount, 10_000)
        XCTAssertEqual(preview.inputs.count, 1)
    }

    func testAChangedFeeIsRefusedBeforeSigning() async throws {
        let service = try await service()
        _ = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .change, index: 0, seed: 0x33)
        let to = try await recipient(service)
        let draft = OnchainSendDraft(address: to, amount: 10_000, sendMax: false, feeRateSatPerVb: 2, coins: nil)
        let preview = try await service.previewSend(draft)
        let understated = OnchainSendPreview(amount: preview.amount, fee: preview.fee - 1, feeRateSatPerVb: 2, inputs: preview.inputs)
        do {
            _ = try await service.send(draft, reviewed: understated)
            XCTFail("signed a fee above the reviewed one")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .feeChanged)
        }
        // Nothing was reserved: the same payment still prices.
        let again = try await service.previewSend(draft)
        XCTAssertEqual(again, preview, "the same coins and fee")
    }

    func testAnUnansweredBroadcastKeepsTheCoinsReserved() async throws {
        let service = try await service()
        let coin = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .change, index: 0, seed: 0x34)
        let to = try await recipient(service)
        let draft = OnchainSendDraft(address: to, amount: 40_000, sendMax: false, feeRateSatPerVb: 1, coins: nil)
        let preview = try await service.previewSend(draft)

        var txid = ""
        do {
            _ = try await service.send(draft, reviewed: preview)
            XCTFail("nothing answered")
        } catch OnchainWalletError.possiblySent(let id) {
            txid = id
        }
        XCTAssertEqual(txid.count, 64)

        // The coin is spent by the reserved payment: a second payment can't
        // take it.
        let coins = try await service.coins()
        XCTAssertFalse(coins.contains { $0.outpoint == coin }, "reserved")
        do {
            _ = try await service.previewSend(draft)
            XCTFail("the reserved coin paid again")
        } catch let error as OnchainWalletError {
            guard case .insufficientFunds = error else { return XCTFail("\(error)") }
        }

        // Checking still can't reach the server: still possibly sent.
        do {
            _ = try await service.confirmBroadcast(txid: txid)
            XCTFail("nothing answered")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .possiblySent(txid: txid))
        }
    }

    func testADefiniteRejectionReleasesTheCoins() async throws {
        let server = try CannedHTTPServer(
            status: 400,
            body: "sendrawtransaction RPC error: bad-txns-inputs-missingorspent",
            getStatus: 404,
            getBody: "Transaction not found"
        )
        defer { server.stop() }
        let service = try await service()
        await service.setServer(.esplora(server.url))
        let coin = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .change, index: 0, seed: 0x35)
        let to = try await recipient(service)
        let draft = OnchainSendDraft(address: to, amount: 40_000, sendMax: false, feeRateSatPerVb: 1, coins: nil)
        let preview = try await service.previewSend(draft)

        do {
            _ = try await service.send(draft, reviewed: preview)
            XCTFail("the server refused it")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .broadcastRejected)
        }
        let coins = try await service.coins()
        XCTAssertTrue(coins.contains { $0.outpoint == coin }, "nothing went out: the coin is free again")
        let again = try await service.previewSend(draft)
        XCTAssertEqual(again.inputs, [coin])
    }

    func testARejectionWithFailedLookupKeepsCoinsReserved() async throws {
        let server = try CannedHTTPServer(
            status: 400,
            body: "sendrawtransaction RPC error: bad-txns-inputs-missingorspent",
            getStatus: 500,
            getBody: "Internal server error"
        )
        defer { server.stop() }
        let service = try await service()
        await service.setServer(.esplora(server.url))
        let coin = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .change, index: 0, seed: 0x37)
        let to = try await recipient(service)
        let draft = OnchainSendDraft(address: to, amount: 40_000, sendMax: false, feeRateSatPerVb: 1, coins: nil)
        let preview = try await service.previewSend(draft)

        do {
            _ = try await service.send(draft, reviewed: preview)
            XCTFail("ambiguous lookup must not release coins")
        } catch let error as OnchainWalletError {
            guard case .possiblySent = error else {
                XCTFail("expected .possiblySent, got \(error)")
                return
            }
        }
        let coins = try await service.coins()
        XCTAssertFalse(coins.contains { $0.outpoint == coin }, "coins stay reserved when lookup cannot confirm absence")
    }

    func testAnAlreadyKnownTransactionCountsAsSent() async throws {
        let server = try CannedHTTPServer(status: 400, body: "sendrawtransaction RPC error: txn-already-in-mempool")
        defer { server.stop() }
        let service = try await service()
        await service.setServer(.esplora(server.url))
        _ = try await service.testingRecordUnconfirmedPayment(amount: 50_000, to: .change, index: 0, seed: 0x36)
        let to = try await recipient(service)
        let draft = OnchainSendDraft(address: to, amount: 40_000, sendMax: false, feeRateSatPerVb: 1, coins: nil)
        let preview = try await service.previewSend(draft)
        let sent = try await service.send(draft, reviewed: preview)
        XCTAssertEqual(sent.fee, preview.fee, "the success screen shows the fee that went out")
        XCTAssertEqual(sent.txid.count, 64)
    }
}

/// Answers every HTTP request with one canned response, on localhost.
private final class CannedHTTPServer: @unchecked Sendable {
    private let listener: NWListener
    private let queue = DispatchQueue(label: "canned-http")
    let url: String

    init(status: Int, body: String, getStatus: Int? = nil, getBody: String? = nil) throws {
        listener = try NWListener(using: .tcp, on: .any)
        let defaultResponse = "HTTP/1.1 \(status) Status\r\nContent-Type: text/plain\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
        let getResponse = getStatus.map { gs in
            let gb = getBody ?? body
            return "HTTP/1.1 \(gs) Status\r\nContent-Type: text/plain\r\nContent-Length: \(gb.utf8.count)\r\nConnection: close\r\n\r\n\(gb)"
        }
        listener.newConnectionHandler = { [queue] connection in
            connection.start(queue: queue)
            connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { data, _, _, _ in
                let isGet = data.flatMap { String(data: $0, encoding: .utf8) }?.hasPrefix("GET ") == true
                let response = (isGet ? getResponse : nil) ?? defaultResponse
                connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in
                    connection.cancel()
                })
            }
        }
        let ready = DispatchSemaphore(value: 0)
        listener.stateUpdateHandler = { state in
            if case .ready = state { ready.signal() }
        }
        listener.start(queue: queue)
        guard ready.wait(timeout: .now() + 5) == .success, let port = listener.port else {
            throw URLError(.cannotConnectToHost)
        }
        url = "http://127.0.0.1:\(port.rawValue)"
    }

    func stop() { listener.cancel() }
}
