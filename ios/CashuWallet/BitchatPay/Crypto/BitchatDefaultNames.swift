import CryptoKit
import Foundation

/// The name a phone goes by nearby until its owner picks one: two plain words,
/// an adjective and an animal or a thing from nature ("Quiet Otter").
///
/// Derivation (must match on every platform, so the same key gets the same name
/// on iOS and Android):
///
/// 1. `digest = SHA-256(noiseStaticPublicKey)` over the 32 raw key bytes.
/// 2. `adjective = adjectives[Int(digest[0] & 0x3F)]`
/// 3. `noun = nouns[Int(digest[1] & 0x3F)]`
/// 4. The name is `"\(adjective) \(noun)"`, both words in title case.
///
/// The lists are part of the contract: 64 entries each, order fixed. Append
/// nothing and reorder nothing without changing every platform at once.
enum BitchatDefaultNames {
    /// 64 neutral, easy-to-say adjectives. Index = `digest[0] & 0x3F`.
    static let adjectives: [String] = [
        "Amber", "Bold", "Brave", "Bright", "Calm", "Clever", "Cosmic", "Cozy",
        "Crisp", "Curious", "Daring", "Dapper", "Eager", "Early", "Fair", "Fancy",
        "Fresh", "Friendly", "Gentle", "Glad", "Golden", "Grand", "Happy", "Hardy",
        "Honest", "Humble", "Jolly", "Keen", "Kind", "Lively", "Lucky", "Merry",
        "Mellow", "Mighty", "Misty", "Modest", "Neat", "Nimble", "Noble", "Patient",
        "Polite", "Proud", "Quick", "Quiet", "Rapid", "Ready", "Rustic", "Shiny",
        "Silver", "Smart", "Snowy", "Steady", "Sunny", "Swift", "Tidy", "Tiny",
        "Velvet", "Warm", "Wise", "Witty", "Zesty", "Breezy", "Cheerful", "Sleepy",
    ]

    /// 64 animals and things from nature. Index = `digest[1] & 0x3F`.
    static let nouns: [String] = [
        "Otter", "Badger", "Beaver", "Bison", "Crane", "Dolphin", "Eagle", "Falcon",
        "Finch", "Fox", "Gecko", "Heron", "Koala", "Lark", "Lemur", "Lion",
        "Llama", "Lynx", "Marten", "Moose", "Newt", "Owl", "Panda", "Parrot",
        "Pelican", "Penguin", "Puffin", "Quail", "Rabbit", "Raven", "Robin", "Salmon",
        "Seal", "Sparrow", "Swan", "Tiger", "Toucan", "Turtle", "Walrus", "Whale",
        "Wombat", "Wren", "Yak", "Zebra", "Acorn", "Aspen", "Birch", "Brook",
        "Cedar", "Clover", "Comet", "Coral", "Fern", "Harbor", "Maple", "Meadow",
        "Pebble", "River", "Willow", "Canyon", "Lagoon", "Glacier", "Orchid", "Hedgehog",
    ]

    private static let indexMask: UInt8 = 0x3F

    /// The default name for a 32-byte Noise static public key.
    static func forNoiseKey(_ noiseStaticPublicKey: Data) -> String {
        let digest = Array(SHA256.hash(data: noiseStaticPublicKey))
        return nameFor(first: digest[0], second: digest[1])
    }

    /// `forNoiseKey` for a hex-encoded key; nil when it isn't 32 bytes of hex.
    static func forNoiseKeyHex(_ noiseStaticPublicKeyHex: String) -> String? {
        guard let decoded = BitchatHex.decode(noiseStaticPublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines)),
              decoded.count == 32
        else {
            return nil
        }
        return forNoiseKey(decoded)
    }

    /// The same name from a peer ID (`hex(SHA-256(key)[0..<8])`). A peer ID too
    /// short or not hex still gets a stable name, from a hash of its text, so
    /// the result is never blank.
    static func forPeerId(_ peerId: String) -> String {
        let trimmed = peerId.trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = String(trimmed.prefix(4))
        if prefix.count == 4, let bytes = BitchatHex.decode(prefix), bytes.count == 2 {
            return nameFor(first: bytes[0], second: bytes[1])
        }
        let digest = Array(SHA256.hash(data: Data(peerId.utf8)))
        return nameFor(first: digest[0], second: digest[1])
    }

    private static func nameFor(first: UInt8, second: UInt8) -> String {
        "\(adjectives[Int(first & indexMask)]) \(nouns[Int(second & indexMask)])"
    }
}
