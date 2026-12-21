import XCTest
@testable import CashuWallet

/// The emoji code is a cross-platform contract (docs/product/nearby-pairing.md):
/// Android's `NearbyEmojiCodeTest` pins the same vectors.
final class NearbyEmojiCodeTests: XCTestCase {

    func testSpecVectorCountingBytes() {
        let hash = Data((0..<32).map { UInt8($0) })
        XCTAssertEqual(NearbyEmojiCode.indexes(for: hash), [0x90, 0x44, 0x7C, 0x70])
        let code = NearbyEmojiCode.emojis(for: hash)
        XCTAssertEqual(code.map(\.glyph), ["🎾", "🍍", "⛄", "🍺"])
        XCTAssertEqual(code.map(\.label), ["Tennis", "Pineapple", "Snowman", "Beer"])
    }

    func testSpecVectorAllOnes() {
        let hash = Data(repeating: 0xFF, count: 32)
        XCTAssertEqual(NearbyEmojiCode.indexes(for: hash), [0x14, 0x97, 0x67, 0x00])
        let code = NearbyEmojiCode.emojis(for: hash)
        XCTAssertEqual(code.map(\.glyph), ["🦉", "🎿", "🍪", "🐶"])
        XCTAssertEqual(code.map(\.label), ["Owl", "Ski", "Cookie", "Dog"])
    }

    func testListHas256DistinctGlyphsAndLabels() {
        let emojis = NearbyEmojiCode.emojis
        XCTAssertEqual(emojis.count, 256)
        XCTAssertEqual(Set(emojis.map(\.glyph)).count, 256, "glyphs repeat")
        XCTAssertEqual(Set(emojis.map(\.label)).count, 256, "labels repeat")
        XCTAssertEqual(Set(emojis.map { $0.label.lowercased() }).count, 256, "labels repeat ignoring case")
    }

    func testEveryEntryIsOneCodePointWithEmojiPresentation() {
        for (index, emoji) in NearbyEmojiCode.emojis.enumerated() {
            let scalars = Array(emoji.glyph.unicodeScalars)
            XCTAssertEqual(scalars.count, 1, "entry \(index) is not a single code point")
            XCTAssertTrue(scalars.first?.properties.isEmojiPresentation == true, "entry \(index) lacks emoji presentation")
            XCTAssertFalse(emoji.label.trimmingCharacters(in: .whitespaces).isEmpty, "entry \(index) has no label")
        }
    }

    func testIndexesAreFourBytesInRangeForAnyHash() {
        for seed in 0..<64 {
            let hash = Data((0..<32).map { UInt8(truncatingIfNeeded: $0 &* 7 &+ seed) })
            let indexes = NearbyEmojiCode.indexes(for: hash)
            XCTAssertEqual(indexes.count, 4)
            XCTAssertTrue(indexes.allSatisfy { (0..<256).contains($0) })
        }
    }

    func testCommitRevealV2VectorMatchesAndroid() {
        let hash = Data((0..<32).map { UInt8($0) })
        let payerNonce = Data(repeating: 0x11, count: 32)
        let receiverNonce = Data(repeating: 0x22, count: 32)
        let commit = NearbyEmojiCode.commitment(
            handshakeHash: hash,
            requestId: "req-1",
            receiverNonce: receiverNonce
        )
        XCTAssertEqual(
            BitchatHex.encode(commit),
            "0b995219fa519c8447d58ae5c2f03eeb96983c190a32758b72c2b135765af30a"
        )
        XCTAssertTrue(
            NearbyEmojiCode.verifyCommitment(
                commit,
                handshakeHash: hash,
                requestId: "req-1",
                receiverNonce: receiverNonce
            )
        )
        XCTAssertFalse(
            NearbyEmojiCode.verifyCommitment(
                commit,
                handshakeHash: hash,
                requestId: "req-2",
                receiverNonce: receiverNonce
            )
        )
        XCTAssertFalse(
            NearbyEmojiCode.verifyCommitment(
                commit,
                handshakeHash: hash,
                requestId: "req-1",
                receiverNonce: payerNonce
            )
        )

        let indexes = NearbyEmojiCode.indexes(
            for: hash,
            requestId: "req-1",
            payerNonce: payerNonce,
            receiverNonce: receiverNonce
        )
        XCTAssertEqual(indexes, [0xA0, 0xC4, 0x0F, 0x87])
        let emojis = NearbyEmojiCode.emojis(
            for: hash,
            requestId: "req-1",
            payerNonce: payerNonce,
            receiverNonce: receiverNonce
        )
        XCTAssertEqual(emojis.map(\.glyph), ["🎺", "📮", "🐔", "🌋"])
        XCTAssertEqual(emojis.map(\.label), ["Trumpet", "Mailbox", "Chicken", "Volcano"])
    }
}
