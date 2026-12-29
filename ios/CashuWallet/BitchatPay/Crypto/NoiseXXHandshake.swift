import CryptoKit
import Foundation

enum NoiseXXError: Error, LocalizedError {
    case invalidState(String)
    case invalidMessageLength(Int)
    case invalidCurveKey
    case lowOrderKey
    case peerIdMismatch(expected: String, actual: String)
    case nonceExhausted
    case ciphertextTooShort
    case replayedNonce(UInt32)
    case decryptionFailed

    var errorDescription: String? {
        switch self {
        case .invalidState(let msg): return msg
        case .invalidMessageLength(let len): return "Invalid Noise XX handshake length: \(len)"
        case .invalidCurveKey: return "Invalid X25519 key."
        case .lowOrderKey: return "Low-order X25519 public key rejected."
        case .peerIdMismatch(let expected, let actual):
            return "Noise peerId mismatch: expected \(expected), authenticated \(actual)"
        case .nonceExhausted: return "Noise send nonce exhausted."
        case .ciphertextTooShort: return "Ciphertext too short."
        case .replayedNonce(let n): return "Replayed or stale Noise nonce: \(n)"
        case .decryptionFailed: return "Noise AEAD decryption failed."
        }
    }
}

/// Pure-Swift Noise Protocol Framework (Rev. 34) implementation of
/// `Noise_XX_25519_ChaChaPoly_SHA256` with bitchat's wire transport framing:
/// - Handshake messages: msg1 (32B), msg2 (96B), msg3 (64B)
/// - Strict remote static key -> peerID binding before exposing transport ciphers
/// - Transport payloads: `<4-byte BE nonce><ChaCha20-Poly1305 ciphertext + 16B MAC>`
/// - 1024-bit sliding-window replay protection
final class NoiseXXSession: @unchecked Sendable {
    enum State: Equatable, Sendable {
        case uninitialized
        case handshaking
        case established
        case failed
    }

    private static let protocolName = "Noise_XX_25519_ChaChaPoly_SHA256"
    private static let nonceSizeBytes = 4
    private static let macSizeBytes = 16
    private static let replayWindowSize = 1024
    private static let replayWindowBytes = replayWindowSize / 8

    let peerId: String
    let isInitiator: Bool

    private let localStaticPrivateKey: Data
    private let localStaticPublicKey: Data
    private let lock = NSLock()

    private var state: State = .uninitialized

    // SymmetricState
    private var ck = Data(repeating: 0, count: 32)
    private var h = Data(repeating: 0, count: 32)
    private var handshakeKey: Data?
    private var handshakeNonce: UInt64 = 0

    // Ephemeral & remote keys during handshake
    private var localEphemeralPriv: Data?
    private var localEphemeralPub: Data?
    private var remoteEphemeralPub: Data?
    private var remoteStaticPub: Data?
    private var step: Int = 0

    // Transport keys after split()
    private var sendKey: Data?
    private var receiveKey: Data?
    private var handshakeHash: Data?
    private var sendNonce: UInt64 = 0

    // Sliding window replay protection (matches bitchat iOS/Android)
    private var highestReceivedNonce: Int64 = -1
    private var replayWindow = [UInt8](repeating: 0, count: replayWindowBytes)

    init(
        peerId: String,
        isInitiator: Bool,
        localStaticPrivateKey: Data,
        localStaticPublicKey: Data
    ) {
        self.peerId = peerId
        self.isInitiator = isInitiator
        self.localStaticPrivateKey = localStaticPrivateKey
        self.localStaticPublicKey = localStaticPublicKey
    }

    var currentState: State {
        lock.withLock { state }
    }

    var isEstablished: Bool {
        lock.withLock { state == .established }
    }

    var authenticatedRemoteStaticKey: Data? {
        lock.withLock {
            state == .established ? remoteStaticPub : nil
        }
    }

    /// The final handshake hash `h` (32 bytes) once the session is
    /// established; nil before. Both ends of one handshake hold the same value.
    var establishedHandshakeHash: Data? {
        lock.withLock {
            state == .established ? handshakeHash : nil
        }
    }

    /// Initiator produces XX message 1 (`-> e`, 32 bytes).
    func startHandshake() throws -> Data {
        try lock.withLock {
            guard isInitiator else {
                throw NoiseXXError.invalidState("Only initiator can start handshake.")
            }
            guard state == .uninitialized else {
                throw NoiseXXError.invalidState("Handshake already started.")
            }
            do {
                initSymmetricState()
                let (ePriv, ePub) = generateEphemeralKeypair()
                localEphemeralPriv = ePriv
                localEphemeralPub = ePub
                mixHash(ePub)
                let emptyEncrypted = try encryptAndHash(Data())
                step = 1
                state = .handshaking
                var out = Data(capacity: ePub.count + emptyEncrypted.count)
                out.append(ePub)
                out.append(emptyEncrypted)
                return out
            } catch {
                failLocked()
                throw error
            }
        }
    }

    /// Processes an inbound handshake message and returns the outbound reply message
    /// (msg2 for responder, msg3 for initiator), or `nil` when handshake completes on msg3.
    func processHandshakeMessage(_ message: Data) throws -> Data? {
        try lock.withLock {
            // Never destroy an already-established session on duplicate/stale/spoofed handshake frames.
            if state == .established {
                return nil
            }

            if isInitiator && state == .handshaking && step == 1 {
                // Snapshot initiator symmetric state so a spoofed or corrupted msg2 can never
                // poison or tear down an in-flight handshake waiting for the real responder.
                var savedCk = ck
                var savedH = h
                var savedKey = handshakeKey
                let savedNonce = handshakeNonce
                defer {
                    savedCk.resetBytes(in: 0..<savedCk.count)
                    savedH.resetBytes(in: 0..<savedH.count)
                    if var k = savedKey {
                        k.resetBytes(in: 0..<k.count)
                    }
                }
                do {
                    // Initiator receives msg 2: <- e, ee, s, es (32 + 48 + 16 = 96 bytes)
                    guard message.count == 96 else {
                        throw NoiseXXError.invalidMessageLength(message.count)
                    }
                    let re = Data(message.prefix(32))
                    try validateCurveKey(re)
                    remoteEphemeralPub = re
                    mixHash(re)
                    guard let ePriv = localEphemeralPriv else {
                        throw NoiseXXError.invalidState("Missing local ephemeral key")
                    }
                    mixKey(try dh(privateKey: ePriv, publicKey: re))

                    let rs = try decryptAndHash(Data(message.subdata(in: 32..<80)))
                    try validateCurveKey(rs)
                    remoteStaticPub = rs
                    mixKey(try dh(privateKey: ePriv, publicKey: rs))
                    _ = try decryptAndHash(Data(message.subdata(in: 80..<96)))

                    // Bind remote static key to claimed peerId BEFORE producing msg3 or splitting
                    try verifyPeerIdBinding(rs)

                    // Initiator writes msg 3: -> s, se (48 + 16 = 64 bytes)
                    let encS = try encryptAndHash(localStaticPublicKey)
                    mixKey(try dh(privateKey: localStaticPrivateKey, publicKey: re))
                    let encPayload = try encryptAndHash(Data())

                    splitLocked()
                    step = 3
                    var out = Data(capacity: encS.count + encPayload.count)
                    out.append(encS)
                    out.append(encPayload)
                    return out
                } catch {
                    ck.resetBytes(in: 0..<ck.count)
                    if var k = handshakeKey { k.resetBytes(in: 0..<k.count) }
                    ck = Data(savedCk)
                    h = Data(savedH)
                    handshakeKey = savedKey.map { Data($0) }
                    handshakeNonce = savedNonce
                    remoteEphemeralPub = nil
                    remoteStaticPub = nil
                    throw error
                }
            }

            do {
                if !isInitiator && state == .uninitialized {
                    // Responder receives msg 1: -> e
                    initSymmetricState()
                    state = .handshaking
                    guard message.count == 32 else {
                        throw NoiseXXError.invalidMessageLength(message.count)
                    }
                    let re = Data(message.prefix(32))
                    try validateCurveKey(re)
                    remoteEphemeralPub = re
                    mixHash(re)
                    _ = try decryptAndHash(Data())

                    // Responder writes msg 2: <- e, ee, s, es
                    let (ePriv, ePub) = generateEphemeralKeypair()
                    localEphemeralPriv = ePriv
                    localEphemeralPub = ePub
                    mixHash(ePub)
                    mixKey(try dh(privateKey: ePriv, publicKey: re))
                    let encS = try encryptAndHash(localStaticPublicKey)
                    mixKey(try dh(privateKey: localStaticPrivateKey, publicKey: re))
                    let encPayload = try encryptAndHash(Data())
                    step = 2
                    var out = Data(capacity: ePub.count + encS.count + encPayload.count)
                    out.append(ePub)
                    out.append(encS)
                    out.append(encPayload)
                    return out
                }

                guard state == .handshaking else {
                    throw NoiseXXError.invalidState("Unexpected handshake state: \(state)")
                }

                if !isInitiator && step == 2 {
                    // Responder receives msg 3: -> s, se (48 + 16 = 64 bytes)
                    guard message.count == 64 else {
                        throw NoiseXXError.invalidMessageLength(message.count)
                    }
                    let rs = try decryptAndHash(Data(message.subdata(in: 0..<48)))
                    try validateCurveKey(rs)
                    remoteStaticPub = rs
                    guard let ePriv = localEphemeralPriv else {
                        throw NoiseXXError.invalidState("Missing local ephemeral key")
                    }
                    mixKey(try dh(privateKey: ePriv, publicKey: rs))
                    _ = try decryptAndHash(Data(message.subdata(in: 48..<64)))

                    // Bind remote static key to claimed peerId BEFORE splitting
                    try verifyPeerIdBinding(rs)

                    splitLocked()
                    step = 3
                    return nil
                }

                throw NoiseXXError.invalidState("Unexpected handshake message in step=\(step) initiator=\(isInitiator)")
            } catch {
                failLocked()
                throw error
            }
        }
    }

    /// Encrypts `plaintext` into `<4-byte BE nonce><ChaCha20-Poly1305 ciphertext + 16B MAC>`.
    func encrypt(_ plaintext: Data) throws -> Data {
        try lock.withLock {
            guard state == .established, let key = sendKey else {
                throw NoiseXXError.invalidState("Noise session is not established.")
            }
            guard sendNonce <= UInt64(UInt32.max) - 1 else {
                throw NoiseXXError.nonceExhausted
            }
            let nonce = sendNonce
            sendNonce += 1
            let ct = try Self.aeadEncrypt(key: key, nonce: nonce, ad: Data(), plaintext: plaintext)
            var out = Data(capacity: Self.nonceSizeBytes + ct.count)
            out.append(UInt8((nonce >> 24) & 0xFF))
            out.append(UInt8((nonce >> 16) & 0xFF))
            out.append(UInt8((nonce >> 8) & 0xFF))
            out.append(UInt8(nonce & 0xFF))
            out.append(ct)
            return out
        }
    }

    /// Decrypts `<4-byte BE nonce><ChaCha20-Poly1305 ciphertext + 16B MAC>` with replay protection.
    func decrypt(_ combined: Data) throws -> Data {
        try lock.withLock {
            guard state == .established, let key = receiveKey else {
                throw NoiseXXError.invalidState("Noise session is not established.")
            }
            guard combined.count >= Self.nonceSizeBytes + Self.macSizeBytes else {
                throw NoiseXXError.ciphertextTooShort
            }
            let bytes = Array(combined.prefix(4))
            let nonce32: UInt32 =
                (UInt32(bytes[0]) << 24) |
                (UInt32(bytes[1]) << 16) |
                (UInt32(bytes[2]) << 8) |
                UInt32(bytes[3])
            let nonce = Int64(nonce32)

            guard isValidNonce(nonce) else {
                throw NoiseXXError.replayedNonce(nonce32)
            }
            let ct = Data(combined.dropFirst(Self.nonceSizeBytes))
            let plaintext = try Self.aeadDecrypt(key: key, nonce: UInt64(nonce32), ad: Data(), ciphertext: ct)
            markNonceSeen(nonce)
            return plaintext
        }
    }

    func destroy() {
        lock.withLock {
            failLocked()
            if var k = sendKey { k.resetBytes(in: 0..<k.count) }
            if var k = receiveKey { k.resetBytes(in: 0..<k.count) }
            if var hh = handshakeHash { hh.resetBytes(in: 0..<hh.count) }
            sendKey = nil
            receiveKey = nil
            handshakeHash = nil
        }
    }

    // MARK: - SymmetricState

    private func initSymmetricState() {
        let nameBytes = Data(Self.protocolName.utf8)
        // PROTOCOL_NAME is exactly 32 bytes (== HASHLEN), so h = protocolName directly per Noise §5.2.
        if nameBytes.count <= 32 {
            var padded = Data(repeating: 0, count: 32)
            padded.replaceSubrange(0..<nameBytes.count, with: nameBytes)
            h = padded
        } else {
            h = Data(SHA256.hash(data: nameBytes))
        }
        ck = h
        handshakeKey = nil
        handshakeNonce = 0
        // MixHash(empty prologue)
        mixHash(Data())
    }

    private func mixHash(_ data: Data) {
        var hasher = SHA256()
        hasher.update(data: h)
        hasher.update(data: data)
        h = Data(hasher.finalize())
    }

    private func mixKey(_ ikm: Data) {
        var mutableIkm = ikm
        let (newCk, tempK) = Self.hkdf2(chainingKey: ck, inputKeyMaterial: mutableIkm)
        mutableIkm.resetBytes(in: 0..<mutableIkm.count)
        ck.resetBytes(in: 0..<ck.count)
        if var oldK = handshakeKey { oldK.resetBytes(in: 0..<oldK.count) }
        ck = newCk
        handshakeKey = tempK
        handshakeNonce = 0
    }

    private func encryptAndHash(_ plaintext: Data) throws -> Data {
        let out: Data
        if let k = handshakeKey {
            let n = handshakeNonce
            handshakeNonce += 1
            out = try Self.aeadEncrypt(key: k, nonce: n, ad: h, plaintext: plaintext)
        } else {
            out = plaintext
        }
        mixHash(out)
        return out
    }

    private func decryptAndHash(_ ciphertext: Data) throws -> Data {
        let pt: Data
        if let k = handshakeKey {
            let n = handshakeNonce
            handshakeNonce += 1
            pt = try Self.aeadDecrypt(key: k, nonce: n, ad: h, ciphertext: ciphertext)
        } else {
            pt = ciphertext
        }
        mixHash(ciphertext)
        return pt
    }

    private func splitLocked() {
        let (k1, k2) = Self.hkdf2(chainingKey: ck, inputKeyMaterial: Data())
        if isInitiator {
            sendKey = k1
            receiveKey = k2
        } else {
            sendKey = k2
            receiveKey = k1
        }
        handshakeHash = h
        sendNonce = 0
        highestReceivedNonce = -1
        for i in 0..<replayWindow.count { replayWindow[i] = 0 }
        zeroHandshakeSecrets()
        state = .established
    }

    private func verifyPeerIdBinding(_ remoteKey: Data) throws {
        guard BitchatIdentity.matchesPeerId(peerId, noiseStaticPublicKey: remoteKey) else {
            let actual = BitchatIdentity.derivePeerId(remoteKey)
            throw NoiseXXError.peerIdMismatch(expected: peerId, actual: actual)
        }
    }

    private func failLocked() {
        zeroHandshakeSecrets()
        state = .failed
    }

    private func zeroHandshakeSecrets() {
        ck.resetBytes(in: 0..<ck.count)
        if var k = handshakeKey { k.resetBytes(in: 0..<k.count) }
        handshakeKey = nil
        if var e = localEphemeralPriv { e.resetBytes(in: 0..<e.count) }
        localEphemeralPriv = nil
    }

    private func generateEphemeralKeypair() -> (Data, Data) {
        let priv = Curve25519.KeyAgreement.PrivateKey()
        return (priv.rawRepresentation, priv.publicKey.rawRepresentation)
    }

    private func dh(privateKey: Data, publicKey: Data) throws -> Data {
        let priv = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKey)
        let pub = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: publicKey)
        let secret = try priv.sharedSecretFromKeyAgreement(with: pub)
        let raw = secret.withUnsafeBytes { Data($0) }
        if raw.allSatisfy({ $0 == 0 }) {
            throw NoiseXXError.lowOrderKey
        }
        return raw
    }

    private func validateCurveKey(_ key: Data) throws {
        if key.count != 32 || key.allSatisfy({ $0 == 0 }) {
            throw NoiseXXError.invalidCurveKey
        }
    }

    // MARK: - Replay Window

    private func isValidNonce(_ nonce: Int64) -> Bool {
        if nonce < 0 { return false }
        if highestReceivedNonce < 0 { return true }
        if nonce + Int64(Self.replayWindowSize) <= highestReceivedNonce { return false }
        if nonce > highestReceivedNonce { return true }
        let offset = Int(highestReceivedNonce - nonce)
        let byteIdx = offset >> 3
        let bitIdx = offset & 7
        return (replayWindow[byteIdx] & (1 << bitIdx)) == 0
    }

    private func markNonceSeen(_ nonce: Int64) {
        if highestReceivedNonce < 0 {
            highestReceivedNonce = nonce
            for i in 0..<replayWindow.count { replayWindow[i] = 0 }
            replayWindow[0] = 1
            return
        }
        if nonce > highestReceivedNonce {
            let shift = Int(nonce - highestReceivedNonce)
            if shift >= Self.replayWindowSize {
                for i in 0..<replayWindow.count { replayWindow[i] = 0 }
            } else {
                let byteShift = shift >> 3
                let bitShift = shift & 7
                for i in stride(from: Self.replayWindowBytes - 1, through: 0, by: -1) {
                    let src = i - byteShift
                    var b: UInt16 = 0
                    if src >= 0 {
                        b = UInt16(replayWindow[src]) << bitShift
                        if src > 0 && bitShift != 0 {
                            b |= UInt16(replayWindow[src - 1]) >> (8 - bitShift)
                        }
                    }
                    replayWindow[i] = UInt8(b & 0xFF)
                }
            }
            highestReceivedNonce = nonce
            replayWindow[0] |= 1
        } else {
            let offset = Int(highestReceivedNonce - nonce)
            let byteIdx = offset >> 3
            let bitIdx = offset & 7
            replayWindow[byteIdx] |= (1 << bitIdx)
        }
    }

    // MARK: - Crypto Primitives

    private static func hmacSha256(key: Data, data: Data) -> Data {
        let symKey = SymmetricKey(data: key)
        let mac = HMAC<SHA256>.authenticationCode(for: data, using: symKey)
        return Data(mac)
    }

    private static func hkdf2(chainingKey: Data, inputKeyMaterial: Data) -> (Data, Data) {
        var tempKey = hmacSha256(key: chainingKey, data: inputKeyMaterial)
        let out1 = hmacSha256(key: tempKey, data: Data([0x01]))
        var input2 = Data(capacity: out1.count + 1)
        input2.append(out1)
        input2.append(0x02)
        let out2 = hmacSha256(key: tempKey, data: input2)
        tempKey.resetBytes(in: 0..<tempKey.count)
        return (out1, out2)
    }

    /// Noise ChaChaPoly nonce: 4 zero bytes + 8-byte little-endian counter.
    private static func noiseNonce12(_ counter: UInt64) throws -> ChaChaPoly.Nonce {
        var iv = Data(repeating: 0, count: 12)
        for i in 0..<8 {
            iv[4 + i] = UInt8((counter >> UInt64(i * 8)) & 0xFF)
        }
        return try ChaChaPoly.Nonce(data: iv)
    }

    private static func aeadEncrypt(key: Data, nonce: UInt64, ad: Data, plaintext: Data) throws -> Data {
        let symKey = SymmetricKey(data: key)
        let n = try noiseNonce12(nonce)
        let sealed = try ChaChaPoly.seal(plaintext, using: symKey, nonce: n, authenticating: ad)
        var out = Data(capacity: sealed.ciphertext.count + sealed.tag.count)
        out.append(sealed.ciphertext)
        out.append(sealed.tag)
        return out
    }

    private static func aeadDecrypt(key: Data, nonce: UInt64, ad: Data, ciphertext: Data) throws -> Data {
        guard ciphertext.count >= macSizeBytes else {
            throw NoiseXXError.decryptionFailed
        }
        let ctLen = ciphertext.count - macSizeBytes
        let ct = ciphertext.prefix(ctLen)
        let tag = ciphertext.suffix(macSizeBytes)
        let symKey = SymmetricKey(data: key)
        let n = try noiseNonce12(nonce)
        let box = try ChaChaPoly.SealedBox(nonce: n, ciphertext: ct, tag: tag)
        do {
            return try ChaChaPoly.open(box, using: symKey, authenticating: ad)
        } catch {
            throw NoiseXXError.decryptionFailed
        }
    }
}
