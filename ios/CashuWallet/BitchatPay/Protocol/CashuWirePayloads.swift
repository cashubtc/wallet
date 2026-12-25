import Foundation

/// Payload type prefixes carried inside `NOISE_ENCRYPTED (0x11)`.
///
/// Values `0x01...0x20` are reserved by bitchat chat/media/verification.
/// Values `0x30...0x34` are dedicated Cashu payment payloads.
enum BitchatNoisePayloadType: UInt8, CaseIterable, Sendable {
    /// Authenticated peer state carrying the peer's Ed25519 signing key (wire-compatible with bitchat 0x21).
    case peerState = 0x21
    case cashuPaymentOffer = 0x30
    case cashuPaymentToken = 0x31
    case cashuPaymentReceipt = 0x32
    case cashuPaymentSelect = 0x33
    case cashuPaymentVerify = 0x34
}

/// Authenticated peer state carried inside `BitchatNoisePayloadType.peerState (0x21)`.
///
/// Wire format (matches Android `AuthenticatedPeerStatePayload`):
/// `[version=0x01][0x01][len=1..8][minimal LE capabilities][0x02][len=32][Ed25519 public key]`
struct AuthenticatedPeerStatePayload: Equatable, Sendable {
    let signingPublicKey: Data
    var capabilities: Data = Data([0x00])

    private static let version: UInt8 = 0x01
    private static let tlvCapabilities: UInt8 = 0x01
    private static let tlvSigningPublicKey: UInt8 = 0x02
    private static let signingKeySize = 32

    func encode() -> Data? {
        guard signingPublicKey.count == Self.signingKeySize,
              (1...8).contains(capabilities.count)
        else { return nil }
        var out = Data(capacity: 1 + 2 + capabilities.count + 2 + Self.signingKeySize)
        out.append(Self.version)
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvCapabilities, value: capabilities)
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvSigningPublicKey, value: signingPublicKey)
        return out
    }

    static func decode(_ data: Data) -> AuthenticatedPeerStatePayload? {
        let bytes = Array(data)
        guard !bytes.isEmpty, bytes[0] == Self.version else { return nil }
        var pos = 1
        var capabilities: Data?
        var signingKey: Data?
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
            pos = next
            switch type {
            case tlvCapabilities:
                guard capabilities == nil, (1...8).contains(v.count) else { return nil }
                capabilities = v
            case tlvSigningPublicKey:
                guard signingKey == nil, v.count == Self.signingKeySize else { return nil }
                signingKey = v
            default:
                break
            }
        }
        guard let capabilities, let signingKey else { return nil }
        return AuthenticatedPeerStatePayload(signingPublicKey: signingKey, capabilities: capabilities)
    }
}

/// Wire envelope inside `NOISE_ENCRYPTED`: `[type_byte][body]`.
struct BitchatNoisePayload: Equatable, Sendable {
    let type: BitchatNoisePayloadType
    let body: Data

    func encode() -> Data {
        var out = Data(capacity: 1 + body.count)
        out.append(type.rawValue)
        out.append(body)
        return out
    }

    static func decode(_ raw: Data) -> BitchatNoisePayload? {
        guard let first = raw.first,
              let type = BitchatNoisePayloadType(rawValue: first)
        else {
            return nil
        }
        return BitchatNoisePayload(type: type, body: Data(raw.dropFirst()))
    }
}

/// Broadcast payload for `BitchatMessageType.cashuPaymentRequest (0x30)`.
struct CashuPaymentRequestBroadcast: Equatable, Sendable {
    let requestId: String
    let encodedRequest: String
    var expiresAtEpochSec: Int64? = nil

    private static let tlvRequestId: UInt8 = 0x01
    private static let tlvCreq: UInt8 = 0x02
    private static let tlvExpiresAt: UInt8 = 0x03

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        let reqBytes = Data(encodedRequest.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255,
              !reqBytes.isEmpty, reqBytes.count <= 65_535
        else {
            return nil
        }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        BitchatTlvCodec.writeTlv2(&out, type: Self.tlvCreq, value: reqBytes)
        if let exp = expiresAtEpochSec {
            BitchatTlvCodec.writeTlv1(&out, type: Self.tlvExpiresAt, value: BitchatTlvCodec.int64ToBytes(exp))
        }
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentRequestBroadcast? {
        let bytes = Array(data)
        var requestId: String?
        var creq: String?
        var expiresAt: Int64?
        var pos = 0
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            switch type {
            case tlvRequestId:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
                requestId = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvCreq:
                guard let (v, next) = BitchatTlvCodec.readTlv2(bytes, offset: pos) else { return nil }
                creq = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvExpiresAt:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos), v.count == 8 else { return nil }
                expiresAt = BitchatTlvCodec.bytesToInt64(v)
                pos = next
            default:
                return nil
            }
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let creq, !creq.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else {
            return nil
        }
        return CashuPaymentRequestBroadcast(requestId: requestId, encodedRequest: creq, expiresAtEpochSec: expiresAt)
    }
}

/// Broadcast payload for `BitchatMessageType.cashuPaymentCancel (0x31)`.
struct CashuPaymentCancelBroadcast: Equatable, Sendable {
    let requestId: String
    private static let tlvRequestId: UInt8 = 0x01

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255 else { return nil }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentCancelBroadcast? {
        let bytes = Array(data)
        var requestId: String?
        var pos = 0
        while pos < bytes.count {
            guard bytes[pos] == tlvRequestId else { return nil }
            pos += 1
            guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
            requestId = String(decoding: v, as: UTF8.self)
            pos = next
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return nil
        }
        return CashuPaymentCancelBroadcast(requestId: requestId)
    }
}

/// Noise payload `CASHU_PAYMENT_SELECT (0x33)` — sent by sender right after Noise XX completes
/// to ask the receiver to confirm the selected payment request over the authenticated channel,
/// optionally carrying the payer's 32-byte SAS commitment for the emoji check.
struct CashuPaymentSelectPayload: Equatable, Sendable {
    let requestId: String
    var sasCommit: Data? = nil

    private static let tlvRequestId: UInt8 = 0x01
    private static let tlvSasCommit: UInt8 = 0x02
    private static let sasCommitSize = 32

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255 else { return nil }
        if let sasCommit, sasCommit.count != Self.sasCommitSize {
            return nil
        }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        if let sasCommit {
            BitchatTlvCodec.writeTlv1(&out, type: Self.tlvSasCommit, value: sasCommit)
        }
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentSelectPayload? {
        let bytes = Array(data)
        var requestId: String?
        var sasCommit: Data?
        var pos = 0
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            switch type {
            case tlvRequestId:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
                requestId = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvSasCommit:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos),
                      sasCommit == nil,
                      v.count == Self.sasCommitSize
                else { return nil }
                sasCommit = v
                pos = next
            default:
                return nil
            }
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return nil
        }
        return CashuPaymentSelectPayload(requestId: requestId, sasCommit: sasCommit)
    }
}

/// Noise payload `CASHU_PAYMENT_OFFER (0x30)` — receiver's Noise-authenticated confirmation
/// of the active `creqA...`, optionally carrying a fresh 32-byte receiver nonce for the emoji check.
struct CashuPaymentOfferPayload: Equatable, Sendable {
    let requestId: String
    let encodedRequest: String
    var receiverNonce: Data? = nil

    private static let tlvRequestId: UInt8 = 0x01
    private static let tlvCreq: UInt8 = 0x02
    private static let tlvReceiverNonce: UInt8 = 0x03
    private static let receiverNonceSize = 32

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        let reqBytes = Data(encodedRequest.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255,
              !reqBytes.isEmpty, reqBytes.count <= 65_535
        else {
            return nil
        }
        if let receiverNonce, receiverNonce.count != Self.receiverNonceSize {
            return nil
        }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        BitchatTlvCodec.writeTlv2(&out, type: Self.tlvCreq, value: reqBytes)
        if let receiverNonce {
            BitchatTlvCodec.writeTlv1(&out, type: Self.tlvReceiverNonce, value: receiverNonce)
        }
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentOfferPayload? {
        let bytes = Array(data)
        var requestId: String?
        var creq: String?
        var receiverNonce: Data?
        var pos = 0
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            switch type {
            case tlvRequestId:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
                requestId = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvCreq:
                guard let (v, next) = BitchatTlvCodec.readTlv2(bytes, offset: pos) else { return nil }
                creq = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvReceiverNonce:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos),
                      receiverNonce == nil,
                      v.count == Self.receiverNonceSize
                else { return nil }
                receiverNonce = v
                pos = next
            default:
                return nil
            }
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let creq, !creq.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else {
            return nil
        }
        return CashuPaymentOfferPayload(requestId: requestId, encodedRequest: creq, receiverNonce: receiverNonce)
    }
}

/// Noise payload `CASHU_PAYMENT_TOKEN (0x31)` — sender's ecash token bound to `requestId`.
struct CashuPaymentTokenPayload: Equatable, Sendable {
    let requestId: String
    let token: String

    private static let tlvRequestId: UInt8 = 0x01
    private static let tlvToken: UInt8 = 0x02

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        let tokBytes = Data(token.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255,
              !tokBytes.isEmpty, tokBytes.count <= 65_535
        else {
            return nil
        }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        BitchatTlvCodec.writeTlv2(&out, type: Self.tlvToken, value: tokBytes)
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentTokenPayload? {
        let bytes = Array(data)
        var requestId: String?
        var token: String?
        var pos = 0
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            switch type {
            case tlvRequestId:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
                requestId = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvToken:
                guard let (v, next) = BitchatTlvCodec.readTlv2(bytes, offset: pos) else { return nil }
                token = String(decoding: v, as: UTF8.self)
                pos = next
            default:
                return nil
            }
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let token, !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else {
            return nil
        }
        return CashuPaymentTokenPayload(requestId: requestId, token: token)
    }
}

/// Where the emoji check (docs/product/nearby-pairing.md) stands. Only the
/// code and (for STARTED) a 32-byte payer nonce travel.
enum PaymentVerifyStatus: UInt8, CaseIterable, Sendable {
    /// Payer → receiver: the payer is showing the emojis and reveals its committed 32-byte nonce.
    case started = 0x01
    /// Payer → receiver: the payer confirmed the emojis match.
    case matched = 0x02
    /// Either way: someone said the emojis don't match. Nothing will be sent.
    case stopped = 0x03
}

/// Noise payload `CASHU_PAYMENT_VERIFY (0x34)`:
/// `[0x01][len][requestId UTF-8][0x02][0x01][status]([0x03][0x20][nonce])?`.
/// Unknown TLVs and unknown statuses make the whole payload invalid.
struct CashuPaymentVerifyPayload: Equatable, Sendable {
    let requestId: String
    let status: PaymentVerifyStatus
    var nonce: Data? = nil

    private static let tlvRequestId: UInt8 = 0x01
    private static let tlvStatus: UInt8 = 0x02
    private static let tlvNonce: UInt8 = 0x03
    private static let nonceSize = 32

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255 else { return nil }
        if let nonce {
            guard nonce.count == Self.nonceSize,
                  status == .started
            else { return nil }
        }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvStatus, value: Data([status.rawValue]))
        if let nonce {
            BitchatTlvCodec.writeTlv1(&out, type: Self.tlvNonce, value: nonce)
        }
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentVerifyPayload? {
        let bytes = Array(data)
        var requestId: String?
        var status: PaymentVerifyStatus?
        var nonce: Data?
        var pos = 0
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            switch type {
            case tlvRequestId:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
                requestId = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvStatus:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos),
                      v.count == 1,
                      let parsed = PaymentVerifyStatus(rawValue: v[0])
                else { return nil }
                status = parsed
                pos = next
            case tlvNonce:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos),
                      nonce == nil,
                      v.count == Self.nonceSize
                else { return nil }
                nonce = v
                pos = next
            default:
                return nil
            }
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let status
        else {
            return nil
        }
        if nonce != nil && status != .started {
            return nil
        }
        return CashuPaymentVerifyPayload(requestId: requestId, status: status, nonce: nonce)
    }
}

enum PaymentReceiptStatus: UInt8, CaseIterable, Sendable {
    case accepted = 0x01
    case rejected = 0x02
}

/// Why a receiver rejected a payment. Only the code travels: each device renders
/// its own words, so a peer can never put text on the other person's screen.
/// Unknown codes from newer peers read as `.unspecified`.
enum PaymentReceiptReason: UInt8, CaseIterable, Sendable {
    case unspecified = 0x00
    /// The request was closed, replaced, or is not the one being paid.
    case requestInactive = 0x01
    /// The receiver is already settling another payment.
    case receiverBusy = 0x02
    /// The payload was not a readable Cashu token.
    case invalidToken = 0x03
    /// Wrong mint, wrong unit, or less than the request asked for.
    case termsNotMet = 0x04
    /// The token was valid but the mint would not redeem it.
    case notClaimed = 0x05

    static func fromCode(_ code: UInt8) -> PaymentReceiptReason {
        PaymentReceiptReason(rawValue: code) ?? .unspecified
    }
}

/// Noise payload `CASHU_PAYMENT_RECEIPT (0x32)` — receiver's encrypted settlement result.
struct CashuPaymentReceiptPayload: Equatable, Sendable {
    let requestId: String
    let status: PaymentReceiptStatus
    var amountReceived: Int64? = nil
    var reason: PaymentReceiptReason? = nil

    private static let tlvRequestId: UInt8 = 0x01
    private static let tlvStatus: UInt8 = 0x02
    private static let tlvAmount: UInt8 = 0x03
    // 0x04 carried free text in early builds; retired so peers send codes only.
    private static let tlvReason: UInt8 = 0x05

    func encode() -> Data? {
        let idBytes = Data(requestId.utf8)
        guard !idBytes.isEmpty, idBytes.count <= 255 else { return nil }
        var out = Data()
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvRequestId, value: idBytes)
        BitchatTlvCodec.writeTlv1(&out, type: Self.tlvStatus, value: Data([status.rawValue]))
        if let amt = amountReceived {
            BitchatTlvCodec.writeTlv1(&out, type: Self.tlvAmount, value: BitchatTlvCodec.int64ToBytes(amt))
        }
        if let reason {
            BitchatTlvCodec.writeTlv1(&out, type: Self.tlvReason, value: Data([reason.rawValue]))
        }
        return out
    }

    static func decode(_ data: Data) -> CashuPaymentReceiptPayload? {
        let bytes = Array(data)
        var requestId: String?
        var status: PaymentReceiptStatus?
        var amount: Int64?
        var reason: PaymentReceiptReason?
        var pos = 0
        while pos < bytes.count {
            let type = bytes[pos]; pos += 1
            switch type {
            case tlvRequestId:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos) else { return nil }
                requestId = String(decoding: v, as: UTF8.self)
                pos = next
            case tlvStatus:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos),
                      v.count == 1,
                      let parsed = PaymentReceiptStatus(rawValue: v[0])
                else { return nil }
                status = parsed
                pos = next
            case tlvAmount:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos), v.count == 8 else { return nil }
                let parsed = BitchatTlvCodec.bytesToInt64(v)
                guard parsed > 0 else { return nil }
                amount = parsed
                pos = next
            case tlvReason:
                guard let (v, next) = BitchatTlvCodec.readTlv1(bytes, offset: pos), v.count == 1 else { return nil }
                reason = PaymentReceiptReason.fromCode(v[0])
                pos = next
            default:
                return nil
            }
        }
        guard let requestId, !requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let status
        else {
            return nil
        }
        return CashuPaymentReceiptPayload(
            requestId: requestId,
            status: status,
            amountReceived: amount,
            reason: reason
        )
    }
}

private enum BitchatTlvCodec {
    static func writeTlv1(_ out: inout Data, type: UInt8, value: Data) {
        out.append(type)
        out.append(UInt8(value.count & 0xFF))
        out.append(value)
    }

    static func writeTlv2(_ out: inout Data, type: UInt8, value: Data) {
        out.append(type)
        out.append(UInt8((value.count >> 8) & 0xFF))
        out.append(UInt8(value.count & 0xFF))
        out.append(value)
    }

    static func readTlv1(_ bytes: [UInt8], offset: Int) -> (Data, Int)? {
        guard offset < bytes.count else { return nil }
        let len = Int(bytes[offset])
        let start = offset + 1
        guard start + len <= bytes.count else { return nil }
        return (Data(bytes[start..<(start + len)]), start + len)
    }

    static func readTlv2(_ bytes: [UInt8], offset: Int) -> (Data, Int)? {
        guard offset + 2 <= bytes.count else { return nil }
        let len = (Int(bytes[offset]) << 8) | Int(bytes[offset + 1])
        let start = offset + 2
        guard start + len <= bytes.count else { return nil }
        return (Data(bytes[start..<(start + len)]), start + len)
    }

    static func int64ToBytes(_ v: Int64) -> Data {
        let u = UInt64(bitPattern: v)
        var out = Data(capacity: 8)
        for shift in stride(from: 56, through: 0, by: -8) {
            out.append(UInt8((u >> UInt64(shift)) & 0xFF))
        }
        return out
    }

    static func bytesToInt64(_ data: Data) -> Int64 {
        var r: UInt64 = 0
        for b in data.prefix(8) {
            r = (r << 8) | UInt64(b)
        }
        return Int64(bitPattern: r)
    }
}
