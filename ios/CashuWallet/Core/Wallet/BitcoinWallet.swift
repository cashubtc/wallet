import BitcoinDevKit
import Foundation

actor BitcoinWallet {
    enum Chain: String, Sendable {
        case mainnet, mutinynet, regtest

        #if DEBUG
        static let app: Self = .mutinynet
        #else
        static let app: Self = .mainnet
        #endif

        var defaultServer: String {
            switch self {
            case .mainnet: "https://blockstream.info/api"
            case .mutinynet: "https://mutinynet.com/api"
            case .regtest: "http://127.0.0.1:3002"
            }
        }

        var description: String { self == .mainnet ? label : "\(label) · Test Bitcoin" }

        // Mutinynet and ordinary signet share their genesis and address format.
        var checkpoint: (height: UInt32, hash: String) {
            switch self {
            case .mainnet: (0, "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f")
            case .mutinynet: (1, "000002855893a0a9b24eaffc5efc770558a326fee4fc10c9da22fc19cd2954f9")
            case .regtest: (0, "0f9188f13cb7b2c71f2a335e3a4fc328bf5beb436012afca590b1a11466e2206")
            }
        }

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
            guard let id = txid.split(separator: ":", maxSplits: 1).first else { return nil }
            return switch self {
            case .mainnet: URL(string: "https://mempool.space/tx/\(id)")
            case .mutinynet: URL(string: "https://mutinynet.com/tx/\(id)")
            case .regtest: nil
            }
        }
    }

    struct Preferences: Codable, Equatable {
        var enabled = Chain.app == .mutinynet
        var server = Chain.app.defaultServer
        var reminderThreshold: UInt64?
        var scanGap: UInt64?

        static func serverURL(_ input: String) -> String? {
            let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let url = URL(string: value, encodingInvalidCharacters: false),
                  url.scheme?.lowercased() == "https", let host = url.host, !host.isEmpty,
                  url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
                  url.port.map({ (1...65535).contains($0) }) ?? true else { return nil }
            return value.hasSuffix("/") ? String(value.dropLast()) : value
        }
    }

    struct Snapshot: Sendable {
        var confirmed: UInt64 = 0
        var pending: UInt64 = 0
        var transactions: [WalletTransaction] = []
        var payouts: [Payout] = []
        var payoutOutputs: [PayoutOutput] = []

        func addingConfirmed(to balances: [String: UInt64]) -> [String: UInt64] {
            guard confirmed > 0 else { return balances }
            var totals = balances
            totals["sat", default: 0] += confirmed
            return totals
        }

        func projectingPayouts(_ settlements: [String: PayoutSettlement], chain: Chain) -> Self {
            guard !payouts.isEmpty else { return self }
            var result = self
            let outputsByQuote = Dictionary(grouping: payoutOutputs, by: \.quoteID)
            var folded: [String: UInt64] = [:]
            for payout in payouts {
                let settlement = settlements[payout.quoteID]
                let candidates = outputsByQuote[payout.quoteID] ?? []
                let output: PayoutOutput?
                if let proof = settlement?.proof, proof.contains(":") {
                    output = candidates.first { $0.outpoint == proof }
                } else {
                    output = candidates.count == 1 ? candidates.first : nil
                }
                if settlement == nil {
                    for held in candidates where held.heldSats > 0 {
                        result.confirmed -= held.heldSats
                        result.pending += held.heldSats
                    }
                }
                let status: WalletTransaction.TransactionStatus = settlement?.status == .failed ? .failed :
                    (settlement?.status == .completed && output?.confirmed == true ? .completed : .pending)
                let note = switch status {
                case .pending: settlement?.status == .completed ? "Waiting for Bitcoin confirmation" : "Waiting for the mint"
                default: nil as String?
                }
                if let output, status != .failed { folded[output.txid, default: 0] += payout.amount }
                let fee = settlement?.status == .completed ? (settlement?.fee ?? 0) + payout.swapFee : 0
                result.transactions.append(WalletTransaction(
                    id: "bitcoin-payout:\(payout.quoteID)", amount: payout.amount, type: .outgoing, kind: .onchain,
                    date: payout.date, status: status, statusNote: note, mintUrl: payout.mintURL,
                    preimage: output?.txid, invoice: payout.address, fee: fee, bitcoinChain: chain,
                    bitcoinPayoutQuoteID: payout.quoteID, quoteId: payout.quoteID
                ))
            }
            result.transactions = result.transactions.compactMap { transaction in
                guard transaction.type == .incoming, let txid = transaction.preimage, let amount = folded[txid] else {
                    return transaction
                }
                guard transaction.amount > amount else { return nil }
                var remainder = transaction
                remainder.amount -= amount
                return remainder
            }
            return result
        }
    }

    enum SyncError: LocalizedError {
        case wrongChain, unavailable

        var errorDescription: String? {
            switch self {
            case .wrongChain: "This server is on a different Bitcoin network."
            case .unavailable: "Couldn’t sync Bitcoin. Check the server and your connection."
            }
        }
    }

    struct PaymentRequest: Sendable {
        let address: String
        let amount: UInt64?

        init(_ request: String) throws {
            address = PaymentRequestParser.normalizeBitcoinRequest(request)
            let uri = URLComponents(string: request)
            let fields = uri?.scheme?.lowercased() == "bitcoin" ? (uri?.queryItems ?? []) : []
            guard !fields.contains(where: { $0.name.hasPrefix("req-") }) else {
                throw SendError.unsupportedRequest
            }
            let amounts = fields.filter { $0.name == "amount" }
            guard !amounts.isEmpty else { amount = nil; return }
            guard amounts.count == 1, let value = amounts[0].value,
                  value.wholeMatch(of: /[0-9]+(\.[0-9]{1,8})?/) != nil,
                  let btc = Decimal(string: value, locale: Locale(identifier: "en_US_POSIX")),
                  btc > 0, btc <= 21_000_000 else { throw SendError.invalidAmount }
            amount = NSDecimalNumber(decimal: btc * 100_000_000).uint64Value
        }
    }

    struct SendReview: Sendable {
        let address: String
        let amount: UInt64
        let fee: UInt64
        let feeRate: UInt64
        fileprivate let owner: BitcoinWallet
        fileprivate let psbt: Psbt
    }

    struct MintDeposit: Codable, Equatable, Sendable {
        let mintURL: String
        let quoteID: String
        let expiry: UInt64?

        var isExpired: Bool {
            guard let expiry, expiry > 0 else { return false }
            return Date.now.timeIntervalSince1970 >= Double(expiry)
        }

        func checkExpiry() throws {
            if isExpired { throw SendError.expiredDeposit }
        }
    }

    struct DepositReview {
        let send: SendReview
        let deposit: MintDeposit
        let confirmations: Int?
    }

    struct Payout: Codable, Sendable {
        let quoteID: String
        let mintURL: String
        let address: String
        let amount: UInt64
        let date: Date
        var swapFee: UInt64 = 0
    }

    struct PayoutReview {
        let quote: MeltQuoteInfo
        let fees: MeltPreparationFees
        let address: String
        fileprivate let owner: BitcoinWallet

        var maximumDebit: UInt64 { quote.totalAmount + fees.input + fees.swap }
    }

    struct PayoutOutput: Sendable {
        let quoteID: String
        let txid: String
        let vout: Int
        let confirmed: Bool
        let heldSats: UInt64

        var outpoint: String { "\(txid):\(vout)" }
    }

    struct PayoutSettlement: Sendable {
        let status: WalletTransaction.TransactionStatus
        let proof: String?
        let fee: UInt64
    }

    enum SendError: LocalizedError {
        case wrongNetwork, invalidAmount, unsupportedRequest, feeUnavailable, inputsChanged, couldNotSign, expiredDeposit

        var errorDescription: String? {
            switch self {
            case .wrongNetwork: "This address is for a different Bitcoin network."
            case .invalidAmount: "Enter a valid Bitcoin amount."
            case .unsupportedRequest: "This Bitcoin request requires a feature this wallet doesn’t support."
            case .feeUnavailable: "Couldn’t get a miner fee estimate. Try again."
            case .inputsChanged: "Your available Bitcoin changed. Review the payment again."
            case .couldNotSign: "Couldn’t sign the Bitcoin payment."
            case .expiredDeposit: "The mint quote expired. Review a new transfer."
            }
        }
    }

    static func sendErrorMessage(_ error: Error) -> String {
        switch error {
        case let error as SendError: error.localizedDescription
        case CreateTxError.OutputBelowDustLimit: "That amount is below the Bitcoin network’s minimum for this address."
        case CreateTxError.InsufficientFunds, CreateTxError.CoinSelection, CreateTxError.NoUtxosSelected:
            "Your confirmed Bitcoin balance can’t cover the amount and miner fee."
        default: "Couldn’t prepare the Bitcoin payment. Try again."
        }
    }

    private struct PendingSend: Codable, Equatable {
        var bytes: Data?
        var inputs: [String]
        let address: String
        let amount: UInt64
        let fee: UInt64
        let date: Date
        let deposit: MintDeposit?
    }

    private let queue = DispatchSerialQueue(label: "BitcoinWallet", qos: .utility)
    nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

    let chain: Chain
    private let server: String
    private let directory: URL
    private var store: Store?
    private var closed = false
    private var pendingSends: [String: PendingSend] = [:]
    private var payouts: [String: Payout] = [:]
    private var activeSends: Set<String> = []

    init(chain: Chain, server: String, directory: URL) {
        self.chain = chain
        self.server = server
        self.directory = directory
    }

    func cachedSnapshot(mnemonic: String) throws -> Snapshot {
        snapshot(try open(mnemonic: mnemonic).wallet)
    }

    func refresh(mnemonic: String, stopGap: UInt64? = nil) async throws -> Snapshot {
        let update: Update
        do {
            let wallet = try open(mnemonic: mnemonic).wallet
            if let stopGap {
                let request = try wallet.startFullScan().build()
                update = try await withEsplora { try $0.fullScan(request: request, stopGap: stopGap, parallelRequests: 4) }
            } else {
                guard wallet.derivationIndex(keychain: .external) != nil || wallet.derivationIndex(keychain: .internal) != nil
                else { return snapshot(wallet) }
                let request = try wallet.startSyncWithRevealedSpks().build()
                update = try await withEsplora { try $0.sync(request: request, parallelRequests: 4) }
            }
        }
        try Task.checkCancellation()
        let store = try open(mnemonic: mnemonic)
        try store.wallet.applyUpdate(update: update)
        _ = try store.wallet.persist(persister: store.persister)
        if pendingSends.values.contains(where: { $0.bytes != nil }) {
            let settled = store.wallet.transactions().filter { Self.isConfirmed($0.chainPosition) }
            let spent = Set(settled.flatMap { $0.transaction.input().map { $0.previousOutput.sendID } })
            let outstanding = pendingSends.compactMapValues { send -> PendingSend? in
                guard !spent.isDisjoint(with: send.inputs) else { return send }
                guard send.deposit != nil else { return nil }
                var settled = send
                settled.bytes = nil
                settled.inputs = []
                return settled
            }
            if outstanding != pendingSends {
                try savePendingSends(outstanding, at: store.pendingSendURL)
            }
        }
        return snapshot(store.wallet)
    }

    private func withEsplora<Value: Sendable>(
        _ operation: @escaping @Sendable (EsploraClient) throws -> Value
    ) async throws -> Value {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .utility).async { [chain, server] in
                continuation.resume(with: Result {
                    let client = EsploraClient(url: server)
                    let checkpoint = chain.checkpoint
                    guard try client.getBlockHash(blockHeight: checkpoint.height).description == checkpoint.hash else {
                        throw SyncError.wrongChain
                    }
                    return try operation(client)
                })
            }
        }
    }

    func prepareSend(mnemonic: String, address: String, amount: UInt64, settledPayouts: Set<String> = []) async throws -> SendReview {
        let recipient = try sendAddress(address)
        let rate = try await withEsplora { client in
            let estimates = try client.getFeeEstimates()
            let target = estimates.keys.min { abs(Int($0) - 6) < abs(Int($1) - 6) }
            guard let target, let estimate = estimates[target],
                  let rate = UInt64(exactly: estimate.rounded(.up)), rate > 0 else { throw SendError.feeUnavailable }
            return rate
        }
        try Task.checkCancellation()
        return try prepareSend(mnemonic: mnemonic, recipient: recipient, amount: amount, feeRate: rate, settledPayouts: settledPayouts)
    }

    func prepareSend(mnemonic: String, address: String, amount: UInt64, feeRate: UInt64) throws -> SendReview {
        try prepareSend(mnemonic: mnemonic, recipient: sendAddress(address), amount: amount, feeRate: feeRate)
    }

    private func sendAddress(_ address: String) throws -> Address {
        guard let recipient = try? Address(address: address, network: chain.network) else { throw SendError.wrongNetwork }
        return recipient
    }

    private func prepareSend(mnemonic: String, recipient: Address, amount: UInt64, feeRate: UInt64,
                             settledPayouts: Set<String> = []) throws -> SendReview {
        guard (1...2_100_000_000_000_000).contains(amount) else { throw SendError.invalidAmount }
        let store = try open(mnemonic: mnemonic)
        let reserved = reservedInputs(in: store.wallet, settledPayouts: settledPayouts)
        let unavailable = store.wallet.listUnspent().filter {
            !Self.isConfirmed($0.chainPosition) || reserved.contains($0.outpoint.sendID)
        }
        let psbt = try TxBuilder()
            .addRecipient(script: recipient.scriptPubkey(), amount: .fromSat(satoshi: amount))
            .unspendable(unspendable: unavailable.map(\.outpoint))
            .feeRate(feeRate: .fromSatPerVb(satVb: feeRate))
            .finish(wallet: store.wallet)
        _ = try store.wallet.persist(persister: store.persister)
        return try SendReview(address: recipient.description, amount: amount, fee: psbt.fee(), feeRate: feeRate, owner: self, psbt: psbt)
    }

    func approveSend(_ review: SendReview, mnemonic: String, deposit: MintDeposit? = nil, settledPayouts: Set<String> = []) throws -> String {
        try deposit?.checkExpiry()
        let store = try open(mnemonic: mnemonic)
        guard review.owner === self else { throw SendError.inputsChanged }
        if let deposit, pendingSends.values.contains(where: { $0.deposit?.quoteID == deposit.quoteID }) {
            throw SendError.inputsChanged
        }
        guard try store.wallet.sign(psbt: review.psbt) else { throw SendError.couldNotSign }
        let transaction = try review.psbt.extractTx()
        let txid = transaction.computeTxid().description
        let inputs = transaction.input().map { $0.previousOutput.sendID }
        let reserved = reservedInputs(in: store.wallet, settledPayouts: settledPayouts)
        let eligible = Set(store.wallet.listUnspent().filter { Self.isConfirmed($0.chainPosition) }.map { $0.outpoint.sendID })
        guard eligible.isSuperset(of: inputs), reserved.isDisjoint(with: inputs) else { throw SendError.inputsChanged }
        var updated = pendingSends
        updated[txid] = PendingSend(bytes: transaction.serialize(), inputs: inputs, address: review.address,
                                    amount: review.amount, fee: review.fee, date: .now, deposit: deposit)
        try savePendingSends(updated, at: store.pendingSendURL)
        return txid
    }

    func broadcastSend(
        txid: String,
        mnemonic: String,
        broadcast: @escaping @Sendable (EsploraClient, Transaction) throws -> Void = { try $0.broadcast(transaction: $1) }
    ) async throws -> Bool {
        _ = try open(mnemonic: mnemonic)
        guard let pending = pendingSends[txid], let bytes = pending.bytes else { return true }
        guard activeSends.insert(txid).inserted else { return false }
        defer { activeSends.remove(txid) }
        return try await withEsplora { client in
            let id = try Txid.fromString(hex: txid)
            if try client.getTx(txid: id) == nil {
                try pending.deposit?.checkExpiry()
                try broadcast(client, Transaction(transactionBytes: bytes))
            }
            return true
        }
    }

    func releaseExpiredDeposit(txid: String, mnemonic: String) async throws -> Snapshot? {
        let store = try open(mnemonic: mnemonic)
        guard let send = pendingSends[txid], let bytes = send.bytes, send.deposit?.isExpired == true,
              activeSends.insert(txid).inserted else { return nil }
        defer { activeSends.remove(txid) }

        // Expiry alone says nothing about whether the signed payment reached the network.
        let unspent = try await withEsplora { client in
            let transaction = try Transaction(transactionBytes: bytes)
            guard try client.getTx(txid: transaction.computeTxid()) == nil else { return false }
            return try transaction.input().allSatisfy { input in
                let output = input.previousOutput
                return try client.getOutputStatus(txid: output.txid, vout: UInt64(output.vout))?.spent == false
            }
        }
        try Task.checkCancellation()
        guard unspent, !closed, pendingSends[txid] == send else { return nil }
        let available = store.wallet.listUnspent().filter { Self.isConfirmed($0.chainPosition) }
        guard Set(available.map { $0.outpoint.sendID }).isSuperset(of: send.inputs) else { return nil }
        var updated = pendingSends
        updated.removeValue(forKey: txid)
        try savePendingSends(updated, at: store.pendingSendURL)
        return snapshot(store.wallet)
    }

    private func reservedInputs(in wallet: BitcoinDevKit.Wallet, settledPayouts: Set<String>? = nil) -> Set<String> {
        var inputs = Set(wallet.listLockedOutpoints().map(\.sendID) + pendingSends.values.flatMap(\.inputs))
        if let settledPayouts {
            let scripts = payoutScripts.filter { !settledPayouts.contains($0.value.quoteID) }
            for output in wallet.listUnspent() where matchesPayout(output.txout, scripts: scripts) != nil {
                inputs.insert(output.outpoint.sendID)
            }
        }
        return inputs
    }

    private static func isConfirmed(_ position: ChainPosition) -> Bool {
        if case .confirmed = position { return true }
        return false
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

    func reservePayoutAddress(mnemonic: String) throws -> String {
        let store = try open(mnemonic: mnemonic)
        let address = store.wallet.revealNextAddress(keychain: .external)
        // Leave the regular Receive flow a distinct address, including after reload.
        _ = store.wallet.revealNextAddress(keychain: .external)
        _ = try store.wallet.persist(persister: store.persister)
        return address.address.description
    }

    func recordPayout(_ payout: Payout, mnemonic: String) throws -> Snapshot {
        let store = try open(mnemonic: mnemonic)
        guard payouts[payout.quoteID] == nil else { throw SendError.inputsChanged }
        var updated = payouts
        updated[payout.quoteID] = payout
        try JSONEncoder().encode(updated).write(to: store.payoutURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        payouts = updated
        return snapshot(store.wallet)
    }

    func close() {
        closed = true
        store = nil
    }

    private func open(mnemonic: String) throws -> Store {
        guard !closed else { throw CancellationError() }
        if let store { return store }
        let store = try Store(mnemonic: mnemonic, chain: chain, directory: directory)
        do {
            pendingSends = try JSONDecoder().decode([String: PendingSend].self, from: Data(contentsOf: store.pendingSendURL))
        } catch CocoaError.fileReadNoSuchFile {
            pendingSends = [:]
        }
        do {
            payouts = try JSONDecoder().decode([String: Payout].self, from: Data(contentsOf: store.payoutURL))
        } catch CocoaError.fileReadNoSuchFile {
            payouts = [:]
        }
        self.store = store
        return store
    }

    private func savePendingSends(_ sends: [String: PendingSend], at url: URL) throws {
        try JSONEncoder().encode(sends).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        pendingSends = sends
    }

    private func snapshot(_ wallet: BitcoinDevKit.Wallet) -> Snapshot {
        let balance = wallet.balance()
        let reserved = reservedInputs(in: wallet)
        let unspent = wallet.listUnspent()
        let scripts = payoutScripts
        let spendable = Set(unspent.filter {
            Self.isConfirmed($0.chainPosition) && !reserved.contains($0.outpoint.sendID)
        }.map { $0.outpoint.sendID })
        var payoutOutputs: [PayoutOutput] = []
        var seen = Set<String>()
        let transactions = wallet.transactions().compactMap { entry -> WalletTransaction? in
            let txid = entry.transaction.computeTxid().description
            if !scripts.isEmpty {
                for (vout, output) in entry.transaction.output().enumerated() {
                    guard let payout = matchesPayout(output, scripts: scripts) else { continue }
                    payoutOutputs.append(PayoutOutput(quoteID: payout.quoteID, txid: txid, vout: vout,
                                                      confirmed: Self.isConfirmed(entry.chainPosition),
                                                      heldSats: spendable.contains("\(txid):\(vout)") ? payout.amount : 0))
                }
            }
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
            seen.insert(txid)
            if let pending = pendingSends[txid] {
                return sendTransaction(txid, pending, status: status)
            }
            let outgoing = sent > received
            let net = outgoing ? sent - received : received - sent
            let fee = outgoing ? (try? wallet.calculateFee(tx: entry.transaction).toSat()) ?? 0 : 0
            return WalletTransaction(
                id: "bitcoin:\(chain.rawValue):\(txid)",
                amount: net - min(fee, net),
                type: outgoing ? .outgoing : .incoming,
                kind: .onchain,
                date: date,
                status: status,
                preimage: txid,
                fee: fee,
                bitcoinChain: chain
            )
        }
        let held = unspent.filter {
            Self.isConfirmed($0.chainPosition) && reserved.contains($0.outpoint.sendID)
        }.reduce(UInt64(0)) { $0 + $1.txout.value.toSat() }
        let confirmed = balance.confirmed.toSat()
        return Snapshot(
            confirmed: confirmed - min(held, confirmed),
            pending: balance.trustedPending.toSat() + balance.untrustedPending.toSat() + balance.immature.toSat(),
            transactions: transactions + pendingSends.compactMap { txid, pending in
                guard pending.bytes != nil, !seen.contains(txid) else { return nil }
                let expired = pending.deposit?.isExpired == true
                return sendTransaction(txid, pending, status: .pending, action: expired ? .releaseDeposit : .retryBroadcast)
            },
            payouts: Array(payouts.values),
            payoutOutputs: payoutOutputs
        )
    }

    private var payoutScripts: [Data: Payout] {
        payouts.values.reduce(into: [:]) { scripts, payout in
            if let address = try? Address(address: payout.address, network: chain.network) {
                scripts[address.scriptPubkey().toBytes()] = payout
            }
        }
    }

    private func matchesPayout(_ output: TxOut, scripts: [Data: Payout]) -> Payout? {
        guard let payout = scripts[output.scriptPubkey.toBytes()], payout.amount == output.value.toSat() else { return nil }
        return payout
    }

    private func sendTransaction(_ txid: String, _ send: PendingSend, status: WalletTransaction.TransactionStatus,
                                 action: WalletTransaction.BitcoinSendAction? = nil) -> WalletTransaction {
        WalletTransaction(id: "bitcoin:\(chain.rawValue):\(txid)", amount: send.amount, type: .outgoing,
                          kind: .onchain, date: send.date, status: status, mintUrl: send.deposit?.mintURL, preimage: txid,
                          invoice: send.address, fee: send.fee, bitcoinChain: chain, bitcoinSendAction: action,
                          bitcoinDepositQuoteID: send.deposit?.quoteID)
    }

    private struct Store {
        let wallet: BitcoinDevKit.Wallet
        let persister: Persister
        let pendingSendURL: URL
        let payoutURL: URL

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
            pendingSendURL = url.deletingPathExtension().appendingPathExtension("sends.json")
            payoutURL = url.deletingPathExtension().appendingPathExtension("payouts.json")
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

private extension OutPoint {
    var sendID: String { "\(txid):\(vout)" }
}

extension WalletManager {
    var canReceiveBitcoin: Bool {
        isRuntimeReady && mnemonic != nil && bitcoinPreferences.enabled && !IntegrationTestConfig.isEnabled
    }

    var bitcoinChain: BitcoinWallet.Chain { bitcoinWallet?.chain ?? .app }

    var showEcashReminder: Bool {
        guard canReceiveBitcoin, let threshold = bitcoinPreferences.reminderThreshold else { return false }
        return balance > threshold && !bitcoinPayoutMints.isEmpty
    }

    var bitcoinPayoutMints: [MintInfo] {
        mints.filter { $0.balance > 0 && $0.units.contains("sat") && $0.canMelt(.onchain) }
    }

    private var resolvedBitcoinPayouts: Set<String> { Set(bitcoinPayoutSettlements.keys) }

    func reviewBitcoinPayout(mintURL: String, amount: UInt64) async throws -> BitcoinWallet.PayoutReview {
        guard let mnemonic, let wallet = try bitcoinWalletForUse() else { throw WalletError.notInitialized }
        let terms = try await MintInfo.fetchOnchainPayoutTerms(mintURL: mintURL)
        try terms.validate(amount: amount, action: "payout")
        try Task.checkCancellation()
        return try await operationCoordinator.perform(kind: .meltQuote, resourceID: mintURL) {
            guard self.bitcoinWallet === wallet, let mint = self.bitcoinPayoutMints.first(where: { $0.url == mintURL }) else {
                throw WalletError.notInitialized
            }
            let address = try await wallet.reservePayoutAddress(mnemonic: mnemonic)
            let (quote, fees) = try await self.lightningService.reviewOnchainPayout(address: address, amount: amount, mint: mint)
            return BitcoinWallet.PayoutReview(quote: quote, fees: fees, address: address, owner: wallet)
        }
    }

    func moveEcashToBitcoin(_ review: BitcoinWallet.PayoutReview) async throws {
        guard let mnemonic, bitcoinWallet === review.owner else { throw CancellationError() }
        guard !review.quote.isExpired else {
            throw WalletError.networkError("The mint quote expired. Review a new transfer.")
        }
        let payout = BitcoinWallet.Payout(quoteID: review.quote.id, mintURL: review.quote.mintUrl, address: review.address,
                                          amount: review.quote.amount, date: .now, swapFee: review.fees.swap)
        do {
            _ = try await meltTokens(quoteId: payout.quoteID, mintUrl: payout.mintURL, selection: .reviewed(review.fees)) {
                guard self.bitcoinWallet === review.owner else { throw CancellationError() }
                let snapshot = try await review.owner.recordPayout(payout, mnemonic: mnemonic)
                guard self.bitcoinWallet === review.owner else { throw CancellationError() }
                self.rawBitcoinSnapshot = snapshot
            }
        } catch is MeltPaymentRecoveryError where rawBitcoinSnapshot?.payouts.contains(where: { $0.quoteID == payout.quoteID }) == true {
            // The existing melt poll reconciles the submitted quote in place.
        }
        await syncBitcoinWallet()
    }

    func bitcoinReceiveAddress(new: Bool) async throws -> String {
        guard let mnemonic, let wallet = try bitcoinWalletForUse() else { throw WalletError.notInitialized }
        let address = try await wallet.receiveAddress(mnemonic: mnemonic, new: new)
        guard bitcoinWallet === wallet else { throw CancellationError() }
        return address
    }

    func reviewBitcoinSend(address: String, amount: UInt64) async throws -> BitcoinWallet.SendReview {
        guard let mnemonic, let wallet = try bitcoinWalletForUse() else { throw WalletError.notInitialized }
        return try await wallet.prepareSend(mnemonic: mnemonic, address: address, amount: amount, settledPayouts: resolvedBitcoinPayouts)
    }

    func reviewBitcoinDeposit(mintURL: String, amount: UInt64) async throws -> BitcoinWallet.DepositReview {
        guard let mnemonic, let wallet = try bitcoinWalletForUse() else { throw WalletError.notInitialized }
        let terms = try await MintInfo.fetchOnchainMintTerms(mintURL: mintURL)
        try terms.validate(amount: amount)
        try Task.checkCancellation()
        guard bitcoinWallet === wallet else { throw CancellationError() }
        let draft = try await createMintQuote(amount: nil, method: .onchain, targetMintURL: mintURL)
        guard let quote = await lightningService.storedMintQuote(quoteId: draft.id) else {
            throw WalletError.networkError("Couldn’t save the mint quote. Try again.")
        }
        let deposit = BitcoinWallet.MintDeposit(mintURL: quote.mintURL ?? mintURL, quoteID: quote.id, expiry: quote.expiry)
        try deposit.checkExpiry()
        let send = try await wallet.prepareSend(
            mnemonic: mnemonic, address: PaymentRequestParser.normalizeBitcoinRequest(quote.request), amount: amount,
            settledPayouts: resolvedBitcoinPayouts
        )
        return BitcoinWallet.DepositReview(send: send, deposit: deposit, confirmations: terms.confirmations)
    }

    func hasIssuedBitcoinDeposit(quoteID: String) -> Bool {
        transactionService.transactions.contains { $0.type == .incoming && $0.status == .completed && $0.quoteId == quoteID }
    }

    func sendBitcoin(_ review: BitcoinWallet.SendReview, deposit: BitcoinWallet.MintDeposit? = nil) async throws -> Bool {
        guard let mnemonic, let wallet = try bitcoinWalletForUse() else { throw WalletError.notInitialized }
        let txid = try await wallet.approveSend(review, mnemonic: mnemonic, deposit: deposit, settledPayouts: resolvedBitcoinPayouts)
        let snapshot = try await wallet.cachedSnapshot(mnemonic: mnemonic)
        guard bitcoinWallet === wallet else { throw CancellationError() }
        rawBitcoinSnapshot = snapshot
        return await broadcastBitcoinSend(txid: txid, wallet: wallet, mnemonic: mnemonic)
    }

    func releaseExpiredBitcoinDeposit(txid: String) async -> Bool {
        guard let mnemonic, let wallet = try? bitcoinWalletForUse() else { return false }
        guard let snapshot = try? await wallet.releaseExpiredDeposit(txid: txid, mnemonic: mnemonic) else {
            if bitcoinWallet === wallet { await syncBitcoinWallet() }
            return false
        }
        guard bitcoinWallet === wallet else { return false }
        rawBitcoinSnapshot = snapshot
        return true
    }

    func retryBitcoinSend(txid: String) async -> Bool {
        guard let mnemonic, let wallet = try? bitcoinWalletForUse() else { return false }
        return await broadcastBitcoinSend(txid: txid, wallet: wallet, mnemonic: mnemonic)
    }

    private func broadcastBitcoinSend(txid: String, wallet: BitcoinWallet, mnemonic: String) async -> Bool {
        let accepted = (try? await wallet.broadcastSend(txid: txid, mnemonic: mnemonic)) == true
        if bitcoinWallet === wallet { await syncBitcoinWallet() }
        return accepted
    }

    func restoreBitcoinWallet(server: String) async {
        guard let url = BitcoinWallet.Preferences.serverURL(server) else { return }
        var preferences = bitcoinPreferences
        preferences.enabled = true
        preferences.server = url
        preferences.scanGap = preferences.scanGap ?? 20
        await applyBitcoinPreferences(preferences)
    }

    func applyBitcoinPreferences(_ preferences: BitcoinWallet.Preferences) async {
        guard let mnemonic, isRuntimeReady else { return }
        var next = preferences
        let serverChanged = next.server != bitcoinPreferences.server
        if next.enabled && (!bitcoinPreferences.enabled || serverChanged) {
            next.scanGap = next.scanGap ?? 20
        }
        bitcoinPreferences = next
        walletStore.bitcoinPreferences = next
        if !next.enabled || serverChanged || (next.scanGap != nil && isSyncingBitcoin) {
            let previous = bitcoinWallet
            bitcoinWallet = nil
            isSyncingBitcoin = true
            if !next.enabled {
                rawBitcoinSnapshot = nil
                bitcoinSyncError = nil
            }
            await previous?.close()
            guard self.mnemonic == mnemonic else { return }
            isSyncingBitcoin = false
        }
        if next.enabled { await syncBitcoinWallet() }
    }

    func syncBitcoinWallet() async {
        guard canReceiveBitcoin, let mnemonic, !isSyncingBitcoin else { return }
        let wallet: BitcoinWallet
        do {
            guard let active = try bitcoinWalletForUse() else { return }
            wallet = active
        } catch {
            bitcoinSyncError = .unavailable
            return
        }
        isSyncingBitcoin = true
        defer { if bitcoinWallet === wallet { isSyncingBitcoin = false } }
        do {
            if bitcoinSnapshot == nil {
                let cached = try await wallet.cachedSnapshot(mnemonic: mnemonic)
                guard bitcoinWallet === wallet else { return }
                rawBitcoinSnapshot = cached
            }
            try Task.checkCancellation()
            let snapshot = try await wallet.refresh(mnemonic: mnemonic, stopGap: bitcoinPreferences.scanGap)
            guard bitcoinWallet === wallet else { return }
            rawBitcoinSnapshot = snapshot
            bitcoinSyncError = nil
            if bitcoinPreferences.scanGap != nil {
                bitcoinPreferences.scanGap = nil
                walletStore.bitcoinPreferences = bitcoinPreferences
            }
        } catch is CancellationError {
        } catch {
            guard bitcoinWallet === wallet else { return }
            bitcoinSyncError = error as? BitcoinWallet.SyncError ?? .unavailable
            AppLogger.wallet.warning("Could not sync Bitcoin wallet")
        }
    }

    private func bitcoinWalletForUse() throws -> BitcoinWallet? {
        guard canReceiveBitcoin else { return nil }
        if let bitcoinWallet { return bitcoinWallet }
        let directory = try walletDirectoryURL(create: true).appendingPathComponent("bitcoin", isDirectory: true)
        let wallet = BitcoinWallet(chain: .app, server: bitcoinPreferences.server, directory: directory)
        bitcoinWallet = wallet
        return wallet
    }
}
