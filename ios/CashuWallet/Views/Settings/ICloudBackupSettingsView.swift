import SwiftUI

struct ICloudBackupSettingsView: View {
    @EnvironmentObject var walletManager: WalletManager
    @State private var showEnableConfirm = false
    @State private var showDisableConfirm = false
    @State private var didBackUp = false
    @State private var backedUpResetTask: Task<Void, Never>?
    @State private var backupError: String?

    var body: some View {
        List {
            Section {
                iCloudRow(
                    title: "Seed phrase",
                    detail: "iCloud Keychain, end-to-end encrypted",
                    systemImage: "key.fill"
                )
                iCloudRow(
                    title: "Mint list",
                    detail: "iCloud, Apple-encrypted",
                    systemImage: "bitcoinsign.bank.building"
                )
            } header: {
                Text("What's backed up")
            }

            Section {
                if !walletManager.iCloudAvailable() {
                    Text("Sign in to iCloud in Settings to enable backup.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                } else {
                    Toggle("Back up to iCloud", isOn: enabledBinding)
                }
            } footer: {
                Text("Your seed phrase is stored in iCloud Keychain, protected by Apple's end-to-end encryption. Mint URLs are stored in iCloud and encrypted by Apple.")
            }

            if walletManager.iCloudBackupEnabled {
                Section {
                    if let date = walletManager.lastICloudBackupDate {
                        LabeledContent("Last backed up") {
                            Text(date.formatted(date: .abbreviated, time: .shortened))
                                .foregroundStyle(.secondary)
                        }
                    }
                    Button(action: backUpNow) {
                        if didBackUp {
                            Label("Backed up", systemImage: "checkmark")
                                .foregroundStyle(.green)
                                .transition(.opacity)
                        } else {
                            Text("Back Up Now")
                                .transition(.opacity)
                        }
                    }
                }
            }
        }
        .navigationTitle("iCloud Backup")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        .backdropSheet(isPresented: $showEnableConfirm) {
            ActionConfirmationSheet(
                title: "Enable iCloud backup?",
                message: "Your seed phrase will be stored in iCloud Keychain, which is end-to-end encrypted and inaccessible to Apple. Mint URLs will be stored in iCloud encrypted by Apple.",
                actionLabel: "Enable"
            ) {
                walletManager.iCloudBackupEnabled = true
                if let outcome = walletManager.lastICloudBackupOutcome {
                    backupError = backupErrorMessage(for: outcome)
                }
            }
        }
        .backdropSheet(isPresented: $showDisableConfirm) {
            ActionConfirmationSheet(
                title: "Disable iCloud backup?",
                message: "Your backup will be removed from iCloud Keychain and iCloud. Your local wallet is not affected.",
                actionLabel: "Disable",
                destructive: true
            ) {
                walletManager.iCloudBackupEnabled = false
            }
        }
        .bottomSheetBackdropHost()
        .errorBanner($backupError, retry: { backUpNow() })
        .onDisappear { backedUpResetTask?.cancel() }
    }

    private var enabledBinding: Binding<Bool> {
        Binding(
            get: { walletManager.iCloudBackupEnabled },
            set: { newValue in
                if newValue { showEnableConfirm = true }
                else { showDisableConfirm = true }
            }
        )
    }

    private func backUpNow() {
        let outcome = walletManager.performICloudBackup()
        if let message = backupErrorMessage(for: outcome) {
            backupError = message
            return
        }
        withAnimation(CashuMotion.crossFade) { didBackUp = true }
        // One pending reset at a time: a second tap restarts the three seconds
        // instead of inheriting what is left of the first.
        backedUpResetTask?.cancel()
        backedUpResetTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled else { return }
            withAnimation(CashuMotion.crossFade) { didBackUp = false }
        }
    }

    /// User-facing message for a non-success backup outcome, or nil on success.
    private func backupErrorMessage(for outcome: ICloudBackupOutcome) -> String? {
        switch outcome {
        case .success: return nil
        case .deferred: return "iCloud backup is paused until wallet recovery finishes."
        case .unavailable: return "iCloud is unavailable. Sign in to iCloud in Settings and try again."
        case .noSeed: return "There's no wallet seed to back up."
        case .failed(let message): return message
        }
    }

    private func iCloudRow(title: String, detail: String, systemImage: String) -> some View {
        HStack(spacing: 12) {
            Image(systemName: systemImage)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.secondary)
                .frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 2)
    }
}
