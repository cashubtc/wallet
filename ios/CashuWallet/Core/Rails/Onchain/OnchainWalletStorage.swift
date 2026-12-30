import Foundation

/// Where the on-chain wallet keeps its databases: one SQLite file per network
/// under Application Support. They hold public descriptors and chain data
/// only; the seed never touches disk here.
enum OnchainWalletStorage {
    static let directoryName = "onchain-bdk"

    static func directoryURL(create: Bool) throws -> URL {
        let support = try FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: create
        )
        var directory = support.appendingPathComponent(directoryName, isDirectory: true)
        if create {
            if !FileManager.default.fileExists(atPath: directory.path) {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            }
            // Keep xpubs, addresses and transaction history out of iCloud Backup.
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? directory.setResourceValues(values)
        }
        return directory
    }

    static func databaseURL(for network: OnchainNetwork, in directory: URL) -> URL {
        directory.appendingPathComponent("\(network.rawValue).sqlite")
    }

    /// The database file and its SQLite sidecars.
    static func databaseFiles(for network: OnchainNetwork, in directory: URL) -> [URL] {
        let base = databaseURL(for: network, in: directory)
        return [base] + ["-wal", "-shm", "-journal"].map { URL(fileURLWithPath: base.path + $0) }
    }

    static func databaseExists(for network: OnchainNetwork, in directory: URL) -> Bool {
        FileManager.default.fileExists(atPath: databaseURL(for: network, in: directory).path)
    }

    static func removeDatabase(for network: OnchainNetwork, in directory: URL) throws {
        for url in databaseFiles(for: network, in: directory)
        where FileManager.default.fileExists(atPath: url.path) {
            try FileManager.default.removeItem(at: url)
        }
    }

    /// Deletes every network's database (wallet reset). The caller must have
    /// closed the wallet first.
    static func removeAllDatabases() throws {
        let directory = try directoryURL(create: false)
        guard FileManager.default.fileExists(atPath: directory.path) else { return }
        try FileManager.default.removeItem(at: directory)
    }
}
