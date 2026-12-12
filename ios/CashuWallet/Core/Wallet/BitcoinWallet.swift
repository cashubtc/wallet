import BitcoinDevKit
import Foundation

actor BitcoinWallet {
    enum Chain: String, Sendable {
        case mainnet, mutinynet, regtest

        var network: Network {
            switch self {
            case .mainnet: .bitcoin
            case .mutinynet: .signet
            case .regtest: .regtest
            }
        }

        var label: String {
            switch self {
            case .mainnet: "Mainnet"
            case .mutinynet: "Mutinynet"
            case .regtest: "Regtest"
            }
        }

        func explorerURL(txid: String) -> URL? {
            switch self {
            case .mainnet: URL(string: "https://mempool.space/tx/\(txid)")
            case .mutinynet: URL(string: "https://mutinynet.com/tx/\(txid)")
            case .regtest: nil
            }
        }
    }

    struct Snapshot: Sendable {
        var confirmed: UInt64 = 0
        var pending: UInt64 = 0
        var transactions: [WalletTransaction] = []

        func addingConfirmed(to balances: [String: UInt64]) -> [String: UInt64] {
            guard confirmed > 0 else { return balances }
            var totals = balances
            totals["sat", default: 0] += confirmed
            return totals
        }
    }

    enum SyncError: Error {
        case wrongChain
    }

    private let queue = DispatchSerialQueue(label: "BitcoinWallet", qos: .utility)
    nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

    let chain: Chain
    private let server: String
    private let directory: URL
    private var store: Store?
    private var closed = false

    init(chain: Chain, server: String, directory: URL) {
        self.chain = chain
        self.server = server
        self.directory = directory
    }

    func cachedSnapshot(mnemonic: String) throws -> Snapshot {
        snapshot(try open(mnemonic: mnemonic).wallet)
    }

    func refresh(mnemonic: String) async throws -> Snapshot {
        let request: SyncRequest
        do {
            let wallet = try open(mnemonic: mnemonic).wallet
            guard wallet.derivationIndex(keychain: .external) != nil else { return snapshot(wallet) }
            request = try wallet.startSyncWithRevealedSpks().build()
        }
        let update = try await fetchUpdate(request: request)
        try Task.checkCancellation()
        let store = try open(mnemonic: mnemonic)
        try store.wallet.applyUpdate(update: update)
        _ = try store.wallet.persist(persister: store.persister)
        return snapshot(store.wallet)
    }

    private func fetchUpdate(request: SyncRequest) async throws -> Update {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .utility).async { [chain, server] in
                continuation.resume(with: Result {
                    let client = EsploraClient(url: server)
                    // Both signets share a genesis block and address format.
                    if chain == .mutinynet,
                       try client.getBlockHash(blockHeight: 1).description != "000002855893a0a9b24eaffc5efc770558a326fee4fc10c9da22fc19cd2954f9" {
                        throw SyncError.wrongChain
                    }
                    return try client.sync(request: request, parallelRequests: 4)
                })
            }
        }
    }

    func receiveAddress(mnemonic: String, new: Bool) throws -> String {
        let store = try open(mnemonic: mnemonic)
        let wallet = store.wallet
        let address: AddressInfo
        if !new, let index = wallet.derivationIndex(keychain: .external),
           let current = wallet.listUnusedAddresses(keychain: .external).first(where: { $0.index == index }) {
            address = current
        } else {
            address = wallet.revealNextAddress(keychain: .external)
        }
        _ = try wallet.persist(persister: store.persister)
        return address.address.description
    }

    func close() {
        closed = true
        store = nil
    }

    private func open(mnemonic: String) throws -> Store {
        guard !closed else { throw CancellationError() }
        if let store { return store }
        let store = try Store(mnemonic: mnemonic, chain: chain, directory: directory)
        self.store = store
        return store
    }

    private func snapshot(_ wallet: BitcoinDevKit.Wallet) -> Snapshot {
        let balance = wallet.balance()
        let transactions = wallet.transactions().compactMap { entry -> WalletTransaction? in
            let values = wallet.sentAndReceived(tx: entry.transaction)
            let received = values.received.toSat()
            let sent = values.sent.toSat()
            guard received != sent else { return nil }
            let (status, date): (WalletTransaction.TransactionStatus, Date)
            switch entry.chainPosition {
            case .confirmed(let block, _):
                (status, date) = (.completed, Date(timeIntervalSince1970: TimeInterval(block.confirmationTime)))
            case .unconfirmed(let timestamp):
                (status, date) = (.pending, Date(timeIntervalSince1970: TimeInterval(timestamp ?? 0)))
            }
            let txid = entry.transaction.computeTxid().description
            return WalletTransaction(
                id: "bitcoin:\(chain.rawValue):\(txid)",
                amount: received > sent ? received - sent : sent - received,
                type: received > sent ? .incoming : .outgoing,
                kind: .onchain,
                date: date,
                status: status,
                preimage: txid,
                bitcoinChain: chain
            )
        }
        return Snapshot(
            confirmed: balance.confirmed.toSat(),
            pending: balance.trustedPending.toSat() + balance.untrustedPending.toSat() + balance.immature.toSat(),
            transactions: transactions
        )
    }

    private struct Store {
        let wallet: BitcoinDevKit.Wallet
        let persister: Persister

        init(mnemonic: String, chain: Chain, directory: URL) throws {
            let kind: NetworkKind = chain == .mainnet ? .main : .test
            let words = try Mnemonic.fromString(mnemonic: mnemonic)
            let key = DescriptorSecretKey(networkKind: kind, mnemonic: words, password: nil)
            let receive = Descriptor.newBip84(secretKey: key, keychainKind: .external, networkKind: kind)
            let change = Descriptor.newBip84(secretKey: key, keychainKind: .internal, networkKind: kind)
            // BDK persists public descriptors and reloads the signers from these in-memory descriptors.
            let identity = receive.descriptorId().description
            try FileManager.default.createDirectory(
                at: directory,
                withIntermediateDirectories: true,
                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
            )
            let url = directory.appendingPathComponent("\(chain.rawValue)-\(identity).sqlite")
            let persister = try Persister.newSqlite(path: url.path)
            self.persister = persister
            do {
                wallet = try BitcoinDevKit.Wallet.loadWithParams(
                    descriptor: receive,
                    changeDescriptor: change,
                    persister: persister,
                    params: LoadParams(checkNetwork: chain.network, checkGenesisHash: nil, lookahead: 25, useSpkCache: false)
                )
            } catch LoadWithPersistError.CouldNotLoad {
                wallet = try BitcoinDevKit.Wallet(
                    descriptor: receive, changeDescriptor: change, network: chain.network, persister: persister
                )
            }
        }
    }
}

extension WalletManager {
    var canReceiveBitcoin: Bool {
        #if DEBUG
        isRuntimeReady && mnemonic != nil && !IntegrationTestConfig.isEnabled
        #else
        false
        #endif
    }

    func bitcoinReceiveAddress(new: Bool) async throws -> String {
        guard let mnemonic, let wallet = try bitcoinWalletForUse() else { throw WalletError.notInitialized }
        let address = try await wallet.receiveAddress(mnemonic: mnemonic, new: new)
        guard bitcoinWallet === wallet else { throw CancellationError() }
        return address
    }

    func syncBitcoinWallet() async {
        guard canReceiveBitcoin, let mnemonic, !isSyncingBitcoin else { return }
        do {
            guard let wallet = try bitcoinWalletForUse() else { return }
            isSyncingBitcoin = true
            defer { if bitcoinWallet === wallet { isSyncingBitcoin = false } }

            if bitcoinSnapshot == nil {
                let cached = try await wallet.cachedSnapshot(mnemonic: mnemonic)
                guard bitcoinWallet === wallet else { return }
                bitcoinSnapshot = cached
            }
            try Task.checkCancellation()
            let snapshot = try await wallet.refresh(mnemonic: mnemonic)
            guard bitcoinWallet === wallet else { return }
            bitcoinSnapshot = snapshot
        } catch is CancellationError {
        } catch {
            AppLogger.wallet.warning("Could not sync Bitcoin wallet")
        }
    }

    private func bitcoinWalletForUse() throws -> BitcoinWallet? {
        guard canReceiveBitcoin else { return nil }
        if let bitcoinWallet { return bitcoinWallet }
        let directory = try walletDirectoryURL(create: true).appendingPathComponent("bitcoin", isDirectory: true)
        let wallet = BitcoinWallet(chain: .mutinynet, server: "https://mutinynet.com/api", directory: directory)
        bitcoinWallet = wallet
        return wallet
    }
}
