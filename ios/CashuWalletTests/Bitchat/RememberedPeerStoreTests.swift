import XCTest
@testable import CashuWallet

final class RememberedPeerStoreTests: XCTestCase {

    func testTrustStatesRememberRenameForgetAndImpersonation() {
        let persistence = InMemoryRememberedPeerPersistence()
        let store = RememberedPeerStore(persistence: persistence)

        let alice = BitchatIdentity.generateRandom()
        let imposter = BitchatIdentity.generateRandom()

        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: alice.noisePublicKeyHex, advertisedNickname: "Alice"),
            .new
        )

        let saved = store.remember(
            noisePublicKeyHex: alice.noisePublicKeyHex,
            signingPublicKeyHex: alice.signingPublicKeyHex,
            label: "Coffee Shop",
            lastSeenNickname: "Alice",
            markPaidNow: true
        )
        XCTAssertEqual(saved.savedLabel, "Coffee Shop")
        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: alice.noisePublicKeyHex, advertisedNickname: "Alice"),
            .remembered(saved)
        )

        // Impersonation: another key advertising either the saved label OR lastSeenNickname is flagged
        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: imposter.noisePublicKeyHex, advertisedNickname: "coffee shop"),
            .possibleImpersonation(conflictingLabel: "Coffee Shop")
        )
        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: imposter.noisePublicKeyHex, advertisedNickname: "ALICE"),
            .possibleImpersonation(conflictingLabel: "Coffee Shop")
        )

        // Even another key whose own generated default name matches a saved contact must be flagged
        let collisionPeer = BitchatIdentity.generateRandom()
        store.remember(
            noisePublicKeyHex: alice.noisePublicKeyHex,
            signingPublicKeyHex: alice.signingPublicKeyHex,
            label: collisionPeer.defaultNickname,
            lastSeenNickname: collisionPeer.defaultNickname
        )
        XCTAssertEqual(
            store.evaluateTrust(
                noisePublicKeyHex: collisionPeer.noisePublicKeyHex,
                advertisedNickname: collisionPeer.defaultNickname
            ),
            .possibleImpersonation(conflictingLabel: collisionPeer.defaultNickname)
        )

        // Persistence round-trip
        let reloaded = RememberedPeerStore(persistence: persistence)
        XCTAssertEqual(reloaded.currentPeers.count, 1)
        reloaded.rename(noisePublicKeyHex: alice.noisePublicKeyHex, newLabel: "Bakery")
        XCTAssertEqual(reloaded.findByNoiseKey(alice.noisePublicKeyHex)?.savedLabel, "Bakery")

        reloaded.forget(noisePublicKeyHex: alice.noisePublicKeyHex)
        XCTAssertTrue(reloaded.currentPeers.isEmpty)
    }

    func testForgetOthersSharingNameKeepsTheConfirmedKey() {
        let store = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let oldCafe = BitchatIdentity.generateRandom()
        let renamedCafe = BitchatIdentity.generateRandom()
        let bakery = BitchatIdentity.generateRandom()
        let newCafe = BitchatIdentity.generateRandom()

        store.remember(noisePublicKeyHex: oldCafe.noisePublicKeyHex, signingPublicKeyHex: oldCafe.signingPublicKeyHex,
                       label: "Cafe", lastSeenNickname: "Cafe")
        // Saved under another label, but last seen as "cafe".
        store.remember(noisePublicKeyHex: renamedCafe.noisePublicKeyHex, signingPublicKeyHex: renamedCafe.signingPublicKeyHex,
                       label: "Corner", lastSeenNickname: " cafe ")
        store.remember(noisePublicKeyHex: bakery.noisePublicKeyHex, signingPublicKeyHex: bakery.signingPublicKeyHex,
                       label: "Bakery", lastSeenNickname: "Bakery")
        store.remember(noisePublicKeyHex: newCafe.noisePublicKeyHex, signingPublicKeyHex: newCafe.signingPublicKeyHex,
                       label: "Cafe", lastSeenNickname: "Cafe")

        XCTAssertEqual(store.forgetOthers(sharingName: "CAFE", exceptNoisePublicKeyHex: newCafe.noisePublicKeyHex.uppercased()), 2)
        XCTAssertNil(store.findByNoiseKey(oldCafe.noisePublicKeyHex))
        XCTAssertNil(store.findByNoiseKey(renamedCafe.noisePublicKeyHex))
        XCTAssertNotNil(store.findByNoiseKey(bakery.noisePublicKeyHex))
        XCTAssertNotNil(store.findByNoiseKey(newCafe.noisePublicKeyHex))
        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: newCafe.noisePublicKeyHex, advertisedNickname: "Cafe"),
            .remembered(store.findByNoiseKey(newCafe.noisePublicKeyHex)!)
        )
        XCTAssertEqual(store.forgetOthers(sharingName: "   ", exceptNoisePublicKeyHex: newCafe.noisePublicKeyHex), 0)
        XCTAssertEqual(store.forgetOthers(sharingName: "Cafe", exceptNoisePublicKeyHex: newCafe.noisePublicKeyHex), 0)
        XCTAssertEqual(store.currentPeers.count, 2)
    }

    func testRememberedPeerRejectsMismatchedSigningKey() {
        let store = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let alice = BitchatIdentity.generateRandom()
        let other = BitchatIdentity.generateRandom()
        let saved = store.remember(
            noisePublicKeyHex: alice.noisePublicKeyHex,
            signingPublicKeyHex: alice.signingPublicKeyHex,
            label: "Coffee Shop",
            lastSeenNickname: "Alice"
        )

        XCTAssertEqual(
            store.evaluateTrust(
                noisePublicKeyHex: alice.noisePublicKeyHex,
                advertisedNickname: "Alice",
                signingPublicKeyHex: alice.signingPublicKeyHex
            ),
            .remembered(saved)
        )
        XCTAssertEqual(
            store.evaluateTrust(
                noisePublicKeyHex: alice.noisePublicKeyHex,
                advertisedNickname: "Alice",
                signingPublicKeyHex: other.signingPublicKeyHex
            ),
            .possibleImpersonation(conflictingLabel: "Coffee Shop")
        )
    }
}
