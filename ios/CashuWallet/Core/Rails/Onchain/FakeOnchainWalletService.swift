#if DEBUG
import Foundation

/// An in-memory `OnchainWalletService` for tests and previews. No BDK, no
/// network: it hands back whatever state it was given and records calls.
actor FakeOnchainWalletService: OnchainWalletService {
    var snapshotValue: OnchainWalletSnapshot
    var coinsValue: [OnchainCoin]
    var feeTable: [UInt16: Double]
    var nextAddress: String
    var pendingEvents: [OnchainWalletEvent] = []
    var loadReturnsNew: Bool
    var failure: OnchainWalletError?
    /// Thrown by `feeEstimates` only.
    var feeFailure: OnchainWalletError?
    /// Thrown by `send` after building, as a broadcast outcome.
    var sendFailure: OnchainWalletError?
    /// Thrown by `confirmBroadcast`; nil resolves it as sent.
    var confirmFailure: OnchainWalletError?
    /// What `previewSend` spends.
    var previewInputs: [String] = ["\(String(repeating: "11", count: 32)):0"]

    private(set) var loadedNetwork: OnchainNetwork?
    private(set) var server: OnchainChainServer?
    private(set) var syncCalls: [Bool] = []
    /// The stop gap of each full scan, rescans included.
    private(set) var fullScanStopGaps: [UInt32] = []
    private(set) var sentDrafts: [OnchainSendDraft] = []
    private(set) var reviewedPreviews: [OnchainSendPreview] = []
    private(set) var confirmCalls: [String] = []
    private(set) var deletedNetworks: [OnchainNetwork] = []
    private(set) var deletedAll = false

    init(
        snapshot: OnchainWalletSnapshot = .empty,
        coins: [OnchainCoin] = [],
        feeTable: [UInt16: Double] = [1: 12, 6: 6, 144: 2],
        nextAddress: String = "tb1qfakeaddressfortestsonly0000000000000",
        loadReturnsNew: Bool = false
    ) {
        self.snapshotValue = snapshot
        self.coinsValue = coins
        self.feeTable = feeTable
        self.nextAddress = nextAddress
        self.loadReturnsNew = loadReturnsNew
    }

    func configure(snapshot: OnchainWalletSnapshot? = nil, events: [OnchainWalletEvent]? = nil, failure: OnchainWalletError?? = nil) {
        if let snapshot { snapshotValue = snapshot }
        if let events { pendingEvents = events }
        if let failure { self.failure = failure }
    }

    func configureOutcomes(
        feeFailure: OnchainWalletError?? = nil,
        sendFailure: OnchainWalletError?? = nil,
        confirmFailure: OnchainWalletError?? = nil,
        feeTable: [UInt16: Double]? = nil
    ) {
        if let feeFailure { self.feeFailure = feeFailure }
        if let sendFailure { self.sendFailure = sendFailure }
        if let confirmFailure { self.confirmFailure = confirmFailure }
        if let feeTable { self.feeTable = feeTable }
    }

    private func check() throws {
        if let failure { throw failure }
    }

    func load(network: OnchainNetwork, mnemonic: String) async throws -> Bool {
        try check()
        loadedNetwork = network
        return loadReturnsNew
    }

    func setServer(_ server: OnchainChainServer?) async {
        self.server = server
    }

    func unload() async {
        loadedNetwork = nil
    }

    func snapshot() async throws -> OnchainWalletSnapshot {
        try check()
        guard loadedNetwork != nil else { throw OnchainWalletError.notLoaded }
        return snapshotValue
    }

    func sync(fullScan: Bool, stopGap: UInt32) async throws -> OnchainSyncOutcome {
        try check()
        guard loadedNetwork != nil else { throw OnchainWalletError.notLoaded }
        syncCalls.append(fullScan)
        if fullScan { fullScanStopGaps.append(stopGap) }
        let events = pendingEvents
        pendingEvents = []
        return OnchainSyncOutcome(events: events, wasFullScan: fullScan, snapshot: snapshotValue)
    }

    func nextReceiveAddress() async throws -> String {
        try check()
        return nextAddress
    }

    nonisolated func isValidAddress(_ address: String, network: OnchainNetwork) async -> Bool {
        network.looksLikeAddress(address)
    }

    func feeEstimates() async throws -> [UInt16: Double] {
        try check()
        if let feeFailure { throw feeFailure }
        return feeTable
    }

    func previewSend(_ draft: OnchainSendDraft) async throws -> OnchainSendPreview {
        try check()
        let fee = draft.feeRateSatPerVb * 141
        let spendable = snapshotValue.balance.spendable
        if draft.sendMax {
            guard spendable > fee else { throw OnchainWalletError.insufficientFunds(available: spendable) }
            return OnchainSendPreview(amount: spendable - fee, fee: fee, feeRateSatPerVb: draft.feeRateSatPerVb, inputs: previewInputs)
        }
        guard draft.amount.saturatingAdd(fee) <= spendable else {
            throw OnchainWalletError.insufficientFunds(available: spendable)
        }
        return OnchainSendPreview(amount: draft.amount, fee: fee, feeRateSatPerVb: draft.feeRateSatPerVb, inputs: previewInputs)
    }

    static let sentTxid = String(repeating: "ab", count: 32)

    func send(_ draft: OnchainSendDraft, reviewed: OnchainSendPreview) async throws -> OnchainSentTransaction {
        let preview = try await previewSend(OnchainSendDraft(
            address: draft.address, amount: draft.amount, sendMax: draft.sendMax,
            feeRateSatPerVb: reviewed.feeRateSatPerVb, coins: draft.coins
        ))
        guard preview.amount == reviewed.amount, preview.fee <= reviewed.fee else { throw OnchainWalletError.feeChanged }
        sentDrafts.append(draft)
        reviewedPreviews.append(reviewed)
        if let sendFailure { throw sendFailure }
        return OnchainSentTransaction(txid: Self.sentTxid, amount: preview.amount, fee: preview.fee)
    }

    func confirmBroadcast(txid: String) async throws -> OnchainSentTransaction {
        confirmCalls.append(txid)
        if let confirmFailure { throw confirmFailure }
        let reviewed = reviewedPreviews.last
        return OnchainSentTransaction(txid: txid, amount: reviewed?.amount ?? 0, fee: reviewed?.fee ?? 0)
    }

    func previewSpeedUp(txid: String, feeRateSatPerVb: UInt64) async throws -> OnchainSendPreview {
        try check()
        return OnchainSendPreview(amount: 0, fee: feeRateSatPerVb * 141, feeRateSatPerVb: feeRateSatPerVb)
    }

    func speedUp(txid: String, feeRateSatPerVb: UInt64, maxFeeSat: UInt64?) async throws -> String {
        try check()
        let fee = feeRateSatPerVb * 141
        if let maxFeeSat, fee > maxFeeSat { throw OnchainWalletError.feeChanged }
        return String(repeating: "cd", count: 32)
    }

    func coins() async throws -> [OnchainCoin] {
        try check()
        return coinsValue
    }

    /// "freeze:<outpoint>" / "unfreeze:<outpoint>", in call order.
    private(set) var frozenCalls: [String] = []

    func setFrozen(_ frozen: Bool, outpoint: String) async throws {
        try check()
        frozenCalls.append("\(frozen ? "freeze" : "unfreeze"):\(outpoint)")
        coinsValue = coinsValue.map { coin in
            guard coin.outpoint == outpoint else { return coin }
            return OnchainCoin(
                outpoint: coin.outpoint, amount: coin.amount, address: coin.address,
                confirmationHeight: coin.confirmationHeight, isFrozen: frozen, isChange: coin.isChange
            )
        }
    }

    func publicDescriptors() async throws -> OnchainPublicDescriptors {
        try check()
        return OnchainPublicDescriptors(
            external: "wpkh([00000000/84'/1'/0']tpubFAKE/0/*)#fake0000",
            internal: "wpkh([00000000/84'/1'/0']tpubFAKE/1/*)#fake0001"
        )
    }

    func testConnection(_ server: OnchainChainServer, expectedNetwork: OnchainNetwork?) async throws -> UInt32 {
        try check()
        return 840_000
    }

    func deleteDatabase(network: OnchainNetwork) async throws {
        deletedNetworks.append(network)
        if loadedNetwork == network { loadedNetwork = nil }
    }

    func deleteAllDatabases() async throws {
        deletedAll = true
        loadedNetwork = nil
    }
}
#endif
