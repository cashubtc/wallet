import Foundation

/// One place the app keeps data between launches.
struct PersistentStore: Hashable {
    enum Kind {
        case defaultsKey, secret, cloudKey, file
        /// A file named after another one; the name is what is appended to it.
        case derivedFile
    }

    let kind: Kind
    let name: String
    /// Whether `name` is the start of a name that is completed at run time.
    var isPrefix = false

    func covers(_ other: PersistentStore) -> Bool {
        kind == other.kind && (isPrefix ? other.name.hasPrefix(name) : !other.isPrefix && other.name == name)
    }

    static func defaultsKey(_ name: String) -> Self { Self(kind: .defaultsKey, name: name) }
    static func defaultsPrefix(_ prefix: String) -> Self { Self(kind: .defaultsKey, name: prefix, isPrefix: true) }
    static func secret(_ name: String) -> Self { Self(kind: .secret, name: name) }
    static func secretPrefix(_ prefix: String) -> Self { Self(kind: .secret, name: prefix, isPrefix: true) }
    static func cloudKey(_ name: String) -> Self { Self(kind: .cloudKey, name: name) }
    static func file(_ name: String) -> Self { Self(kind: .file, name: name) }
    static func filePrefix(_ prefix: String) -> Self { Self(kind: .file, name: prefix, isPrefix: true) }
    static func derivedFile(_ suffix: String) -> Self { Self(kind: .derivedFile, name: suffix) }
    static func derivedFilePrefix(_ suffix: String) -> Self { Self(kind: .derivedFile, name: suffix, isPrefix: true) }
}

/// Something that belongs to one wallet, and its part in deleting or replacing
/// that wallet. Each hook is one step; a component implements the steps it takes
/// part in, and `WalletScopedRegistry` runs them. A hook that throws stops its
/// step, and the caller decides whether to roll back.
///
/// - Delete: `pause`, `delete`.
/// - Replace: `pause`, `secretsToJournal`, `clearBeforeInstall`, the next wallet
///   is installed, `clearAfterInstall`, the journal is committed, `resume`.
/// - Replacement rolled back, now or at the next launch: the journal puts
///   secrets and defaults back, then `reload`. Without a relaunch, `resume`
///   follows.
///
/// The hooks that clear data take the lease, so they only run while nothing
/// else uses the wallet repository.
@MainActor
protocol WalletScopedComponent {
    /// What this component keeps on disk for the current wallet.
    var stores: [PersistentStore] { get }

    /// Stop work that uses the current wallet. Runs before the lease is taken,
    /// because that work may be holding it.
    func pause() async

    func delete(holding lease: borrowing WalletLease) throws

    /// Keychain items the journal keeps until the replacement is committed.
    var secretsToJournal: [String] { get }

    /// The previous wallet is in the journal; the next one is not installed.
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease)

    /// The next wallet's seed, database and keys are in place, uncommitted.
    func clearAfterInstall(holding lease: borrowing WalletLease)

    /// Read restored storage again. Also runs at launch, where nothing else is
    /// using the wallet yet and there is no lease.
    func reload()

    func resume() async
}

extension WalletScopedComponent {
    var stores: [PersistentStore] { [] }
    func pause() async {}
    func delete(holding lease: borrowing WalletLease) throws {}
    var secretsToJournal: [String] { [] }
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {}
    func clearAfterInstall(holding lease: borrowing WalletLease) {}
    func reload() {}
    func resume() async {}
}

/// Runs each step over `components`, in order.
@MainActor
struct WalletScopedRegistry {
    let components: [any WalletScopedComponent]

    func pause() async {
        for component in components { await component.pause() }
    }

    func delete(holding lease: borrowing WalletLease) throws {
        for component in components { try component.delete(holding: lease) }
    }

    var secretsToJournal: [String] { components.flatMap(\.secretsToJournal) }

    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        for component in components { component.clearBeforeInstall(restoring: restoring, holding: lease) }
    }

    func clearAfterInstall(holding lease: borrowing WalletLease) {
        for component in components { component.clearAfterInstall(holding: lease) }
    }

    func reload() {
        for component in components { component.reload() }
    }

    func resume() async {
        for component in components { await component.resume() }
    }
}

/// A store that deleting or replacing the wallet leaves alone.
struct DeviceScopedStore {
    let store: PersistentStore
    let reason: String
}
