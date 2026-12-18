import CryptoKit
import Foundation
import Security

/// Local bitchat mesh cryptographic identity:
/// - Curve25519 static keypair for Noise XX
/// - Ed25519 signing keypair for packet authentication
/// - 16-hex `peerId` deterministically bound to `SHA-256(noisePublicKey)[0..<8]`
final class BitchatIdentity: @unchecked Sendable {
    private static let noiseDomain = "cashu-bitchat-noise-v1:"
    private static let ed25519Domain = "cashu-bitchat-ed25519-v1:"
    private static let safetyDomain = "cashu-bitchat-safety-v1:"

    private let lock = NSLock()
    private var _noisePrivateKey: Data
    private var _signingPrivateKey: Data

    let noisePublicKey: Data
    let signingPublicKey: Data
    let noisePublicKeyHex: String
    let signingPublicKeyHex: String
    let peerId: String
    let peerIdBytes: Data
    let safetyCode: String
    let shortFingerprint: String
    /// Two words from this key ("Quiet Otter"); see `BitchatDefaultNames` for the derivation.
    let defaultNickname: String

    var noisePrivateKey: Data {
        lock.withLock { _noisePrivateKey }
    }

    var signingPrivateKey: Data {
        lock.withLock { _signingPrivateKey }
    }

    private init(
        noisePrivateKey: Data,
        noisePublicKey: Data,
        signingPrivateKey: Data,
        signingPublicKey: Data
    ) {
        self._noisePrivateKey = noisePrivateKey
        self.noisePublicKey = noisePublicKey
        self._signingPrivateKey = signingPrivateKey
        self.signingPublicKey = signingPublicKey
        self.noisePublicKeyHex = BitchatHex.encode(noisePublicKey)
        self.signingPublicKeyHex = BitchatHex.encode(signingPublicKey)
        self.peerId = Self.derivePeerId(noisePublicKey)
        self.peerIdBytes = BitchatHex.peerIdToBytes(self.peerId)
        self.safetyCode = Self.computeSafetyCode(noisePublicKey)
        self.shortFingerprint = Self.formatShortFingerprint(self.noisePublicKeyHex)
        self.defaultNickname = BitchatDefaultNames.forNoiseKey(noisePublicKey)
    }

    func sign(_ data: Data) -> Data? {
        let privBytes = signingPrivateKey
        guard privBytes.count == 32,
              let key = try? Curve25519.Signing.PrivateKey(rawRepresentation: privBytes),
              let sig = try? key.signature(for: data)
        else {
            return nil
        }
        return sig
    }

    func destroy() {
        lock.withLock {
            _noisePrivateKey.resetBytes(in: 0..<_noisePrivateKey.count)
            _signingPrivateKey.resetBytes(in: 0..<_signingPrivateKey.count)
        }
    }

    static func fromMnemonic(_ mnemonic: String) throws -> BitchatIdentity {
        let normalized = mnemonic.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else {
            throw BitchatIdentityError.emptyMnemonic
        }
        var mnemonicBytes = Data(normalized.utf8)
        var noiseInput = Data(noiseDomain.utf8)
        noiseInput.append(mnemonicBytes)
        var signingInput = Data(ed25519Domain.utf8)
        signingInput.append(mnemonicBytes)
        var noiseSeed = sha256(noiseInput)
        var signingSeed = sha256(signingInput)
        defer {
            mnemonicBytes.resetBytes(in: 0..<mnemonicBytes.count)
            noiseInput.resetBytes(in: 0..<noiseInput.count)
            signingInput.resetBytes(in: 0..<signingInput.count)
            noiseSeed.resetBytes(in: 0..<noiseSeed.count)
            signingSeed.resetBytes(in: 0..<signingSeed.count)
        }
        return try fromSeeds(noisePrivateSeed: noiseSeed, signingPrivateSeed: signingSeed)
    }

    static func generateRandom() -> BitchatIdentity {
        var noiseSeed = randomBytes(count: 32)
        var signingSeed = randomBytes(count: 32)
        defer {
            noiseSeed.resetBytes(in: 0..<noiseSeed.count)
            signingSeed.resetBytes(in: 0..<signingSeed.count)
        }
        // Safe: seeds are always 32 bytes.
        return try! fromSeeds(noisePrivateSeed: noiseSeed, signingPrivateSeed: signingSeed)
    }

    static func fromSeeds(noisePrivateSeed: Data, signingPrivateSeed: Data) throws -> BitchatIdentity {
        guard noisePrivateSeed.count == 32, signingPrivateSeed.count == 32 else {
            throw BitchatIdentityError.invalidSeedLength
        }
        let xPriv = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: noisePrivateSeed)
        let xPub = xPriv.publicKey.rawRepresentation

        let edPriv = try Curve25519.Signing.PrivateKey(rawRepresentation: signingPrivateSeed)
        let edPub = edPriv.publicKey.rawRepresentation

        return BitchatIdentity(
            noisePrivateKey: xPriv.rawRepresentation,
            noisePublicKey: xPub,
            signingPrivateKey: edPriv.rawRepresentation,
            signingPublicKey: edPub
        )
    }

    /// Bitchat canonical peer ID: `hex(SHA-256(noiseStaticPublicKey)[0..<8])`.
    static func derivePeerId(_ noiseStaticPublicKey: Data) -> String {
        precondition(noiseStaticPublicKey.count == 32, "Noise static public key must be 32 bytes.")
        let digest = sha256(noiseStaticPublicKey)
        return BitchatHex.encode(digest.prefix(8))
    }

    static func matchesPeerId(_ claimedPeerId: String, noiseStaticPublicKey: Data) -> Bool {
        guard noiseStaticPublicKey.count == 32 else { return false }
        let expected = derivePeerId(noiseStaticPublicKey)
        return expected.caseInsensitiveCompare(claimedPeerId.trimmingCharacters(in: .whitespacesAndNewlines)) == .orderedSame
    }

    /// Human-verifiable 6-digit visual code formatted as `"123 456"`.
    static func computeSafetyCode(_ noiseStaticPublicKey: Data) -> String {
        var input = Data(safetyDomain.utf8)
        input.append(noiseStaticPublicKey)
        let digest = Array(sha256(input))
        let raw: UInt32 =
            (UInt32(digest[0]) << 24) |
            (UInt32(digest[1]) << 16) |
            (UInt32(digest[2]) << 8) |
            UInt32(digest[3])
        let six = Int((raw & 0x7FFF_FFFF) % 1_000_000)
        let formatted = String(format: "%06d", six)
        let split = formatted.index(formatted.startIndex, offsetBy: 3)
        return "\(formatted[..<split]) \(formatted[split...])"
    }

    static func formatShortFingerprint(_ noisePublicKeyHex: String) -> String {
        let clean = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard clean.count >= 12 else { return clean }
        return "\(clean.prefix(6))…\(clean.suffix(6))"
    }

    /// The default name for a peer known only by its ID; equals the key's `defaultNickname`.
    static func defaultNicknameForPeerId(_ peerId: String) -> String {
        BitchatDefaultNames.forPeerId(peerId)
    }

    static func verifyEd25519(signature: Data, data: Data, publicKey: Data) -> Bool {
        guard signature.count == 64, publicKey.count == 32,
              let key = try? Curve25519.Signing.PublicKey(rawRepresentation: publicKey)
        else {
            return false
        }
        return key.isValidSignature(signature, for: data)
    }

    static func sha256(_ data: Data) -> Data {
        Data(SHA256.hash(data: data))
    }

    private static func randomBytes(count: Int) -> Data {
        var bytes = [UInt8](repeating: 0, count: count)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        if status != errSecSuccess {
            for i in 0..<count { bytes[i] = UInt8.random(in: 0...255) }
        }
        return Data(bytes)
    }
}

enum BitchatIdentityError: Error {
    case emptyMnemonic
    case invalidSeedLength
}
