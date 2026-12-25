import Cdk
import XCTest
@testable import CashuWallet

final class BitcoinWalletTests: XCTestCase {
    private let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    private let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)

    override func tearDownWithError() throws {
        if FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.removeItem(at: directory)
        }
    }

    func testBIP84AddressPersistsAcrossReopen() async throws {
        let wallet = makeWallet(.mainnet)
        let first = try await wallet.receiveAddress(mnemonic: mnemonic, new: false)
        XCTAssertEqual(first, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")

        let second = try await wallet.receiveAddress(mnemonic: mnemonic, new: true)
        XCTAssertEqual(second, "bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g")
        await wallet.close()

        let reopened = makeWallet(.mainnet)
        let current = try await reopened.receiveAddress(mnemonic: mnemonic, new: false)
        XCTAssertEqual(current, second)
        let third = try await reopened.receiveAddress(mnemonic: mnemonic, new: true)
        XCTAssertNotEqual(third, second)
        XCTAssertNotEqual(third, first)
        await reopened.close()

        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        let database = try XCTUnwrap(files.first { $0.pathExtension == "sqlite" })
        let contents = String(decoding: try Data(contentsOf: database), as: UTF8.self)
        XCTAssertTrue(contents.contains("xpub"))
        XCTAssertTrue(contents.contains("/0/*"))
        XCTAssertTrue(contents.contains("/1/*"))
        XCTAssertFalse(contents.contains(mnemonic))
        for prefix in ["xprv", "zprv", "tprv", "vprv"] {
            XCTAssertFalse(contents.contains(prefix))
        }
    }

    func testStoresAreSeparatedByChainAndSeed() async throws {
        let signet = makeWallet(.mutinynet)
        let regtest = makeWallet(.regtest)
        let otherWallet = makeWallet(.mutinynet)
        let signetAddress = try await signet.receiveAddress(mnemonic: mnemonic, new: false)
        let regtestAddress = try await regtest.receiveAddress(mnemonic: mnemonic, new: false)
        let otherAddress = try await otherWallet.receiveAddress(mnemonic: Cdk.generateMnemonic(), new: false)
        XCTAssertTrue(signetAddress.hasPrefix("tb1q"))
        XCTAssertTrue(regtestAddress.hasPrefix("bcrt1q"))
        XCTAssertNotEqual(signetAddress, otherAddress)
        let databases = try FileManager.default.contentsOfDirectory(atPath: directory.path)
        XCTAssertEqual(databases.filter { $0.hasSuffix(".sqlite") }.count, 3)
        await signet.close()
        await regtest.close()
        await otherWallet.close()
    }

    func testCombinedBalanceExcludesPendingAndPreservesOtherUnits() {
        let bitcoin = BitcoinWallet.Snapshot(confirmed: 100, pending: 50)
        XCTAssertEqual(bitcoin.addingConfirmed(to: ["sat": 200, "usd": 500]), ["sat": 300, "usd": 500])
        XCTAssertEqual(bitcoin.addingConfirmed(to: [:]), ["sat": 100])
    }

    @MainActor
    func testBitcoinPreferencesFollowWalletAndReminderUsesOnlyEcash() async {
        let store = WalletStore(storage: InMemoryStorage())
        let manager = WalletManager(walletStore: store)
        XCTAssertEqual(manager.bitcoinPreferences.enabled, BitcoinWallet.Chain.app == .mutinynet)
        XCTAssertNil(manager.bitcoinPreferences.reminderThreshold)
        let preferences = BitcoinWallet.Preferences(enabled: true, server: "https://node.example/api", reminderThreshold: 100)
        store.bitcoinPreferences = preferences
        let reopened = WalletManager(walletStore: store)
        XCTAssertEqual(reopened.bitcoinPreferences, preferences)
        reopened.mnemonic = mnemonic
        reopened.isRuntimeReady = true
        reopened.rawBitcoinSnapshot = .init(confirmed: 1_000)
        reopened.mints = [MintInfo(url: "https://mint.example", name: "Mint", isActive: true, balance: 101,
                                   supportedMeltMethods: [.onchain])]
        reopened.balance = 100
        XCTAssertFalse(reopened.showEcashReminder)
        reopened.balance = 101
        XCTAssertTrue(reopened.showEcashReminder)
        var disabled = preferences
        disabled.enabled = false
        await reopened.applyBitcoinPreferences(disabled)
        XCTAssertFalse(reopened.canReceiveBitcoin)
        XCTAssertNil(reopened.bitcoinSnapshot)
        XCTAssertFalse(reopened.showEcashReminder)
        store.removeAllWalletData()
        XCTAssertEqual(store.bitcoinPreferences, BitcoinWallet.Preferences())
    }

    func testRestoreSelectionSupportsBitcoinAloneAndWithMints() {
        var restore = RestoreFlowState()
        XCTAssertFalse(restore.canRestore)
        restore.includeBitcoin = true
        XCTAssertTrue(restore.canRestore)
        XCTAssertEqual(restore.restoreButtonTitle, "Restore Bitcoin")
        restore.scanningBitcoin = true
        XCTAssertFalse(restore.allSettled)
        restore.scanningBitcoin = false
        XCTAssertTrue(restore.allSettled)
        XCTAssertEqual(restore.recoveredTotal(confirmedBitcoin: 200), 200)
        XCTAssertEqual(restore.bitcoinStatus(error: .unavailable), "Bitcoin recovery needs another attempt.")
        restore.mintsToRestore = ["https://mint.example"]
        XCTAssertEqual(restore.restoreButtonTitle, "Restore Bitcoin and ecash")
        restore.bitcoinServer = "http://node.example"
        XCTAssertFalse(restore.canRestore)
        restore.includeBitcoin = false
        XCTAssertTrue(restore.canRestore)
        XCTAssertEqual(restore.restoreButtonTitle, "Restore from 1 mint")
        XCTAssertEqual(restore.recoveredTotal(confirmedBitcoin: 200), 0)
    }

    func testEsploraServerAcceptsHTTPSBasePaths() {
        XCTAssertEqual(BitcoinWallet.Preferences.serverURL(" https://node.example:8443/api/ "), "https://node.example:8443/api")
        for input in ["http://node.example", "https://", "https://user@node.example", "https://node.example?x=1",
                      "https://node.example/#path", "https://node.example:65536"] {
            XCTAssertNil(BitcoinWallet.Preferences.serverURL(input))
        }
    }

    @MainActor
    func testRegtestRestoreDiscoversChangeAndDeepGapAndRetainsOfflineBalance() async throws {
        guard (try? await fixture("health")["bitcoin_wallet"] as? Bool) == true else {
            throw XCTSkip("Start CI/run-quote-recovery-regtest.sh --with-esplora")
        }
        let seed = try Cdk.generateMnemonic()
        let source = makeWallet(.regtest)
        let first = try await source.receiveAddress(mnemonic: seed, new: false)
        _ = try await fixture("fund", body: ["address": first])
        _ = try await fixture("mine", body: [:])
        _ = try await sync(source, mnemonic: seed) { $0.confirmed == 21_000 }
        let recipient = try await makeWallet(.regtest).receiveAddress(mnemonic: Cdk.generateMnemonic(), new: false)
        let payment = try await source.prepareSend(mnemonic: seed, address: recipient, amount: 4_000, feeRate: 2)
        let txid = try await source.approveSend(payment, mnemonic: seed)
        _ = try await source.broadcastSend(txid: txid, mnemonic: seed)
        for _ in 0..<30 { _ = try await source.receiveAddress(mnemonic: seed, new: true) }
        let distant = try await source.receiveAddress(mnemonic: seed, new: true)
        _ = try await fixture("fund", body: ["address": distant])
        _ = try await fixture("mine", body: [:])
        let change = 17_000 - payment.fee
        _ = try await sync(source, mnemonic: seed) { $0.confirmed == change + 21_000 }
        await source.close()

        let restoredDirectory = directory.appendingPathComponent("restore")
        let restored = BitcoinWallet(chain: .regtest, server: BitcoinWallet.Chain.regtest.defaultServer, directory: restoredDirectory)
        let standard = try await restored.refresh(mnemonic: seed, stopGap: 20)
        XCTAssertEqual(standard.confirmed, change)
        XCTAssertEqual(standard.transactions.first { $0.preimage == txid }?.fee, payment.fee)
        let deep = try await restored.refresh(mnemonic: seed, stopGap: 100)
        XCTAssertEqual(deep.confirmed, change + 21_000)
        XCTAssertEqual(deep.transactions.count, 3)
        let next = try await restored.receiveAddress(mnemonic: seed, new: false)
        XCTAssertNotEqual(next, distant)
        await restored.close()

        let manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
        manager.mnemonic = seed
        manager.isRuntimeReady = true
        manager.bitcoinWallet = BitcoinWallet(chain: .regtest, server: "http://127.0.0.1:1", directory: restoredDirectory)
        await manager.syncBitcoinWallet()
        XCTAssertEqual(manager.bitcoinSyncError, .unavailable)
        XCTAssertEqual(manager.bitcoinSnapshot?.confirmed, deep.confirmed)
        await manager.bitcoinWallet?.close()
        manager.bitcoinWallet = BitcoinWallet(chain: .regtest, server: BitcoinWallet.Chain.regtest.defaultServer, directory: restoredDirectory)
        await manager.syncBitcoinWallet()
        XCTAssertNil(manager.bitcoinSyncError)
        XCTAssertEqual(manager.bitcoinSnapshot?.confirmed, deep.confirmed)
        await manager.bitcoinWallet?.close()

        for chain in [BitcoinWallet.Chain.mainnet, .mutinynet] {
            let wrong = makeWallet(chain)
            do {
                _ = try await wrong.refresh(mnemonic: seed, stopGap: 20)
                XCTFail("Expected the server checkpoint to be rejected")
            } catch BitcoinWallet.SyncError.wrongChain {}
            await wrong.close()
        }
    }

    func testBitcoinRequestPreservesExactBIP21Amount() throws {
        let address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
        XCTAssertNil(try BitcoinWallet.PaymentRequest(address).amount)
        let payment = try BitcoinWallet.PaymentRequest("bitcoin:\(address)?amount=0.00001001&label=Test")
        XCTAssertEqual(payment.address, address)
        XCTAssertEqual(payment.amount, 1_001)
        for query in ["amount=0.000000001", "amount=0", "amount=1&amount=2", "amount=1e-3", "req-unknown=1"] {
            XCTAssertThrowsError(try BitcoinWallet.PaymentRequest("bitcoin:\(address)?\(query)"))
        }
    }

    func testSendRejectsAddressForAnotherNetwork() async throws {
        let wallet = makeWallet(.mutinynet)
        do {
            _ = try await wallet.prepareSend(mnemonic: mnemonic, address: "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu",
                                             amount: 1_000, feeRate: 2)
            XCTFail("Expected a network mismatch")
        } catch BitcoinWallet.SendError.wrongNetwork {}
    }

    func testOnchainMintTermsRequireSatDepositsAndValidateLimits() throws {
        let info = """
        {"nuts":{"4":{"disabled":false,"methods":[
            {"method":"onchain","unit":"usd","min_amount":50},
            {"method":"onchain","unit":"sat","min_amount":1000,"max_amount":500000,"options":{"confirmations":2}}
        ]}}}
        """
        let terms = try XCTUnwrap(MintInfo.onchainMintTerms(fromInfoJSON: Data(info.utf8)))
        XCTAssertEqual(terms.confirmations, 2)
        XCTAssertThrowsError(try terms.validate(amount: 999))
        XCTAssertNoThrow(try terms.validate(amount: 1_000))
        XCTAssertThrowsError(try terms.validate(amount: 500_001))
        XCTAssertNil(MintInfo.onchainMintTerms(fromInfoJSON: Data(info.replacingOccurrences(of: "false", with: "true").utf8)))
    }

    func testPayoutExplorerUsesTransactionIDFromStoredOutpoint() {
        let payout = WalletTransaction(id: "payout", amount: 2_000, type: .outgoing, kind: .onchain,
                                       date: .now, status: .pending, bitcoinChain: .mutinynet)
        let quote = TransactionTechnicalDetails.MeltQuoteSnapshot(request: "address", state: "PAID",
            paymentMethod: .onchain, amount: 2_000, feeReserve: 87, expiry: 0, paymentProof: "tx:2")
        let details = TransactionTechnicalDetails(transaction: payout, meltQuote: quote)
        XCTAssertEqual(details.explorerURL?.absoluteString, "https://mutinynet.com/tx/tx")
        XCTAssertEqual(BitcoinWallet.Chain.mainnet.explorerURL(txid: "tx:0")?.absoluteString, "https://mempool.space/tx/tx")
        XCTAssertNil(BitcoinWallet.Chain.regtest.explorerURL(txid: "tx:2"))
    }

    func testPayoutProjectionUsesExactOutpointAndPreservesOtherBatchOutputs() {
        let first = BitcoinWallet.Payout(quoteID: "first", mintURL: "https://mint.example", address: "one", amount: 2_000, date: .now)
        let second = BitcoinWallet.Payout(quoteID: "second", mintURL: "https://mint.example", address: "two", amount: 3_000, date: .now)
        let batch = WalletTransaction(id: "batch", amount: 6_000, type: .incoming, kind: .onchain,
                                      date: .now, status: .completed, preimage: "tx")
        let snapshot = BitcoinWallet.Snapshot(confirmed: 8_000, transactions: [batch], payouts: [first, second], payoutOutputs: [
            .init(quoteID: "first", txid: "tx", vout: 0, confirmed: true, heldSats: 2_000),
            .init(quoteID: "first", txid: "different", vout: 0, confirmed: true, heldSats: 2_000),
            .init(quoteID: "second", txid: "tx", vout: 2, confirmed: true, heldSats: 3_000)
        ])
        let pending = snapshot.projectingPayouts([:], chain: .regtest)
        XCTAssertEqual(pending.confirmed, 1_000)
        XCTAssertEqual(pending.pending, 7_000)
        XCTAssertNil(pending.transactions.first { $0.bitcoinPayoutQuoteID == first.quoteID }?.preimage)

        let settled = snapshot.projectingPayouts([first.quoteID: .init(status: .completed, proof: "tx:0", fee: 87)], chain: .regtest)
        XCTAssertEqual(settled.confirmed, 5_000)
        XCTAssertEqual(settled.transactions.first { $0.id == "batch" }?.amount, 1_000)
        let payout = settled.transactions.first { $0.bitcoinPayoutQuoteID == first.quoteID }
        XCTAssertEqual(payout?.preimage, "tx")
        XCTAssertEqual(payout?.status, .completed)
        XCTAssertEqual(payout?.fee, 87)

        let mismatch = snapshot.projectingPayouts([first.quoteID: .init(status: .completed, proof: "tx:1", fee: 87)], chain: .regtest)
        XCTAssertEqual(mismatch.transactions.first { $0.bitcoinPayoutQuoteID == first.quoteID }?.status, .pending)
    }

    @MainActor
    func testRegtestEcashPayoutReopensAndSettlesOnce() async throws {
        guard (try? await fixture("health")["bitcoin_wallet"] as? Bool) == true else {
            throw XCTSkip("Start CI/run-quote-recovery-regtest.sh --with-esplora")
        }
        let mintURL = "http://127.0.0.1:3340"
        let seed = try Cdk.generateMnemonic()
        let fundingWallet = makeWallet(.regtest)
        let fundingSeed = try Cdk.generateMnemonic()
        let fundingAddress = try await fundingWallet.receiveAddress(mnemonic: fundingSeed, new: false)
        _ = try await fixture("fund", body: ["address": fundingAddress])
        _ = try await fixture("mine", body: [:])
        _ = try await sync(fundingWallet, mnemonic: fundingSeed) { $0.confirmed == 21_000 }

        func openWallet() async throws -> WalletManager {
            let db = try WalletSqliteDatabase(filePath: directory.appendingPathComponent("payout.db").path)
            let repo = try WalletRepository(mnemonic: seed, store: customWalletStore(db: db))
            try await repo.createWallet(mintUrl: MintUrl(url: mintURL), unit: .sat, targetProofCount: nil)
            let manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
            manager.db = db
            manager.walletRepository = repo
            manager.isRuntimeReady = true
            manager.mnemonic = seed
            manager.bitcoinWallet = makeWallet(.regtest)
            let mint = MintInfo(url: mintURL, name: "Regtest mint", isActive: true, balance: 0,
                                supportedMintMethods: [.onchain], supportedMeltMethods: [.onchain])
            manager.mints = [mint]
            manager.activeMint = mint
            await manager.refreshBalance()
            return manager
        }

        let amount: UInt64 = 3_000
        let initialEcash: UInt64 = 15_000
        let id: String
        let maxDebit: UInt64
        do {
            let manager = try await openWallet()
            let deposit = try await manager.createMintQuote(amount: nil, method: .onchain, targetMintURL: mintURL)
            let send = try await fundingWallet.prepareSend(mnemonic: fundingSeed,
                address: PaymentRequestParser.normalizeBitcoinRequest(deposit.request), amount: initialEcash, feeRate: 2)
            let txid = try await fundingWallet.approveSend(send, mnemonic: fundingSeed)
            _ = try await fundingWallet.broadcastSend(txid: txid, mnemonic: fundingSeed)
            for _ in 0..<3 { _ = try await fixture("mine", body: [:]) }
            for _ in 0..<30 {
                await manager.syncPendingMintQuotes(force: true)
                if manager.balance == initialEcash { break }
                try await Task.sleep(for: .seconds(1))
            }
            XCTAssertEqual(manager.balance, initialEcash)

            let terms = try await MintInfo.fetchOnchainPayoutTerms(mintURL: mintURL)
            let minimum = try XCTUnwrap(terms.minimum)
            XCTAssertThrowsError(try terms.validate(amount: minimum - 1, action: "payout"))
            if let maximum = terms.maximum { XCTAssertThrowsError(try terms.validate(amount: maximum + 1, action: "payout")) }

            let canceled = try await manager.reviewBitcoinPayout(mintURL: mintURL, amount: amount)
            await manager.refreshBalance()
            XCTAssertEqual(manager.balance, initialEcash)
            XCTAssertFalse(manager.transactions.contains { $0.bitcoinPayoutQuoteID == canceled.quote.id })

            let review = try await manager.reviewBitcoinPayout(mintURL: mintURL, amount: amount)
            XCTAssertNotEqual(review.address, canceled.address)
            XCTAssertNotNil(review.quote.estimatedBlocks)
            XCTAssertGreaterThan(review.quote.feeReserve, 0)
            XCTAssertEqual(review.maximumDebit, amount + review.quote.feeReserve + review.fees.input + review.fees.swap)
            let fault = try await fixture("drop-next-payout-response", body: [:])
            let previousDrops = try XCTUnwrap(fault["dropped"] as? Int)
            try await manager.moveEcashToBitcoin(review)
            let responses = try await fixture("payout-responses")
            XCTAssertEqual(responses["dropped"] as? Int, previousDrops + 1)
            id = review.quote.id
            maxDebit = review.maximumDebit
            XCTAssertEqual(manager.transactions.first { $0.bitcoinPayoutQuoteID == id }?.status, .pending)
            XCTAssertLessThan(manager.balance, initialEcash)
            await manager.bitcoinWallet?.close()
        }

        let reopened = try await openWallet()
        let wallet = try XCTUnwrap(reopened.bitcoinWallet)
        let restored = try await wallet.cachedSnapshot(mnemonic: seed)
        XCTAssertEqual(restored.payouts.map(\.quoteID), [id])
        let seen = try await sync(wallet, mnemonic: seed) { !$0.payoutOutputs.isEmpty }
        XCTAssertEqual(seen.confirmed, 0)
        _ = try await fixture("mine", body: [:])
        reopened.rawBitcoinSnapshot = try await sync(wallet, mnemonic: seed) { $0.confirmed == amount }
        XCTAssertEqual(reopened.bitcoinSnapshot?.confirmed, 0)
        XCTAssertEqual(reopened.bitcoinSnapshot?.pending, amount)
        do {
            _ = try await wallet.prepareSend(mnemonic: seed, address: fundingAddress, amount: 1_000, feeRate: 2)
            XCTFail("The confirmed output is still held for ecash settlement")
        } catch {
            XCTAssertTrue(BitcoinWallet.sendErrorMessage(error).contains("miner fee"))
        }

        for _ in 0..<2 { _ = try await fixture("mine", body: [:]) }
        for _ in 0..<30 {
            await reopened.syncPendingMeltQuotes()
            if reopened.bitcoinSnapshot?.confirmed == amount { break }
            try await Task.sleep(for: .seconds(1))
        }
        await reopened.syncPendingMeltQuotes()
        await reopened.syncBitcoinWallet()
        let receipt = try XCTUnwrap(reopened.transactions.first { $0.bitcoinPayoutQuoteID == id })
        XCTAssertEqual(receipt.status, .completed)
        XCTAssertNotNil(receipt.preimage)
        XCTAssertEqual(reopened.bitcoinSnapshot?.confirmed, amount)
        XCTAssertEqual(reopened.balance, initialEcash - amount - receipt.fee)
        XCTAssertLessThanOrEqual(amount + receipt.fee, maxDebit)
        XCTAssertEqual(reopened.transactions.filter { $0.preimage == receipt.preimage && $0.kind == .onchain }.count, 1)
        await wallet.close()
    }

    @MainActor
    func testRegtestBitcoinDepositReopensAndIssuesOnceAtMintThreshold() async throws {
        guard (try? await fixture("health")["bitcoin_wallet"] as? Bool) == true else {
            throw XCTSkip("Start CI/run-quote-recovery-regtest.sh --with-esplora")
        }
        let mintURL = "http://127.0.0.1:3341"
        let seed = try Cdk.generateMnemonic()
        let sender = makeWallet(.regtest)
        let address = try await sender.receiveAddress(mnemonic: seed, new: false)
        _ = try await fixture("fund", body: ["address": address])
        _ = try await fixture("mine", body: [:])
        let original = try await sync(sender, mnemonic: seed) { $0.confirmed == 21_000 }

        func openEcashWallet() async throws -> WalletManager {
            let db = try WalletSqliteDatabase(filePath: directory.appendingPathComponent("ecash.db").path)
            let repo = try WalletRepository(mnemonic: seed, store: customWalletStore(db: db))
            try await repo.createWallet(mintUrl: MintUrl(url: mintURL), unit: .sat, targetProofCount: nil)
            let manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
            manager.db = db
            manager.walletRepository = repo
            manager.isRuntimeReady = true
            let mint = MintInfo(url: mintURL, name: "Regtest mint", isActive: true, balance: 0,
                                supportedMintMethods: [.onchain])
            manager.mints = [mint]
            manager.activeMint = mint
            return manager
        }

        let amount: UInt64 = 3_000
        let deposit: BitcoinWallet.MintDeposit
        let review: BitcoinWallet.SendReview
        let txid: String
        do {
            let manager = try await openEcashWallet()
            let terms = try await MintInfo.fetchOnchainMintTerms(mintURL: mintURL)
            XCTAssertEqual(terms.confirmations, 3)
            try terms.validate(amount: amount)
            let quote = try await manager.createMintQuote(amount: nil, method: .onchain, targetMintURL: mintURL)
            XCTAssertTrue(quote.isAmountless)
            deposit = BitcoinWallet.MintDeposit(mintURL: mintURL, quoteID: quote.id, expiry: quote.expiry)
            review = try await sender.prepareSend(mnemonic: seed,
                address: PaymentRequestParser.normalizeBitcoinRequest(quote.request), amount: amount, feeRate: 2)

            let expired = BitcoinWallet.MintDeposit(mintURL: mintURL, quoteID: quote.id, expiry: 1)
            do {
                _ = try await sender.approveSend(review, mnemonic: seed, deposit: expired)
                XCTFail("Expected an expired quote to require a new review")
            } catch BitcoinWallet.SendError.expiredDeposit {}
            let beforeApproval = try await sender.cachedSnapshot(mnemonic: seed)
            XCTAssertEqual(beforeApproval.confirmed, original.confirmed)

            txid = try await sender.approveSend(review, mnemonic: seed, deposit: deposit)
            let reserved = try await sender.cachedSnapshot(mnemonic: seed)
            XCTAssertEqual(reserved.confirmed, 0)
            XCTAssertEqual(reserved.transactions.first { $0.preimage == txid }?.bitcoinDepositQuoteID, quote.id)
            let broadcast = try await sender.broadcastSend(txid: txid, mnemonic: seed)
            XCTAssertTrue(broadcast)
            await sender.close()
        }

        let reopened = makeWallet(.regtest)
        let manager = try await openEcashWallet()
        let restored = try await reopened.cachedSnapshot(mnemonic: seed)
        XCTAssertEqual(restored.confirmed, 0)
        let payment = try XCTUnwrap(restored.transactions.first { $0.preimage == txid })
        XCTAssertEqual(payment.bitcoinDepositQuoteID, deposit.quoteID)
        let details = TransactionTechnicalDetails(transaction: payment)
        XCTAssertTrue(details.copyAllText.contains("Quote ID: \(deposit.quoteID)"))
        XCTAssertTrue(details.copyAllText.contains("Type: Mint quote"))
        let mempool = await manager.refreshPendingMintQuote(quoteId: deposit.quoteID, force: true)
        XCTAssertEqual(mempool?.quote.amountIssued, 0)
        XCTAssertEqual(manager.balance, 0)

        _ = try await fixture("mine", body: [:])
        let change = original.confirmed - amount - review.fee
        let confirmed = try await sync(reopened, mnemonic: seed) { $0.confirmed == change }
        XCTAssertEqual(confirmed.transactions.first { $0.preimage == txid }?.status, .completed)
        XCTAssertEqual(confirmed.transactions.first { $0.preimage == txid }?.bitcoinDepositQuoteID, deposit.quoteID)
        let early = await manager.refreshPendingMintQuote(quoteId: deposit.quoteID, force: true)
        XCTAssertEqual(early?.quote.amountIssued, 0)
        XCTAssertEqual(manager.balance, 0)

        _ = try await fixture("mine", body: [:])
        let beforeThreshold = await manager.refreshPendingMintQuote(quoteId: deposit.quoteID, force: true)
        XCTAssertEqual(beforeThreshold?.quote.amountPaid, 0)
        XCTAssertEqual(beforeThreshold?.quote.amountIssued, 0)
        XCTAssertEqual(manager.balance, 0)

        _ = try await fixture("mine", body: [:])
        let deadline = ContinuousClock.now.advanced(by: .seconds(30))
        repeat {
            await manager.syncPendingMintQuotes(force: true)
            if manager.balance == amount { break }
            try await Task.sleep(for: .milliseconds(500))
        } while ContinuousClock.now < deadline

        await manager.syncPendingMintQuotes(force: true)
        XCTAssertEqual(manager.balance, amount)
        XCTAssertTrue(manager.hasIssuedBitcoinDeposit(quoteID: deposit.quoteID))
        let issued = try await manager.checkMintQuote(quoteId: deposit.quoteID)
        XCTAssertEqual(issued.amountPaid, amount)
        XCTAssertEqual(issued.amountIssued, amount)
        let snapshot = await manager.transactionQuoteSnapshot(for: payment)
        XCTAssertNil(snapshot.melt)
        XCTAssertEqual(snapshot.mint?.amountPaid, amount)
        XCTAssertEqual(snapshot.mint?.amountIssued, amount)
        XCTAssertTrue(snapshot.details(for: payment).copyAllText.contains("Expiry: Never"))
        XCTAssertEqual(confirmed.addingConfirmed(to: manager.balancesByUnit)["sat"], original.confirmed - review.fee)
        XCTAssertEqual(confirmed.transactions.filter { $0.preimage == txid }.count, 1)

        await reopened.close()
        let settled = try await makeWallet(.regtest).cachedSnapshot(mnemonic: seed)
        XCTAssertEqual(settled.transactions.first { $0.preimage == txid }?.bitcoinDepositQuoteID, deposit.quoteID)

        // Recover both balances from just the seed and mint URL in fresh stores.
        let fresh = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
        let db = try WalletSqliteDatabase(filePath: directory.appendingPathComponent("recovered.db").path)
        fresh.db = db
        fresh.walletRepository = try WalletRepository(mnemonic: seed, store: customWalletStore(db: db))
        fresh.mnemonic = seed
        fresh.isRuntimeReady = true
        fresh.bitcoinWallet = BitcoinWallet(chain: .regtest, server: BitcoinWallet.Chain.regtest.defaultServer,
                                            directory: directory.appendingPathComponent("recovered"))
        async let bitcoin: Void = fresh.restoreBitcoinWallet(server: fresh.bitcoinPreferences.server)
        let ecash = try await fresh.restoreFromMint(url: mintURL)
        await bitcoin
        XCTAssertEqual(ecash.unspent, amount)
        XCTAssertEqual(fresh.balance, amount)
        XCTAssertEqual(fresh.bitcoinSnapshot?.confirmed, change)
        XCTAssertNil(fresh.bitcoinPreferences.scanGap)
        XCTAssertNil(fresh.bitcoinSyncError)
        await fresh.bitcoinWallet?.close()
    }

    func testRegtestSendReconcilesLostBroadcastResponseAfterReopen() async throws {
        guard (try? await fixture("health")["bitcoin_wallet"] as? Bool) == true else {
            throw XCTSkip("Start CI/run-quote-recovery-regtest.sh --with-esplora")
        }
        let sender = makeWallet(.regtest)
        let recipient = makeWallet(.regtest)
        let senderSeed = try Cdk.generateMnemonic()
        let recipientSeed = try Cdk.generateMnemonic()
        let from = try await sender.receiveAddress(mnemonic: senderSeed, new: false)
        let to = try await recipient.receiveAddress(mnemonic: recipientSeed, new: false)
        _ = try await fixture("fund", body: ["address": from])
        _ = try await sync(sender, mnemonic: senderSeed) { $0.pending == 21_000 }
        do {
            _ = try await sender.prepareSend(mnemonic: senderSeed, address: to, amount: 2_000, feeRate: 2)
            XCTFail("Expected the unconfirmed deposit to be unavailable")
        } catch {
            XCTAssertTrue(BitcoinWallet.sendErrorMessage(error).contains("miner fee"), String(reflecting: error))
        }
        _ = try await fixture("mine", body: [:])
        let starting = try await sync(sender, mnemonic: senderSeed) { $0.confirmed == 21_000 }

        for amount: UInt64 in [1, 21_000] {
            do {
                _ = try await sender.prepareSend(mnemonic: senderSeed, address: to, amount: amount, feeRate: 2)
                XCTFail("Expected the amount or fee check to fail")
            } catch {
                XCTAssertTrue(BitcoinWallet.sendErrorMessage(error).contains(amount == 1 ? "minimum" : "miner fee"),
                              "\(amount) sats: \(String(reflecting: error))")
            }
        }

        let amount: UInt64 = 2_000
        _ = try await sender.prepareSend(mnemonic: senderSeed, address: to, amount: amount, feeRate: 2)
        let afterCancel = try await sender.cachedSnapshot(mnemonic: senderSeed)
        XCTAssertEqual(afterCancel.confirmed, starting.confirmed)
        XCTAssertEqual(afterCancel.transactions.map(\.id), starting.transactions.map(\.id))

        let review = try await sender.prepareSend(mnemonic: senderSeed, address: to, amount: amount, feeRate: 2)
        XCTAssertGreaterThan(review.fee, 0)
        let txid = try await sender.approveSend(review, mnemonic: senderSeed)
        do {
            _ = try await sender.approveSend(review, mnemonic: senderSeed)
            XCTFail("Expected the original approval to reserve the inputs")
        } catch BitcoinWallet.SendError.inputsChanged {}
        do {
            _ = try await sender.broadcastSend(txid: txid, mnemonic: senderSeed) { client, tx in
                XCTAssertEqual(tx.computeTxid().description, txid)
                try client.broadcast(transaction: tx)
                throw URLError(.networkConnectionLost)
            }
            XCTFail("Expected the simulated loss of the broadcast response")
        } catch URLError.networkConnectionLost {}
        await sender.close()

        let reopened = makeWallet(.regtest)
        let waiting = try await reopened.cachedSnapshot(mnemonic: senderSeed)
        XCTAssertEqual(waiting.confirmed, 0)
        XCTAssertEqual(waiting.transactions.filter { $0.preimage == txid }.map(\.bitcoinSendAction), [.retryBroadcast])
        let mempool = try await sync(recipient, mnemonic: recipientSeed) { $0.pending == amount }
        XCTAssertEqual(mempool.transactions.map(\.preimage), [txid])
        let accepted = try await reopened.broadcastSend(txid: txid, mnemonic: senderSeed) { _, _ in
            XCTFail("Esplora already has the approved transaction")
        }
        XCTAssertTrue(accepted)

        _ = try await fixture("mine", body: [:])
        let received = try await sync(recipient, mnemonic: recipientSeed) { $0.confirmed == amount }
        let change = starting.confirmed - amount - review.fee
        let settled = try await sync(reopened, mnemonic: senderSeed) { $0.confirmed == change }
        XCTAssertEqual(received.transactions.map(\.preimage), [txid])
        let outgoing = settled.transactions.filter { $0.preimage == txid }
        XCTAssertEqual(outgoing.map(\.amount), [amount])
        XCTAssertEqual(outgoing.map(\.fee), [review.fee])
        XCTAssertEqual(outgoing.map(\.status), [.completed])
        XCTAssertEqual(outgoing.map(\.bitcoinSendAction), [nil])
    }

    func testRegtestExpiredDepositReleasesOnlyUnspentInputsAfterReopen() async throws {
        guard (try? await fixture("health")["bitcoin_wallet"] as? Bool) == true else {
            throw XCTSkip("Start CI/run-quote-recovery-regtest.sh --with-esplora")
        }
        let seed = try Cdk.generateMnemonic()
        var wallet = makeWallet(.regtest)
        let from = try await wallet.receiveAddress(mnemonic: seed, new: false)
        let to = try await makeWallet(.regtest).receiveAddress(mnemonic: mnemonic, new: false)
        _ = try await fixture("fund", body: ["address": from])
        _ = try await fixture("mine", body: [:])
        _ = try await sync(wallet, mnemonic: seed) { $0.confirmed == 21_000 }

        for broadcast in [false, true] {
            let review = try await wallet.prepareSend(mnemonic: seed, address: to, amount: 2_000, feeRate: 2)
            let expiry = UInt64(Date.now.timeIntervalSince1970) + 4
            let deposit = BitcoinWallet.MintDeposit(mintURL: "https://mint.example", quoteID: UUID().uuidString, expiry: expiry)
            let txid = try await wallet.approveSend(review, mnemonic: seed, deposit: deposit)
            let early = try await wallet.releaseExpiredDeposit(txid: txid, mnemonic: seed)
            XCTAssertNil(early)
            if broadcast {
                _ = try await wallet.broadcastSend(txid: txid, mnemonic: seed)
            }
            await wallet.close()
            while !deposit.isExpired { try await Task.sleep(for: .milliseconds(100)) }
            wallet = makeWallet(.regtest)
            let pending = try await wallet.cachedSnapshot(mnemonic: seed)
            XCTAssertEqual(pending.confirmed, 0)
            XCTAssertEqual(pending.transactions.first { $0.preimage == txid }?.bitcoinSendAction, .releaseDeposit)
            if !broadcast {
                let offline = BitcoinWallet(chain: .regtest, server: "http://127.0.0.1:1", directory: directory)
                do {
                    _ = try await offline.releaseExpiredDeposit(txid: txid, mnemonic: seed)
                    XCTFail("Expected an offline check to fail")
                } catch {
                    let held = try await offline.cachedSnapshot(mnemonic: seed)
                    XCTAssertEqual(held.confirmed, 0)
                }
                await offline.close()
            }
            let released = try await wallet.releaseExpiredDeposit(txid: txid, mnemonic: seed)
            XCTAssertEqual(released?.confirmed, broadcast ? nil : 21_000)
            await wallet.close()
            wallet = makeWallet(.regtest)
            let restored = try await wallet.cachedSnapshot(mnemonic: seed)
            XCTAssertEqual(restored.confirmed, broadcast ? 0 : 21_000)
            XCTAssertEqual(restored.transactions.contains { $0.preimage == txid }, broadcast)
        }
        await wallet.close()
    }

    @MainActor
    func testRegtestReceiveConfirmsAndPersists() async throws {
        let wallet = makeWallet(.regtest)
        let mnemonic = try Cdk.generateMnemonic()
        guard (try? await fixture("health")["bitcoin_wallet"] as? Bool) == true else {
            throw XCTSkip("Start CI/run-quote-recovery-regtest.sh --with-esplora")
        }

        let address = try await wallet.receiveAddress(mnemonic: mnemonic, new: false)
        let funding = try await fixture("fund", body: ["address": address])
        let txid = try XCTUnwrap(funding["txid"] as? String)
        let amount: UInt64 = 21_000
        let manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
        manager.mnemonic = mnemonic
        manager.isRuntimeReady = true
        manager.bitcoinPreferences.enabled = true
        manager.bitcoinWallet = wallet
        manager.startPendingQuoteForegroundPolling()
        defer { manager.stopPendingQuoteForegroundPolling() }
        let deadline = ContinuousClock.now.advanced(by: .seconds(25))
        while manager.bitcoinSnapshot?.pending != amount && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(250))
        }
        let pending = try XCTUnwrap(manager.bitcoinSnapshot)
        XCTAssertEqual(pending.pending, amount)
        XCTAssertEqual(pending.confirmed, 0)
        XCTAssertEqual(pending.transactions.map(\.status), [.pending])
        XCTAssertEqual(pending.transactions.first?.preimage, txid)
        XCTAssertNil(pending.transactions.first?.blockExplorerURL(proof: txid))

        _ = try await fixture("mine", body: [:])
        let confirmed = try await sync(wallet, mnemonic: mnemonic) { $0.confirmed == amount }
        XCTAssertEqual(confirmed.pending, 0)
        XCTAssertEqual(confirmed.transactions.map(\.id), pending.transactions.map(\.id))
        XCTAssertEqual(confirmed.transactions.map(\.status), [.completed])
        await wallet.close()

        let reopened = makeWallet(.regtest)
        let cached = try await reopened.cachedSnapshot(mnemonic: mnemonic)
        XCTAssertEqual(cached.confirmed, amount)
        XCTAssertEqual(cached.transactions.map(\.id), confirmed.transactions.map(\.id))
        await reopened.close()
    }

    private func makeWallet(_ chain: BitcoinWallet.Chain) -> BitcoinWallet {
        BitcoinWallet(chain: chain, server: "http://127.0.0.1:3002", directory: directory)
    }

    private func fixture(_ path: String, body: [String: String]? = nil) async throws -> [String: Any] {
        let url = try XCTUnwrap(URL(string: "http://127.0.0.1:3340/\(path)"))
        var request = URLRequest(url: url, timeoutInterval: 3)
        if let body {
            request.httpMethod = "POST"
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let (data, response) = try await URLSession.shared.data(for: request)
        let http = try XCTUnwrap(response as? HTTPURLResponse)
        guard http.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    private func sync(
        _ wallet: BitcoinWallet,
        mnemonic: String,
        until done: (BitcoinWallet.Snapshot) -> Bool
    ) async throws -> BitcoinWallet.Snapshot {
        let deadline = ContinuousClock.now.advanced(by: .seconds(20))
        repeat {
            let snapshot = try await wallet.refresh(mnemonic: mnemonic)
            if done(snapshot) { return snapshot }
            try await Task.sleep(for: .milliseconds(250))
        } while ContinuousClock.now < deadline
        throw URLError(.timedOut)
    }
}
