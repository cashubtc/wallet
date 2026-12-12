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
        let pending = try await sync(wallet, mnemonic: mnemonic) { $0.pending == amount }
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
