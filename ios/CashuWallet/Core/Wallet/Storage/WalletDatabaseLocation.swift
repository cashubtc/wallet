import Foundation

/// Where the wallet database is on disk. An app that looked anywhere else would
/// not find the wallet of an earlier version, so these paths never change.
enum WalletDatabaseLocation {
    static let directoryName = "cashu-swift"
    static let filename = "wallet.db"

    static func directoryURL(create: Bool) throws -> URL {
        let directoryURL = try applicationSupportURL(create: create)
            .appendingPathComponent(directoryName, isDirectory: true)
        if create && !FileManager.default.fileExists(atPath: directoryURL.path) {
            try FileManager.default.createDirectory(at: directoryURL, withIntermediateDirectories: true)
        }
        return directoryURL
    }

    /// The database to open. Creates its directory, and moves the database of
    /// the first versions into it.
    static func preparedDatabaseURL() throws -> URL {
        let databaseURL = try directoryURL(create: true).appendingPathComponent(filename)
        try migrateLegacyDatabaseIfNeeded(from: legacyDatabaseURL(), to: databaseURL)
        return databaseURL
    }

    /// Where the first versions kept the database.
    static func legacyDatabaseURL() -> URL {
        let documentsPath = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        return documentsPath.appendingPathComponent("cashu_wallet.db")
    }

    /// Looks in both places, and creates nothing.
    static func hasDatabase() throws -> Bool {
        let databaseURLs = [
            try directoryURL(create: false).appendingPathComponent(filename),
            legacyDatabaseURL()
        ]
        return databaseURLs.contains { FileManager.default.fileExists(atPath: $0.path) }
    }

    /// Everything that deleting or replacing the wallet takes away. The
    /// replacement journal refers to these by position.
    static func boundaryURLs() throws -> [URL] {
        let directoryURL = try directoryURL(create: false)
        let legacyDatabaseURL = legacyDatabaseURL()
        return [directoryURL, legacyDatabaseURL] + sidecarURLs(of: legacyDatabaseURL)
    }

    static func removeBoundaryFiles() throws {
        let fileManager = FileManager.default

        for url in try boundaryURLs() {
            guard fileManager.fileExists(atPath: url.path) else { continue }
            try fileManager.removeItem(at: url)
        }
    }

    /// A directory to try a seed in, away from the wallet in use.
    static func temporaryDirectoryURL() throws -> URL {
        try applicationSupportURL(create: true).appendingPathComponent(
            "\(directoryName).restore.\(UUID().uuidString)",
            isDirectory: true
        )
    }

    static func migrateLegacyDatabaseIfNeeded(from legacyURL: URL, to databaseURL: URL) throws {
        guard FileManager.default.fileExists(atPath: legacyURL.path) else { return }
        guard !FileManager.default.fileExists(atPath: databaseURL.path) else { return }
        try moveDatabase(from: legacyURL, to: databaseURL)
    }

    /// Leaves the corrupt database next to where the new one is made.
    static func moveCorruptDatabaseAside(_ databaseURL: URL) throws {
        let timestamp = Int(Date().timeIntervalSince1970)
        let backupURL = databaseURL.deletingLastPathComponent()
            .appendingPathComponent("\(filename).corrupt.\(timestamp)")
        try moveDatabase(from: databaseURL, to: backupURL)
    }

    private static func applicationSupportURL(create: Bool) throws -> URL {
        try FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: create
        )
    }

    private static func moveDatabase(from sourceURL: URL, to destinationURL: URL) throws {
        var moves = [WalletFileMove(sourceURL: sourceURL, destinationURL: destinationURL)]

        for (sidecarURL, movedSidecarURL) in zip(sidecarURLs(of: sourceURL), sidecarURLs(of: destinationURL)) {
            guard FileManager.default.fileExists(atPath: sidecarURL.path) else { continue }
            moves.append(WalletFileMove(sourceURL: sidecarURL, destinationURL: movedSidecarURL))
        }

        try WalletFileMoves.move(moves, displacedURL: displacedURL)
    }

    /// The files SQLite keeps next to a database.
    private static func sidecarURLs(of databaseURL: URL) -> [URL] {
        ["-wal", "-shm", "-journal"].map {
            URL(fileURLWithPath: databaseURL.path + $0)
        }
    }

    private static func displacedURL(for destinationURL: URL) -> URL {
        destinationURL.deletingLastPathComponent()
            .appendingPathComponent(
                "\(destinationURL.lastPathComponent).move-displaced.\(UUID().uuidString)"
            )
    }
}
