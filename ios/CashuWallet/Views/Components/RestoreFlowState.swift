import SwiftUI

/// Shared restore input and mint staging state. Each host owns its own instance.
struct RestoreFlowState {
    var seedEntry = SeedPhraseEntry()
    var seedNotice: SeedEntryNotice?
    var mintUrlInput = ""
    var mintsToRestore: [String] = []
    var restoringMints: [String] = []
    var restorePhases: [String: MintRestorePhase] = [:]
    var stagedMintIconUrls: [String: String] = [:]
    var stagedMintNames: [String: String] = [:]
    var includeBitcoin = false
    var bitcoinServer = BitcoinWallet.Chain.app.defaultServer
    var scanningBitcoin = false

    var canRestore: Bool {
        includeBitcoin ? BitcoinWallet.Preferences.serverURL(bitcoinServer) != nil : !mintsToRestore.isEmpty
    }

    var restoreButtonTitle: String {
        if includeBitcoin { return mintsToRestore.isEmpty ? "Restore Bitcoin" : "Restore Bitcoin and ecash" }
        if mintsToRestore.isEmpty { return "Restore" }
        return "Restore from \(mintsToRestore.count) mint\(mintsToRestore.count == 1 ? "" : "s")"
    }

    var allSettled: Bool {
        !scanningBitcoin && restorePhases.values.allSatisfy { phase in
            switch phase {
            case .recovered, .failed: true
            case .pending, .restoring: false
            }
        }
    }

    func recoveredTotal(confirmedBitcoin: UInt64?) -> UInt64 {
        let bitcoin = includeBitcoin ? confirmedBitcoin ?? 0 : 0
        return restorePhases.values.reduce(bitcoin) { total, phase in
            if case .recovered(let result) = phase { return total + result.unspent }
            return total
        }
    }

    func bitcoinStatus(error: BitcoinWallet.SyncError?) -> String? {
        guard includeBitcoin else { return nil }
        if scanningBitcoin { return "Checking Bitcoin addresses…" }
        if error != nil { return "Bitcoin recovery needs another attempt." }
        return restoringMints.isEmpty ? "Bitcoin scan complete." : nil
    }

    /// Returns whether checksum review took focus away from the field.
    @MainActor
    mutating func reviewChecksum(validate: (String) -> Bool) -> Bool {
        guard seedEntry.isComplete else { return false }
        guard !validate(seedEntry.phrase) else {
            seedNotice = nil
            return false
        }
        seedEntry.markReviewing()
        seedNotice = SeedEntryNotice(message: SeedEntryCopy.checksumBody, title: SeedEntryCopy.checksumTitle, severity: .error)
        HapticFeedback.notification(.error)
        return true
    }

    /// Returns the intended keyboard focus after a paste and checksum review.
    @MainActor
    mutating func pasteSeed(_ content: String, validate: (String) -> Bool) -> Bool {
        switch seedEntry.fill(from: content) {
        case .filled:
            HapticFeedback.notification(.success)
            seedNotice = nil
            return !reviewChecksum(validate: validate)
        case .partial(let count):
            HapticFeedback.selection()
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pastePartial(count), severity: .caution)
        case .invalid(let index):
            HapticFeedback.notification(.warning)
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pasteInvalid(at: index), severity: .caution)
        case .unusable:
            HapticFeedback.notification(.error)
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pasteUnusable, severity: .caution)
        }
        return true
    }
    static func normalizedMintURL(from rawUrl: String) -> String? {
        var url = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !url.isEmpty else { return nil }

        url = url.trimmingCharacters(in: CharacterSet(charactersIn: "\"'"))

        // Only a bare host gets https. A URL that names another scheme is
        // rejected rather than read as a host ("ftp://nope" must not become
        // https://ftp://nope, whose host is "ftp").
        if let scheme = explicitScheme(in: url) {
            guard scheme == "http" || scheme == "https" else { return nil }
        } else {
            url = "https://" + url
        }

        if url.hasSuffix("/") {
            url = String(url.dropLast())
        }

        guard let parsed = URL(string: url),
              let host = parsed.host,
              !MintURLIdentity.isMistypedSchemeHost(host) else { return nil }
        return url
    }

    /// The lowercased scheme when the text starts with one (`scheme://`), else nil.
    static func explicitScheme(in text: String) -> String? {
        guard let match = text.range(of: #"^[A-Za-z][A-Za-z0-9+.-]*://"#, options: .regularExpression) else {
            return nil
        }
        return String(text[match].dropLast(3)).lowercased()
    }
}

struct BitcoinRestoreOption: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Binding var restore: RestoreFlowState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle("Restore Bitcoin · \(walletManager.bitcoinChain.label)", isOn: $restore.includeBitcoin)
            if restore.includeBitcoin {
                BitcoinServerField(server: $restore.bitcoinServer)
                    .textFieldStyle(.roundedBorder)
                Text("The selected Esplora server can link your IP address, wallet addresses and transactions during recovery.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

struct BitcoinServerField: View {
    @Binding var server: String

    var body: some View {
        TextField("HTTPS server URL", text: $server)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .keyboardType(.URL)
            .accessibilityLabel("Esplora server URL")
        if BitcoinWallet.Preferences.serverURL(server) == nil {
            Text("Enter an HTTPS URL without credentials, query, or fragment.").foregroundStyle(.secondary)
        }
    }
}

struct BitcoinSyncStatus: View {
    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if walletManager.isSyncingBitcoin {
                ProgressView(walletManager.bitcoinPreferences.scanGap == nil ? "Syncing Bitcoin…" : "Scanning receive and change addresses…")
            } else if let error = walletManager.bitcoinSyncError {
                InlineNotice(message: error.localizedDescription + " Check Bitcoin wallet settings to retry.", severity: .caution)
            }
            if let snapshot = walletManager.bitcoinSnapshot, !settings.hideBalances {
                LabeledContent(walletManager.bitcoinSyncError == nil ? "Available Bitcoin" : "Last known Bitcoin",
                               value: "\(snapshot.confirmed.formatted()) sats")
                if snapshot.pending > 0 {
                    LabeledContent("Pending Bitcoin", value: "\(snapshot.pending.formatted()) sats")
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.vertical, 8)
    }
}
