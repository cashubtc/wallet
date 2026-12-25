import Foundation

/// Crash recovery journal is kept in the device-only Keychain. Database backups remain
/// intact throughout replay; even an interrupted rollback can be repeated on the next launch.
struct DurableWalletReplacement {
    static let key = "wallet_replacement_journal_v1"
    private enum Phase: String, Codable { case preparing, installing, restoring, committed, restored }
    private struct Record: Codable {
        var phase: Phase
        let existed: [Bool]
        let state: Data
    }
    let storage: SecureStorageProtocol
    let urls: [URL]
    private var backups: [URL] { urls.map { URL(fileURLWithPath: $0.path + ".replacement-backup-v1") } }
    private let fm = FileManager.default

    private func read() throws -> Record? {
        guard let value = try storage.loadSecret(forKey: Self.key) else { return nil }
        guard let data = Data(base64Encoded: value) else { throw CocoaError(.fileReadCorruptFile) }
        return try PropertyListDecoder().decode(Record.self, from: data)
    }
    private func write(_ record: Record) throws {
        try storage.saveSecret(PropertyListEncoder().encode(record).base64EncodedString(), forKey: Self.key)
    }
    func requireNoStagedRestore() throws {
        if try read()?.phase == .restoring {
            throw WalletError.networkError("Finish the current restore before installing a different wallet. The previous wallet is still backed up.")
        }
    }
    func stageRestore() throws {
        guard var record = try read(), record.phase == .installing else { throw CocoaError(.fileReadCorruptFile) }
        record.phase = .restoring
        try write(record)
    }
    /// Completion retries must also work after the commit succeeded but cleanup failed.
    func finishRestore() throws {
        guard var record = try read() else { return }
        guard record.phase == .restoring || record.phase == .committed else { throw CocoaError(.fileReadCorruptFile) }
        if record.phase == .restoring {
            try validateBackups(record)
            record.phase = .committed
            try write(record)
        }
    }
    private func validateBackups(_ record: Record) throws {
        guard record.existed.count == urls.count,
              urls.indices.allSatisfy({ !record.existed[$0] || fm.fileExists(atPath: backups[$0].path) }) else {
            throw CocoaError(.fileReadNoSuchFile)
        }
    }
    func begin(state: Data) throws {
        guard try read() == nil, backups.allSatisfy({ !fm.fileExists(atPath: $0.path) }) else {
            throw CocoaError(.fileWriteFileExists)
        }
        var record = Record(phase: .preparing, existed: urls.map { fm.fileExists(atPath: $0.path) }, state: state)
        try write(record)
        for i in urls.indices where record.existed[i] { try fm.copyItem(at: urls[i], to: backups[i]) }
        record.phase = .installing
        try write(record)
        for url in urls { try remove(url) }
    }
    func commit() throws {
        guard var record = try read(), record.phase == .installing else { throw CocoaError(.fileReadCorruptFile) }
        record.phase = .committed
        try write(record)
    }
    func recover(restoreState: (Data) throws -> Void) throws {
        guard var record = try read() else { return }
        guard record.existed.count == urls.count else { throw CocoaError(.fileReadCorruptFile) }
        // Do not roll back recovered funds or discard the previous wallet merely
        // because the user closed restore or the process restarted.
        if record.phase == .restoring {
            try validateBackups(record)
            return
        }
        if record.phase == .installing {
            guard urls.indices.allSatisfy({ !record.existed[$0] || fm.fileExists(atPath: backups[$0].path) }) else {
                throw CocoaError(.fileReadNoSuchFile)
            }
            for i in urls.indices {
                try remove(urls[i])
                if record.existed[i] { try fm.copyItem(at: backups[i], to: urls[i]) }
            }
            try restoreState(record.state)
            record.phase = .restored
            try write(record)
        }
        for backup in backups { try remove(backup) }
        try storage.deleteSecret(forKey: Self.key)
    }
    private func remove(_ url: URL) throws {
        if fm.fileExists(atPath: url.path) { try fm.removeItem(at: url) }
    }
}
