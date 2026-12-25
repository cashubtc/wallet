import Foundation

/// Bitchat mesh wire message types.
///
/// Values `0x01...0x29` match `bitchat` iOS and `bitchat-android` verbatim.
/// Values `0x30+` are dedicated Cashu payment extensions that existing bitchat
/// relay nodes forward transparently without surfacing chat UI artifacts.
enum BitchatMessageType: UInt8, CaseIterable, Sendable {
    case announce = 0x01
    case message = 0x02
    case leave = 0x03
    case noiseHandshake = 0x10
    case noiseEncrypted = 0x11
    case fragment = 0x20
    case requestSync = 0x21
    case fileTransfer = 0x22
    case groupMessage = 0x25
    case voiceFrame = 0x29

    /// Ed25519-signed Cashu payment request broadcast (creqA with bitchat transport).
    case cashuPaymentRequest = 0x30

    /// Ed25519-signed cancellation/withdrawal of an active Cashu payment request.
    case cashuPaymentCancel = 0x31
}

enum BitchatSpecialRecipients {
    static let broadcast = Data(repeating: 0xFF, count: 8)
}

/// Preserves the exact compressed/uncompressed payload bytes received on the wire so
/// Ed25519 signature verification and TTL-decremented relay re-encoding hash the exact
/// originator bytes (DEFLATE output varies between JVM and Apple compression encoders).
struct BitchatWirePayload: Equatable, Sendable {
    let bytes: Data
    let compressed: Bool
    let forPayload: Data
}

/// Wire-compatible bitchat mesh packet (v1 and v2).
struct BitchatPacket: Equatable, Sendable {
    var version: UInt8 = 1
    var type: UInt8
    var senderID: Data
    var recipientID: Data? = nil
    var timestamp: UInt64
    var payload: Data
    var signature: Data? = nil
    var ttl: UInt8
    var route: [Data]? = nil
    var wirePayload: BitchatWirePayload? = nil

    var senderPeerId: String {
        BitchatHex.bytesToPeerId(senderID)
    }

    var recipientPeerId: String? {
        recipientID.map(BitchatHex.bytesToPeerId)
    }

    var isBroadcast: Bool {
        guard let recipientID else { return true }
        return recipientID == BitchatSpecialRecipients.broadcast
    }

    func toBinaryData(padding: Bool = true) -> Data? {
        BitchatBinaryProtocol.encode(self, padding: padding)
    }

    /// Canonical binary representation for Ed25519 signing/verification:
    /// signature cleared and TTL fixed to 0 so intermediate relays can decrement TTL
    /// without invalidating the originator's signature.
    func toBinaryDataForSigning() -> Data? {
        var unsigned = self
        unsigned.signature = nil
        unsigned.ttl = 0
        return BitchatBinaryProtocol.encode(unsigned, padding: true)
    }

    static func == (lhs: BitchatPacket, rhs: BitchatPacket) -> Bool {
        lhs.version == rhs.version &&
            lhs.type == rhs.type &&
            lhs.senderID == rhs.senderID &&
            lhs.recipientID == rhs.recipientID &&
            lhs.timestamp == rhs.timestamp &&
            lhs.payload == rhs.payload &&
            lhs.signature == rhs.signature &&
            lhs.ttl == rhs.ttl &&
            (lhs.route ?? []) == (rhs.route ?? [])
    }
}
