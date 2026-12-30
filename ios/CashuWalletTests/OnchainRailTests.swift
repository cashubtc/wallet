import XCTest
@testable import CashuWallet

// MARK: - Activation policy

final class OnchainRailActivationTests: XCTestCase {
    /// `mints`: on-chain mint URLs, each with the network read from its
    /// deposit address (nil: not detected yet).
    private func input(
        ready: Bool = true,
        savingsEnabled: Bool? = nil,
        onByDefault: Bool = true,
        mints: KeyValuePairs<String, OnchainNetwork?> = [:],
        override: OnchainNetwork? = nil,
        defaultNetwork: OnchainNetwork = .bitcoin,
        retained: Set<OnchainNetwork> = [],
        funded: Set<OnchainNetwork> = [],
        forced: OnchainNetwork? = nil
    ) -> OnchainRailActivation.Input {
        OnchainRailActivation.Input(
            isWalletReady: ready,
            savingsEnabled: savingsEnabled,
            savingsOnByDefault: onByDefault,
            onchainMintURLs: mints.map(\.key),
            mintNetworks: Dictionary(uniqueKeysWithValues: mints.compactMap { url, network in
                network.map { (MintURLIdentity.normalized(url), $0) }
            }),
            networkOverride: override,
            defaultNetwork: defaultNetwork,
            retainedNetworks: retained,
            debugForcedNetwork: forced,
            fundedNetworks: funded
        )
    }

    func testAFreshInstallWithoutAnOnchainMintIsOnMainnet() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input()),
            .init(network: .bitcoin, reason: .defaultOn)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(defaultNetwork: .signet)),
            .init(network: .signet, reason: .defaultOn),
            "debug builds keep their configurable default"
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(override: .testnet)),
            .init(network: .testnet, reason: .defaultOn)
        )
    }

    func testTurnedOffSavingsStaysOff() {
        XCTAssertNil(OnchainRailActivation.resolve(input(savingsEnabled: false)))
        XCTAssertNil(OnchainRailActivation.resolve(input(savingsEnabled: false, retained: [.bitcoin])),
                     "history alone doesn't keep it on")
    }

    func testTurnedOffButFundedStaysOn() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(savingsEnabled: false, funded: [.bitcoin])),
            .init(network: .bitcoin, reason: .retainedFunds)
        )
    }

    func testDefaultOffWhenTestsAskForIt() {
        XCTAssertNil(OnchainRailActivation.resolve(input(onByDefault: false)))
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(savingsEnabled: true, onByDefault: false)),
            .init(network: .bitcoin, reason: .userEnabled)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(onByDefault: false, mints: ["https://mint.example.com": .bitcoin])),
            .init(network: .bitcoin, reason: .mint)
        )
    }

    func testEnableSavingsActivatesMainnetByDefaultAndRespectsDeveloperDefault() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(savingsEnabled: true)),
            .init(network: .bitcoin, reason: .userEnabled)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(savingsEnabled: true, defaultNetwork: .signet)),
            .init(network: .signet, reason: .userEnabled)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(savingsEnabled: true, override: .testnet)),
            .init(network: .testnet, reason: .userEnabled)
        )
    }

    func testDisablingSavingsTurnsItOffWhenEmptyButNeverHidesFunds() {
        XCTAssertNil(
            OnchainRailActivation.resolve(input(savingsEnabled: false, mints: ["https://onchain.cashudevkit.org": .signet]))
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(
                savingsEnabled: false,
                mints: ["https://onchain.cashudevkit.org": .signet],
                funded: [.bitcoin]
            )),
            .init(network: .bitcoin, reason: .retainedFunds)
        )
    }

    func testUnavailableUntilTheWalletIsReady() {
        XCTAssertNil(OnchainRailActivation.resolve(input(ready: false, mints: ["https://mint.example.com": .bitcoin])))
        XCTAssertNil(OnchainRailActivation.resolve(input(ready: false, forced: .signet)))
    }

    func testAnOnchainMintActivatesOnItsDetectedNetwork() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://onchain.cashudevkit.org": .signet])),
            .init(network: .signet, reason: .mint)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com": .bitcoin])),
            .init(network: .bitcoin, reason: .mint)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["http://127.0.0.1:3338": .regtest]))?.network,
            .regtest,
            "a local mint is on the network its address says, not mainnet"
        )
    }

    func testAMintDoesNotSetTheNetworkUntilItIsKnown() {
        XCTAssertNil(
            OnchainRailActivation.resolve(input(onByDefault: false, mints: ["http://127.0.0.1:3338": nil])),
            "no guessing from the hostname"
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://onchain.cashudevkit.org": nil])),
            .init(network: .bitcoin, reason: .defaultOn),
            "on by default: the default network until the mint's is read"
        )
    }

    func testTheFirstMintWithAKnownNetworkWins() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: [
                "https://a.example": .regtest, "https://b.example": .bitcoin,
            ]))?.network,
            .regtest
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: [
                "https://a.example": nil, "https://b.example": .signet,
            ]))?.network,
            .signet,
            "a mint still being read doesn't hold up one that's known"
        )
    }

    func testTheOverrideReplacesTheMintsNetwork() {
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com": .bitcoin], override: .testnet)),
            .init(network: .testnet, reason: .mint)
        )
        XCTAssertEqual(
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com": nil], override: .testnet)),
            .init(network: .testnet, reason: .mint),
            "the user's override needs no detection"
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
            OnchainRailActivation.resolve(input(mints: ["https://mint.example.com": .bitcoin], forced: .signet)),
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

        var meltOnly = MintInfo(url: "https://d.example.com", name: "D", isActive: false, balance: 0)
        meltOnly.supportedMeltMethods = [.onchain]
        XCTAssertEqual(
            OnchainRailActivation.onchainMintURLs(mints: [lightningOnly, meltOnly], activeMintURL: nil),
            [meltOnly.url]
        )
    }

    func testExplicitNetworkOverrideWinsOverFundsOnAnotherNetwork() {
        var inp = input(mints: ["https://onchain.cashudevkit.org": .signet], override: .bitcoin)
        inp.fundedNetworks = [.signet]
        XCTAssertEqual(
            OnchainRailActivation.resolve(inp),
            .init(network: .bitcoin, reason: .mint)
        )
    }
}

// MARK: - Network and server mapping

final class OnchainNetworkMappingTests: XCTestCase {
    /// The host mapping is only the mint's BIP-353 network hint now; the
    /// rail's network comes from the mint's deposit address.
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
        XCTAssertEqual(settings.defaultNetwork, .bitcoin, "mainnet by default")

        defaults.set("signet", forKey: OnchainRailSettings.Keys.launchDefaultNetwork)
        XCTAssertEqual(settings.defaultNetwork, .signet, "developer launch arg selects mutinynet default")

        defaults.set("signet", forKey: OnchainRailSettings.Keys.launchForceNetwork)
        defaults.set("https://mutinynet.com/api", forKey: OnchainRailSettings.Keys.launchEsploraURL)
        XCTAssertEqual(settings.debugForcedNetwork, .signet, "the launch argument forces the rail")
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
private final class StubRail: SendingRail {
    let id: PaymentRailID
    let privacy: PaymentPrivacy
    var isAvailable: Bool
    var balance: RailBalance
    let activity: [RailActivity] = []
    var payable: (PaymentDestination) -> Bool
    var receivable: Set<String>
    var feeSat: UInt64 = 10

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

    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 {
        balance.spendableSat
    }

    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        let needed = request.amountSat + feeSat
        guard needed <= balance.spendableSat else {
            return .unaffordable(availableSat: balance.spendableSat, neededSat: needed)
        }
        return .quoted(RailQuote(
            railID: id, privacy: privacy, request: request,
            amountSat: request.amountSat, feeSat: feeSat, feeKind: .exact, payload: .balanceEstimate
        ))
    }

    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult {
        .amount(balance.spendableSat.saturatingSubtract(feeSat), adjustedForFee: feeSat > 0)
    }

    func pay(_ quote: RailQuote) async throws -> RailPaymentResult {
        .settled(RailPaymentReceipt(
            railID: id, reference: nil, amountSat: quote.amountSat, feeSat: quote.feeSat,
            explorerURL: nil, payload: .onchain(RailSendResult(reference: "stub", amountSat: quote.amountSat, feeSat: quote.feeSat))
        ))
    }

    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult { .pending(pending) }
}

@MainActor
final class PaymentRouterTests: XCTestCase {
    private let address = PaymentDestination.bitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")

    private func cashu(available: Bool = true, onchainMelt: Bool = true, balance: UInt64 = 100_000) -> StubRail {
        StubRail(id: .cashu, privacy: .private, available: available, balance: RailBalance(spendableSat: balance, pendingIncomingSat: 0, pendingOutgoingSat: 0), payable: { destination in
            switch destination.kind {
            case .bitcoinAddress: return onchainMelt && destination.isSatUnit
            default: return true
            }
        }, receivable: ["onchainAddress", "lightningInvoice", "ecash"])
    }

    private func onchain(available: Bool = true, balance: UInt64 = 100_000) -> StubRail {
        StubRail(id: .onchain, privacy: .standard, available: available, balance: RailBalance(spendableSat: balance, pendingIncomingSat: 0, pendingOutgoingSat: 0), payable: { destination in
            destination.kind == .bitcoinAddress && destination.isSatUnit
        }, receivable: ["onchainAddress"])
    }

    func testBitcoinAddressWithBothRailsShowsTheSwitch() async {
        let router = PaymentRouter(rails: [cashu(), onchain()])
        XCTAssertEqual(router.privacyChoice(for: address), .choosable)
        XCTAssertTrue(router.privacyChoice(for: address).showsSwitch)
        let mint = await router.plan(destination: address, amount: 1_000, preference: .private)
        XCTAssertEqual(mint.selected?.railID, .cashu)
        XCTAssertEqual(mint.switchState, .enabled)
        let own = await router.plan(destination: address, amount: 1_000, preference: .standard)
        XCTAssertEqual(own.selected?.railID, .onchain)
    }

    func testLightningAndCashuDestinationsNeverShowTheSwitch() async {
        let router = PaymentRouter(rails: [cashu(), onchain()])
        for destination in [
            PaymentDestination.lightningInvoice("lnbc1"), .lightningOffer("lno1"), .lightningAddress("a@b.c"), .cashuToken, .cashuRequest
        ] {
            XCTAssertEqual(router.privacyChoice(for: destination), .fixed(.private), "\(destination.kind)")
            let plan = await router.plan(destination: destination, amount: 1_000, preference: .standard)
            XCTAssertEqual(plan.switchState, .hidden, "\(destination.kind)")
            XCTAssertEqual(plan.selected?.railID, .cashu)
        }
    }

    func testUnavailableOnchainRailHidesTheSwitch() async {
        let router = PaymentRouter(rails: [cashu(), onchain(available: false)])
        XCTAssertEqual(router.privacyChoice(for: address), .fixed(.private))
        let plan = await router.plan(destination: address, amount: 1_000, preference: .standard)
        XCTAssertEqual(plan.switchState, .hidden)
        XCTAssertEqual(plan.selected?.railID, .cashu)
    }

    func testNonSatUnitHidesTheSwitch() async {
        let router = PaymentRouter(rails: [cashu(), onchain()])
        let destination = PaymentDestination.bitcoinAddress("bc1qexample", unit: "usd")
        XCTAssertEqual(router.privacyChoice(for: destination), .unavailable)
        let plan = await router.plan(destination: destination, amount: 1_000, preference: .private)
        XCTAssertTrue(plan.hasNoCandidates)
        XCTAssertEqual(plan.switchState, .hidden)
    }

    func testOnlyTheOnchainRailCanPay() async {
        let router = PaymentRouter(rails: [cashu(onchainMelt: false), onchain()])
        XCTAssertEqual(router.privacyChoice(for: address), .fixed(.standard))
        let plan = await router.plan(destination: address, amount: 1_000, preference: .private)
        XCTAssertEqual(plan.selected?.railID, .onchain, "the only rail, whatever the preference")
        XCTAssertEqual(plan.switchState, .hidden)
        XCTAssertTrue(plan.payable)
    }

    func testNoRailCanPay() async {
        let router = PaymentRouter(rails: [cashu(onchainMelt: false), onchain(available: false)])
        XCTAssertEqual(router.privacyChoice(for: address), .unavailable)
        let plan = await router.plan(destination: address, amount: 1_000, preference: .private)
        XCTAssertNil(plan.selected)
        XCTAssertFalse(plan.payable)
    }

    func testBalancesDecideBeforeTheSwitchShows() async {
        // Private preferred and the mint can't cover it: privacy stays, Send waits.
        let short = PaymentRouter(rails: [cashu(balance: 500), onchain()])
        let keep = await short.plan(destination: address, amount: 1_000, preference: .private)
        XCTAssertEqual(keep.selected?.railID, .cashu)
        XCTAssertFalse(keep.payable)
        XCTAssertEqual(keep.note, .keepPrivateCannotPay)
        XCTAssertEqual(keep.switchState, .enabled)

        // Standard preferred and on-chain is short: the mint pays, the switch can't go back.
        let onchainShort = PaymentRouter(rails: [cashu(), onchain(balance: 500)])
        let fallback = await onchainShort.plan(destination: address, amount: 1_000, preference: .standard)
        XCTAssertEqual(fallback.selected?.railID, .cashu)
        XCTAssertTrue(fallback.payable)
        XCTAssertEqual(fallback.note, .fellBackToPrivate)
        XCTAssertEqual(fallback.switchState, .disabled)
    }

    func testReceiveChoice() {
        XCTAssertEqual(PaymentRouter(rails: [cashu(), onchain()]).receivePrivacyChoice(for: .onchainAddress), .choosable)
        XCTAssertEqual(PaymentRouter(rails: [cashu(), onchain(available: false)]).receivePrivacyChoice(for: .onchainAddress), .fixed(.private))
        XCTAssertEqual(PaymentRouter(rails: [cashu(), onchain()]).receivePrivacyChoice(for: .lightningInvoice), .fixed(.private))
    }

    func testChoiceResolvesWithTheRememberedPreference() {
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
        XCTAssertEqual(row.onchainRowNote, "Pending", "one word, like a Spending deposit; the count is in the receipt")
        XCTAssertFalse(row.isPendingOnchainDeposit, "not a mint deposit")
        XCTAssertFalse(row.isPrivatePayment)
        XCTAssertNil(row.liveReceiveQuoteID)
        XCTAssertNil(row.mintQuoteIdForStatusRefresh)
        XCTAssertTrue(HomeActivity.recentTransactions(from: [row], limit: 5).contains { $0.id == row.id }, "pending rows show on Home")
    }

    func testProjectionOfAConfirmedOutgoingPaymentShowsTheDate() {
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
        XCTAssertNil(row.onchainRowNote, "confirmed: the row shows its date, not a count")
        XCTAssertEqual(row.onchainRail?.confirmations, 2, "the receipt still counts")
        XCTAssertEqual(row.onchainRail?.counterpartyAddress, "tb1qrecipient")
    }

    func testUnconfirmedOutgoingRBFPaymentCanBeSpedUp() {
        XCTAssertTrue(OnchainActivityProjection.activity(from: onchainTransaction(sent: 10_000, fee: 200), tipHeight: 5).canSpeedUp)
        XCTAssertFalse(OnchainActivityProjection.activity(from: onchainTransaction(sent: 10_000, fee: 200, rbf: false), tipHeight: 5).canSpeedUp)
    }

    func testEcashRowsStayPrivate() {
        XCTAssertTrue(row("c", 1).isPrivatePayment)
        XCTAssertEqual(row("c", 1).displayTitle, "Ecash received")
        XCTAssertNil(row("c", 1).onchainRowNote)
    }
}

// MARK: - Privacy default

final class PrivacyDefaultPersistenceTests: XCTestCase {
    func testEachDirectionDefaultsToPrivateAndPersistsOnItsOwn() {
        let storage = InMemoryStorage()
        let store = SettingsStore(storage: storage)
        XCTAssertEqual(store.sendPrivacyPreference, .private, "Private is on by default")
        XCTAssertEqual(store.receivePrivacyPreference, .private)

        store.sendPrivacyPreference = .standard
        let relaunched = SettingsStore(storage: storage)
        XCTAssertEqual(relaunched.sendPrivacyPreference, .standard, "survives a relaunch")
        XCTAssertEqual(relaunched.receivePrivacyPreference, .private, "Receive keeps its own")

        store.receivePrivacyPreference = .standard
        store.sendPrivacyPreference = .private
        XCTAssertEqual(SettingsStore(storage: storage).sendPrivacyPreference, .private)
        XCTAssertEqual(SettingsStore(storage: storage).receivePrivacyPreference, .standard)
    }

    func testTheOldSharedValueMigratesIntoBoth() throws {
        let storage = InMemoryStorage()
        try storage.set(false, forKey: StorageKeys.privatePaymentsDefault)
        let store = SettingsStore(storage: storage)
        XCTAssertEqual(store.sendPrivacyPreference, .standard)
        XCTAssertEqual(store.receivePrivacyPreference, .standard)

        // Once migrated, each direction moves on its own.
        store.sendPrivacyPreference = .private
        XCTAssertEqual(SettingsStore(storage: storage).sendPrivacyPreference, .private)
        XCTAssertEqual(SettingsStore(storage: storage).receivePrivacyPreference, .standard)
    }

    /// Installed wallets hold these names; Savings settings are device settings.
    func testSavingsSettingsKeepTheirStoredNames() {
        XCTAssertEqual(OnchainRailSettings.Keys.savingsEnabled, "settings.onchain.savingsEnabled")
        XCTAssertEqual(OnchainRailSettings.Keys.servers, "settings.onchain.servers")
        XCTAssertEqual(OnchainRailSettings.Keys.networkOverride, "settings.onchain.networkOverride")
        XCTAssertEqual(StorageKeys.sendPrivacyPreference, "settings.sendPrivacyPreference")
        XCTAssertEqual(StorageKeys.receivePrivacyPreference, "settings.receivePrivacyPreference")
    }

    func testIsADevicePreferenceNotWalletData() {
        for key in [StorageKeys.sendPrivacyPreference, StorageKeys.receivePrivacyPreference] {
            XCTAssertFalse(key.hasPrefix(StorageKeys.walletDataPrefix), key)
            XCTAssertFalse(StorageKeys.walletBoundaryKeys.contains(key), key)
        }
    }

    @MainActor
    func testSettingsManagerReadsAndWritesEachDirection() {
        let storage = InMemoryStorage()
        let store = SettingsStore(storage: storage)
        store.sendPrivacyPreference = .standard
        let manager = SettingsManager(settingsStore: store)
        XCTAssertEqual(manager.sendPrivacyPreference, .standard)
        XCTAssertEqual(manager.receivePrivacyPreference, .private)

        manager.sendPrivacyPreference = .private
        manager.receivePrivacyPreference = .standard
        XCTAssertEqual(SettingsStore(storage: storage).sendPrivacyPreference, .private)
        XCTAssertEqual(SettingsStore(storage: storage).receivePrivacyPreference, .standard)
    }

    func testSourceCopy() {
        XCTAssertEqual(PaymentSourceCopy.spendingTitle("Testnut"), "Spending · Testnut")
        XCTAssertEqual(PaymentSourceCopy.spendingTitle(nil), "Spending")
        XCTAssertEqual(PaymentSourceCopy.name(.standard), "Savings")
        XCTAssertEqual(PaymentSourceCopy.rowLabel(.send), "From")
        XCTAssertEqual(PaymentSourceCopy.rowLabel(.receive), "To")
        XCTAssertEqual(PaymentSourceCopy.listTitle(.send), "Pay from")
        XCTAssertEqual(PaymentSourceCopy.listTitle(.receive), "Receive to")
        XCTAssertEqual(PaymentSourceCopy.accessibilityLabel(.send, value: "Spending · Testnut"), "Pay from, Spending, Testnut")
        XCTAssertEqual(PaymentSourceCopy.accessibilityLabel(.receive, value: "Savings"), "Receive to, Savings")
        XCTAssertEqual(PaymentSourceCopy.accessibilityHint(.send), "Shows where this payment can come from")
        XCTAssertEqual(PaymentSourceCopy.accessibilityHint(.receive), "Shows where this payment can go")
        XCTAssertEqual(PaymentSourceCopy.receiveSpending, "Arrives at your mint")
        XCTAssertEqual(PaymentSourceCopy.receiveSavings, "Your own address")
        // The trade-off is said once, under the list.
        XCTAssertTrue(PaymentSourceCopy.listFootnote(.send).contains("public on the Bitcoin network"))
        XCTAssertTrue(PaymentSourceCopy.listFootnote(.receive).contains("public on the Bitcoin network"))
        XCTAssertFalse((PaymentSourceCopy.listFootnote(.send) + PaymentSourceCopy.listFootnote(.receive)).lowercased().contains("private"))
        XCTAssertEqual(PaymentSourceCopy.firstSentence("Couldn't reach the mint. Try again later."), "Couldn't reach the mint.")
        XCTAssertEqual(PaymentSourceCopy.firstSentence("The mint didn't answer"), "The mint didn't answer.")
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
            XCTAssertTrue(message.hasPrefix("Not enough in Savings. "), message)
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

    func testRescanUsesTheStandardStopGapAndDeepRescanTheWiderOne() async throws {
        let service = FakeOnchainWalletService()
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()

        try await rail.rescan()
        try await rail.rescan(stopGap: OnchainStopGap.deep)

        let gaps = await service.fullScanStopGaps
        XCTAssertEqual(gaps, [OnchainStopGap.standard, OnchainStopGap.standard, OnchainStopGap.deep])
        XCTAssertEqual(OnchainStopGap.standard, 20)
        XCTAssertEqual(OnchainStopGap.deep, 100)
        XCTAssertTrue(rail.isLoaded)
    }

    func testRescanRefusesAndSyncDefersWhilePendingBroadcastUnresolved() async throws {
        let service = FakeOnchainWalletService(
            snapshot: OnchainWalletSnapshot(
                balance: OnchainBalance(confirmed: 50_000, trustedPending: 0, untrustedPending: 0, immature: 0, total: 50_000),
                transactions: [],
                tipHeight: 100
            )
        )
        let pendingTxid = String(repeating: "ab", count: 32)
        await service.configureOutcomes(
            sendFailure: OnchainWalletError.possiblySent(txid: pendingTxid),
            confirmFailure: OnchainWalletError.possiblySent(txid: pendingTxid)
        )
        let rail = makeRail(service)
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()
        let syncsBeforeSend = await service.syncCalls.count

        let quote = try await rail.prepareSend(RailSendRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 10_000))
        do {
            _ = try await rail.send(quote)
            XCTFail("expected possiblySent")
        } catch OnchainWalletError.possiblySent(let id) {
            XCTAssertEqual(id, pendingTxid)
        }

        // Sync must not proceed while a pending broadcast remains unresolved.
        await rail.syncNow()
        let syncsAfterAttempt = await service.syncCalls.count
        XCTAssertEqual(syncsAfterAttempt, syncsBeforeSend)

        // Rescan must refuse to wipe the database while unresolved.
        do {
            try await rail.rescan()
            XCTFail("expected pendingBroadcastsExist")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .pendingBroadcastsExist)
        }
        let deleted = await service.deletedNetworks
        XCTAssertTrue(deleted.isEmpty)
    }

    func testBroadcastFailureClassificationAndServerNormalization() {
        // "already spent" must NOT be treated as alreadyKnown!
        XCTAssertEqual(
            OnchainBroadcastFailure.classify(rejection: "sendrawtransaction RPC error: inputs already spent"),
            .rejected(.broadcastRejected)
        )
        XCTAssertEqual(
            OnchainBroadcastFailure.classify(rejection: "txn-already-in-mempool"),
            .alreadyKnown
        )
        XCTAssertEqual(
            OnchainBroadcastFailure.classify(rejection: "Transaction already in block chain"),
            .alreadyKnown
        )
        XCTAssertTrue(OnchainBroadcastFailure.isDefiniteHttpRejection(status: 400))
        XCTAssertFalse(OnchainBroadcastFailure.isDefiniteHttpRejection(status: 408))
        XCTAssertFalse(OnchainBroadcastFailure.isDefiniteHttpRejection(status: 429))
        XCTAssertFalse(OnchainBroadcastFailure.isDefiniteHttpRejection(status: 499))
        XCTAssertTrue(OnchainBroadcastFailure.isElectrumTransactionNotFound("No such mempool or blockchain transaction"))
        XCTAssertFalse(OnchainBroadcastFailure.isElectrumTransactionNotFound("Rate limit exceeded"))

        XCTAssertEqual(
            OnchainChainServer.parse("SSL://Electrum.Example.COM:50002"),
            .electrum("ssl://electrum.example.com:50002")
        )
        XCTAssertNil(OnchainChainServer.parse("ssl://user:pass@example.com:50002"))
        XCTAssertNil(OnchainChainServer.parse("https://user:pass@mempool.space/api"))
    }
}

// MARK: - Settings → Savings copy

final class SavingsSettingsCopyTests: XCTestCase {
    func testLastUpdatedSaysWhenInShortWords() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        func value(_ secondsAgo: TimeInterval?, updating: Bool = false) -> String {
            BitcoinSettingsCopy.lastUpdatedValue(
                isUpdating: updating,
                lastSyncedAt: secondsAgo.map { now.addingTimeInterval(-$0) },
                now: now
            )
        }
        XCTAssertEqual(value(0, updating: true), "Updating…")
        XCTAssertEqual(value(nil), "Not yet")
        XCTAssertEqual(value(59), "Just now")
        XCTAssertEqual(value(120), "2 min ago")
        XCTAssertEqual(value(3 * 3_600), "3 hr ago")
        XCTAssertEqual(value(25 * 3_600), "1 day ago")
        XCTAssertEqual(value(49 * 3_600), "2 days ago")
        XCTAssertEqual(value(-5), "Just now", "a clock running behind reads as now")
    }

    func testRescanCopyIsShortAndMatchesAndroid() {
        XCTAssertEqual(BitcoinSettingsCopy.rescanTitle, "Rescan wallet?")
        XCTAssertEqual(BitcoinSettingsCopy.rescanMessage, "Checks the blockchain again for this wallet's payments.")
        XCTAssertEqual(BitcoinSettingsCopy.rescan, "Rescan")
        XCTAssertEqual(BitcoinSettingsCopy.deepRescan, "Deep rescan")
        XCTAssertEqual(BitcoinSettingsCopy.connected(height: 850_000), "Connected · block 850,000")
    }
}
