import Foundation
import BitcoinDevKit

/// The on-chain wallet on BDK. This file is the only place in the app that
/// imports BitcoinDevKit (a guard test enforces it).
///
/// - An actor on its own serial queue: wallet access is serialized and BDK's
///   blocking calls never run on the main thread or the cooperative pool.
/// - Chain-server I/O (scan, sync, fees, broadcast) runs on a separate queue
///   while the actor stays free, and an update is only applied to the wallet
///   it was requested for.
/// - Persists after every mutation. Only public descriptors and chain data
///   reach disk; the seed phrase is used to derive descriptors and dropped.
/// - Never logs addresses, txids, descriptors or the seed.
actor BdkOnchainWalletService: OnchainWalletService {
    enum Storage: Sendable {
        /// One SQLite database per network under Application Support.
        case sqlite
        /// Nothing on disk (tests, previews).
        case inMemory
    }

    enum Keychain: Sendable {
        case receive
        case change
    }

    fileprivate static let stopGap: UInt64 = 20
    fileprivate static let lookahead: UInt32 = 25
    fileprivate static let parallelRequests: UInt64 = 4
    fileprivate static let electrumBatchSize: UInt64 = 10
    private static let networkQueue = DispatchQueue(
        label: "com.cashu.me.onchain.network",
        qos: .userInitiated,
        attributes: .concurrent
    )

    private let storage: Storage
    private let walletQueue = DispatchSerialQueue(label: "com.cashu.me.onchain.wallet", qos: .userInitiated)

    nonisolated var unownedExecutor: UnownedSerialExecutor {
        walletQueue.asUnownedSerialExecutor()
    }

    private var wallet: Wallet?
    private var persister: Persister?
    private var network: OnchainNetwork?
    private var server: OnchainChainServer?
    /// Bumped whenever the open wallet changes, so a scan that finishes after
    /// an unload or a network switch is dropped instead of applied.
    private var generation: UInt64 = 0
    /// Signed transactions whose broadcast outcome is still unknown, by txid.
    /// Their coins are reserved in the wallet; these are sent again as they
    /// are, never rebuilt.
    private var pendingBroadcasts: [String: Transaction] = [:]
    /// Reservation timestamp (`lastSeen`) per txid so eviction always uses a
    /// strictly greater timestamp even if the system clock steps backward.
    private var reservedTimestamps: [String: UInt64] = [:]
    private var onBroadcastReserved: (@Sendable (String) -> Void)?

    func setOnBroadcastReserved(_ listener: (@Sendable (String) -> Void)?) async {
        onBroadcastReserved = listener
    }

    init(storage: Storage = .sqlite) {
        self.storage = storage
    }

    // MARK: - Lifecycle

    func load(network: OnchainNetwork, mnemonic: String) async throws -> Bool {
        if wallet != nil, self.network == network { return false }
        closeWallet()

        let descriptors = try Self.descriptors(mnemonic: mnemonic, network: network)
        let bdkNetwork = network.bdkNetwork

        switch storage {
        case .inMemory:
            let persister = try Persister.newInMemory()
            let wallet = try Wallet(
                descriptor: descriptors.external,
                changeDescriptor: descriptors.internal,
                network: bdkNetwork,
                persister: persister,
                lookahead: Self.lookahead
            )
            _ = try wallet.persist(persister: persister)
            install(wallet, persister: persister, network: network)
            return true

        case .sqlite:
            let directory = try OnchainWalletStorage.directoryURL(create: true)
            let path = OnchainWalletStorage.databaseURL(for: network, in: directory).path
            // Frozen coins survive a rebuild of the same wallet's database.
            var carriedLocks: [OutPoint] = []
            if OnchainWalletStorage.databaseExists(for: network, in: directory) {
                let persister = try Persister.newSqlite(path: path)
                do {
                    let wallet = try Wallet.load(
                        descriptor: descriptors.external,
                        changeDescriptor: descriptors.internal,
                        persister: persister,
                        lookahead: Self.lookahead
                    )
                    if wallet.network() == bdkNetwork {
                        install(wallet, persister: persister, network: network)
                        return false
                    }
                    carriedLocks = wallet.listLockedOutpoints()
                    AppLogger.wallet.error("onchain load: database network mismatch, recreating")
                } catch LoadWithPersistError.CouldNotLoad {
                    // An empty database: create the wallet in it below.
                    let wallet = try Wallet(
                        descriptor: descriptors.external,
                        changeDescriptor: descriptors.internal,
                        network: bdkNetwork,
                        persister: persister,
                        lookahead: Self.lookahead
                    )
                    _ = try wallet.persist(persister: persister)
                    install(wallet, persister: persister, network: network)
                    return true
                } catch LoadWithPersistError.InvalidChangeSet {
                    // Written for another seed. It holds public chain data
                    // only, so it is rebuilt from a full scan.
                    AppLogger.wallet.error("onchain load: database belongs to another wallet, recreating")
                }
                try OnchainWalletStorage.removeDatabase(for: network, in: directory)
            }
            let persister = try Persister.newSqlite(path: path)
            let wallet = try Wallet(
                descriptor: descriptors.external,
                changeDescriptor: descriptors.internal,
                network: bdkNetwork,
                persister: persister,
                lookahead: Self.lookahead
            )
            for outpoint in carriedLocks {
                wallet.lockOutpoint(outpoint: outpoint)
            }
            _ = try wallet.persist(persister: persister)
            install(wallet, persister: persister, network: network)
            return true
        }
    }

    func setServer(_ server: OnchainChainServer?) async {
        self.server = server
    }

    func unload() async {
        closeWallet()
    }

    private func install(_ wallet: Wallet, persister: Persister, network: OnchainNetwork) {
        self.wallet = wallet
        self.persister = persister
        self.network = network
        generation &+= 1
    }

    private func closeWallet() {
        // Dropping the last references closes the SQLite connection.
        wallet = nil
        persister = nil
        network = nil
        pendingBroadcasts = [:]
        reservedTimestamps = [:]
        generation &+= 1
    }

    private func requireWallet() throws -> (Wallet, Persister, OnchainNetwork) {
        guard let wallet, let persister, let network else { throw OnchainWalletError.notLoaded }
        return (wallet, persister, network)
    }

    private func requireServer() throws -> OnchainChainServer {
        guard let server else { throw OnchainWalletError.noServer }
        return server
    }

    private func persist() throws {
        guard let wallet, let persister else { return }
        do {
            _ = try wallet.persist(persister: persister)
        } catch {
            AppLogger.wallet.error("onchain persist failed error_type=\(Self.typeName(error), privacy: .public)")
            throw OnchainWalletError.storageFailed
        }
    }

    // MARK: - State

    func snapshot() async throws -> OnchainWalletSnapshot {
        let (wallet, _, network) = try requireWallet()
        return Self.snapshot(of: wallet, network: network)
    }

    func sync(fullScan: Bool) async throws -> OnchainSyncOutcome {
        let (wallet, _, _) = try requireWallet()
        let server = try requireServer()
        let requestGeneration = generation
        let knownBefore = Set(wallet.transactions().map { $0.transaction.computeTxid().description })

        let update: Update
        do {
            if fullScan {
                let request = try wallet.startFullScan().build()
                update = try await Self.runBlocking {
                    try ChainClient.make(server).fullScan(request)
                }
            } else {
                let request = try wallet.startSyncWithRevealedSpks().build()
                update = try await Self.runBlocking {
                    try ChainClient.make(server).sync(request)
                }
            }
        } catch {
            throw Self.mapped(error, context: "sync")
        }

        // The wallet was closed or switched while the server answered.
        guard requestGeneration == generation, let current = self.wallet, let network else {
            throw CancellationError()
        }
        let walletEvents: [WalletEvent]
        do {
            walletEvents = try current.applyUpdateEvents(update: update)
        } catch {
            throw Self.mapped(error, context: "apply")
        }
        try persist()

        let events = walletEvents.compactMap { event -> OnchainWalletEvent? in
            switch event {
            case .txUnconfirmed(let txid, let tx, _):
                return Self.arrival(txid: txid, tx: tx, confirmed: false, knownBefore: knownBefore, wallet: current)
            case .txConfirmed(let txid, let tx, _, _):
                return Self.arrival(txid: txid, tx: tx, confirmed: true, knownBefore: knownBefore, wallet: current)
                    ?? .confirmed(txid: txid.description)
            case .txReplaced(let txid, _, _):
                return .replaced(txid: txid.description)
            case .txDropped(let txid, _):
                return .dropped(txid: txid.description)
            default:
                return nil
            }
        }
        return OnchainSyncOutcome(
            events: events,
            wasFullScan: fullScan,
            snapshot: Self.snapshot(of: current, network: network)
        )
    }

    private static func arrival(
        txid: Txid,
        tx: Transaction,
        confirmed: Bool,
        knownBefore: Set<String>,
        wallet: Wallet
    ) -> OnchainWalletEvent? {
        let id = txid.description
        guard !knownBefore.contains(id) else { return nil }
        let values = wallet.sentAndReceived(tx: tx)
        let sent = values.sent.toSat()
        let received = values.received.toSat()
        guard received > sent else { return nil }
        return .received(txid: id, amount: received - sent, confirmed: confirmed)
    }

    // MARK: - Receive

    func nextReceiveAddress() async throws -> String {
        let (wallet, _, _) = try requireWallet()
        let info = wallet.nextUnusedAddress(keychain: .external)
        // Persist before handing it out, so it is never given twice.
        try persist()
        return info.address.description
    }

    /// Peeks an address without revealing it (tests and diagnostics).
    func peekAddress(_ keychain: Keychain, index: UInt32) throws -> String {
        let (wallet, _, _) = try requireWallet()
        return wallet.peekAddress(keychain: keychain.bdkKeychain, index: index).address.description
    }

    #if DEBUG
    /// Tests only: records an unconfirmed payment of `amount` sats from a
    /// made-up outside coin to the wallet's address `index` on `keychain`
    /// (`.receive`: someone else paid; `.change`: the wallet's own change).
    /// Returns the new coin as "txid:vout".
    func testingRecordUnconfirmedPayment(amount: UInt64, to keychain: Keychain, index: UInt32, seed: UInt8) throws -> String {
        let (wallet, _, _) = try requireWallet()
        let script = wallet.peekAddress(keychain: keychain.bdkKeychain, index: index).address.scriptPubkey().toBytes()
        var bytes: [UInt8] = [0x02, 0x00, 0x00, 0x00, 0x01]
        bytes += [UInt8](repeating: seed, count: 32) + [0x00, 0x00, 0x00, 0x00]
        bytes += [0x00, 0xfd, 0xff, 0xff, 0xff, 0x01]
        bytes += withUnsafeBytes(of: amount.littleEndian, Array.init)
        bytes += [UInt8(script.count)] + script
        bytes += [0x00, 0x00, 0x00, 0x00]
        let tx = try Transaction(transactionBytes: Data(bytes))
        wallet.applyUnconfirmedTxs(unconfirmedTxs: [UnconfirmedTx(tx: tx, lastSeen: UInt64(Date().timeIntervalSince1970) - 60)])
        try persist()
        return "\(tx.computeTxid().description):0"
    }
    #endif

    nonisolated func isValidAddress(_ address: String, network: OnchainNetwork) async -> Bool {
        Self.parseAddress(address, network: network) != nil
    }

    private static func parseAddress(_ raw: String, network: OnchainNetwork) -> Address? {
        let normalized = PaymentRequestParser.normalizeBitcoinRequest(raw)
        guard let address = try? Address(address: normalized, network: network.bdkNetwork),
              address.isValidForNetwork(network: network.bdkNetwork) else { return nil }
        return address
    }

    // MARK: - Send

    func feeEstimates() async throws -> [UInt16: Double] {
        let server = try requireServer()
        do {
            return try await Self.runBlocking { try ChainClient.make(server).feeEstimates() }
        } catch {
            throw Self.mapped(error, context: "fees")
        }
    }

    func previewSend(_ draft: OnchainSendDraft) async throws -> OnchainSendPreview {
        let (wallet, _, network) = try requireWallet()
        let built = try build(draft, wallet: wallet, network: network)
        defer { Self.releaseChange(of: built.psbt, wallet: wallet) }
        return built.preview
    }

    func send(_ draft: OnchainSendDraft, reviewed: OnchainSendPreview) async throws -> OnchainSentTransaction {
        let (wallet, _, network) = try requireWallet()
        let server = try requireServer()
        // Exactly the reviewed coins, so the signed payment is the reviewed
        // one: same inputs and rate give the same amount and fee.
        let pinned = OnchainSendDraft(
            address: draft.address,
            amount: draft.amount,
            sendMax: draft.sendMax,
            feeRateSatPerVb: reviewed.feeRateSatPerVb,
            coins: reviewed.inputs.isEmpty ? draft.coins : reviewed.inputs
        )
        let built: BuiltSend
        do {
            built = try build(pinned, wallet: wallet, network: network, pinned: !reviewed.inputs.isEmpty)
        } catch OnchainWalletError.insufficientFunds {
            // A reviewed coin was spent or frozen since: price it again.
            throw OnchainWalletError.feeChanged
        }
        guard built.preview.amount == reviewed.amount, built.preview.fee <= reviewed.fee else {
            Self.releaseChange(of: built.psbt, wallet: wallet)
            throw OnchainWalletError.feeChanged
        }
        let tx = try await signAndBroadcast(built.psbt, wallet: wallet, server: server)
        return Self.sent(tx, wallet: wallet)
    }

    func confirmBroadcast(txid: String) async throws -> OnchainSentTransaction {
        let (wallet, _, _) = try requireWallet()
        let server = try requireServer()
        let id: Txid
        do { id = try Txid.fromString(hex: txid) } catch { throw OnchainWalletError.broadcastRejected }
        let held = try? wallet.getTx(txid: id)
        guard let tx = pendingBroadcasts[txid] ?? held?.transaction else {
            // The wallet no longer holds it (a sync dropped it): nothing to
            // send again, and its coins are free.
            pendingBroadcasts[txid] = nil
            throw OnchainWalletError.broadcastRejected
        }
        if case .confirmed? = held?.chainPosition {
            pendingBroadcasts[txid] = nil
            return Self.sent(tx, wallet: wallet)
        }
        let known: Bool
        do {
            known = try await Self.runBlocking { try ChainClient.make(server).knowsTransaction(id) }
        } catch {
            AppLogger.wallet.error("onchain broadcast check failed error_type=\(Self.typeName(error), privacy: .public)")
            throw OnchainWalletError.possiblySent(txid: txid)
        }
        if !known {
            try await broadcastReserved(tx, wallet: wallet, server: server, allowNotSentRejection: false)
        }
        pendingBroadcasts[txid] = nil
        reservedTimestamps[txid] = nil
        return Self.sent(tx, wallet: wallet)
    }

    func previewSpeedUp(txid: String, feeRateSatPerVb: UInt64) async throws -> OnchainSendPreview {
        let (wallet, _, _) = try requireWallet()
        let psbt = try bumpFeePsbt(txid: txid, feeRateSatPerVb: feeRateSatPerVb, wallet: wallet)
        defer { Self.releaseChange(of: psbt, wallet: wallet) }
        let fee: UInt64
        do { fee = try psbt.fee() } catch { throw Self.mapped(error, context: "bump-fee") }
        let tx = psbt.extractTxUncheckedFeeRate()
        let toOthers = tx.output()
            .filter { !wallet.isMine(script: $0.scriptPubkey) }
            .reduce(UInt64(0)) { $0.saturatingAdd($1.value.toSat()) }
        return OnchainSendPreview(amount: toOthers, fee: fee, feeRateSatPerVb: feeRateSatPerVb)
    }

    func speedUp(txid: String, feeRateSatPerVb: UInt64, maxFeeSat: UInt64? = nil) async throws -> String {
        let (wallet, _, _) = try requireWallet()
        let server = try requireServer()
        let psbt = try bumpFeePsbt(txid: txid, feeRateSatPerVb: feeRateSatPerVb, wallet: wallet)
        if let maxFeeSat {
            let fee: UInt64
            do { fee = try psbt.fee() } catch {
                Self.releaseChange(of: psbt, wallet: wallet)
                throw Self.mapped(error, context: "bump-fee")
            }
            guard fee <= maxFeeSat else {
                Self.releaseChange(of: psbt, wallet: wallet)
                throw OnchainWalletError.feeChanged
            }
        }
        return try await signAndBroadcast(psbt, wallet: wallet, server: server).computeTxid().description
    }

    private struct BuiltSend {
        let psbt: Psbt
        let preview: OnchainSendPreview
    }

    /// `pinned`: `draft.coins` are the reviewed inputs, spent as they are.
    private func build(
        _ draft: OnchainSendDraft,
        wallet: Wallet,
        network: OnchainNetwork,
        pinned: Bool = false
    ) throws -> BuiltSend {
        guard let address = Self.parseAddress(draft.address, network: network) else {
            let otherNetwork = OnchainNetwork.allCases.contains { $0 != network && Self.parseAddress(draft.address, network: $0) != nil }
            throw otherNetwork ? OnchainWalletError.wrongNetwork : OnchainWalletError.invalidAddress
        }
        guard draft.sendMax || draft.amount > 0 else { throw OnchainWalletError.amountTooSmall }
        let script = address.scriptPubkey()
        let clampedRate = min(max(1, draft.feeRateSatPerVb), OnchainFeeEstimates.maximumRateSatPerVb)
        let feeRate: FeeRate
        do {
            feeRate = try FeeRate.fromSatPerVb(satVb: clampedRate)
        } catch {
            throw Self.mapped(error, context: "fee-rate")
        }

        // Coins that never fund a payment: frozen ones, and unconfirmed ones
        // someone else paid (the sender could still replace them). The
        // wallet's own unconfirmed change stays spendable.
        let excluded = Self.unspendableOutpoints(of: wallet)
        var builder = TxBuilder().feeRate(feeRate: feeRate)
        if let coins = draft.coins {
            let chosen = try coins.map(Self.outPoint(from:))
            let excludedKeys = Set(excluded.map(Self.key(of:)))
            guard !chosen.isEmpty else {
                throw pinned ? OnchainWalletError.feeChanged : OnchainWalletError.insufficientFunds(available: 0)
            }
            if chosen.contains(where: { excludedKeys.contains(Self.key(of: $0)) }) {
                throw pinned ? OnchainWalletError.feeChanged : OnchainWalletError.insufficientFunds(available: 0)
            }
            builder = builder.addUtxos(outpoints: chosen).manuallySelectedOnly()
        } else {
            if !excluded.isEmpty {
                builder = builder.unspendable(unspendable: excluded)
            }
            if draft.sendMax {
                builder = builder.drainWallet()
            }
        }
        if draft.sendMax {
            builder = builder.drainTo(script: script)
        } else {
            builder = builder.addRecipient(script: script, amount: Amount.fromSat(satoshi: draft.amount))
        }

        let psbt: Psbt
        let fee: UInt64
        do {
            psbt = try builder.finish(wallet: wallet)
            fee = try psbt.fee()
        } catch CreateTxError.UnknownUtxo where pinned {
            throw OnchainWalletError.feeChanged
        } catch {
            throw Self.mapped(error, context: "build")
        }
        let recipientBytes = script.toBytes()
        let tx = psbt.extractTxUncheckedFeeRate()
        let amount = draft.sendMax
            ? tx.output()
                .filter { $0.scriptPubkey.toBytes() == recipientBytes }
                .reduce(UInt64(0)) { $0.saturatingAdd($1.value.toSat()) }
            : draft.amount
        let inputs = tx.input().map { Self.key(of: $0.previousOutput) }
        return BuiltSend(
            psbt: psbt,
            preview: OnchainSendPreview(
                amount: amount,
                fee: fee,
                feeRateSatPerVb: clampedRate,
                inputs: inputs
            )
        )
    }

    /// Frozen coins and unconfirmed coins paid by others.
    private static func unspendableOutpoints(of wallet: Wallet) -> [OutPoint] {
        var excluded = wallet.listLockedOutpoints()
        var keys = Set(excluded.map(key(of:)))
        for output in wallet.listUnspent() where output.keychain == .external {
            if case .unconfirmed = output.chainPosition, keys.insert(key(of: output.outpoint)).inserted {
                excluded.append(output.outpoint)
            }
        }
        return excluded
    }

    /// "txid:vout", the form coins travel in outside this file.
    private static func key(of outpoint: OutPoint) -> String {
        "\(outpoint.txid.description):\(outpoint.vout)"
    }

    private func bumpFeePsbt(txid: String, feeRateSatPerVb: UInt64, wallet: Wallet) throws -> Psbt {
        let blockedKeys = Set(Self.unspendableOutpoints(of: wallet).map(Self.key(of:)))
        let psbt: Psbt
        do {
            let id = try Txid.fromString(hex: txid)
            let clamped = min(max(1, feeRateSatPerVb), OnchainFeeEstimates.maximumRateSatPerVb)
            let rate = try FeeRate.fromSatPerVb(satVb: clamped)
            psbt = try BumpFeeTxBuilder(txid: id, feeRate: rate).finish(wallet: wallet)
        } catch let error as CreateTxError {
            switch error {
            case .FeeTooLow, .FeeRateTooLow:
                // BIP125: the replacement must pay a higher rate than the
                // original plus the relay increment.
                throw OnchainWalletError.feeTooLow
            case .InsufficientFunds(_, let available):
                throw OnchainWalletError.insufficientFunds(available: available)
            default:
                AppLogger.wallet.error("onchain bump-fee failed error_type=\(Self.typeName(error), privacy: .public)")
                throw OnchainWalletError.cannotSpeedUp
            }
        } catch {
            AppLogger.wallet.error("onchain bump-fee failed error_type=\(Self.typeName(error), privacy: .public)")
            throw OnchainWalletError.cannotSpeedUp
        }
        // Never allow RBF to pull in frozen or unconfirmed incoming coins.
        let inputs = psbt.extractTxUncheckedFeeRate().input().map { Self.key(of: $0.previousOutput) }
        if inputs.contains(where: { blockedKeys.contains($0) }) {
            Self.releaseChange(of: psbt, wallet: wallet)
            throw OnchainWalletError.cannotSpeedUp
        }
        return psbt
    }

    /// Signs, reserves the coins by recording the payment as unconfirmed,
    /// then broadcasts. Returns the transaction that went out.
    private func signAndBroadcast(_ psbt: Psbt, wallet: Wallet, server: OnchainChainServer) async throws -> Transaction {
        let tx: Transaction
        do {
            guard try wallet.sign(psbt: psbt, signOptions: nil) else {
                Self.releaseChange(of: psbt, wallet: wallet)
                throw OnchainWalletError.signingFailed
            }
            tx = try psbt.extractTx()
        } catch let error as OnchainWalletError {
            throw error
        } catch {
            Self.releaseChange(of: psbt, wallet: wallet)
            AppLogger.wallet.error("onchain sign failed error_type=\(Self.typeName(error), privacy: .public)")
            throw OnchainWalletError.signingFailed
        }

        // Reserve the coins before anything leaves: until the network answers
        // for certain, no other payment may spend them.
        let txid = tx.computeTxid().description
        let now = UInt64(Date().timeIntervalSince1970)
        wallet.applyUnconfirmedTxs(unconfirmedTxs: [UnconfirmedTx(tx: tx, lastSeen: now)])
        do {
            try persist()
        } catch {
            // Can't record the reservation: don't send.
            Self.evict(tx, from: wallet, reservedAt: now)
            Self.releaseChange(of: psbt, wallet: wallet)
            throw error
        }
        pendingBroadcasts[txid] = tx
        reservedTimestamps[txid] = now
        onBroadcastReserved?(txid)
        try await broadcastReserved(tx, wallet: wallet, server: server, allowNotSentRejection: true)
        pendingBroadcasts[txid] = nil
        reservedTimestamps[txid] = nil
        return tx
    }

    /// Broadcasts a transaction whose coins are already reserved. A definite
    /// rejection (verified by checking the server doesn't have the tx) releases
    /// them; an unknown outcome keeps them and throws `possiblySent`.
    private func broadcastReserved(
        _ tx: Transaction,
        wallet: Wallet,
        server: OnchainChainServer,
        allowNotSentRejection: Bool
    ) async throws {
        let txid = tx.computeTxid().description
        let failure: OnchainBroadcastFailure
        var definitelyNeverSent = false
        do {
            try await Self.runBlocking {
                // Connecting can fail before anything is sent.
                let client: ChainClient
                do { client = try ChainClient.make(server) } catch { throw NotSent(underlying: error) }
                try client.broadcast(tx)
            }
            return
        } catch let error as NotSent {
            AppLogger.wallet.error("onchain broadcast: no connection error_type=\(Self.typeName(error.underlying), privacy: .public)")
            if allowNotSentRejection {
                definitelyNeverSent = true
                failure = .rejected(.serverUnreachable)
            } else {
                // During confirmBroadcast a connect error only proves the retry
                // failed, not that the original send never reached the network.
                failure = .unknown
            }
        } catch {
            AppLogger.wallet.error("onchain broadcast failed error_type=\(Self.typeName(error), privacy: .public)")
            failure = OnchainBroadcastFailure.classify(rejection: Self.rejectionMessage(of: error))
        }

        switch failure {
        case .alreadyKnown:
            return
        case .unknown:
            throw OnchainWalletError.possiblySent(txid: txid)
        case .rejected(let reason):
            if !definitelyNeverSent {
                // Confirm the server genuinely doesn't have the transaction
                // before evicting it and unlocking its coins.
                let id = tx.computeTxid()
                let known: Bool
                do {
                    known = try await Self.runBlocking { try ChainClient.make(server).knowsTransaction(id) }
                } catch {
                    throw OnchainWalletError.possiblySent(txid: txid)
                }
                if known { return }
            }
            let reservedAt = reservedTimestamps[txid] ?? Self.unconfirmedLastSeen(of: tx.computeTxid(), in: wallet)
            pendingBroadcasts[txid] = nil
            reservedTimestamps[txid] = nil
            if let current = self.wallet, current === wallet {
                Self.evict(tx, from: wallet, reservedAt: reservedAt)
                do { try persist() } catch {
                    AppLogger.wallet.error("onchain persist after rejection deferred")
                }
            }
            throw reason
        }
    }

    private struct NotSent: Error {
        let underlying: Error
    }

    /// The server's refusal, when the error is a definite answer from it.
    private static func rejectionMessage(of error: Error) -> String? {
        switch error {
        case EsploraError.HttpResponse(let status, let message) where OnchainBroadcastFailure.isDefiniteHttpRejection(status: status):
            return message.isEmpty ? "rejected" : message
        case ElectrumError.Protocol(let message):
            return message.isEmpty ? "rejected" : message
        default:
            return nil
        }
    }

    private static func unconfirmedLastSeen(of txid: Txid, in wallet: Wallet) -> UInt64? {
        guard let held = try? wallet.getTx(txid: txid),
              case .unconfirmed(let timestamp) = held.chainPosition else { return nil }
        return timestamp
    }

    /// Drops a reserved transaction that never went out, freeing its coins.
    private static func evict(_ tx: Transaction, from wallet: Wallet, reservedAt: UInt64? = nil) {
        // Strictly after both wall-clock and reservation time so clock step-back cannot defeat eviction.
        let now = UInt64(Date().timeIntervalSince1970)
        let at = max(now, reservedAt ?? 0) + 1
        wallet.applyEvictedTxs(evictedTxs: [EvictedTx(txid: tx.computeTxid(), evictedAt: at)])
    }

    /// What a broadcast transaction pays others, and its fee.
    private static func sent(_ tx: Transaction, wallet: Wallet) -> OnchainSentTransaction {
        let toOthers = tx.output()
            .filter { !wallet.isMine(script: $0.scriptPubkey) }
            .reduce(UInt64(0)) { $0.saturatingAdd($1.value.toSat()) }
        let fee = (try? wallet.calculateFee(tx: tx).toSat()) ?? 0
        return OnchainSentTransaction(txid: tx.computeTxid().description, amount: toOthers, fee: fee)
    }

    /// Building a payment marks a change address as used. A preview that is
    /// never sent gives it back, so previews don't widen the address gap a
    /// restore has to scan across.
    private static func releaseChange(of psbt: Psbt, wallet: Wallet) {
        for output in psbt.extractTxUncheckedFeeRate().output() {
            guard let derivation = wallet.derivationOfSpk(spk: output.scriptPubkey),
                  derivation.keychain == .internal else { continue }
            _ = wallet.unmarkUsed(keychain: .internal, index: derivation.index)
        }
    }

    // MARK: - Coins

    func coins() async throws -> [OnchainCoin] {
        let (wallet, _, network) = try requireWallet()
        return wallet.listUnspent().map { output in
            let height: UInt32?
            if case .confirmed(let blockTime, _) = output.chainPosition {
                height = blockTime.blockId.height
            } else {
                height = nil
            }
            return OnchainCoin(
                outpoint: "\(output.outpoint.txid.description):\(output.outpoint.vout)",
                amount: output.txout.value.toSat(),
                address: try? Address.fromScript(script: output.txout.scriptPubkey, network: network.bdkNetwork).description,
                confirmationHeight: height,
                isFrozen: wallet.isOutpointLocked(outpoint: output.outpoint),
                isChange: output.keychain == .internal,
                isPendingIncoming: height == nil && output.keychain == .external
            )
        }
        .sorted { lhs, rhs in
            lhs.amount == rhs.amount ? lhs.outpoint < rhs.outpoint : lhs.amount > rhs.amount
        }
    }

    func setFrozen(_ frozen: Bool, outpoint: String) async throws {
        let (wallet, _, _) = try requireWallet()
        let point = try Self.outPoint(from: outpoint)
        if frozen {
            wallet.lockOutpoint(outpoint: point)
        } else {
            wallet.unlockOutpoint(outpoint: point)
        }
        try persist()
    }

    // MARK: - Descriptors

    func publicDescriptors() async throws -> OnchainPublicDescriptors {
        let (wallet, _, _) = try requireWallet()
        return OnchainPublicDescriptors(
            external: wallet.publicDescriptor(keychain: .external),
            internal: wallet.publicDescriptor(keychain: .internal)
        )
    }

    // MARK: - Server

    func testConnection(_ server: OnchainChainServer, expectedNetwork: OnchainNetwork? = nil) async throws -> UInt32 {
        do {
            return try await Self.runBlocking {
                let client = try ChainClient.make(server)
                if let expectedNetwork {
                    let genesis = try client.genesisHash()
                    guard genesis.lowercased() == expectedNetwork.genesisHash else {
                        throw OnchainWalletError.wrongNetworkServer
                    }
                }
                return try client.height()
            }
        } catch {
            throw Self.mapped(error, context: "test-connection")
        }
    }

    // MARK: - Databases

    func deleteDatabase(network: OnchainNetwork) async throws {
        if self.network == network { closeWallet() }
        guard case .sqlite = storage else { return }
        let directory = try OnchainWalletStorage.directoryURL(create: false)
        try OnchainWalletStorage.removeDatabase(for: network, in: directory)
    }

    func deleteAllDatabases() async throws {
        closeWallet()
        guard case .sqlite = storage else { return }
        try OnchainWalletStorage.removeAllDatabases()
    }

    // MARK: - Helpers

    private static func descriptors(
        mnemonic phrase: String,
        network: OnchainNetwork
    ) throws -> (external: Descriptor, internal: Descriptor) {
        let normalized = phrase
            .lowercased()
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
        let mnemonic: Mnemonic
        do {
            mnemonic = try Mnemonic.fromString(mnemonic: normalized)
        } catch {
            AppLogger.wallet.error("onchain load: seed phrase rejected error_type=\(Self.typeName(error), privacy: .public)")
            throw OnchainWalletError.signingFailed
        }
        let kind = network.bdkNetworkKind
        let secret = DescriptorSecretKey(networkKind: kind, mnemonic: mnemonic, password: nil)
        // BIP84 native segwit: m/84'/coin'/0'/0/* and …/1/*, coin 0 on
        // bitcoin and 1 elsewhere.
        return (
            Descriptor.newBip84(secretKey: secret, keychainKind: .external, networkKind: kind),
            Descriptor.newBip84(secretKey: secret, keychainKind: .internal, networkKind: kind)
        )
    }

    private static func snapshot(of wallet: Wallet, network: OnchainNetwork) -> OnchainWalletSnapshot {
        let balance = wallet.balance()
        let tip = wallet.latestCheckpoint().height
        let transactions = wallet.transactions().map { canonical in
            transaction(from: canonical, wallet: wallet, network: network)
        }
        .sorted { lhs, rhs in
            let left = lhs.confirmationTime ?? lhs.lastSeen ?? .distantFuture
            let right = rhs.confirmationTime ?? rhs.lastSeen ?? .distantFuture
            return left == right ? lhs.txid < rhs.txid : left > right
        }
        return OnchainWalletSnapshot(
            balance: OnchainBalance(
                confirmed: balance.confirmed.toSat(),
                trustedPending: balance.trustedPending.toSat(),
                untrustedPending: balance.untrustedPending.toSat(),
                immature: balance.immature.toSat(),
                total: balance.total.toSat()
            ),
            transactions: transactions,
            tipHeight: tip > 0 ? tip : nil
        )
    }

    private static func transaction(from canonical: CanonicalTx, wallet: Wallet, network: OnchainNetwork) -> OnchainTransaction {
        let tx = canonical.transaction
        let txid = tx.computeTxid()
        let details = wallet.txDetails(txid: txid)
        let sent: UInt64
        let received: UInt64
        if let details {
            sent = details.sent.toSat()
            received = details.received.toSat()
        } else {
            let values = wallet.sentAndReceived(tx: tx)
            sent = values.sent.toSat()
            received = values.received.toSat()
        }
        let fee = details?.fee?.toSat() ?? (try? wallet.calculateFee(tx: tx).toSat())

        var height: UInt32?
        var confirmedAt: Date?
        var lastSeen: Date?
        switch canonical.chainPosition {
        case .confirmed(let blockTime, _):
            height = blockTime.blockId.height
            confirmedAt = Date(timeIntervalSince1970: TimeInterval(blockTime.confirmationTime))
        case .unconfirmed(let timestamp):
            lastSeen = timestamp.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        }

        var recipient: String?
        var own: String?
        for output in tx.output() {
            let script = output.scriptPubkey
            if wallet.isMine(script: script) {
                if own == nil,
                   let derivation = wallet.derivationOfSpk(spk: script),
                   derivation.keychain == .external {
                    own = try? Address.fromScript(script: script, network: network.bdkNetwork).description
                }
            } else if recipient == nil {
                recipient = try? Address.fromScript(script: script, network: network.bdkNetwork).description
            }
        }

        return OnchainTransaction(
            txid: txid.description,
            sent: sent,
            received: received,
            fee: fee,
            vsize: tx.vsize(),
            confirmationHeight: height,
            confirmationTime: confirmedAt,
            lastSeen: lastSeen,
            recipientAddress: recipient,
            ownAddress: own,
            signalsRBF: tx.isExplicitlyRbf()
        )
    }

    private static func outPoint(from raw: String) throws -> OutPoint {
        let parts = raw.split(separator: ":")
        guard parts.count == 2, let vout = UInt32(parts[1]),
              let txid = try? Txid.fromString(hex: String(parts[0])) else {
            throw OnchainWalletError.storageFailed
        }
        return OutPoint(txid: txid, vout: vout)
    }

    private static func runBlocking<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            networkQueue.async {
                continuation.resume(with: Result { try work() })
            }
        }
    }

    private static func typeName(_ error: Error) -> String {
        String(reflecting: type(of: error))
    }

    /// Plain-language errors for the UI; the log keeps only the error type.
    private static func mapped(_ error: Error, context: String, broadcasting: Bool = false) -> Error {
        if error is OnchainWalletError || error is CancellationError { return error }
        AppLogger.wallet.error(
            "onchain \(context, privacy: .public) failed error_type=\(typeName(error), privacy: .public)"
        )
        switch error {
        case let error as CreateTxError:
            switch error {
            case .InsufficientFunds(_, let available):
                return OnchainWalletError.insufficientFunds(available: available)
            case .NoUtxosSelected, .CoinSelection:
                return OnchainWalletError.insufficientFunds(available: 0)
            case .OutputBelowDustLimit:
                return OnchainWalletError.amountTooSmall
            case .FeeTooLow, .FeeRateTooLow:
                return OnchainWalletError.feeTooLow
            default:
                return OnchainWalletError.signingFailed
            }
        case let error as EsploraError:
            if broadcasting, case .HttpResponse = error { return OnchainWalletError.broadcastRejected }
            return OnchainWalletError.serverUnreachable
        case let error as ElectrumError:
            if broadcasting, case .Protocol = error { return OnchainWalletError.broadcastRejected }
            return OnchainWalletError.serverUnreachable
        case is AddressParseError:
            return OnchainWalletError.invalidAddress
        case is PersistenceError:
            return OnchainWalletError.storageFailed
        case is RequestBuilderError, is CannotConnectError:
            return OnchainWalletError.serverUnreachable
        default:
            return broadcasting ? OnchainWalletError.serverUnreachable : error
        }
    }
}

// MARK: - Chain client

/// Esplora or Electrum behind one switch. Made fresh per call on the network
/// queue: an Electrum client connects as it is created.
private enum ChainClient: Sendable {
    typealias Service = BdkOnchainWalletService

    case esplora(EsploraClient)
    case electrum(ElectrumClient)

    static func make(_ server: OnchainChainServer) throws -> ChainClient {
        switch server {
        case .esplora(let url):
            return .esplora(EsploraClient(url: url, proxy: nil, timeout: 30))
        case .electrum(let url):
            return .electrum(try ElectrumClient(url: url, socks5: nil, timeout: 30, retry: 2, validateDomain: true))
        }
    }

    func fullScan(_ request: FullScanRequest) throws -> Update {
        switch self {
        case .esplora(let client):
            return try client.fullScan(request: request, stopGap: Service.stopGap, parallelRequests: Service.parallelRequests)
        case .electrum(let client):
            return try client.fullScan(request: request, stopGap: Service.stopGap, batchSize: Service.electrumBatchSize, fetchPrevTxouts: true)
        }
    }

    func sync(_ request: SyncRequest) throws -> Update {
        switch self {
        case .esplora(let client):
            return try client.sync(request: request, parallelRequests: Service.parallelRequests)
        case .electrum(let client):
            return try client.sync(request: request, batchSize: Service.electrumBatchSize, fetchPrevTxouts: true)
        }
    }

    func broadcast(_ tx: Transaction) throws {
        switch self {
        case .esplora(let client):
            try client.broadcast(transaction: tx)
        case .electrum(let client):
            _ = try client.transactionBroadcast(tx: tx)
        }
    }

    /// Whether the server has the transaction (mempool or chain).
    func knowsTransaction(_ txid: Txid) throws -> Bool {
        switch self {
        case .esplora(let client):
            return try client.getTx(txid: txid) != nil
        case .electrum(let client):
            do {
                _ = try client.transactionGetRaw(txid: txid)
                return true
            } catch let error as ElectrumError {
                if case .Protocol(let message) = error,
                   OnchainBroadcastFailure.isElectrumTransactionNotFound(message) {
                    return false
                }
                throw error
            }
        }
    }

    func genesisHash() throws -> String {
        switch self {
        case .esplora(let client):
            return try client.getBlockHash(blockHeight: 0).description
        case .electrum(let client):
            return try client.serverFeatures().genesisHash.description
        }
    }

    /// Confirmation target in blocks → sat/vB.
    func feeEstimates() throws -> [UInt16: Double] {
        switch self {
        case .esplora(let client):
            return try client.getFeeEstimates()
        case .electrum(let client):
            var table: [UInt16: Double] = [:]
            for target in FeeTier.allCases.map(\.targetBlocks) + [2] {
                // BTC per kvB; negative when the server has no estimate.
                let btcPerKvB = try client.estimateFee(number: UInt64(target))
                if btcPerKvB > 0 { table[target] = btcPerKvB * 100_000 }
            }
            return table
        }
    }

    func height() throws -> UInt32 {
        switch self {
        case .esplora(let client):
            return try client.getHeight()
        case .electrum(let client):
            return UInt32(clamping: try client.blockHeadersSubscribe().height)
        }
    }
}

// MARK: - Network mapping

private extension OnchainNetwork {
    var bdkNetwork: Network {
        switch self {
        case .bitcoin: return .bitcoin
        case .signet: return .signet
        case .testnet: return .testnet
        case .regtest: return .regtest
        }
    }

    var bdkNetworkKind: NetworkKind {
        self == .bitcoin ? .main : .test
    }
}

private extension BdkOnchainWalletService.Keychain {
    var bdkKeychain: KeychainKind {
        switch self {
        case .receive: return .external
        case .change: return .internal
        }
    }
}
