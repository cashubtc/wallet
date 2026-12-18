import CryptoKit
import XCTest
@testable import CashuWallet

final class BitchatDefaultNamesTests: XCTestCase {

    func testWordListsHold64DistinctTitleCaseWordsEach() {
        for words in [BitchatDefaultNames.adjectives, BitchatDefaultNames.nouns] {
            XCTAssertEqual(words.count, 64)
            XCTAssertEqual(Set(words).count, 64)
            for word in words {
                XCTAssertNotNil(word.range(of: "^[A-Z][a-z]+$", options: .regularExpression), "'\(word)' must be one plain word")
            }
        }
    }

    func testFirstTwoDigestBytesPickTheWords() {
        // Fixed key pinning the exact derivation shared between iOS and Android.
        let key = Data((0..<32).map { UInt8($0) })
        let digest = Array(SHA256.hash(data: key))
        let expected = "\(BitchatDefaultNames.adjectives[Int(digest[0] & 0x3F)]) \(BitchatDefaultNames.nouns[Int(digest[1] & 0x3F)])"
        XCTAssertEqual(BitchatDefaultNames.forNoiseKey(key), expected)
        XCTAssertEqual(BitchatDefaultNames.forNoiseKeyHex(BitchatHex.encode(key)), expected)
    }

    func testKeyKeepsItsNameAndPeerIdGivesSameName() {
        for _ in 0..<50 {
            let identity = BitchatIdentity.generateRandom()
            let again = BitchatDefaultNames.forNoiseKey(identity.noisePublicKey)
            XCTAssertEqual(identity.defaultNickname, again)
            XCTAssertEqual(identity.defaultNickname, BitchatIdentity.defaultNicknameForPeerId(identity.peerId))
            XCTAssertEqual(identity.defaultNickname, BitchatDefaultNames.forPeerId(identity.peerId.uppercased()))
        }
    }

    func testNamesAreNeverBlankEvenForMalformedPeerIds() {
        for peerId in ["", "z", "zz", "not hex at all", "abc"] {
            let name = BitchatDefaultNames.forPeerId(peerId)
            XCTAssertFalse(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            XCTAssertEqual(name.split(separator: " ").count, 2)
            XCTAssertEqual(name, BitchatDefaultNames.forPeerId(peerId))
        }
        XCTAssertNil(BitchatDefaultNames.forNoiseKeyHex("abcd"))
        XCTAssertNil(BitchatDefaultNames.forNoiseKeyHex("not hex"))
    }
}
