import Foundation

// MARK: - Storage Protocol

/// Protocol for persistent storage operations.
/// Abstracts storage implementation to allow for different backends (UserDefaults, SQLite, Keychain, etc.)
protocol StorageProtocol {
    /// Store a value for a key
    func set<T: Codable>(_ value: T, forKey key: String) throws
    
    /// Retrieve a value for a key
    func get<T: Codable>(forKey key: String) throws -> T?
    
    /// Remove a value for a key
    func remove(forKey key: String) throws
    
    /// Check if a key exists
    func exists(forKey key: String) -> Bool
    
    /// Get all keys with a given prefix
    func keys(withPrefix prefix: String) -> [String]
}

// MARK: - Secure Storage Protocol

/// Protocol for secure storage (Keychain)
protocol SecureStorageProtocol {
    /// Store a secret securely
    func saveSecret(_ secret: String, forKey key: String) throws
    
    /// Retrieve a secret
    func loadSecret(forKey key: String) throws -> String?
    
    /// Delete a secret
    func deleteSecret(forKey key: String) throws
    
    /// Check if a secret exists
    func hasSecret(forKey key: String) -> Bool
}

// MARK: - UserDefaults Storage Implementation

/// Storage implementation using UserDefaults
final class UserDefaultsStorage: StorageProtocol {
    private let defaults: UserDefaults
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()
    
    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }
    
    func set<T: Codable>(_ value: T, forKey key: String) throws {
        let data = try encoder.encode(value)
        defaults.set(data, forKey: key)
    }
    
    func get<T: Codable>(forKey key: String) throws -> T? {
        if let data = defaults.data(forKey: key) {
            return try decoder.decode(T.self, from: data)
        }

        // Legacy compatibility for values previously written directly to UserDefaults.
        return defaults.object(forKey: key) as? T
    }
    
    func remove(forKey key: String) throws {
        defaults.removeObject(forKey: key)
    }
    
    func exists(forKey key: String) -> Bool {
        defaults.object(forKey: key) != nil
    }
    
    func keys(withPrefix prefix: String) -> [String] {
        defaults.dictionaryRepresentation().keys.filter { $0.hasPrefix(prefix) }
    }
}

extension StorageProtocol {
    func migratedValue<T: Codable>(forKey key: String, legacyKeys: [String]) -> T? {
        if let value: T = try? get(forKey: key) { return value }
        for legacyKey in legacyKeys {
            if let value: T = try? get(forKey: legacyKey) {
                saveValue(value, forKey: key)
                return value
            }
        }
        return nil
    }

    func saveValue<T: Codable>(_ value: T, forKey key: String) {
        do { try set(value, forKey: key) }
        catch { AppLogger.wallet.error("Failed to save \(key): \(error)") }
    }

    func saveOptionalValue<T: Codable>(_ value: T?, forKey key: String) {
        do {
            if let value { try set(value, forKey: key) }
            else { try remove(forKey: key) }
        } catch { AppLogger.wallet.error("Failed to update \(key): \(error)") }
    }

    func removeValues(keys: [String]) {
        for key in Set(keys) {
            do { try remove(forKey: key) }
            catch { AppLogger.wallet.error("Failed to remove \(key): \(error)") }
        }
    }
}
