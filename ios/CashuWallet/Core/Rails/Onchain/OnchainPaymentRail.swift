import Foundation
import Combine

/// The self-custodial on-chain rail, over `OnchainWalletService`. Owns
/// activation (load, first full scan), syncing (foreground, pull-to-refresh,
/// every 60 s while something is unconfirmed, right after a broadcast),
/// arrival feedback, and the send/receive/speed-up operations the screens use.
@MainActor
final class OnchainPaymentRail: ObservableObject, SendingRail, ReceivingRail {
    let id = PaymentRailID.onchain
    let privacy = PaymentPrivacy.standard

    /// The BDK-agnostic wallet. Settings screens (coins, server, descriptor
    /// export) may use it through this accessor; payments go through the rail.
    let service: OnchainWalletService

    private let settings: OnchainRailSettings
    private let mnemonicProvider: @Sendable () throws -> String?
    private let notificationCenter: NotificationCenter
    private let pollInterval: Duration

    @Published private(set) var decision: OnchainRailActivation.Decision?
    @Published private(set) var isLoaded = false
    @Published private(set) var snapshot: OnchainWalletSnapshot = .empty
    @Published private(set) var isSyncing = false
    @Published private(set) var isFullScanning = false
    /// The last sync's failure, in plain words; nil once a sync succeeds.
    @Published private(set) var syncError: String?
    @Published private(set) var lastSyncedAt: Date?
    /// History rows in the wallet's shared shape, newest first.
    @Published private(set) var walletTransactions: [WalletTransaction] = []
    /// The fee tiers last fetched, for the review's fee line. Never invented.
    @Published private(set) var feeEstimates: OnchainFeeEstimates?
    /// The last fetch of fee rates failed: only a custom rate can be priced.
    @Published private(set) var feeEstimatesFailed = false

    private var activationTask: Task<Void, Never>?
    private var syncTask: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    /// Serializes send, speed-up, confirmBroadcast and rescan so actor
    /// reentrancy cannot run concurrent broadcasts or wipe an active send.
    private var sendBusy = false
    private var sendWaiters: [CheckedContinuation<Void, Never>] = []
    private var isForeground = true
    private var announcedTxids: Set<String> = []
    /// True for a receive that is the wallet's own money arriving (a move to
    /// Savings, onchain-wallet.md §10): it plays no arrival. Set by
    /// `SavingsMoveService`, which knows the moves.
    var isOwnMoneyArrival: (OnchainTransaction) -> Bool = { _ in false }
    private var cachedFees: (estimates: OnchainFeeEstimates, fetchedAt: Date)?

    init(
        service: OnchainWalletService,
        settings: OnchainRailSettings = .shared,
        notificationCenter: NotificationCenter = .default,
        pollInterval: Duration = .seconds(60),
        mnemonicProvider: @escaping @Sendable () throws -> String? = { try KeychainService().loadMnemonic() }
    ) {
        self.service = service
        self.settings = settings
        self.notificationCenter = notificationCenter
        self.pollInterval = pollInterval
        self.mnemonicProvider = mnemonicProvider
    }

    // MARK: - PaymentRail

    var isAvailable: Bool { decision != nil }

    var network: OnchainNetwork? { decision?.network }

    var server: OnchainChainServer? { network.flatMap(settings.effectiveServer(for:)) }

    var balance: RailBalance {
        RailBalance(
            spendableSat: snapshot.balance.spendable,
            pendingIncomingSat: snapshot.balance.untrustedPending,
            pendingOutgoingSat: 0
        )
    }

    var activity: [RailActivity] {
        snapshot.transactions.map { OnchainActivityProjection.activity(from: $0, tipHeight: snapshot.tipHeight) }
    }

    func canPay(_ destination: PaymentDestination) -> Bool {
        guard isAvailable, let network, destination.kind == .bitcoinAddress, destination.isSatUnit,
              let target = destination.target else { return false }
        return network.looksLikeAddress(target)
    }

    func canReceive(_ kind: ReceiveKind) -> Bool {
        isAvailable && kind == .onchainAddress
    }

    func refresh() async {
        await syncNow()
    }

    // MARK: - Activation

    /// Applies an activation decision. Calls are serialized: each waits for
    /// the previous one, so the wallet never loads twice or on a stale network.
    func apply(_ newDecision: OnchainRailActivation.Decision?) {
        let previous = activationTask
        activationTask = Task { [weak self] in
            await previous?.value
            await self?.performApply(newDecision)
        }
    }

    /// Waits for pending activation work (tests, and sends that start while
    /// the wallet is still opening).
    func waitForActivation() async {
        await activationTask?.value
    }

    private func performApply(_ newDecision: OnchainRailActivation.Decision?) async {
        let networkChanged = newDecision?.network != decision?.network
        guard networkChanged || newDecision != decision || (newDecision != nil && !isLoaded) else { return }
        decision = newDecision
        if networkChanged || newDecision == nil {
            await closeWallet()
        }
        guard let network = newDecision?.network, !isLoaded else { return }
        await openWallet(network: network)
    }

    private func openWallet(network: OnchainNetwork, stopGap: UInt32 = OnchainStopGap.standard) async {
        let provider = mnemonicProvider
        do {
            let mnemonic = try await Task.detached(priority: .userInitiated) { try provider() }.value
            guard let mnemonic, decision?.network == network else { return }
            await service.setServer(settings.effectiveServer(for: network))
            await service.setOnBroadcastReserved { [weak self] txid in
                Task { @MainActor [weak self] in
                    self?.settings.setPendingBroadcast(true, txid: txid, network: network)
                }
            }
            let isNew = try await service.load(network: network, mnemonic: mnemonic)
            guard decision?.network == network else { return }
            if isNew {
                settings.setFullScanCompleted(false, network: network)
                // A new or rebuilt database: the coins the user froze stay frozen.
                for outpoint in settings.frozenCoins(network: network) {
                    try? await service.setFrozen(true, outpoint: outpoint)
                }
            }
            let local = try await service.snapshot()
            guard decision?.network == network else { return }
            // What the wallet held before this launch is not news.
            announcedTxids = Set(local.transactions.map(\.txid))
            publish(local, network: network)
            isLoaded = true
            syncError = nil
        } catch {
            AppLogger.wallet.error("onchain open failed error_type=\(String(reflecting: type(of: error)), privacy: .public)")
            syncError = Self.message(for: error)
            return
        }
        await syncNow(stopGap: stopGap)
    }

    private func closeWallet() async {
        pollTask?.cancel()
        pollTask = nil
        syncTask?.cancel()
        syncTask = nil
        cachedFees = nil
        feeEstimates = nil
        feeEstimatesFailed = false
        isLoaded = false
        isSyncing = false
        isFullScanning = false
        snapshot = .empty
        walletTransactions = []
        announcedTxids = []
        await service.unload()
    }

    /// Pauses the on-chain wallet before a wallet boundary without deleting
    /// its databases, so a rollback preserves any locally reserved transactions.
    func pauseForWalletBoundary() async {
        activationTask?.cancel()
        await activationTask?.value
        activationTask = nil
        decision = nil
        syncError = nil
        lastSyncedAt = nil
        await closeWallet()
    }

    /// Wallet reset or a new seed: close the wallet, delete every on-chain
    /// database and forget the wallet-scoped markers. The next activation
    /// starts from a full scan.
    func resetForWalletBoundary() async {
        await pauseForWalletBoundary()
        do {
            try await service.deleteAllDatabases()
        } catch {
            AppLogger.wallet.error("onchain reset: database removal failed error_type=\(String(reflecting: type(of: error)), privacy: .public)")
        }
        settings.clearWalletScopedData()
    }

    // MARK: - Sync

    /// Syncs now, or joins a sync already running. A network's first sync
    /// is a full scan, up to `stopGap` unused addresses.
    func syncNow(forceFullScan: Bool = false, stopGap: UInt32 = OnchainStopGap.standard) async {
        if let syncTask {
            await syncTask.value
            if !forceFullScan { return }
        }
        guard isLoaded, let network else { return }
        let fullScan = forceFullScan || !settings.fullScanCompletedNetworks.contains(network)
        let task = Task { [weak self] () -> Void in
            await self?.performSync(fullScan: fullScan, stopGap: stopGap, network: network)
        }
        syncTask = task
        await task.value
        if syncTask == task { syncTask = nil }
    }

    private func performSync(fullScan: Bool, stopGap: UInt32, network: OnchainNetwork) async {
        isSyncing = true
        isFullScanning = fullScan
        defer {
            isSyncing = false
            isFullScanning = false
        }
        // A payment whose broadcast outcome was unknown goes out again as it
        // was signed, before a sync could forget it. If any remain unresolved,
        // skip sync so BDK cannot evict a still-propagating transaction.
        let allResolved = await resolvePendingBroadcasts(network: network)
        guard allResolved else {
            schedulePolling()
            return
        }
        do {
            let outcome = try await service.sync(fullScan: fullScan, stopGap: stopGap)
            guard decision?.network == network, isLoaded else { return }
            if fullScan { settings.setFullScanCompleted(true, network: network) }
            publish(outcome.snapshot, network: network)
            syncError = nil
            lastSyncedAt = Date()
            announceArrivals(outcome.events, fromFullScan: outcome.wasFullScan)
        } catch is CancellationError {
            return
        } catch {
            guard decision?.network == network else { return }
            syncError = Self.message(for: error)
        }
        schedulePolling()
    }

    private func publish(_ snapshot: OnchainWalletSnapshot, network: OnchainNetwork) {
        self.snapshot = snapshot
        walletTransactions = OnchainActivityProjection.walletTransactions(from: snapshot, network: network)
        if snapshot.hasFundsOrHistory {
            settings.setRetained(true, network: network)
        } else if settings.fullScanCompletedNetworks.contains(network) {
            settings.setRetained(false, network: network)
        }
        if snapshot.balance.total > 0 {
            settings.setFunded(true, network: network)
        } else if settings.fullScanCompletedNetworks.contains(network) {
            settings.setFunded(false, network: network)
        }
    }

    /// An incoming payment seen during a sync plays the same arrival the ecash
    /// rail uses (haptic, "+N", announcement), once per transaction. A full
    /// scan (restore, rescan) finds history, not news, and a move to Savings
    /// is the user's own money, not a payment received.
    private func announceArrivals(_ events: [OnchainWalletEvent], fromFullScan: Bool) {
        for event in events {
            guard case .received(let txid, let amount, _) = event else { continue }
            let isNew = announcedTxids.insert(txid).inserted
            guard isNew, !fromFullScan, amount > 0 else { continue }
            if let transaction = snapshot.transactions.first(where: { $0.txid == txid }),
               isOwnMoneyArrival(transaction) {
                continue
            }
            notificationCenter.post(
                name: .cashuTokenReceived,
                object: nil,
                userInfo: ["amount": amount, "unit": "sat", "source": "onchain", "homeHaptic": true]
            )
        }
        if fromFullScan {
            announcedTxids.formUnion(snapshot.transactions.map(\.txid))
        }
    }

    /// True while a transaction still has fewer than three confirmations, so
    /// its row keeps counting.
    var hasSettlingTransactions: Bool {
        snapshot.transactions.contains { $0.confirmations(tipHeight: snapshot.tipHeight) < OnchainActivityProjection.settledConfirmations }
    }

    private func schedulePolling() {
        let needsPolling = isLoaded && isForeground && hasSettlingTransactions
        guard needsPolling else {
            pollTask?.cancel()
            pollTask = nil
            return
        }
        guard pollTask == nil else { return }
        let interval = pollInterval
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: interval)
                guard !Task.isCancelled, let self else { return }
                await self.syncNow()
                if !self.hasSettlingTransactions || !self.isForeground { break }
            }
            self?.pollTask = nil
        }
    }

    func setForeground(_ foreground: Bool) {
        guard foreground != isForeground else { return }
        isForeground = foreground
        if foreground {
            Task { await syncNow() }
        } else {
            pollTask?.cancel()
            pollTask = nil
        }
    }

    // MARK: - Receive

    func receiveRequest(amountSat: UInt64?) async throws -> RailReceiveRequest {
        try await requireLoaded()
        let address = try await service.nextReceiveAddress()
        return RailReceiveRequest(
            address: address,
            paymentURI: OnchainBIP21.uri(address: address, amountSat: amountSat),
            amountSat: amountSat
        )
    }

    /// The incoming transaction to `address`, once one is seen.
    func incomingTransaction(to address: String) -> OnchainTransaction? {
        snapshot.transactions.first { $0.isIncoming && $0.ownAddress == address }
    }

    // MARK: - Send

    /// Fee tiers, cached for a minute.
    func currentFeeEstimates(forceRefresh: Bool = false) async throws -> OnchainFeeEstimates {
        if !forceRefresh, let cachedFees, Date().timeIntervalSince(cachedFees.fetchedAt) < 60 {
            return cachedFees.estimates
        }
        try await requireLoaded()
        let table: [UInt16: Double]
        do {
            table = try await service.feeEstimates()
        } catch is CancellationError {
            throw CancellationError()
        } catch OnchainWalletError.noServer {
            feeEstimatesFailed = true
            throw OnchainWalletError.noServer
        } catch {
            feeEstimatesFailed = true
            throw OnchainWalletError.feeRatesUnavailable
        }
        guard let estimates = OnchainFeeEstimates.from(targets: table) else {
            feeEstimatesFailed = true
            throw OnchainWalletError.feeRatesUnavailable
        }
        cachedFees = (estimates, Date())
        feeEstimates = estimates
        feeEstimatesFailed = false
        return estimates
    }

    // MARK: - SendingRail (routing contract, onchain-wallet.md §7)

    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 {
        balance.spendableSat
    }

    /// Prices the payment from an unsigned transaction: the fee speed (or a
    /// custom rate) and the coins come from the review's options.
    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        let spendable = balance.spendableSat
        let sendMax = request.sendsMax(on: id)
        let options = request.options
        if !sendMax, options.coins == nil, request.amountSat > spendable {
            // Plainly over the balance: no transaction to build. The fee line
            // still gets its rates.
            Task { _ = try? await self.currentFeeEstimates() }
            return .unaffordable(availableSat: spendable, neededSat: request.amountSat)
        }
        do {
            do {
                _ = try await currentFeeEstimates()
            } catch OnchainWalletError.feeRatesUnavailable {
                // A custom rate needs no estimate; a tier can't be priced.
                guard case .custom = options.fee else { throw OnchainWalletError.feeRatesUnavailable }
            }
            let quote = try await prepareSend(Self.sendRequest(request, sendMax: sendMax))
            return .quoted(RailQuote(
                railID: id,
                privacy: privacy,
                request: request,
                amountSat: quote.amountSat,
                feeSat: quote.feeSat,
                feeKind: .exact,
                payload: .onchain(quote)
            ))
        } catch OnchainWalletError.insufficientFunds(let available) {
            // Chosen coins report what they hold; otherwise the whole balance.
            return .unaffordable(
                availableSat: options.coins != nil ? available : spendable,
                neededSat: request.amountSat
            )
        } catch {
            return .failed(message: Self.message(for: error))
        }
    }

    /// Send max: everything the wallet (or the chosen coins) holds, less the
    /// fee at the current speed.
    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult {
        do {
            let quote = try await prepareSend(Self.sendRequest(request, sendMax: true))
            return .amount(quote.amountSat, adjustedForFee: quote.amountSat < balance.spendableSat)
        } catch OnchainWalletError.insufficientFunds(let available) {
            let shown = request.options.coins != nil ? available : balance.spendableSat
            return .unaffordable(message: Self.message(for: OnchainWalletError.insufficientFunds(available: shown)))
        } catch {
            return .failed(RailQuoteFailure(message: Self.message(for: error), severity: .caution))
        }
    }

    /// Signs and broadcasts the reviewed transaction. An unknown broadcast
    /// outcome is pending ("possibly sent"), never a failure.
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult {
        guard case .onchain(let sendQuote) = quote.payload else {
            return .failed(Self.failure(OnchainWalletError.invalidAddress))
        }
        do {
            return .settled(receipt(for: try await send(sendQuote)))
        } catch OnchainWalletError.possiblySent(let txid) {
            return .pending(possiblySent(txid))
        } catch {
            return .failed(Self.failure(error))
        }
    }

    /// Checks a possibly sent payment by its id, sending the same signed
    /// transaction again when the network doesn't have it.
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult {
        guard pending.kind == .possiblySent, let txid = pending.reference else { return .pending(pending) }
        do {
            return .settled(receipt(for: try await confirmBroadcast(txid: txid)))
        } catch OnchainWalletError.possiblySent {
            return .pending(pending)
        } catch {
            // A definite answer: nothing went out and the coins are free.
            return .failed(Self.failure(error))
        }
    }

    private func receipt(for result: RailSendResult) -> RailPaymentReceipt {
        RailPaymentReceipt(
            railID: id,
            reference: result.reference,
            amountSat: result.amountSat,
            feeSat: result.feeSat,
            explorerURL: network?.explorerTransactionURL(txid: result.reference),
            payload: .onchain(result)
        )
    }

    private func possiblySent(_ txid: String) -> RailPendingPayment {
        RailPendingPayment(
            kind: .possiblySent,
            railID: id,
            reference: txid,
            message: Self.message(for: OnchainWalletError.possiblySent(txid: txid))
        )
    }

    /// The fee may have moved: paying again prices it again.
    private static func failure(_ error: Error) -> RailPaymentFailure {
        RailPaymentFailure(error: error, message: message(for: error), requiresFreshQuote: true)
    }

    private static func sendRequest(_ request: RailQuoteRequest, sendMax: Bool) -> RailSendRequest {
        RailSendRequest(
            destination: .bitcoinAddress(request.destination.target ?? ""),
            amountSat: request.amountSat,
            sendMax: sendMax,
            fee: request.options.fee,
            coins: request.options.coins
        )
    }

    func prepareSend(_ request: RailSendRequest) async throws -> RailSendQuote {
        guard request.destination.kind == .bitcoinAddress, let address = request.destination.target else {
            throw OnchainWalletError.invalidAddress
        }
        try await requireLoaded()
        let rate: UInt64
        switch request.fee {
        case .custom(let satPerVb):
            rate = min(max(1, satPerVb), OnchainFeeEstimates.maximumRateSatPerVb)
        case .tier(let tier):
            rate = try await currentFeeEstimates().rate(for: tier)
        }
        let preview = try await service.previewSend(Self.draft(for: request, address: address, rate: rate))
        return RailSendQuote(
            request: request,
            amountSat: preview.amount,
            feeSat: preview.fee,
            feeRateSatPerVb: preview.feeRateSatPerVb,
            inputs: preview.inputs
        )
    }

    /// Signs and broadcasts exactly the reviewed payment. Returns what
    /// actually went out. `possiblySent` means the outcome is unknown: the
    /// coins stay reserved, and `confirmBroadcast` (or the next sync) sends
    /// the same transaction again; never build a new one for it.
    func send(_ quote: RailSendQuote) async throws -> RailSendResult {
        guard let address = quote.request.destination.target else { throw OnchainWalletError.invalidAddress }
        try await requireLoaded()
        return try await withSendLock {
            let draft = Self.draft(for: quote.request, address: address, rate: quote.feeRateSatPerVb)
            let reviewed = OnchainSendPreview(
                amount: quote.amountSat,
                fee: quote.feeSat,
                feeRateSatPerVb: quote.feeRateSatPerVb,
                inputs: quote.inputs
            )
            do {
                let sent = try await service.send(draft, reviewed: reviewed)
                if let network { settings.setPendingBroadcast(false, txid: sent.txid, network: network) }
                return await didSend(sent)
            } catch OnchainWalletError.possiblySent(let txid) {
                await recordPossiblySent(txid)
                throw OnchainWalletError.possiblySent(txid: txid)
            } catch {
                await clearUnreservedPendingBroadcasts()
                throw error
            }
        }
    }

    /// Checks a payment whose broadcast outcome was unknown and sends the
    /// same transaction again if the network doesn't have it.
    func confirmBroadcast(txid: String) async throws -> RailSendResult {
        try await requireLoaded()
        guard let network else { throw OnchainWalletError.notLoaded }
        return try await withSendLock {
            do {
                let sent = try await service.confirmBroadcast(txid: txid)
                settings.setPendingBroadcast(false, txid: txid, network: network)
                return await didSend(sent)
            } catch OnchainWalletError.possiblySent(let txid) {
                throw OnchainWalletError.possiblySent(txid: txid)
            } catch let error as OnchainWalletError {
                // A definite answer: the network refused it and its coins are free.
                settings.setPendingBroadcast(false, txid: txid, network: network)
                await refreshLocalState()
                throw error
            }
        }
    }

    /// Payments still waiting on a definite broadcast outcome.
    var pendingBroadcastTxids: [String] {
        network.map(settings.pendingBroadcasts(network:)) ?? []
    }

    private func recordPossiblySent(_ txid: String) async {
        if let network { settings.setPendingBroadcast(true, txid: txid, network: network) }
        announcedTxids.insert(txid)
        // The reserved payment shows as pending, its coins no longer spendable.
        await refreshLocalState()
    }

    private func didSend(_ sent: OnchainSentTransaction) async -> RailSendResult {
        announcedTxids.insert(sent.txid)
        await refreshLocalState()
        Task { await self.syncNow() }
        return RailSendResult(reference: sent.txid, amountSat: sent.amount, feeSat: sent.fee)
    }

    /// Resolves persisted pending broadcasts. Returns true once none remain
    /// unresolved; false if at least one is still possibly sent.
    private func resolvePendingBroadcasts(network: OnchainNetwork) async -> Bool {
        let pending = settings.pendingBroadcasts(network: network)
        guard !pending.isEmpty else { return true }
        var allResolved = true
        for txid in pending {
            do {
                _ = try await withSendLock {
                    try await service.confirmBroadcast(txid: txid)
                }
                settings.setPendingBroadcast(false, txid: txid, network: network)
            } catch OnchainWalletError.possiblySent {
                allResolved = false
            } catch is CancellationError {
                return false
            } catch {
                settings.setPendingBroadcast(false, txid: txid, network: network)
            }
        }
        return allResolved
    }

    private func clearUnreservedPendingBroadcasts() async {
        guard let network, let local = try? await service.snapshot() else { return }
        let known = Set(local.transactions.map(\.txid))
        for txid in settings.pendingBroadcasts(network: network) where !known.contains(txid) {
            settings.setPendingBroadcast(false, txid: txid, network: network)
        }
    }

    private func withSendLock<T>(_ work: () async throws -> T) async rethrows -> T {
        while sendBusy {
            await withCheckedContinuation { continuation in
                sendWaiters.append(continuation)
            }
        }
        sendBusy = true
        defer {
            sendBusy = false
            if !sendWaiters.isEmpty {
                let next = sendWaiters.removeFirst()
                next.resume()
            }
        }
        return try await work()
    }

    func previewSpeedUp(txid: String, feeRateSatPerVb: UInt64) async throws -> OnchainSendPreview {
        try await requireLoaded()
        return try await service.previewSpeedUp(txid: txid, feeRateSatPerVb: feeRateSatPerVb)
    }

    func speedUp(txid: String, feeRateSatPerVb: UInt64, maxFeeSat: UInt64? = nil) async throws -> String {
        try await requireLoaded()
        return try await withSendLock {
            let replacement: String
            do {
                replacement = try await service.speedUp(txid: txid, feeRateSatPerVb: feeRateSatPerVb, maxFeeSat: maxFeeSat)
            } catch OnchainWalletError.possiblySent(let replacementTxid) {
                await recordPossiblySent(replacementTxid)
                throw OnchainWalletError.possiblySent(txid: replacementTxid)
            } catch {
                await clearUnreservedPendingBroadcasts()
                throw error
            }
            if let network { settings.setPendingBroadcast(false, txid: replacement, network: network) }
            announcedTxids.insert(replacement)
            await refreshLocalState()
            Task { await self.syncNow() }
            return replacement
        }
    }

    private static func draft(for request: RailSendRequest, address: String, rate: UInt64) -> OnchainSendDraft {
        OnchainSendDraft(
            address: address,
            amount: request.amountSat,
            sendMax: request.sendMax,
            feeRateSatPerVb: rate,
            coins: request.coins
        )
    }

    private func requireLoaded() async throws {
        if !isLoaded { await activationTask?.value }
        guard isLoaded else { throw OnchainWalletError.notLoaded }
    }

    private func refreshLocalState() async {
        guard let network, let local = try? await service.snapshot() else { return }
        publish(local, network: network)
        schedulePolling()
    }

    // MARK: - Coins, descriptors, server

    func coins() async throws -> [OnchainCoin] {
        try await requireLoaded()
        return try await service.coins()
    }

    func setFrozen(_ frozen: Bool, coin: OnchainCoin) async throws {
        try await requireLoaded()
        try await service.setFrozen(frozen, outpoint: coin.outpoint)
        if let network { settings.setFrozenCoin(frozen, outpoint: coin.outpoint, network: network) }
    }

    func publicDescriptors() async throws -> OnchainPublicDescriptors {
        try await requireLoaded()
        return try await service.publicDescriptors()
    }

    func testConnection(_ server: OnchainChainServer) async throws -> UInt32 {
        try await service.testConnection(server, expectedNetwork: network)
    }

    /// Saves the user's server for the current network (nil restores the
    /// default) and syncs through it.
    func setCustomServer(_ server: OnchainChainServer?) async {
        guard let network else { return }
        settings.setCustomServer(server, for: network)
        cachedFees = nil
        await service.setServer(settings.effectiveServer(for: network))
        await syncNow()
    }

    /// Drops this network's database and scans the chain again, up to
    /// `stopGap` unused addresses (`OnchainStopGap.deep` for a deep rescan).
    func rescan(stopGap: UInt32 = OnchainStopGap.standard) async throws {
        guard let network else { throw OnchainWalletError.notLoaded }
        await activationTask?.value
        // Never wipe SQLite while an unresolved signed transaction lives only in it.
        guard await resolvePendingBroadcasts(network: network) else {
            throw OnchainWalletError.pendingBroadcastsExist
        }
        try await withSendLock {
            // Coins frozen in the database being dropped come back frozen.
            if let coins = try? await service.coins() {
                for coin in coins where coin.isFrozen {
                    settings.setFrozenCoin(true, outpoint: coin.outpoint, network: network)
                }
            }
            await closeWallet()
            try await service.deleteDatabase(network: network)
            settings.setFullScanCompleted(false, network: network)
            await openWallet(network: network, stopGap: stopGap)
        }
    }

    // MARK: - Errors

    static func message(for error: Error) -> String {
        if let error = error as? OnchainWalletError, let text = error.errorDescription { return text }
        return "Something went wrong with Savings. Try again."
    }
}

// MARK: - Projection

/// Turns on-chain wallet transactions into rail activity and History rows.
enum OnchainActivityProjection {
    /// The receipt counts confirmations up to this ("N of 3 confirmations").
    static let settledConfirmations = 3

    static func activity(from transaction: OnchainTransaction, tipHeight: UInt32?) -> RailActivity {
        let confirmations = transaction.confirmations(tipHeight: tipHeight)
        return RailActivity(
            id: transaction.txid,
            railID: .onchain,
            direction: transaction.isIncoming ? .incoming : .outgoing,
            amountSat: transaction.amount,
            feeSat: transaction.fee,
            feeRateSatPerVb: transaction.feeRateSatPerVb,
            date: transaction.confirmationTime ?? transaction.lastSeen ?? Date(),
            confirmations: confirmations,
            blockHeight: transaction.confirmationHeight,
            counterparty: transaction.recipientAddress,
            ownAddress: transaction.ownAddress,
            reference: transaction.txid,
            canSpeedUp: !transaction.isIncoming && confirmations == 0 && transaction.signalsRBF
        )
    }

    static func walletTransaction(from activity: RailActivity, network: OnchainNetwork) -> WalletTransaction {
        var row = WalletTransaction(
            id: rowID(txid: activity.id),
            amount: activity.amountSat,
            type: activity.direction == .incoming ? .incoming : .outgoing,
            kind: .onchain,
            date: activity.date,
            memo: nil,
            status: activity.isPending ? .pending : .completed
        )
        row.statusNote = rowNote(isPending: activity.isPending)
        row.preimage = activity.reference
        row.fee = activity.feeSat ?? 0
        row.unit = "sat"
        row.onchainRail = OnchainRailDetails(
            txid: activity.id,
            network: network,
            confirmations: activity.confirmations,
            blockHeight: activity.blockHeight,
            feeRateSatPerVb: activity.feeRateSatPerVb,
            counterpartyAddress: activity.direction == .incoming ? nil : activity.counterparty,
            ownAddress: activity.ownAddress,
            canSpeedUp: activity.canSpeedUp
        )
        return row
    }

    static func walletTransactions(from snapshot: OnchainWalletSnapshot, network: OnchainNetwork) -> [WalletTransaction] {
        snapshot.transactions
            .map { walletTransaction(from: activity(from: $0, tipHeight: snapshot.tipHeight), network: network) }
            .sorted { $0.date > $1.date }
    }

    /// History row ids are prefixed so they never collide with ecash ids.
    static func rowID(txid: String) -> String { "onchain-\(txid)" }

    /// The row's note: "Pending" until the first confirmation, then nil so
    /// the row shows its date — the same one word a Spending deposit uses.
    /// The confirmation count lives in the receipt, not in History.
    static func rowNote(isPending: Bool) -> String? {
        isPending ? "Pending" : nil
    }
}

/// What a History row from the on-chain rail carries beyond the shared fields.
struct OnchainRailDetails: Equatable, Sendable {
    let txid: String
    let network: OnchainNetwork
    let confirmations: Int
    let blockHeight: UInt32?
    let feeRateSatPerVb: Double?
    /// The recipient of a send.
    let counterpartyAddress: String?
    /// The wallet's address a receive arrived at.
    let ownAddress: String?
    let canSpeedUp: Bool

    var explorerURL: URL? { network.explorerTransactionURL(txid: txid) }
}
