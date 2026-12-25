import Foundation
import SwiftUI
import Cdk

// MARK: - Signer Type

/// Type of Nostr key source (matches cashu.me implementation)
enum NostrSignerType: String, Codable, CaseIterable {
    case seed = "SEED"           // Uses wallet seed (default)
    case privateKey = "PRIVATEKEY" // Uses custom nsec/private key
    
    var displayName: String {
        switch self {
        case .seed: return "Wallet Seed"
        case .privateKey: return "Custom Key"
        }
    }
    
    var description: String {
        switch self {
        case .seed: return "Derived from your wallet's seed phrase"
        case .privateKey: return "Use a custom Nostr private key"
        }
    }
}

/// Service for Nostr key management, backed by CDK's Nostr key APIs
@MainActor
class NostrService: ObservableObject {
    static let shared = NostrService()
    
    // MARK: - Published Properties
    
    /// Public key in hex format (32 bytes x-only)
    @Published var publicKeyHex: String = ""
    
    /// Public key in bech32 npub format
    @Published var npub: String = ""
    
    /// Private key in bech32 nsec format (for display/export)
    @Published var nsec: String = ""
    
    /// Whether the keypair has been initialized
    @Published var isInitialized: Bool = false
    
    /// Current signer type
    @Published var signerType: NostrSignerType = .seed {
        didSet {
            settingsStore.nostrSignerType = signerType.rawValue
        }
    }
    
    // MARK: - Private Properties
    
    private struct DerivedKeypair {
        let privateKeyHex: String
        let publicKeyHex: String
        let npub: String
        let nsec: String
    }

    private var privateKeyHex: String?
    private var currentSeed: Data?  // Store seed for switching back
    private let secureStorage: SecureStorageProtocol
    private let settingsStore: SettingsStore
    
    // MARK: - Initialization
    
    init(
        secureStorage: SecureStorageProtocol = KeychainService(),
        settingsStore: SettingsStore = .shared
    ) {
        self.secureStorage = secureStorage
        self.settingsStore = settingsStore
        // Load saved signer type
        if let savedType = settingsStore.nostrSignerType,
           let type = NostrSignerType(rawValue: savedType) {
            self.signerType = type
        }
    }
    
    // MARK: - Key Derivation
    
    /// Returns the 64-character hex x-only public key for a 64-character hex secret key, derived by CDK.
    static func publicKeyHex(forPrivateKeyHex hex: String) throws -> String {
        let normalizedHex = hex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard normalizedHex.count == 64,
              let data = Data(hexString: normalizedHex),
              data.count == 32 else {
            throw NostrError.invalidPrivateKey
        }
        do {
            let publicKeyHex = try nostrGetPubkey(nostrSecretKey: normalizedHex)
            guard publicKeyHex.count == 64,
                  let pubKeyData = Data(hexString: publicKeyHex),
                  pubKeyData.count == 32 else {
                throw NostrError.keypairCreationFailed
            }
            return publicKeyHex
        } catch let error as NostrError {
            throw error
        } catch {
            print("Failed to create Nostr keys: \(error)")
            throw NostrError.keypairCreationFailed
        }
    }

    /// Derive Nostr keypair from the wallet's NIP-06 secret key
    /// The caller passes the NIP-06-derived secret key (m/44'/1237'/0'/0/0
    /// from the BIP39 seed); the first 32 bytes are used as the private key.
    func deriveKeypair(from seed: Data) throws {
        guard seed.count >= 32 else {
            throw NostrError.invalidSeed
        }
        
        // Store seed for later use (switching back to seed-derived key)
        self.currentSeed = seed
        
        // Check if we should use a custom private key
        if signerType == .privateKey,
           let customKeyHex = try? secureStorage.loadSecret(forKey: KeychainService.nostrPrivateKeyKey) {
            let derived = try Self.makeDerivedKeypair(fromHex: customKeyHex)
            apply(derived)
            return
        }
        
        // Use seed-derived key
        let privateKeyBytes = Array(seed.prefix(32))
        let derived = try Self.makeDerivedKeypair(fromBytes: privateKeyBytes)
        signerType = .seed
        apply(derived)
    }
    
    private static func makeDerivedKeypair(fromBytes privateKeyBytes: [UInt8]) throws -> DerivedKeypair {
        guard privateKeyBytes.count == 32 else {
            throw NostrError.invalidPrivateKey
        }
        return try makeDerivedKeypair(fromHex: Data(privateKeyBytes).hexEncodedString)
    }

    private static func makeDerivedKeypair(fromHex hex: String) throws -> DerivedKeypair {
        let normalizedHex = hex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard normalizedHex.count == 64,
              let privateKeyData = Data(hexString: normalizedHex),
              privateKeyData.count == 32 else {
            throw NostrError.invalidPrivateKey
        }
        let publicKeyHex = try publicKeyHex(forPrivateKeyHex: normalizedHex)
        guard let pubKeyData = Data(hexString: publicKeyHex), pubKeyData.count == 32 else {
            throw NostrError.keypairCreationFailed
        }
        do {
            let npub = try Bech32.encode(hrp: "npub", data: pubKeyData)
            let nsec = try Bech32.encode(hrp: "nsec", data: privateKeyData)
            return DerivedKeypair(
                privateKeyHex: normalizedHex,
                publicKeyHex: publicKeyHex,
                npub: npub,
                nsec: nsec
            )
        } catch {
            print("Failed to create Nostr keys: \(error)")
            throw NostrError.keypairCreationFailed
        }
    }

    private func apply(_ derived: DerivedKeypair) {
        self.privateKeyHex = derived.privateKeyHex
        self.publicKeyHex = derived.publicKeyHex
        self.npub = derived.npub
        self.nsec = derived.nsec
        self.isInitialized = true
        
        print("Nostr keypair initialized (\(signerType.displayName)):")
        print("  pubkey: \(publicKeyHex)")
        print("  npub: \(npub)")
    }
    
    // MARK: - Key Management
    
    /// Generate a new random Nostr keypair
    func generateRandomKeypair() throws {
        let derived = try Self.makeDerivedKeypair(fromHex: nostrGenerateSecretKey())
        
        // Save to secure storage before updating observable state
        try secureStorage.saveSecret(derived.privateKeyHex, forKey: KeychainService.nostrPrivateKeyKey)
        
        // Set as current key
        signerType = .privateKey
        apply(derived)
        
        print("Generated new random Nostr keypair")
    }
    
    /// Import a private key from nsec (bech32) format
    func importNsec(_ nsecString: String) throws {
        // Decode nsec to get raw private key bytes
        let privateKeyBytes = try Bech32.decode(hrp: "nsec", bech32: nsecString)
        guard privateKeyBytes.count == 32 else {
            throw NostrError.invalidNsec
        }
        
        // Validate and derive via CDK before touching secure storage or state
        let derived = try Self.makeDerivedKeypair(fromBytes: privateKeyBytes)
        
        // Save to secure storage
        try secureStorage.saveSecret(derived.privateKeyHex, forKey: KeychainService.nostrPrivateKeyKey)
        
        // Set as current key
        signerType = .privateKey
        apply(derived)
        
        print("Imported nsec successfully")
    }
    
    /// Reset to seed-derived key
    func resetToSeedKey() throws {
        guard let seed = currentSeed else {
            throw NostrError.noSeedAvailable
        }
        
        let privateKeyBytes = Array(seed.prefix(32))
        let derived = try Self.makeDerivedKeypair(fromBytes: privateKeyBytes)
        
        // Delete custom key from secure storage
        try? secureStorage.deleteSecret(forKey: KeychainService.nostrPrivateKeyKey)
        
        // Switch back to seed
        signerType = .seed
        apply(derived)
        
        print("Reset to seed-derived Nostr key")
    }
    
    /// Switch signer type (called from settings)
    func switchSignerType(to type: NostrSignerType) throws {
        switch type {
        case .seed:
            try resetToSeedKey()
        case .privateKey:
            // Check if we have a custom key stored
            if let customKeyHex = try? secureStorage.loadSecret(forKey: KeychainService.nostrPrivateKeyKey) {
                let derived = try Self.makeDerivedKeypair(fromHex: customKeyHex)
                signerType = .privateKey
                apply(derived)
            } else {
                // No custom key exists, generate one
                try generateRandomKeypair()
            }
        }
    }
    
    /// Check if a custom private key is stored
    func hasCustomPrivateKey() -> Bool {
        return secureStorage.hasSecret(forKey: KeychainService.nostrPrivateKeyKey)
    }

    func resetForWalletBoundary(deleteStoredKey: Bool = true) {
        if deleteStoredKey {
            try? secureStorage.deleteSecret(forKey: KeychainService.nostrPrivateKeyKey)
        }
        settingsStore.nostrSignerType = nil
        signerType = .seed
        privateKeyHex = nil
        currentSeed = nil
        publicKeyHex = ""
        npub = ""
        nsec = ""
        isInitialized = false
    }

    /// Current signing key in its copyable Nostr representation.
    func getNsec() -> String { nsec }

    /// Get private key hex (for internal use)
    func getPrivateKeyHex() -> String? {
        privateKeyHex
    }
    
}

// MARK: - Error Types

enum NostrError: LocalizedError {
    case invalidSeed
    case keypairCreationFailed
    case notInitialized
    case signingFailed
    case invalidPrivateKey
    case invalidNsec
    case randomGenerationFailed
    case noSeedAvailable
    case bech32DecodingFailed
    
    var errorDescription: String? {
        switch self {
        case .invalidSeed:
            return "Invalid seed data - must be at least 32 bytes"
        case .keypairCreationFailed:
            return "Failed to create Nostr keypair"
        case .notInitialized:
            return "Nostr service not initialized"
        case .signingFailed:
            return "Failed to sign Nostr event"
        case .invalidPrivateKey:
            return "Invalid private key - must be 32 bytes"
        case .invalidNsec:
            return "Invalid nsec format"
        case .randomGenerationFailed:
            return "Failed to generate random bytes"
        case .noSeedAvailable:
            return "No wallet seed available"
        case .bech32DecodingFailed:
            return "Failed to decode bech32 string"
        }
    }
}
