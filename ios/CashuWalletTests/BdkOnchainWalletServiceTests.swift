import XCTest
@testable import CashuWallet

/// BDK-backed tests: an in-memory wallet, no network.
final class BdkOnchainWalletServiceTests: XCTestCase {
    /// BIP84 test vector seed ("abandon" × 11, "about").
    private let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    private func loadedService(network: OnchainNetwork) async throws -> BdkOnchainWalletService {
        let service = BdkOnchainWalletService(storage: .inMemory)
        let isNew = try await service.load(network: network, mnemonic: mnemonic)
        XCTAssertTrue(isNew, "a fresh wallet needs a full scan")
        return service
    }

    func testBIP84VectorOnBitcoin() async throws {
        let service = try await loadedService(network: .bitcoin)
        let receive = try await service.peekAddress(.receive, index: 0)
        let change = try await service.peekAddress(.change, index: 0)
        XCTAssertEqual(receive, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
        XCTAssertEqual(change, "bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el")
    }

    func testFirstReceiveAddressIsTheVectorsFirstAddress() async throws {
        let service = try await loadedService(network: .bitcoin)
        let address = try await service.nextReceiveAddress()
        XCTAssertEqual(address, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
        let again = try await service.nextReceiveAddress()
        XCTAssertEqual(again, address, "unused: the same address until it is paid")
    }

    func testSeedPhraseWhitespaceAndCaseAreNormalized() async throws {
        let service = BdkOnchainWalletService(storage: .inMemory)
        _ = try await service.load(network: .bitcoin, mnemonic: "  ABANDON abandon abandon abandon abandon abandon\nabandon abandon abandon abandon abandon about ")
        let receive = try await service.peekAddress(.receive, index: 0)
        XCTAssertEqual(receive, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
    }

    func testTestNetworksUseCoinTypeOne() async throws {
        let service = try await loadedService(network: .signet)
        let receive = try await service.peekAddress(.receive, index: 0)
        XCTAssertTrue(receive.hasPrefix("tb1q"), receive)
        let descriptors = try await service.publicDescriptors()
        XCTAssertTrue(descriptors.external.contains("84'/1'/0'"), "coin type 1 off mainnet")
        XCTAssertTrue(descriptors.external.contains("tpub"))
    }

    func testDescriptorExportHoldsNoPrivateKey() async throws {
        let service = try await loadedService(network: .bitcoin)
        let descriptors = try await service.publicDescriptors()
        for descriptor in [descriptors.external, descriptors.internal, descriptors.exportText] {
            XCTAssertFalse(descriptor.contains("prv"), "no xprv/tprv in a watch-only export")
            XCTAssertFalse(descriptor.lowercased().contains("abandon"))
        }
        XCTAssertTrue(descriptors.external.hasPrefix("wpkh("))
        XCTAssertTrue(descriptors.external.contains("xpub"))
        XCTAssertTrue(descriptors.external.contains("84'/0'/0'"))
        XCTAssertTrue(descriptors.external.contains("/0/*"))
        XCTAssertTrue(descriptors.internal.contains("/1/*"))
    }

    func testAnEmptyWalletHasNothingToSpend() async throws {
        let service = try await loadedService(network: .signet)
        let snapshot = try await service.snapshot()
        XCTAssertEqual(snapshot.balance, .zero)
        XCTAssertTrue(snapshot.transactions.isEmpty)
        XCTAssertFalse(snapshot.hasFundsOrHistory)
        let coins = try await service.coins()
        XCTAssertTrue(coins.isEmpty)

        let receive = try await service.peekAddress(.receive, index: 5)
        do {
            _ = try await service.previewSend(OnchainSendDraft(
                address: receive, amount: 10_000, sendMax: false, feeRateSatPerVb: 2, coins: nil
            ))
            XCTFail("an empty wallet can't pay")
        } catch let error as OnchainWalletError {
            guard case .insufficientFunds = error else { return XCTFail("\(error)") }
        }
    }

    func testAddressValidationIsPerNetwork() async throws {
        let service = BdkOnchainWalletService(storage: .inMemory)
        let mainnet = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
        var valid = await service.isValidAddress(mainnet, network: .bitcoin)
        XCTAssertTrue(valid)
        valid = await service.isValidAddress("bitcoin:\(mainnet)?amount=0.1", network: .bitcoin)
        XCTAssertTrue(valid, "BIP21 URIs are read for their address")
        valid = await service.isValidAddress(mainnet, network: .signet)
        XCTAssertFalse(valid)
        valid = await service.isValidAddress("bc1qnotanaddress", network: .bitcoin)
        XCTAssertFalse(valid)
    }

    func testWrongNetworkAddressIsRefusedPlainly() async throws {
        let service = try await loadedService(network: .signet)
        do {
            _ = try await service.previewSend(OnchainSendDraft(
                address: "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu",
                amount: 1_000, sendMax: false, feeRateSatPerVb: 1, coins: nil
            ))
            XCTFail("a mainnet address on signet")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .wrongNetwork)
        }
    }

    func testNothingWorksBeforeLoadAndAfterUnload() async throws {
        let service = BdkOnchainWalletService(storage: .inMemory)
        do {
            _ = try await service.snapshot()
            XCTFail("not loaded")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .notLoaded)
        }
        _ = try await service.load(network: .bitcoin, mnemonic: mnemonic)
        await service.unload()
        do {
            _ = try await service.nextReceiveAddress()
            XCTFail("unloaded")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .notLoaded)
        }
    }

    func testSyncWithoutAServerSaysSo() async throws {
        let service = try await loadedService(network: .regtest)
        do {
            _ = try await service.sync(fullScan: true)
            XCTFail("no server configured")
        } catch let error as OnchainWalletError {
            XCTAssertEqual(error, .noServer)
        }
    }
}

/// Against mutinynet over the network. Opt-in: run with
/// `TEST_RUNNER_ONCHAIN_NETWORK_TESTS=1 xcodebuild test …`.
final class BdkOnchainWalletServiceNetworkTests: XCTestCase {
    func testFullScanFeesAndConnectionOnMutinynet() async throws {
        try XCTSkipUnless(
            ProcessInfo.processInfo.environment["ONCHAIN_NETWORK_TESTS"] == "1",
            "network test; set ONCHAIN_NETWORK_TESTS=1 to run"
        )
        let server = OnchainChainServer.esplora("https://mutinynet.com/api")
        let service = BdkOnchainWalletService(storage: .inMemory)
        _ = try await service.load(
            network: .signet,
            mnemonic: "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        )
        await service.setServer(server)

        let height = try await service.testConnection(server)
        XCTAssertGreaterThan(height, 0)

        let outcome = try await service.sync(fullScan: true)
        XCTAssertTrue(outcome.wasFullScan)
        XCTAssertNotNil(outcome.snapshot.tipHeight)
        let incremental = try await service.sync(fullScan: false)
        XCTAssertFalse(incremental.wasFullScan)

        let table = try await service.feeEstimates()
        XCTAssertNotNil(OnchainFeeEstimates.from(targets: table))
    }
}

/// Only the BDK adapter may import BDK (docs/product/onchain-wallet.md §3).
final class OnchainBdkImportGuardTests: XCTestCase {
    func testOnlyTheBdkAdapterImportsBitcoinDevKit() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()   // CashuWalletTests
            .deletingLastPathComponent()   // ios
            .appendingPathComponent("CashuWallet")
            .resolvingSymlinksInPath()
        try XCTSkipUnless(
            FileManager.default.fileExists(atPath: root.path),
            "Source tree not readable from the test host — source-scanning guards skipped"
        )
        let walker = try XCTUnwrap(FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil))
        let pattern = try NSRegularExpression(pattern: #"(?m)^\s*(@testable\s+)?import\s+(class\s+|struct\s+|enum\s+|func\s+)?BitcoinDevKit\b"#)

        var importers: [String] = []
        for case let url as URL in walker where url.pathExtension == "swift" {
            let text = try String(contentsOf: url, encoding: .utf8)
            guard pattern.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil else { continue }
            importers.append(url.resolvingSymlinksInPath().path.replacingOccurrences(of: root.path + "/", with: ""))
        }

        let offenders = importers.filter { path in
            !(path.hasPrefix("Core/Rails/Onchain/") && (path as NSString).lastPathComponent.hasPrefix("Bdk"))
        }
        XCTAssertTrue(offenders.isEmpty, "Only Core/Rails/Onchain/Bdk* may import BitcoinDevKit. Offenders: \(offenders.sorted())")
        XCTAssertEqual(importers, ["Core/Rails/Onchain/BdkOnchainWalletService.swift"])
    }
}
