import XCTest
@testable import CashuWallet

// MARK: - Activation policy

final class OnchainRailActivationTests: XCTestCase {
    private func input(
        ready: Bool = true,
        mints: [String] = [],
        override: OnchainNetwork? = nil,
        retained: Set<OnchainNetwork> = [],
        forced: OnchainNetwork? = nil
    ) -> OnchainRailActivation.Input {
        OnchainRailActivation.Input(
            isWalletReady: ready,
            onchainMintURLs: mints,
            networkOverride: override,
            retainedNetworks: retained,
            debugForcedNetwork: forced
        )
    }

    func testUnavailableWithoutAnOnchainMintOrFunds() {
        XCTAssertNil(OnchainRailActivation.resolve(input()))
    }

    func testUnavailableUntilTheWalletIsReady() {
        XCTAssertNil(OnchainRailActivation.resolve(input(ready: false, mints: ["https://mint.example.com"])))
        XCTAssertNil(OnchainRailActivation.resolve(input(ready: false, forced: .signet)))
    }

    func testAnOnchainMintActivatesOnItsNetwork() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://onchain.cashudevkit.org"])),
            .init(network: .signet, reason: .mint)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com"])),
            .init(network: .bitcoin, reason: .mint)
        )
    }

    func testTheFirstQualifyingMintWins() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://regtest.local", "https://mint.example.com"]))?.network,
            .regtest
        )
    }

    func testTheOverrideReplacesTheMintsNetwork() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com"], override: .testnet)),
            .init(network: .testnet, reason: .mint)
        )
    }

    func testFundsKeepTheRailAfterTheMintIsGone() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(retained: [.signet])),
            .init(network: .signet, reason: .retainedFunds)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(retained: [.signet, .bitcoin]))?.network,
            .bitcoin,
            "real money is preferred when several networks hold funds"
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(override: .signet, retained: [.signet, .bitcoin]))?.network,
            .signet
        )
    }

    func testDebugForcingWinsAndNeedsNoMint() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com"], forced: .signet)),
            .init(network: .signet, reason: .debugForced)
        )
    }

    func testOnchainMintURLsPutTheActiveMintFirst() {
        var lightningOnly = MintInfo(url: "https://a.example.com", name: "A", isActive: false, balance: 0)
        lightningOnly.supportedMintMethods = [.bolt11]
        var first = MintInfo(url: "https://b.example.com", name: "B", isActive: false, balance: 0)
        first.supportedMintMethods = [.bolt11, .onchain]
        var active = MintInfo(url: "https://c.example.com", name: "C", isActive: true, balance: 0)
        active.supportedMintMethods = [.onchain]

        XCTAssertEqual(
            OnchainRailActivation.onchainMintURLs(mints: [lightningOnly, first, active], activeMintURL: active.url),
            [active.url, first.url]
        )
        XCTAssertEqual(
            OnchainRailActivation.onchainMintURLs(mints: [lightningOnly, first, active], activeMintURL: lightningOnly.url),
            [first.url, active.url]
        )
    }
}

// MARK: - Network and server mapping

final class OnchainNetworkMappingTests: XCTestCase {
    func testMintHostsMapToNetworks() {
        XCTAssertEqual(OnchainNetwork.forMintURL("https://onchain.cashudevkit.org"), .signet)
        XCTAssertEqual(OnchainNetwork.forMintURL("https://mint.mutinynet.example"), .signet)
        XCTAssertEqual(OnchainNetwork.forMintURL("https://signet.mint.example"), .signet)
        XCTAssertEqual(OnchainNetwork.forMintURL("http://regtest.local:3338"), .regtest)
        XCTAssertEqual(OnchainNetwork.forMintURL("https://testnet.mint.example"), .testnet)
        XCTAssertEqual(OnchainNetwork.forMintURL("https://mint.minibits.cash/Bitcoin"), .bitcoin)
        XCTAssertEqual(OnchainNetwork.forMintURL("not a url"), .bitcoin)
    }

    func testDefaultServers() {
        XCTAssertEqual(OnchainNetwork.bitcoin.defaultServer, .esplora("https://mempool.space/api"))
        XCTAssertEqual(OnchainNetwork.signet.defaultServer, .esplora("https://mutinynet.com/api"))
        XCTAssertEqual(OnchainNetwork.testnet.defaultServer, .esplora("https://mempool.space/testnet/api"))
        XCTAssertNil(OnchainNetwork.regtest.defaultServer, "regtest needs the user's own server")
    }

    func testExplorerLinks() {
        let txid = String(repeating: "a1", count: 32)
        XCTAssertEqual(OnchainNetwork.bitcoin.explorerTransactionURL(txid: txid)?.absoluteString, "https://mempool.space/tx/\(txid)")
        XCTAssertEqual(OnchainNetwork.signet.explorerTransactionURL(txid: txid)?.absoluteString, "https://mutinynet.com/tx/\(txid)")
        XCTAssertEqual(OnchainNetwork.testnet.explorerTransactionURL(txid: txid)?.absoluteString, "https://mempool.space/testnet/tx/\(txid)")
        XCTAssertNil(OnchainNetwork.regtest.explorerTransactionURL(txid: txid))
        XCTAssertNil(OnchainNetwork.bitcoin.explorerTransactionURL(txid: "not-a-txid"))
    }

    func testCoinTypes() {
        XCTAssertEqual(OnchainNetwork.bitcoin.bip84CoinType, 0)
        XCTAssertEqual(OnchainNetwork.signet.bip84CoinType, 1)
        XCTAssertEqual(OnchainNetwork.testnet.bip84CoinType, 1)
        XCTAssertEqual(OnchainNetwork.regtest.bip84CoinType, 1)
    }

    func testAddressShapesPerNetwork() {
        XCTAssertTrue(OnchainNetwork.bitcoin.looksLikeAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"))
        XCTAssertTrue(OnchainNetwork.bitcoin.looksLikeAddress("bitcoin:bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu?amount=0.1"))
        XCTAssertTrue(OnchainNetwork.bitcoin.looksLikeAddress("3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy"))
        XCTAssertFalse(OnchainNetwork.bitcoin.looksLikeAddress("tb1qfakeaddress"))
        XCTAssertFalse(OnchainNetwork.bitcoin.looksLikeAddress("bcrt1qfakeaddress"))
        XCTAssertTrue(OnchainNetwork.signet.looksLikeAddress("tb1qfakeaddress"))
        XCTAssertFalse(OnchainNetwork.signet.looksLikeAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"))
        XCTAssertTrue(OnchainNetwork.regtest.looksLikeAddress("bcrt1qfakeaddress"))
    }

    func testServerParsing() {
        XCTAssertEqual(OnchainChainServer.parse("https://mempool.space/api/"), .esplora("https://mempool.space/api"))
        XCTAssertEqual(OnchainChainServer.parse(" http://localhost:3002 "), .esplora("http://localhost:3002"))
        XCTAssertEqual(OnchainChainServer.parse("ssl://electrum.blockstream.info:50002"), .electrum("ssl://electrum.blockstream.info:50002"))
        XCTAssertEqual(OnchainChainServer.parse("tcp://127.0.0.1:50001"), .electrum("tcp://127.0.0.1:50001"))
        XCTAssertEqual(OnchainChainServer.parse("electrum.example.com:50002"), .electrum("ssl://electrum.example.com:50002"))
        XCTAssertNil(OnchainChainServer.parse(""))
        XCTAssertNil(OnchainChainServer.parse("mempool space"))
        XCTAssertNil(OnchainChainServer.parse("ssl://nohostport"))
        XCTAssertNil(OnchainChainServer.parse("ftp://example.com"))
    }

    func testEffectiveServerPrefersTheUsersOwn() {
        let settings = OnchainRailSettings(storage: InMemoryStorage(), launchArguments: UserDefaults(suiteName: "onchain-tests-\(UUID().uuidString)")!)
        XCTAssertEqual(settings.effectiveServer(for: .signet), .esplora("https://mutinynet.com/api"))
        settings.setCustomServer(.electrum("ssl://e.example.com:50002"), for: .signet)
        XCTAssertEqual(settings.effectiveServer(for: .signet), .electrum("ssl://e.example.com:50002"))
        XCTAssertEqual(settings.effectiveServer(for: .bitcoin), .esplora("https://mempool.space/api"))
        XCTAssertNil(settings.effectiveServer(for: .regtest))
        settings.setCustomServer(nil, for: .signet)
        XCTAssertEqual(settings.effectiveServer(for: .signet), .esplora("https://mutinynet.com/api"))
    }

    #if DEBUG
    func testDebugLaunchArgumentsForceTheRailAndServer() throws {
        let suite = "onchain-tests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let settings = OnchainRailSettings(storage: InMemoryStorage(), launchArguments: defaults)
        XCTAssertNil(settings.debugForcedNetwork)

        settings.debugForceEnabled = true
        settings.debugForcedNetworkSetting = .testnet
        XCTAssertEqual(settings.debugForcedNetwork, .testnet)

        defaults.set("signet", forKey: OnchainRailSettings.Keys.launchForceNetwork)
        defaults.set("https://mutinynet.com/api", forKey: OnchainRailSettings.Keys.launchEsploraURL)
        XCTAssertEqual(settings.debugForcedNetwork, .signet, "the launch argument wins")
        XCTAssertEqual(settings.effectiveServer(for: .signet), .esplora("https://mutinynet.com/api"))
    }
    #endif

    func testWalletScopedMarkersClearButPreferencesStay() {
        let settings = OnchainRailSettings(storage: InMemoryStorage(), launchArguments: UserDefaults(suiteName: "onchain-tests-\(UUID().uuidString)")!)
        settings.setRetained(true, network: .signet)
        settings.setFullScanCompleted(true, network: .signet)
        settings.networkOverride = .testnet
        settings.setCustomServer(.esplora("https://my.example/api"), for: .signet)

        settings.clearWalletScopedData()

        XCTAssertTrue(settings.retainedNetworks.isEmpty)
        XCTAssertTrue(settings.fullScanCompletedNetworks.isEmpty)
        XCTAssertEqual(settings.networkOverride, .testnet)
        XCTAssertEqual(settings.customServer(for: .signet), .esplora("https://my.example/api"))
    }

    func testWalletScopedKeysAreWipedWithTheWallet() {
        XCTAssertTrue(OnchainRailSettings.Keys.retainedNetworks.hasPrefix(StorageKeys.walletDataPrefix))
        XCTAssertTrue(OnchainRailSettings.Keys.fullScanCompleted.hasPrefix(StorageKeys.walletDataPrefix))
    }
}

// MARK: - Router and switch visibility

@MainActor
private final class StubRail: PaymentRail {
    let id: PaymentRailID
    let privacy: PaymentPrivacy
    var isAvailable: Bool
    var balance: RailBalance
    let activity: [RailActivity] = []
    var payable: (PaymentDestination) -> Bool
    var receivable: Set<String>

    init(
        id: PaymentRailID,
        privacy: PaymentPrivacy,
        available: Bool = true,
        balance: RailBalance = .zero,
        payable: @escaping (PaymentDestination) -> Bool,
        receivable: Set<String> = []
    ) {
        self.id = id
        self.privacy = privacy
        self.isAvailable = available
        self.balance = balance
        self.payable = payable
        self.receivable = receivable
    }

    func canPay(_ destination: PaymentDestination) -> Bool { payable(destination) }
    func canReceive(_ kind: ReceiveKind) -> Bool { receivable.contains(String(describing: kind)) }
    func refresh() async {}
}

@MainActor
final class PaymentRouterTests: XCTestCase {
    private let address = PaymentDestination.bitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")

    private func cashu(available: Bool = true, onchainMelt: Bool = true) -> StubRail {
        StubRail(id: .cashu, privacy: .private, available: available, payable: { destination in
            switch destination.kind {
            case .bitcoinAddress: return onchainMelt && destination.isSatUnit
            default: return true
            }
        }, receivable: ["onchainAddress", "lightningInvoice", "ecash"])
    }

    private func onchain(available: Bool = true) -> StubRail {
        StubRail(id: .onchain, privacy: .standard, available: available, payable: { destination in
            destination.kind == .bitcoinAddress && destination.isSatUnit
        }, receivable: ["onchainAddress"])
    }

    func testBitcoinAddressWithBothRailsShowsTheSwitch() {
        let router = PaymentRouter(rails: [cashu(), onchain()])
        XCTAssertEqual(router.privacyChoice(for: address), .choosable)
        XCTAssertTrue(router.privacyChoice(for: address).showsSwitch)
        XCTAssertEqual(router.rail(for: address, privacy: .private)?.id, .cashu)
        XCTAssertEqual(router.rail(for: address, privacy: .standard)?.id, .onchain)
    }

    func testLightningAndCashuDestinationsNeverShowTheSwitch() {
        let router = PaymentRouter(rails: [cashu(), onchain()])
        for destination in [
            PaymentDestination.lightningInvoice(), .lightningOffer(), .lightningAddress(), .cashuToken, .cashuRequest
        ] {
            XCTAssertEqual(router.privacyChoice(for: destination), .fixed(.private), "\(destination.kind)")
            XCTAssertFalse(router.privacyChoice(for: destination).showsSwitch)
        }
    }

    func testUnavailableOnchainRailHidesTheSwitch() {
        let router = PaymentRouter(rails: [cashu(), onchain(available: false)])
        XCTAssertEqual(router.privacyChoice(for: address), .fixed(.private))
    }

    func testNonSatUnitHidesTheSwitch() {
        let router = PaymentRouter(rails: [cashu(), onchain()])
        XCTAssertEqual(router.privacyChoice(for: .bitcoinAddress("bc1qexample", unit: "usd")), .unavailable)
    }

    func testOnlyTheOnchainRailCanPay() {
        let router = PaymentRouter(rails: [cashu(onchainMelt: false), onchain()])
        XCTAssertEqual(router.privacyChoice(for: address), .fixed(.standard))
        XCTAssertEqual(router.rail(for: address, privacy: .private)?.id, .onchain, "falls back to the only rail")
    }

    func testNoRailCanPay() {
        let router = PaymentRouter(rails: [cashu(onchainMelt: false), onchain(available: false)])
        XCTAssertEqual(router.privacyChoice(for: address), .unavailable)
        XCTAssertNil(router.rail(for: address, privacy: .private))
    }

    func testReceiveChoice() {
        XCTAssertEqual(PaymentRouter(rails: [cashu(), onchain()]).receivePrivacyChoice(for: .onchainAddress), .choosable)
        XCTAssertEqual(PaymentRouter(rails: [cashu(), onchain(available: false)]).receivePrivacyChoice(for: .onchainAddress), .fixed(.private))
        XCTAssertEqual(PaymentRouter(rails: [cashu(), onchain()]).receivePrivacyChoice(for: .lightningInvoice), .fixed(.private))
    }

    func testChoiceResolvesWithTheRememberedDefault() {
        XCTAssertEqual(PrivacyChoice.choosable.resolved(default: .standard), .standard)
        XCTAssertEqual(PrivacyChoice.choosable.resolved(default: .private), .private)
        XCTAssertEqual(PrivacyChoice.fixed(.private).resolved(default: .standard), .private)
        XCTAssertNil(PrivacyChoice.unavailable.resolved(default: .private))
    }

    func testRealOnchainRailOnlyPaysAddressesOnItsNetwork() async {
        let rail = OnchainPaymentRail(
            service: FakeOnchainWalletService(),
            settings: OnchainRailSettings(storage: InMemoryStorage(), launchArguments: UserDefaults(suiteName: "onchain-tests-\(UUID().uuidString)")!),
            mnemonicProvider: { "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about" }
        )
        XCTAssertFalse(rail.canPay(.bitcoinAddress("tb1qfakeaddress")), "unavailable before activation")
        rail.apply(.init(network: .signet, reason: .debugForced))
        await rail.waitForActivation()
        XCTAssertTrue(rail.canPay(.bitcoinAddress("tb1qfakeaddress")))
        XCTAssertFalse(rail.canPay(.bitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")))
        XCTAssertFalse(rail.canPay(.lightningInvoice("lnbc1")))
        XCTAssertTrue(rail.canReceive(.onchainAddress))
        XCTAssertFalse(rail.canReceive(.lightningInvoice))
    }
}

// MARK: - Fee tiers

final class OnchainFeeTierTests: XCTestCase {
    func testMapsTargetsToTiers() throws {
        let estimates = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 25.3, 2: 20, 3: 18, 6: 12.1, 144: 2.4, 504: 1.1]))
        XCTAssertEqual(estimates.fast, 26, "rounded up")
        XCTAssertEqual(estimates.normal, 13)
        XCTAssertEqual(estimates.slow, 3)
        XCTAssertEqual(estimates.rate(for: .fast), 26)
        XCTAssertEqual(estimates.rate(for: FeeSelection.custom(satPerVb: 7)), 7)
        XCTAssertEqual(estimates.rate(for: FeeSelection.custom(satPerVb: 0)), 1)
    }

    func testFastFallsBackToTwoBlocks() throws {
        let estimates = try XCTUnwrap(OnchainFeeEstimates.from(targets: [2: 9, 6: 5, 144: 1]))
        XCTAssertEqual(estimates.fast, 9)
    }

    func testMissingTargetsUseTheNearestSlowerOneThenFaster() throws {
        let estimates = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 30, 10: 8]))
        XCTAssertEqual(estimates.normal, 8, "6 blocks takes the 10-block estimate")
        XCTAssertEqual(estimates.slow, 8, "nothing slower: the slowest listed")
    }

    func testRatesNeverDropBelowOneOrDecreaseWithSpeed() throws {
        let estimates = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 0.2, 6: 3, 144: 5]))
        XCTAssertEqual(estimates.slow, 5)
        XCTAssertEqual(estimates.normal, 5)
        XCTAssertEqual(estimates.fast, 5)
        let tiny = try XCTUnwrap(OnchainFeeEstimates.from(targets: [1: 0.5]))
        XCTAssertEqual([tiny.slow, tiny.normal, tiny.fast], [1, 1, 1])
    }

    func testEmptyOrInvalidTablesHaveNoEstimates() {
        XCTAssertNil(OnchainFeeEstimates.from(targets: [:]))
        XCTAssertNil(OnchainFeeEstimates.from(targets: [1: -1, 6: .nan]))
    }

    func testTierCopy() {
        XCTAssertEqual(FeeTier.allCases.map(\.title), ["Slow", "Normal", "Fast"])
        XCTAssertEqual(FeeTier.allCases.map(\.arrivalHint), ["~1 day", "~1 hr", "~10 min"])
        XCTAssertEqual(FeeTier.allCases.map(\.targetBlocks), [144, 6, 1])
    }
}

// MARK: - BIP21

final class OnchainBIP21Tests: XCTestCase {
    private let address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"

    func testBareAddressWithoutAmount() {
        XCTAssertEqual(OnchainBIP21.uri(address: address, amountSat: nil), address)
        XCTAssertEqual(OnchainBIP21.uri(address: address, amountSat: 0), address)
    }

    func testAmountIsDecimalBitcoin() {
        XCTAssertEqual(OnchainBIP21.uri(address: address, amountSat: 21), "bitcoin:\(address)?amount=0.00000021")
        XCTAssertEqual(OnchainBIP21.uri(address: address, amountSat: 100_000_000), "bitcoin:\(address)?amount=1")
        XCTAssertEqual(OnchainBIP21.uri(address: address, amountSat: 150_000_000), "bitcoin:\(address)?amount=1.5")
        XCTAssertEqual(OnchainBIP21.uri(address: address, amountSat: 123_456), "bitcoin:\(address)?amount=0.00123456")
    }

    func testAmountParsing() {
        XCTAssertEqual(OnchainBIP21.amountSat(in: "bitcoin:\(address)?amount=0.00123456"), 123_456)
        XCTAssertEqual(OnchainBIP21.amountSat(in: "bitcoin:\(address)?label=x&amount=1.5"), 150_000_000)
        XCTAssertNil(OnchainBIP21.amountSat(in: "bitcoin:\(address)"))
        XCTAssertNil(OnchainBIP21.amountSat(in: "bitcoin:\(address)?amount=0.000000001"), "more than 8 decimals")
        XCTAssertNil(OnchainBIP21.amountSat(in: "bitcoin:\(address)?amount=1,5"))
    }

    func testRoundTrip() {
        for sats: UInt64 in [1, 546, 21_000, 99_999_999, 2_100_000_000_000_000] {
            XCTAssertEqual(OnchainBIP21.amountSat(in: OnchainBIP21.uri(address: address, amountSat: sats)), sats)
        }
    }
}

// MARK: - Balance and history

final class RailAggregationTests: XCTestCase {
    func testTotalBalance() {
        let total = RailBalanceAggregation.total([
            RailBalance(spendableSat: 1_000, pendingIncomingSat: 5, pendingOutgoingSat: 0),
            RailBalance(spendableSat: 20_000, pendingIncomingSat: 300, pendingOutgoingSat: 7)
        ])
        XCTAssertEqual(total, RailBalance(spendableSat: 21_000, pendingIncomingSat: 305, pendingOutgoingSat: 7))
        XCTAssertEqual(
            RailBalanceAggregation.total([RailBalance(spendableSat: .max, pendingIncomingSat: 0, pendingOutgoingSat: 0),
                                          RailBalance(spendableSat: 1, pendingIncomingSat: 0, pendingOutgoingSat: 0)]).spendableSat,
            .max,
            "saturates rather than trapping"
        )
    }

    func testHomeBalanceAddsOnchainSpendableToSats() {
        XCTAssertEqual(
            RailBalanceAggregation.unifiedBalancesByUnit(cashu: ["sat": 1_000, "usd": 250], onchainSpendableSat: 20_000),
            ["sat": 21_000, "usd": 250]
        )
        XCTAssertEqual(
            RailBalanceAggregation.unifiedBalancesByUnit(cashu: ["usd": 250], onchainSpendableSat: 5),
            ["usd": 250, "sat": 5]
        )
        XCTAssertEqual(
            RailBalanceAggregation.unifiedBalancesByUnit(cashu: ["SAT": 1], onchainSpendableSat: 1),
            ["SAT": 2]
        )
    }

    func testCashuOnlyBalanceIsUntouched() {
        let cashu: [String: UInt64] = ["sat": 42, "eur": 7]
        XCTAssertEqual(RailBalanceAggregation.unifiedBalancesByUnit(cashu: cashu, onchainSpendableSat: 0), cashu)
    }

    func testOnchainBalanceCountsOwnUnconfirmedChangeButNotIncoming() {
        let balance = OnchainBalance(confirmed: 10_000, trustedPending: 2_000, untrustedPending: 50_000, immature: 0, total: 62_000)
        XCTAssertEqual(balance.spendable, 12_000)
    }

    private func row(_ id: String, _ seconds: TimeInterval, kind: WalletTransaction.TransactionKind = .ecash) -> WalletTransaction {
        WalletTransaction(id: id, amount: 1, type: .incoming, kind: kind, date: Date(timeIntervalSince1970: seconds), memo: nil, status: .completed)
    }

    func testHistoryMergeIsNewestFirstAndStable() {
        let cashu = [row("c3", 300), row("c1", 100), row("tie-cashu", 200)]
        let onchain = [row("o4", 400, kind: .onchain), row("tie-onchain", 200, kind: .onchain), row("o0", 0, kind: .onchain)]
        XCTAssertEqual(
            RailHistoryMerge.merge([cashu, onchain]).map(\.id),
            ["o4", "c3", "tie-cashu", "tie-onchain", "c1", "o0"]
        )
        XCTAssertEqual(RailHistoryMerge.merge([cashu, []]).map(\.id), ["c3", "tie-cashu", "c1"])
        XCTAssertTrue(RailHistoryMerge.merge([[], []]).isEmpty)
    }

    private func onchainTransaction(
        txid: String = String(repeating: "ab", count: 32),
        sent: UInt64 = 0,
        received: UInt64 = 0,
        fee: UInt64? = nil,
        height: UInt32? = nil,
        rbf: Bool = true
    ) -> OnchainTransaction {
        OnchainTransaction(
            txid: txid, sent: sent, received: received, fee: fee, vsize: 141,
            confirmationHeight: height,
            confirmationTime: height.map { Date(timeIntervalSince1970: TimeInterval($0) * 600) },
            lastSeen: Date(timeIntervalSince1970: 1_000),
            recipientAddress: "tb1qrecipient", ownAddress: "tb1qown", signalsRBF: rbf
        )
    }

    func testProjectionOfAnIncomingUnconfirmedPayment() {
        let tx = onchainTransaction(received: 50_000)
        let activity = OnchainActivityProjection.activity(from: tx, tipHeight: 100)
        XCTAssertEqual(activity.direction, .incoming)
        XCTAssertEqual(activity.amountSat, 50_000)
        XCTAssertEqual(activity.confirmations, 0)
        XCTAssertFalse(activity.canSpeedUp)

        let row = OnchainActivityProjection.walletTransaction(from: activity, network: .signet)
        XCTAssertEqual(row.id, "onchain-\(tx.txid)")
        XCTAssertEqual(row.displayTitle, "Bitcoin received", "the same title as a mint deposit")
        XCTAssertEqual(row.status, .pending)
        XCTAssertEqual(row.onchainConfirmationText, "0 of 3 confirmations")
        XCTAssertFalse(row.isPendingOnchainDeposit, "not a mint deposit")
        XCTAssertFalse(row.isPrivatePayment)
        XCTAssertNil(row.liveReceiveQuoteID)
        XCTAssertNil(row.mintQuoteIdForStatusRefresh)
        XCTAssertTrue(HomeActivity.recentTransactions(from: [row], limit: 5).contains { $0.id == row.id }, "pending rows show on Home")
    }

    func testProjectionOfAnOutgoingPaymentCountsConfirmationsThenShowsTheDate() {
        let tx = onchainTransaction(sent: 100_000, received: 39_000, fee: 1_000, height: 99)
        let activity = OnchainActivityProjection.activity(from: tx, tipHeight: 100)
        XCTAssertEqual(activity.direction, .outgoing)
        XCTAssertEqual(activity.amountSat, 60_000, "what the recipient got, fee excluded")
        XCTAssertEqual(activity.confirmations, 2)
        XCTAssertFalse(activity.canSpeedUp, "confirmed")

        let row = OnchainActivityProjection.walletTransaction(from: activity, network: .signet)
        XCTAssertEqual(row.displayTitle, "Bitcoin sent", "the same title as a mint withdrawal")
        XCTAssertEqual(row.status, .completed)
        XCTAssertEqual(row.fee, 1_000)
        XCTAssertEqual(row.onchainConfirmationText, "2 of 3 confirmations")
        XCTAssertEqual(row.onchainRail?.counterpartyAddress, "tb1qrecipient")

        let settled = OnchainActivityProjection.walletTransaction(
            from: OnchainActivityProjection.activity(from: tx, tipHeight: 120), network: .signet
        )
        XCTAssertNil(settled.onchainConfirmationText, "three or more: the row shows its date")
    }

    func testUnconfirmedOutgoingRBFPaymentCanBeSpedUp() {
        XCTAssertTrue(OnchainActivityProjection.activity(from: onchainTransaction(sent: 10_000, fee: 200), tipHeight: 5).canSpeedUp)
        XCTAssertFalse(OnchainActivityProjection.activity(from: onchainTransaction(sent: 10_000, fee: 200, rbf: false), tipHeight: 5).canSpeedUp)
    }

    func testEcashRowsStayPrivate() {
        XCTAssertTrue(row("c", 1).isPrivatePayment)
        XCTAssertEqual(row("c", 1).displayTitle, "Ecash received")
        XCTAssertNil(row("c", 1).onchainConfirmationText)
    }
}

// MARK: - Privacy default

final class PrivacyDefaultPersistenceTests: XCTestCase {
    func testDefaultsToPrivateAndPersists() {
        let storage = InMemoryStorage()
        let store = SettingsStore(storage: storage)
        XCTAssertTrue(store.privatePaymentsDefault, "Private is on by default")

        store.privatePaymentsDefault = false
        XCTAssertFalse(SettingsStore(storage: storage).privatePaymentsDefault, "the remembered value survives a relaunch")

        store.privatePaymentsDefault = true
        XCTAssertTrue(SettingsStore(storage: storage).privatePaymentsDefault)
    }

    func testIsADevicePreferenceNotWalletData() {
        XCTAssertFalse(StorageKeys.privatePaymentsDefault.hasPrefix(StorageKeys.walletDataPrefix))
        XCTAssertFalse(StorageKeys.walletBoundaryKeys.contains(StorageKeys.privatePaymentsDefault))
    }

    @MainActor
    func testSettingsManagerReadsAndWritesTheRememberedValue() {
        let storage = InMemoryStorage()
        let store = SettingsStore(storage: storage)
        store.privatePaymentsDefault = false
        let manager = SettingsManager(settingsStore: store, secureStorage: KeychainService())
        XCTAssertEqual(manager.defaultPaymentPrivacy, .standard)

        manager.defaultPaymentPrivacy = .private
        XCTAssertTrue(SettingsStore(storage: storage).privatePaymentsDefault)
    }

    func testSwitchCopy() {
        XCTAssertEqual(PrivatePaymentToggleRow.supportingText(context: .send, isPrivate: true), "Paid through your mint as ecash")
        XCTAssertEqual(PrivatePaymentToggleRow.supportingText(context: .send, isPrivate: false), "Sent on-chain. Visible on the blockchain")
        XCTAssertEqual(PrivatePaymentToggleRow.supportingText(context: .receive, isPrivate: true), "Received as ecash at your mint")
        XCTAssertEqual(PrivatePaymentToggleRow.supportingText(context: .receive, isPrivate: false), "Your own address. Visible on the blockchain")
    }
}

// MARK: - Rail behaviour over a fake wallet

@MainActor
final class OnchainPaymentRailTests: XCTestCase {
    private var center: NotificationCenter!
    private var settings: OnchainRailSettings!

    override func setUp() {
        super.setUp()
        center = NotificationCenter()
        settings = OnchainRailSettings(
            storage: InMemoryStorage(),
            launchArguments: UserDefaults(suiteName: "onchain-tests-\(UUID().uuidString)")!
        )
    }

    private func makeRail(_ service: FakeOnchainWalletService) -> OnchainPaymentRail {
        OnchainPaymentRail(
            service: service,
            settings: settings,
            notificationCenter: center,
            mnemonicProvider: { "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about" }
        )
    }

    private func incoming(_ txid: String, amount: UInt64, height: UInt32? = nil) -> OnchainTransaction {
        OnchainTransaction(
            txid: txid, sent: 0, received: amount, fee: nil, vsize: 141,
            confirmationHeight: height, confirmationTime: nil, lastSeen: Date(),
            recipientAddress: nil, ownAddress: "tb1qown", signalsRBF: false
        )
    }

    func testFirstActivationLoadsAndFullScans() async {
        let service = FakeOnchainWalletService(loadReturnsNew: true)
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()

        XCTAssertTrue(rail.isLoaded)
        let loaded = await service.loadedNetwork
        XCTAssertEqual(loaded, .signet)
        let server = await service.server
        XCTAssertEqual(server, .esplora("https://mutinynet.com/api"))
        var calls = await service.syncCalls
        XCTAssertEqual(calls, [true], "a new wallet scans the whole chain first")
        XCTAssertTrue(settings.fullScanCompletedNetworks.contains(.signet))

        await rail.syncNow()
        calls = await service.syncCalls
        XCTAssertEqual(calls, [true, false], "then syncs incrementally")
    }

    func testRestoreDoesNotCelebrateOldPaymentsButANewOneArrives() async {
        let service = FakeOnchainWalletService(loadReturnsNew: true)
        let old = incoming(String(repeating: "01", count: 32), amount: 5_000, height: 10)
        await service.configure(
            snapshot: OnchainWalletSnapshot(
                balance: OnchainBalance(confirmed: 5_000, trustedPending: 0, untrustedPending: 0, immature: 0, total: 5_000),
                transactions: [old],
                tipHeight: 20
            ),
            events: [.received(txid: old.txid, amount: 5_000, confirmed: true)]
        )
        var received: [UInt64] = []
        let observer = center.addObserver(forName: .cashuTokenReceived, object: nil, queue: nil) { note in
            if let amount = note.userInfo?["amount"] as? UInt64 { received.append(amount) }
        }
        defer { center.removeObserver(observer) }

        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()
        XCTAssertEqual(received, [], "a full scan finds history, not news")
        XCTAssertTrue(settings.retainedNetworks.contains(.signet), "funds keep the rail available")
        XCTAssertEqual(rail.balance.spendableSat, 5_000)

        let fresh = incoming(String(repeating: "02", count: 32), amount: 21_000)
        await service.configure(
            snapshot: OnchainWalletSnapshot(
                balance: OnchainBalance(confirmed: 5_000, trustedPending: 0, untrustedPending: 21_000, immature: 0, total: 26_000),
                transactions: [fresh, old],
                tipHeight: 20
            ),
            events: [.received(txid: fresh.txid, amount: 21_000, confirmed: false)]
        )
        await rail.syncNow()
        XCTAssertEqual(received, [21_000])
        XCTAssertEqual(rail.balance.spendableSat, 5_000, "incoming unconfirmed is not balance")
        XCTAssertEqual(rail.balance.pendingIncomingSat, 21_000)
        XCTAssertEqual(rail.walletTransactions.first?.status, .pending)

        await service.configure(events: [.received(txid: fresh.txid, amount: 21_000, confirmed: true)])
        await rail.syncNow()
        XCTAssertEqual(received, [21_000], "announced once per transaction")
    }

    func testSendPricesBroadcastsAndRefuses() async throws {
        let service = FakeOnchainWalletService()
        await service.configure(snapshot: OnchainWalletSnapshot(
            balance: OnchainBalance(confirmed: 100_000, trustedPending: 0, untrustedPending: 0, immature: 0, total: 100_000),
            transactions: [], tipHeight: 1
        ))
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()

        let request = RailSendRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 50_000, fee: .tier(.fast))
        let quote = try await rail.prepareSend(request)
        XCTAssertEqual(quote.feeRateSatPerVb, 12)
        XCTAssertEqual(quote.amountSat, 50_000)
        XCTAssertEqual(quote.totalSat, 50_000 + quote.feeSat)

        let result = try await rail.send(quote)
        XCTAssertEqual(result.amountSat, 50_000)
        let sent = await service.sentDrafts
        XCTAssertEqual(sent.first?.feeRateSatPerVb, 12)

        let max = try await rail.prepareSend(RailSendRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 0, sendMax: true, fee: .custom(satPerVb: 1)))
        XCTAssertEqual(max.amountSat + max.feeSat, 100_000, "Send max spends everything, less the fee")

        do {
            _ = try await rail.prepareSend(RailSendRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 200_000))
            XCTFail("over the balance")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .insufficientFunds(available: 100_000))
            let message = try XCTUnwrap(error.errorDescription)
            XCTAssertTrue(message.hasPrefix("Not enough on-chain balance. "), message)
            XCTAssertTrue(message.hasSuffix(" available"), message)
        }
    }

    func testReceiveRequestCarriesBIP21() async throws {
        let service = FakeOnchainWalletService(nextAddress: "tb1qreceive")
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()
        let plain = try await rail.receiveRequest(amountSat: nil)
        XCTAssertEqual(plain.paymentURI, "tb1qreceive")
        let withAmount = try await rail.receiveRequest(amountSat: 2_100)
        XCTAssertEqual(withAmount.paymentURI, "bitcoin:tb1qreceive?amount=0.000021")
    }

    func testDeactivationAndWalletResetClearEverything() async {
        let service = FakeOnchainWalletService(loadReturnsNew: true)
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()
        settings.setRetained(true, network: .signet)

        await rail.resetForWalletBoundary()

        XCTAssertFalse(rail.isAvailable)
        XCTAssertFalse(rail.isLoaded)
        let deletedAll = await service.deletedAll
        XCTAssertTrue(deletedAll, "wallet reset deletes the on-chain databases")
        XCTAssertTrue(settings.retainedNetworks.isEmpty)
        XCTAssertTrue(settings.fullScanCompletedNetworks.isEmpty, "a restore scans again from the start")
    }

    func testNetworkSwitchReloadsTheOtherWallet() async {
        let service = FakeOnchainWalletService()
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        rail.apply(.init(network: .testnet, reason: .mint))
        await rail.waitForActivation()
        let loaded = await service.loadedNetwork
        XCTAssertEqual(loaded, .testnet)
        XCTAssertEqual(rail.network, .testnet)

        rail.apply(nil)
        await rail.waitForActivation()
        XCTAssertFalse(rail.isLoaded)
        let unloaded = await service.loadedNetwork
        XCTAssertNil(unloaded)
    }

    func testRescanDropsTheDatabaseAndScansAgain() async throws {
        let service = FakeOnchainWalletService()
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()

        try await rail.rescan()

        let deleted = await service.deletedNetworks
        XCTAssertEqual(deleted, [.signet])
        let calls = await service.syncCalls
        XCTAssertEqual(calls.last, true)
        XCTAssertTrue(rail.isLoaded)
    }
}
