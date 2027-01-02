import Foundation
import SQLite3

/// Native FFI handles can be released asynchronously. A successful checkpoint
/// establishes a stable database image before the replacement journal copies it.
enum WalletReplacementCheckpoint {
    static func flushDatabases(in urls: [URL], retryTimeout: Duration = .seconds(1)) async throws {
        for url in urls {
            var directory: ObjCBool = false
            guard FileManager.default.fileExists(atPath: url.path, isDirectory: &directory) else { continue }
            let candidates = directory.boolValue
                ? try FileManager.default.contentsOfDirectory(at: url, includingPropertiesForKeys: nil)
                : [url]
            for database in candidates where database.pathExtension == "db" || database.pathExtension == "sqlite" {
                try await flush(database, retryTimeout: retryTimeout)
            }
        }
    }

    private static func flush(_ url: URL, retryTimeout: Duration) async throws {
        var connection: OpaquePointer?
        guard sqlite3_open_v2(url.path, &connection, SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK else {
            if let connection { sqlite3_close(connection) }
            throw CocoaError(.fileReadUnknown)
        }
        defer { sqlite3_close(connection) }

        // CDK's final native reference is released asynchronously. Retry both
        // schema locks during prepare and busy checkpoint results while that
        // teardown finishes. A competing checkpoint bypasses SQLite's busy
        // handler, so a busy timeout alone cannot cover every transient lock.
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: retryTimeout)
        while true {
            try Task.checkCancellation()
            do {
                try checkpoint(connection)
                return
            } catch WalletCheckpointError.busy {
                guard clock.now < deadline else { throw WalletCheckpointError.busy }
                try await clock.sleep(until: min(deadline, clock.now.advanced(by: .milliseconds(20))))
            }
        }
    }

    private static func checkpoint(_ connection: OpaquePointer?) throws {
        var statement: OpaquePointer?
        let prepared = sqlite3_prepare_v2(connection, "PRAGMA wal_checkpoint(TRUNCATE)", -1, &statement, nil)
        defer { sqlite3_finalize(statement) }
        guard prepared == SQLITE_OK else {
            if isBusy(prepared) { throw WalletCheckpointError.busy }
            throw CocoaError(.fileWriteUnknown)
        }
        let result = sqlite3_step(statement)
        if isBusy(result) || (result == SQLITE_ROW && sqlite3_column_int(statement, 0) != 0) {
            throw WalletCheckpointError.busy
        }
        guard result == SQLITE_ROW else {
            throw CocoaError(.fileWriteUnknown)
        }
    }

    private static func isBusy(_ result: Int32) -> Bool {
        let primaryCode = result & 0xff
        return primaryCode == SQLITE_BUSY || primaryCode == SQLITE_LOCKED
    }
}
