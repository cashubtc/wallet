import SwiftUI
import LocalAuthentication

struct SettingsView: View {
    @EnvironmentObject var walletManager: WalletManager
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ObservedObject var settings = SettingsManager.shared
    @ObservedObject var npcService = NPCService.shared
    @ObservedObject var nwc = NWCManager.shared

    @State private var showBackup = false
    @State private var showDeleteConfirm = false
    @State private var isCheckingPayments = false
    @State private var showMintPicker = false
    @State private var showCurrencySheet = false

    // Nostr key + relay state is owned by the sections themselves
    // (NostrKeysSettingsSection / NostrRelaysSettingsSection), matching the
    // self-contained P2PKSettingsSection.
    @State private var walletActionError: String?

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                sectionGroup(title: "Display") {
                    currencyRow
                    toggleRow(
                        "Use ₿ symbol",
                        icon: "bitcoinsign",
                        isOn: $settings.useBitcoinSymbol
                    )
                }

                sectionGroup(title: "Backup & Security") {
                    navRow("Backup & Restore", icon: "key.fill") {
                        backupDetailView
                    }
                    navRow("App Lock", icon: "lock.shield") {
                        securityDetailView
                    }
                }

                sectionGroup(title: "Payments") {
                    navRow(NearbyCopy.settingsTitle, icon: NearbyIcon.systemName) {
                        NearbyPaymentsView()
                    }
                    navRow("Bitcoin wallet", icon: "bitcoinsign.circle") {
                        BitcoinSettingsView(preferences: walletManager.bitcoinPreferences)
                    }
                    navRow("Contactless", icon: "wave.3.right") {
                        ContactlessSettingsView()
                    }
                    navRow("Lightning", icon: "bolt.fill") {
                        lightningDetailView
                    }
                    navRow("Locked Ecash", icon: "lock.fill") {
                        p2pkDetailView
                    }
                }

                sectionGroup(title: "Integrations") {
                    navRow("Nostr", icon: "person.circle") {
                        nostrDetailView
                    }
                }

                sectionGroup(title: "Privacy") {
                    navRow("Privacy", icon: "eye.slash") {
                        privacyDetailView
                    }
                }

                sectionGroup(title: "About") {
                    externalLinkRow("Learn about Cashu",
                                    icon: "globe",
                                    url: URL(string: "https://cashu.space")!)
                    externalLinkRow("Protocol Specs (NUTs)",
                                    icon: "doc.text",
                                    url: URL(string: "https://github.com/cashubtc/nuts")!)
                }

                sectionGroup(title: "Danger") {
                    Button(role: .destructive) {
                        HapticFeedback.selection()
                        showDeleteConfirm = true
                    } label: {
                        settingsRow("Delete Wallet", icon: "trash", isDestructive: true)
                    }
                    .buttonStyle(.plain)
                }

                Text(versionFooter)
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
                    .frame(maxWidth: .infinity)
                    .padding(.top, 24)
                    .padding(.bottom, 32)
            }
            .padding(.horizontal)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .navigationTitle("Settings")
        .accessibilityIdentifier("settings-screen")
        .backdropSheet(isPresented: $showCurrencySheet) {
            CurrencyPickerSheet()
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .backdropSheet(isPresented: $showDeleteConfirm) {
            ActionConfirmationSheet(
                title: "Delete wallet?",
                message: "This deletes the wallet from this device. Make sure you have backed up your seed phrase before continuing. This cannot be undone.",
                actionLabel: "Delete",
                destructive: true,
                action: deleteWallet
            )
        }
        .errorBanner($walletActionError)
        // Softens this page while any sheet reported from its subtree is up —
        // the same canvas blur Home and History wear behind their sheets.
        .bottomSheetBackdropHost()
    }

    // MARK: - Section + Row Helpers

    /// Footer mirrors Android's "Cashu Wallet · <VERSION_NAME>", sourced from bundle
    /// metadata so a version bump never leaves Settings showing a stale literal.
    private var versionFooter: String {
        if let version = AppVersion.displayString() {
            return "Cashu Wallet \(version)"
        }
        return "Cashu Wallet"
    }

    @ViewBuilder
    private func sectionGroup<Content: View>(
        title: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title)
                .cashuText(.overline)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 4)
                .padding(.top, 16)
                .padding(.bottom, 8)

            VStack(spacing: 0) {
                content()
            }
            .padding(.horizontal, 4)
        }
    }

    private func navRow<Destination: View>(
        _ title: String,
        icon: String,
        @ViewBuilder destination: () -> Destination
    ) -> some View {
        NavigationLink {
            destination()
        } label: {
            settingsRow(title, icon: icon, showChevron: true)
        }
        .buttonStyle(.plain)
        .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
    }

    /// A `navRow` variant with a trailing status value ("On" / "Off"), matching
    /// the iOS Settings idiom for toggleable features behind a push.
    private func navValueRow<Destination: View>(
        _ title: String,
        icon: String,
        value: String,
        @ViewBuilder destination: () -> Destination
    ) -> some View {
        NavigationLink {
            destination()
        } label: {
            rowLayout {
                SettingsRowIcon(systemName: icon)

                HStack(spacing: 14) {
                    titleAndValue(title, value: value)

                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal, 4)
            .padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
    }

    private func externalLinkRow(_ title: String, icon: String, url: URL) -> some View {
        Link(destination: url) {
            settingsRow(title, icon: icon, showChevron: true, isExternal: true)
        }
        .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
    }

    /// A row's icon beside the rest, or above it at the accessibility sizes,
    /// as the Mints actions do, so a title gets the row's width: beside the
    /// icon a single long word broke mid-word ("Contact-less").
    private var rowLayout: AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 14))
    }

    private func settingsRow(
        _ title: String,
        icon: String,
        showChevron: Bool = false,
        isExternal: Bool = false,
        isDestructive: Bool = false
    ) -> some View {
        rowLayout {
            SettingsRowIcon(systemName: icon, tint: isDestructive ? .red : .secondary)

            HStack(spacing: 14) {
                Text(title)
                    .font(.body)
                    .foregroundStyle(isDestructive ? .red : .primary)
                    .multilineTextAlignment(.leading)

                Spacer(minLength: 8)

                if showChevron {
                    Image(systemName: isExternal ? "arrow.up.right" : "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
            }
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 14)
        .contentShape(Rectangle())
    }

    /// Currency row in the Display group — shows the active fiat code (or "Off"
    /// when fiat display is disabled) and opens the bottom-sheet selector.
    private var currencyRow: some View {
        Button {
            HapticFeedback.selection()
            showCurrencySheet = true
        } label: {
            valueRow(
                "Currency",
                icon: "coloncurrencysign",
                value: settings.showFiatBalance ? settings.bitcoinPriceCurrency : "Off"
            )
        }
        .buttonStyle(.plain)
    }

    /// A row's title and its trailing value ("USD", "On"). The value is
    /// never broken mid-word: at the accessibility sizes it moves under the
    /// title, as in the system Settings app; beside it, the title gives way.
    @ViewBuilder
    private func titleAndValue(_ title: String, value: String) -> some View {
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.body)
                    .foregroundStyle(.primary)
                Text(value)
                    .font(.body)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
        } else {
            Text(title)
                .font(.body)
                .foregroundStyle(.primary)

            Spacer(minLength: 8)

            Text(value)
                .font(.body)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: true, vertical: false)
                .layoutPriority(1)
        }
    }

    /// A row with a trailing value + chevron (a tap target that opens a sheet).
    private func valueRow(_ title: String, icon: String, value: String) -> some View {
        rowLayout {
            SettingsRowIcon(systemName: icon)

            HStack(spacing: 14) {
                titleAndValue(title, value: value)

                Image(systemName: "chevron.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.tertiary)
            }
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 14)
        .contentShape(Rectangle())
    }

    /// A row carrying a trailing toggle, matching the tile + 14pt rhythm.
    private func toggleRow(
        _ title: String,
        subtitle: String? = nil,
        icon: String,
        isOn: Binding<Bool>
    ) -> some View {
        rowLayout {
            SettingsRowIcon(systemName: icon)

            HStack(spacing: 14) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.body)
                        .foregroundStyle(.primary)
                    if let subtitle {
                        Text(subtitle)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer(minLength: 8)

                Toggle(title, isOn: isOn)
                    .labelsHidden()
            }
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 14)
    }

    // MARK: - Detail Views

    private var backupDetailView: some View {
        ScrollView {
            BackupSettingsSection(showBackup: $showBackup)
                .padding(.horizontal)
                .padding(.bottom, 32)
        }
        .navigationTitle("Backup & Restore")
        .toolbarBackground(.hidden, for: .navigationBar)
        // Presented here, not on the root page: this pushed page is what is
        // visible behind the sheet, so it owns the presentation and the blur.
        .backdropSheet(isPresented: $showBackup) {
            BackupView()
                .environmentObject(walletManager)
        }
        .bottomSheetBackdropHost()
    }

    private var lightningDetailView: some View {
        ScrollView {
            LightningAddressSettingsSection(
                isCheckingPayments: $isCheckingPayments,
                showMintPicker: $showMintPicker
            )
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .refreshable {
            await npcService.checkAndClaimPayments()
        }
        .navigationTitle("Lightning")
        .toolbarBackground(.hidden, for: .navigationBar)
        .bottomSheetBackdropHost()
    }

    private var nostrDetailView: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                Text("Nostr powers your Lightning address, npub.cash requests, encrypted backups, and Wallet Connect.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 4)
                    .padding(.top, 8)
                    .padding(.bottom, 28)

                NostrKeysSettingsSection()
                NostrRelaysSettingsSection()

                SettingsSectionGroup("Apps") {
                    navValueRow(
                        "Wallet Connect",
                        icon: "bolt.horizontal.circle",
                        value: nwc.isEnabled ? "On" : "Off"
                    ) {
                        NWCSettingsView()
                    }
                }
                SettingsSectionFooter {
                    Text("Let a Nostr app create invoices and pay Lightning invoices from this wallet.")
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .navigationTitle("Nostr")
        .toolbarBackground(.hidden, for: .navigationBar)
        .bottomSheetBackdropHost()
    }

    private var p2pkDetailView: some View {
        ScrollView {
            P2PKSettingsSection()
                .padding(.horizontal)
                .padding(.bottom, 32)
        }
        .navigationTitle("Locked Ecash")
        .toolbarBackground(.hidden, for: .navigationBar)
        .bottomSheetBackdropHost()
    }

    private var privacyDetailView: some View {
        ScrollView {
            PrivacySettingsSection()
                .padding(.horizontal)
                .padding(.bottom, 32)
        }
        .navigationTitle("Privacy")
        .toolbarBackground(.hidden, for: .navigationBar)
    }

    private var securityDetailView: some View {
        ScrollView {
            SecuritySettingsSection()
                .padding(.horizontal)
                .padding(.bottom, 32)
        }
        .navigationTitle("App Lock")
        .toolbarBackground(.hidden, for: .navigationBar)
    }

    private func deleteWallet() {
        Task { @MainActor in
            do {
                try await walletManager.deleteWallet()
            } catch {
                walletActionError = error.userFacingWalletMessage
            }
        }
    }

}

// MARK: - Security Settings Section

struct SecuritySettingsSection: View {
    @ObservedObject var settings = SettingsManager.shared

    @State private var biometryNoun = "Face ID"
    @State private var biometryAvailable = true
    @State private var authError: String?

    var body: some View {
        LazyVStack(spacing: 0) {
            SettingsSectionGroup(nil) {
                Toggle(isOn: appLockBinding) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Require \(biometryNoun)")
                        Text("Ask for \(biometryNoun) when opening the wallet.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.horizontal, 4)
                .padding(.vertical, 14)
            }

            SettingsSectionFooter {
                VStack(alignment: .leading, spacing: 8) {
                    if let authError {
                        InlineNotice(message: authError, severity: .error)
                    }
                    if !biometryAvailable {
                        Text("Set a device passcode in iOS Settings to use App Lock.")
                    }
                    Text("Your seed phrase always requires authentication to reveal, even when App Lock is off.")
                }
            }
        }
        .task { refreshBiometry() }
    }

    /// Enabling first confirms with a live auth and reverts to off on failure —
    /// you can't switch on a lock you can't satisfy.
    private var appLockBinding: Binding<Bool> {
        Binding(
            get: { settings.appLockEnabled },
            set: { newValue in
                authError = nil
                guard newValue else {
                    settings.appLockEnabled = false
                    return
                }
                Task {
                    let ok = await AppLockManager.shared.authenticateForAppLockEnablement()
                    settings.appLockEnabled = ok
                    if !ok {
                        authError = "Authentication failed. App Lock was not enabled. Try turning it on again."
                    }
                }
            }
        )
    }

    private func refreshBiometry() {
        let context = LAContext()
        let available = context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
        biometryAvailable = available
        switch context.biometryType {
        case .faceID: biometryNoun = "Face ID"
        case .touchID: biometryNoun = "Touch ID"
        default: biometryNoun = available ? "your passcode" : "Face ID"
        }
    }
}

// MARK: - Shared Types

struct QRPayload: Identifiable {
    let id = UUID()
    let title: String
    let content: String
    /// The toast after Copy names what was copied ("Copied key"), since the
    /// sheet's title ("Your Key", "Receive Locked Ecash") doesn't read as one.
    let copiedMessage: String
}

private struct BitcoinSettingsView: View {
    @EnvironmentObject private var walletManager: WalletManager
    @State private var enabled: Bool
    @State private var server: String
    @State private var remind: Bool
    @State private var threshold: String

    init(preferences: BitcoinWallet.Preferences) {
        _enabled = State(initialValue: preferences.enabled)
        _server = State(initialValue: preferences.server)
        _remind = State(initialValue: preferences.reminderThreshold != nil)
        _threshold = State(initialValue: preferences.reminderThreshold.map(String.init) ?? "")
    }

    private var draft: BitcoinWallet.Preferences? {
        var preferences = walletManager.bitcoinPreferences
        preferences.enabled = enabled
        if enabled {
            guard let url = BitcoinWallet.Preferences.serverURL(server) else { return nil }
            preferences.server = url
            preferences.reminderThreshold = remind ? UInt64(threshold) : nil
            if remind && (preferences.reminderThreshold ?? 0) == 0 { return nil }
        }
        return preferences
    }

    var body: some View {
        Form {
            Section {
                Toggle("Enable Bitcoin wallet", isOn: $enabled)
                LabeledContent("Network", value: walletManager.bitcoinChain.description)
            } footer: {
                Text("Your recovery phrase also controls this Bitcoin wallet. Turning it off hides its balance and stops syncing.")
            }
            if enabled {
                Section {
                    BitcoinServerField(server: $server)
                    Button("Use default server") { server = walletManager.bitcoinChain.defaultServer }
                } header: {
                    Text("Esplora server")
                } footer: {
                    Text("This server can link your IP address, wallet addresses and transactions. A recovery scan queries more addresses. Changing servers applies to future requests.")
                }
                Section {
                    Toggle("Ecash balance reminder", isOn: $remind)
                    if remind {
                        LabeledContent("Above (sats)") {
                            TextField("Amount", text: $threshold)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                                .accessibilityLabel("Ecash threshold in sats")
                        }
                    }
                } footer: {
                    Text("Show a reminder on Wallet when your available ecash exceeds this amount. Each transfer needs your approval.")
                }
            }
            Section {
                Button("Save") {
                    guard let draft else { return }
                    Task { await walletManager.applyBitcoinPreferences(draft) }
                }
                .disabled(draft == nil || draft == walletManager.bitcoinPreferences || walletManager.isSyncingBitcoin)
            }
            if walletManager.canReceiveBitcoin {
                Section {
                    BitcoinSyncStatus()
                    Button("Sync now") { Task { await walletManager.syncBitcoinWallet() } }
                        .disabled(walletManager.isSyncingBitcoin || draft != walletManager.bitcoinPreferences)
                    Button("Deep rescan") {
                        var preferences = walletManager.bitcoinPreferences
                        preferences.scanGap = 100
                        Task { await walletManager.applyBitcoinPreferences(preferences) }
                    }
                    .disabled(walletManager.isSyncingBitcoin || draft != walletManager.bitcoinPreferences)
                } header: {
                    Text("Recovery")
                } footer: {
                    Text("Recovery checks receive and change addresses until it finds 20 unused addresses in a row on each branch. A deep rescan checks gaps of 100. For ecash, keep your mint URLs and deposit quote IDs with your backup.")
                }
            }
        }
        .navigationTitle("Bitcoin wallet")
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
    }
}

// MARK: - Restore Wallet View

struct RestoreWalletView: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @ObservedObject private var nostrBackupService = NostrMintBackupService.shared

    @State private var restore = RestoreFlowState()
    @State private var step: RestoreStep = .seed
    /// Back's job changes with the step in the same spot; see StepTapGate.
    @State private var backGate = StepTapGate()
    @State private var seedFieldFocused = false
    @State private var isRestoringSeed = false
    @State private var seedError: String?
    @State private var completionError: String?
    /// Set on the Continue tap until the restore is finished or has failed.
    @State private var isFinishing = false

    @State private var mintError: String?
    @State private var mintNoticeSeverity: ErrorSeverity = .info

    /// The restore mint-list channel carries successes ("Added 3 mint URLs…") and
    /// gentle advisories as well as real errors, so it sets a severity, not just text.
    private func setMintNotice(_ message: String?, severity: ErrorSeverity = .info) {
        mintError = message
        mintNoticeSeverity = severity
    }
    @FocusState private var mintFieldFocused: Bool

    private enum RestoreStep {
        case seed
        case mints
        case progress
    }

    var body: some View {
        ZStack {
            // Quiet cross-fade between restore steps — no lateral slide. This mirrors
            // OnboardingView's restore twin (which documents the horizontal push as
            // "jarring here"), and honors DESIGN.md rule #6: an in-place flow swap
            // cross-fades; only cross-screen pushes slide. The outgoing step
            // stops taking touches as it starts to go, so a quick tap cannot
            // focus its field and raise the keyboard over the arriving step.
            switch step {
            case .seed:
                seedStep
                    .transition(stepTransition)
            case .mints:
                mintStep
                    .transition(stepTransition)
            case .progress:
                progressStep
                    .transition(stepTransition)
            }
        }
        .animation(CashuMotion.stepSwap, value: step)
        .navigationTitle("Restore")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        // On the seed step Back simply leaves Restore, so the edge swipe that
        // leaves a page works there too. The later steps go back a step, not
        // out, so they take no swipe.
        .edgeSwipeBack(enabled: step == .seed && !isRestoringSeed)
        .toolbarBackground(.hidden, for: .navigationBar)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .navigationBarLeading) {
                // Forward-only on the restore/results screen — no back chevron there.
                if step != .progress {
                    Button(action: handleBackNavigation) {
                        Image(systemName: "chevron.left")
                            .toolbarIconTapTarget()
                    }
                    .disabled(isRestoringSeed)
                    .accessibilityLabel(step == .seed ? "Back" : "Back to seed phrase")
                    // Back from the mints becomes the leave on the seed step,
                    // in the same spot; a double tap goes back one step only.
                    .settlesBeforeTaps(after: step)
                }
            }
        }
    }

    private var stepTransition: AnyTransition {
        AnyTransition.opacity.combined(with: .leavesInert)
    }

    private var seedStep: some View {
        let canContinue = restore.seedEntry.isComplete && !restore.seedEntry.isReviewing && !isRestoringSeed

        // The same word-by-word field the onboarding step uses. This screen and
        // that one ask for the identical thing, so they ask for it the same way.
        return VStack(spacing: 16) {
            VStack(spacing: 6) {
                Text("Restore Wallet")
                    .font(.title.weight(.semibold))

                Text(SeedEntryCopy.subhead)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.top, 12)

            ScrollView {
                SeedWordEntryField(
                    entry: $restore.seedEntry,
                    isFocused: $seedFieldFocused,
                    notice: restore.seedNotice,
                    onOutcome: handleSeedOutcome,
                    onPaste: pasteMnemonicFromClipboard
                )
                .padding(.top, 24)
                .padding(.bottom, ScrollFadeMetrics.band)
            }
            .scrollDismissesKeyboard(.never)
            .scrollBounceBehavior(.basedOnSize)
            .scrollEdgeFade(bottom: 0)
            .frame(maxHeight: .infinity)

            if let seedError {
                ErrorBannerView(message: seedError, severity: .error)
                    .padding(.horizontal)
            }

            Button(action: initializeAndProceed) {
                LoadingButtonLabel(title: "Next", isLoading: isRestoringSeed)
            }
            .glassButton()
            .disabled(!canContinue)
            .accessibilityLabel("Next")
            .accessibilityValue(isRestoringSeed ? "In progress" : "")
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .padding(.top)
        .onAppear { seedFieldFocused = true }
        .onDisappear { seedFieldFocused = false }
        .onChange(of: restore.seedEntry.isReviewing) { _, reviewing in
            if !reviewing { restore.seedNotice = nil }
        }
    }

    private var mintStep: some View {
        VStack(spacing: 0) {
            // Fixed header — stays put below the nav bar / top safe area.
            VStack(spacing: 6) {
                Text("Restore Funds")
                    .font(.title2.weight(.semibold))

                Text("Add the mints you used before to recover funds from this seed.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 12)
            .padding(.bottom, 16)

            // Scrollable body — input + the staged mints the user has added.
            ScrollView {
                VStack(spacing: 20) {
                    VStack(spacing: 12) {
                        TextField("mint.example.com", text: $restore.mintUrlInput)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                            .textContentType(.URL)
                            .focused($mintFieldFocused)
                            .submitLabel(.done)
                            .onSubmit(addMintUrl)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 14)
                            .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 14))

                        HStack(spacing: 8) {
                            Button(action: addMintUrl) {
                                capsuleChipLabel("Add", systemImage: "plus")
                            }
                            .buttonStyle(.plain)
                            .disabled(restore.mintUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            .opacity(restore.mintUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.4 : 1)

                            Button(action: pasteMintUrlsFromClipboard) {
                                capsuleChipLabel("Paste", systemImage: "doc.on.clipboard")
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Paste mint URLs from clipboard")

                            Button(action: searchNostrMintBackups) {
                                capsuleChipLabel(
                                    nostrBackupService.isSearching ? "Searching…" : "Nostr",
                                    systemImage: "antenna.radiowaves.left.and.right"
                                )
                            }
                            .buttonStyle(.plain)
                            .disabled(nostrBackupService.isSearching)
                            .opacity(nostrBackupService.isSearching ? 0.4 : 1)
                            .accessibilityLabel("Find mints from your Nostr backup")
                        }
                    }
                    .padding(.horizontal)

                    BitcoinRestoreOption(restore: $restore)
                        .padding(.horizontal)
                    restoreMintList

                    if let mintError {
                        InlineNotice(message: mintError, severity: mintNoticeSeverity)
                            .padding(.horizontal)
                    }
                }
                .padding(.bottom, 8)
            }
            .scrollDismissesKeyboard(.interactively)
            // Tap anywhere off the field dismisses the keyboard. Guarded so the
            // first tap that focuses the field isn't immediately revoked.
            .simultaneousGesture(
                TapGesture().onEnded {
                    if mintFieldFocused { mintFieldFocused = false }
                }
            )
        }
        // Pinned footer — one Restore CTA, enabled once a mint is staged. Back is
        // the nav-bar chevron.
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 12) {
                Button(action: startRestoreFlow) {
                    Text(restore.restoreButtonTitle)
                }
                .glassButton()
                .disabled(!restore.canRestore)
                // Each step's CTA sits where the last step's was, so it waits
                // out the step swap, as onboarding's restore does.
                .settlesBeforeTaps()
                .padding(.horizontal)
            }
            .padding(.horizontal)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .background(.background)
        }
        .animation(CashuMotion.settle, value: mintError)
        .onAppear { mintFieldFocused = false }
    }

    /// Inline Liquid-Glass capsule chip (Add / Paste). Non-interactive glass so
    /// taps land reliably on the plain Button label; falls back to `.quaternary`
    /// below iOS 26. The leading SF Symbol is the affordance — inline chips are
    /// the documented exception to the iconless-CTA rule.
    private func capsuleChipLabel(_ title: String, systemImage: String) -> some View {
        Label(title, systemImage: systemImage)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.primary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .liquidGlass(in: Capsule())
            .contentShape(Capsule())
    }

    @ViewBuilder
    private var restoreMintList: some View {
        if !restore.mintsToRestore.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(restore.mintsToRestore.enumerated()), id: \.element) { index, url in
                    stagedMintRow(url: url)
                }
            }
            .padding(.horizontal)
        }
    }

    private func stagedMintRow(url: String) -> some View {
        RestoreStagedMintRow(url: url, iconUrl: restore.stagedMintIconUrls[url], name: restore.stagedMintNames[url] ?? shortenedURL(url)) { restore.mintsToRestore.removeAll { $0 == url } }
    }

    // MARK: - Restore Progress / Results (forward-only)

    private var restoreTotalRecovered: UInt64 {
        restore.recoveredTotal(confirmedBitcoin: walletManager.bitcoinSnapshot?.confirmed)
    }

    /// First mint currently restoring — used to keep it scrolled into view.
    private var currentRestoringUrl: String? {
        restore.restoringMints.first { url in
            if case .restoring = restore.restorePhases[url] { return true }
            return false
        }
    }

    private var restoreSubhead: String {
        if let status = restore.bitcoinStatus(error: walletManager.bitcoinSyncError) { return status }
        if !restore.allSettled { return "Recovering funds from your mints…" }
        return restoreTotalRecovered > 0
            ? "Here's what we recovered."
            : "No funds found on these mints."
    }

    private var progressStep: some View {
        VStack(spacing: 0) {
            if let completionError {
                InlineNotice(message: completionError, severity: .error)
                    .padding(.horizontal)
            }
            VStack(spacing: 6) {
                Text(restore.allSettled ? "Restore Complete" : "Restoring…")
                    .font(.title2.weight(.semibold))
                    .contentTransition(.opacity)

                Text(restoreSubhead)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)

                if restoreTotalRecovered > 0 {
                    Label("Recovered: \(AmountFormatter.grouped(restoreTotalRecovered)) sats", systemImage: "checkmark.circle.fill")
                        .font(.subheadline.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(.green)
                        .contentTransition(.numericText(value: Double(restoreTotalRecovered)))
                        .padding(.top, 2)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 12)
            .padding(.bottom, 16)
            .animation(CashuMotion.settle, value: restoreTotalRecovered)
            .animation(CashuMotion.settle, value: restore.allSettled)

            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 0) {
                        if restore.includeBitcoin { BitcoinSyncStatus() }
                        ForEach(restore.restoringMints, id: \.self) { url in
                            restoreProgressRow(url: url, phase: restore.restorePhases[url] ?? .pending)
                                .id(url)
                        }
                    }
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                }
                .onChange(of: currentRestoringUrl) { _, active in
                    guard let active else { return }
                    withAnimation(CashuMotion.settle) { proxy.scrollTo(active, anchor: .center) }
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            // Forward-only — Continue enables once every mint has settled.
            VStack(spacing: 12) {
                Text("If you restored a different seed, continuing replaces your previous wallet. Its backup is kept until you continue.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button(action: finishRestore) {
                    Text("Continue")
                }
                .glassButton()
                .disabled(!restore.allSettled)
                .settlesBeforeTaps()
                .padding(.horizontal)
            }
            .padding(.horizontal)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .background(.background)
        }
    }

    private func restoreProgressRow(url: String, phase: MintRestorePhase) -> some View {
        RestoreMintProgressRow(url: url, phase: phase, iconUrl: restore.stagedMintIconUrls[url], name: restore.stagedMintNames[url] ?? shortenedURL(url)) { retry(url) }
    }

    /// Twin of `OnboardingView.handleSeedOutcome`.
    private func handleSeedOutcome(_ outcome: SeedCommitOutcome) {
        if outcome != .ignored { restore.seedNotice = nil }
        guard outcome == .completed else { return }
        runSeedChecksum()
    }

    /// A checksum failure names no single word, so it hands back all twelve.
    private func runSeedChecksum() {
        if restore.reviewChecksum(validate: walletManager.validateMnemonic) { seedFieldFocused = false }
    }

    private func pasteMnemonicFromClipboard() {
        guard let content = UIPasteboard.general.string else {
            restore.seedNotice = SeedEntryNotice(message: SeedEntryCopy.pasteUnusable, severity: .caution)
            return
        }
        seedError = nil
        seedFieldFocused = restore.pasteSeed(content, validate: walletManager.validateMnemonic)
    }

    private func initializeAndProceed() {
        // Already normalised: every word was committed from the wordlist.
        let cleanedMnemonic = restore.seedEntry.phrase

        guard walletManager.validateMnemonic(cleanedMnemonic) else {
            runSeedChecksum()
            return
        }

        isRestoringSeed = true
        seedError = nil

        Task { @MainActor in
            defer { isRestoringSeed = false }

            do {
                try await walletManager.initializeRestoredWallet(mnemonic: cleanedMnemonic)
                restore.bitcoinServer = walletManager.bitcoinPreferences.server
                backGate.stepChanged()
                step = .mints
            } catch {
                seedError = "Couldn't open the wallet. \(error.userFacingWalletMessage)"
            }
        }
    }

    private func addMintUrl() {
        if addMintUrlToRestoreList(restore.mintUrlInput, showDuplicateError: true, showValidationError: true) {
            restore.mintUrlInput = ""
            mintFieldFocused = false
            HapticFeedback.selection()
        }
    }

    private func pasteMintUrlsFromClipboard() {
        guard let clipboardContent = UIPasteboard.general.string else {
            setMintNotice("Clipboard is empty.")
            return
        }

        let separators = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ",;"))
        let candidates = clipboardContent
            .components(separatedBy: separators)
            .filter { !$0.isEmpty }

        var addedCount = 0
        var invalidCount = 0

        for candidate in candidates {
            guard let normalized = normalizedMintURL(from: candidate) else {
                invalidCount += 1
                continue
            }

            if addMintUrlToRestoreList(normalized, showDuplicateError: false, showValidationError: false) {
                addedCount += 1
            }
        }

        if addedCount == 0 {
            setMintNotice(invalidCount > 0 ? "Nothing in the clipboard looked like a mint URL." : "No new mint URLs to add.")
        } else if invalidCount > 0 {
            setMintNotice("Added \(addedCount) mint URL\(addedCount == 1 ? "" : "s"). Skipped \(invalidCount) invalid.")
        } else {
            mintError = nil
        }
    }

    /// Look up the encrypted mint-list backup for this seed on the user's
    /// relays (NUT-27, fetched by cdk) and stage every mint it contains.
    private func searchNostrMintBackups() {
        HapticFeedback.selection()

        Task { @MainActor in
            do {
                let urls = try await nostrBackupService.fetchBackedUpMintURLs()
                var addedCount = 0
                for url in urls where addMintUrlToRestoreList(url, showDuplicateError: false, showValidationError: false) {
                    addedCount += 1
                }
                if urls.isEmpty {
                    setMintNotice("No Nostr mint backup found on your relays.", severity: .caution)
                } else if addedCount == 0 {
                    setMintNotice("Backup found — its mints are already in the list.")
                } else {
                    setMintNotice("Added \(addedCount) mint\(addedCount == 1 ? "" : "s") from your Nostr backup.")
                }
            } catch {
                // Through the shared mapper, never `localizedDescription` —
                // a relay failure here surfaced as a raw CDK FFI dump.
                setMintNotice(error.userFacingWalletMessage, severity: .error)
            }
        }
    }

    @discardableResult
    private func addMintUrlToRestoreList(_ rawUrl: String, showDuplicateError: Bool, showValidationError: Bool) -> Bool {
        guard let url = normalizedMintURL(from: rawUrl) else {
            if showValidationError {
                setMintNotice("That doesn't look like a mint URL.", severity: .caution)
            }
            return false
        }

        guard !restore.mintsToRestore.contains(url) else {
            if showDuplicateError {
                setMintNotice("This mint is already in the list.", severity: .caution)
            }
            return false
        }

        restore.mintsToRestore.append(url)
        mintError = nil
        fetchStagedMintInfo(url)
        return true
    }

    /// Pull the mint's name + logo through CDK so the staged row shows the
    /// mint's own profile pic. Best-effort failures leave the monogram fallback
    /// in place.
    private func fetchStagedMintInfo(_ url: String) {
        guard restore.stagedMintIconUrls[url] == nil, restore.stagedMintNames[url] == nil else { return }
        Task { @MainActor in
            guard let info = await walletManager.fetchMintPreviewInfo(url: url) else { return }
            if let icon = info.iconUrl, !icon.isEmpty { restore.stagedMintIconUrls[url] = icon }
            if let name = info.name, !name.isEmpty { restore.stagedMintNames[url] = name }
        }
    }

    /// Snapshot the staged mints and move to the dedicated restore screen, which
    /// runs the recovery and shows per-mint progress + results.
    private func startRestoreFlow() {
        mintFieldFocused = false
        restore.scanningBitcoin = restore.includeBitcoin
        restore.restoringMints = restore.mintsToRestore
        restore.restorePhases = Dictionary(uniqueKeysWithValues: restore.mintsToRestore.map { ($0, .pending) })
        step = .progress
        runRestore()
    }

    private func runRestore() {
        if restore.scanningBitcoin {
            Task {
                await walletManager.restoreBitcoinWallet(server: restore.bitcoinServer)
                restore.scanningBitcoin = false
            }
        }
        Task { @MainActor in
            for url in restore.restoringMints {
                if case .recovered = restore.restorePhases[url] { continue }   // keep successes on retry-all
                withAnimation(CashuMotion.settle) { restore.restorePhases[url] = .restoring }
                do {
                    let result = try await walletManager.restoreFromMint(url: url)
                    withAnimation(CashuMotion.settle) { restore.restorePhases[url] = .recovered(result) }
                } catch {
                    withAnimation(CashuMotion.settle) { restore.restorePhases[url] = .failed(error.userFacingWalletMessage) }
                    AppLogger.wallet.error("Restore error for \(url): \(error)")
                }
            }
        }
    }

    private func retry(_ url: String) {
        // One restore per tap: a second tap on the leaving Retry finds the
        // mint already restoring.
        guard case .failed = restore.restorePhases[url] else { return }
        withAnimation(CashuMotion.settle) { restore.restorePhases[url] = .restoring }
        Task { @MainActor in
            do {
                let result = try await walletManager.restoreFromMint(url: url)
                withAnimation(CashuMotion.settle) { restore.restorePhases[url] = .recovered(result) }
            } catch {
                withAnimation(CashuMotion.settle) { restore.restorePhases[url] = .failed(error.userFacingWalletMessage) }
                AppLogger.wallet.error("Retry restore error for \(url): \(error)")
            }
        }
    }

    private func finishRestore() {
        // One finish per tap: a second Continue while the first is still
        // finishing would run the wallet switch again and close the page twice.
        guard !isFinishing else { return }
        isFinishing = true
        completionError = nil
        Task { @MainActor in
            if await walletManager.completeRestore() { dismiss() }
            else {
                completionError = walletManager.errorMessage
                isFinishing = false
            }
        }
    }

    private func handleBackNavigation() {
        guard backGate.isSettled else { return }
        HapticFeedback.selection()
        if step == .seed {
            dismiss()
        } else {
            goBackToSeed()
        }
    }

    private func goBackToSeed() {
        restore.mintsToRestore.removeAll()
        mintError = nil
        backGate.stepChanged()
        step = .seed
    }

    private func normalizedWords(from phrase: String) -> [String] {
        phrase
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .split(whereSeparator: { $0.isWhitespace })
            .map(String.init)
    }

    private func normalizedMintURL(from rawUrl: String) -> String? {
        RestoreFlowState.normalizedMintURL(from: rawUrl)
    }

    private func shortenedURL(_ url: String) -> String {
        var shortened = url
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")

        if shortened.hasSuffix("/") {
            shortened = String(shortened.dropLast())
        }

        return shortened
    }
}

// MARK: - QR Code Detail Sheet

struct QRCodeDetailSheet: View {
    let title: String
    let content: String
    /// Names what was copied ("Copied connection code"). The title can't stand
    /// in for it: "Copied wallet connect" or "Copied your key" read wrong.
    let copiedMessage: String
    /// The content can spend or sign (a Wallet Connect code), so a copy stays
    /// on this phone and expires, as seed phrases and private keys do.
    var secret = false
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                Text(title)
                    .font(.title2.weight(.semibold))
                    .multilineTextAlignment(.center)

                QRCodeView(content: content, showControls: false, staticOnly: true)
                    .padding()
                    .frame(width: 280, height: 280)
                    .background(Color.white)
                    .clipShape(.rect(cornerRadius: 16))
                    // Every shareable QR answers a long press with Copy and
                    // Share, as the payment QRs do (`PaymentCodeCard`).
                    .contextMenu {
                        Button(action: copyToClipboard) {
                            Label("Copy", systemImage: "doc.on.doc")
                        }
                        ShareLink(item: content) {
                            Label("Share", systemImage: "square.and.arrow.up")
                        }
                    }
                    .padding(.top, 24)

                // The fixed 8…6 cut every opaque string uses; Copy and
                // Share carry the whole value.
                Text(PaymentRequestDecoder.middleTruncated(content))
                    .cashuText(.monoDisplay)
                    // Two codes can share their first 8 and last 6 characters
                    // (a Wallet Connect code before and after a reset), so
                    // automation tells them apart by a short fingerprint. The
                    // value itself stays off the screen and out of the tree.
                    .accessibilityIdentifier("qr-sheet-content-" + contentFingerprint)
                    .padding(.top, 16)

                HStack(spacing: 12) {
                    Button(action: copyToClipboard) {
                        Text("Copy")
                    }
                    .flatSheetSecondaryButton()

                    ShareLink(item: content) {
                        Text("Share")
                    }
                    .glassButton()
                }
                .padding(.top, 24)
            }
            .padding(.horizontal, 24)
            .padding(.top, 20)
            .padding(.bottom, 16)
            .contentFitMeasured { contentHeight = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .contentFitDetent(contentHeight, estimate: 480, navigationBar: false)
        .compactBottomSheetSurface()
        .presentationDragIndicator(.visible)
    }

    private var contentFingerprint: String {
        String(Data(content.utf8).sha256().hexEncodedString.prefix(12))
    }

    private func copyToClipboard() {
        if secret {
            Clipboard.copySecret(content, confirmation: copiedMessage)
        } else {
            Clipboard.copy(content, confirmation: copiedMessage)
        }
    }
}

// MARK: - Import P2PK Sheet

struct ImportP2PKSheet: View {
    let onImport: (String) throws -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var nsecText = ""
    @State private var validationError: String?
    @State private var submitted = false

    private var trimmed: String {
        nsecText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Text("Paste a private key (nsec) to add it. You'll be able to claim ecash locked to it.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 4)
                    .padding(.top, 8)

                HStack(spacing: 10) {
                    TextField("nsec1…", text: $nsecText)
                        .font(.system(.body, design: .monospaced))
                        // ASCII keyboard, and nothing the keyboard can learn
                        // the key from or offer it back later.
                        .privateKeyEntry()
                        // Return imports, as Import Nostr Key's return submits.
                        .onSubmit { if !trimmed.isEmpty { importKey() } }

                    Button(action: { nsecText.isEmpty ? paste() : clear() }) {
                        // Padding expands the hit area; the negative outer
                        // padding cancels the layout growth so the field row
                        // keeps its height.
                        Image(systemName: nsecText.isEmpty ? "doc.on.clipboard" : "xmark.circle.fill")
                            .font(.body.weight(.medium))
                            .foregroundStyle(.secondary)
                            .padding(10)
                            .contentShape(Rectangle())
                            .padding(-10)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(nsecText.isEmpty ? "Paste" : "Clear")
                }
                .padding(14)
                .liquidGlass(in: RoundedRectangle(cornerRadius: 12))

                if let validationError {
                    InlineNotice(message: validationError, severity: .error)
                        .padding(.horizontal, 4)
                        .transition(.opacity)
                }

                Spacer(minLength: 0)

                Button(action: importKey) {
                    Text("Import key")
                }
                .glassButton()
                .disabled(trimmed.isEmpty)
            }
            .padding(.horizontal)
            .padding(.bottom, 16)
            .animation(CashuMotion.crossFade, value: validationError)
            .navigationTitle("Import a key")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .flatBottomSheetSurface()
    }

    private func paste() {
        if let clip = UIPasteboard.general.string {
            HapticFeedback.selection()
            nsecText = clip.trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }

    private func clear() {
        HapticFeedback.selection()
        nsecText = ""
        validationError = nil
    }

    private func importKey() {
        // One import per sheet: a cheap guard against a second submit
        // importing the key again and failing as a duplicate.
        guard !submitted, validate() else { return }
        do {
            try onImport(trimmed)
            submitted = true
            dismiss()
        } catch {
            validationError = ActionErrorMessages.message(for: error, context: .keyImport)
        }
    }

    private func validate() -> Bool {
        validationError = nil
        guard trimmed.lowercased().hasPrefix("nsec1") else {
            validationError = "That doesn't look like an nsec key. It should start with “nsec1”."
            return false
        }
        return true
    }
}

// MARK: - Backup View

struct BackupView: View {
    @EnvironmentObject var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showWords = false
    @State private var contentHeight: CGFloat = 0


    var body: some View {
        let words = walletManager.getMnemonicWords()

        VStack(spacing: 24) {
            Text("Backup Wallet")
                .font(.title2.weight(.semibold))

            Text(showWords
                 ? "Write down these words in order and store them somewhere safe. Do not share them with anyone."
                 : "Your recovery phrase is the only way to restore your wallet. Keep it private and stored somewhere safe. Never share it with anyone.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            if showWords {
                ScrollView {
                    RecoveryWordGrid(words: words, boxed: true)
                }
                .frame(maxHeight: 260)
                // Reduce Motion keeps the fade and drops the rise.
                .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .bottom)))
            }

            // Reveal is the sheet's one primary action; once the words are
            // showing, Copy is a quieter follow-up and drops to the secondary
            // style, as on the private-key sheet.
            if showWords {
                // Arrives where Reveal was: the second tap of a double tap
                // must not copy the phrase.
                Button("Copy Recovery Phrase") { copyToClipboard() }
                    .flatSheetSecondaryButton()
                    .settlesBeforeTaps()
            } else {
                // Copy takes this spot once the words show; the leaving Reveal
                // stops taking touches, so a tap meant for Copy is not taken
                // as a second Reveal.
                Button("Reveal Recovery Phrase") { revealWords() }
                    .glassButton()
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 20)
        .contentFitMeasured { contentHeight = $0 }
        .contentFitDetent(
            contentHeight,
            estimate: showWords ? 460 : 250,
            navigationBar: false,
            step: showWords,
            stepResize: .milliseconds(300)
        )
        .presentationDragIndicator(.visible)
        .flatBottomSheetSurface()
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: showWords)
    }

    /// Revealing always requires authentication, regardless of the App Lock setting.
    private func revealWords() {
        Task {
            if await AppLockManager.shared.authenticate(reason: "Reveal your seed phrase") {
                showWords = true
            }
        }
    }

    private func copyToClipboard() {
        Task {
            guard await AppLockManager.shared.authenticate(reason: "Copy your seed phrase") else { return }
            let words = walletManager.getMnemonicWords().joined(separator: " ")
            Clipboard.copySecret(words, confirmation: "Copied recovery phrase")
        }
    }
}

// MARK: - iCloud Backup Settings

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

// MARK: - Mint Picker Sheet

struct MintPickerSheet: View {
    var title: String = "Select Mint"
    let mints: [MintInfo]
    @Binding var selectedMintUrl: String?
    let onSelect: (String) -> Void
    var mintSubtitle: ((MintInfo) -> String)? = nil

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(mints, id: \.url) { mint in
                Button {
                    // Selection is confirmed by the server round-trip in
                    // onSelect; writing it here would show a mint the server
                    // never accepted.
                    HapticFeedback.selection()
                    onSelect(mint.url)
                    dismiss()
                } label: {
                    MintPickerRow(mint: mint,
                                  subtitle: mintSubtitle?(mint) ?? (SettingsManager.shared.formatAmountBalance(mint.balance) + " sat"),
                                  isSelected: selectedMintUrl == mint.url,
                                  truncatesSubtitle: mintSubtitle != nil,
                                  usesMonogram: true,
                                  subtitleIsAmount: mintSubtitle == nil,
                                  // A subtitle that is already the address
                                  // isn't repeated under the name.
                                  address: mintSubtitle == nil
                                      ? MintInfo.distinguishingAddress(for: mint, among: mints) : nil)
                    .contentShape(Rectangle())
                }
                .listRowSeparator(.hidden)
                .listRowBackground(Color.clear)
                .buttonStyle(.plain)
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(Color.clear)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
        }
        .compactBottomSheetSurface()
        .presentationDetents([.medium, .large])
    }
}

// MARK: - Import Nsec Sheet

/// Imports a custom Nostr key on the same content-fit sheet recipe as
/// `BackupView` and `PrivateKeyRevealSheet`: in-content title, secondary copy,
/// one primary CTA, dismissed by drag. Two faces on one sheet — entry and the
/// replace-key confirmation — cross-fade while the sheet resizes between them,
/// instead of stacking an alert on top of the sheet.
struct ImportNsecSheet: View {
    @Binding var nsecText: String
    let replacementWarning: String
    /// Returns nil on success, or a message to render here. Reporting back keeps
    /// a decode failure visible instead of leaving it on the screen behind us.
    let onImport: () -> String?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dismiss) private var dismiss
    @State private var errorMessage: String?
    @State private var step: Step = .entry
    @State private var contentHeight: CGFloat = 0
    @FocusState private var fieldFocused: Bool

    private enum Step: Hashable { case entry, confirm, success }

    private var canImport: Bool {
        !nsecText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        VStack(spacing: 24) {
            switch step {
            case .entry: entryFace
            case .confirm: confirmFace
            case .success: successFace
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 20)
        .contentFitMeasured { contentHeight = $0 }
        .contentFitDetent(
            contentHeight,
            estimate: 300,
            navigationBar: false,
            step: [AnyHashable(step), AnyHashable(errorMessage)],
            stepResize: .milliseconds(300)
        )
        .presentationDragIndicator(.visible)
        .flatBottomSheetSurface()
        // The faces swap on the same staged fade as the other sheets that
        // change face, and the sheet resizes on the same beat.
        .animation(SharedAxis.animation(reduceMotion: reduceMotion), value: step)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: errorMessage)
    }

    /// The outgoing face is gone before the next one fades in, so the two are
    /// never legible at once. It stops taking touches as it leaves, so a
    /// second tap on Import cannot run the import again on the field it just
    /// cleared. Nothing moves, so Reduce Motion keeps it.
    private var faceTransition: AnyTransition {
        SharedAxis.fadeThrough
    }

    @ViewBuilder private var entryFace: some View {
        Group {
            Text("Import Key")
                .font(.title2.weight(.semibold))

            Text("Enter your nsec (Nostr private key) to use it for your Lightning address.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            VStack(spacing: 12) {
                // Field and action row copy the Add Mint form: a clear affordance
                // in the field, Paste as the secondary button beside the CTA.
                HStack(spacing: 10) {
                    TextField("nsec1…", text: $nsecText)
                        .font(.system(.body, design: .monospaced))
                        .accessibilityLabel("Nostr private key")
                        // ASCII keyboard, and nothing the keyboard can learn
                        // the key from or offer it back later.
                        .privateKeyEntry()
                        .focused($fieldFocused)
                        .onSubmit(review)
                        .onChange(of: nsecText) {
                            if errorMessage != nil { errorMessage = nil }
                        }

                    if !nsecText.isEmpty {
                        Button {
                            nsecText = ""
                            errorMessage = nil
                        } label: {
                            // Padding expands the hit area to 44pt; the negative
                            // padding outside the button keeps the row's height.
                            Image(systemName: "xmark.circle.fill")
                                .font(.body)
                                .foregroundStyle(.secondary)
                                .padding(12)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.borderless)
                        .padding(-12)
                        .accessibilityLabel("Clear")
                    }
                }
                .animation(.smooth(duration: 0.2), value: nsecText.isEmpty)
                .padding(.horizontal, 16)
                .padding(.vertical, 14)
                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 12))
            }

            HStack(spacing: 12) {
                Button("Paste", action: pasteFromClipboard)
                    .flatSheetSecondaryButton()
                    .accessibilityHint("Pastes an nsec key from the clipboard")

                Button("Review Import", action: review)
                    .glassButton()
                    .disabled(!canImport)
            }
            // Back from the confirm face, Paste and Review Import land where
            // Cancel and Import were, so they wait out the swap.
            .settlesBeforeTaps()

            // Under the buttons: the error answers a tap on Paste or Review
            // Import, and arriving here it moves neither.
            if let errorMessage {
                InlineNotice(message: errorMessage, severity: .error)
                    .transition(.opacity)
            }
        }
        .transition(faceTransition)
    }

    @ViewBuilder private var confirmFace: some View {
        Group {
            Text("Replace Nostr Key?")
                .font(.title2.weight(.semibold))

            Text(replacementWarning)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            HStack(spacing: 12) {
                Button("Cancel") { step = .entry }
                    .flatSheetSecondaryButton()

                Button("Import", action: confirmImport)
                    .glassButton()
            }
            // Import sits where Review Import was: the second tap of a double
            // tap must not replace the key.
            .settlesBeforeTaps()
        }
        .transition(faceTransition)
    }

    @ViewBuilder private var successFace: some View {
        Group {
            Text("Key Imported")
                .font(.title2.weight(.semibold))

            Image(systemName: "checkmark.circle.fill")
                .font(.statusGlyph)
                .foregroundStyle(ErrorSeverity.success.foreground)
                .accessibilityLabel("Success")

            Text("Your Nostr key was replaced with the imported key. Your Lightning address and npub.cash now come from this key.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            Button("Done") { dismiss() }
                .flatSheetSecondaryButton()
                // Arrives under the finger that pressed Import.
                .settlesBeforeTaps()
        }
        .transition(faceTransition)
    }

    private func pasteFromClipboard() {
        guard let text = UIPasteboard.general.string,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            errorMessage = "Clipboard is empty."
            return
        }
        nsecText = text.trimmingCharacters(in: .whitespacesAndNewlines)
        errorMessage = nil
    }

    private func review() {
        guard canImport, validateNsec() else { return }
        // Resign concurrently with the face swap — sequencing behind the
        // keyboard leaves the morph waiting on keyboard-blind geometry.
        fieldFocused = false
        step = .confirm
    }

    private func confirmImport() {
        // The key is imported once; the confirm face is gone after that.
        guard step == .confirm else { return }
        if let failure = onImport() {
            // Import failed: morph back to the entry face with the error
            // inline, where the field is available to fix it.
            errorMessage = failure
            step = .entry
        } else {
            step = .success
        }
    }

    private func validateNsec() -> Bool {
        errorMessage = nil
        let trimmed = nsecText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard trimmed.hasPrefix("nsec1") else {
            errorMessage = "Invalid format. nsec must start with 'nsec1'"
            return false
        }
        guard trimmed.count >= 59 else {
            errorMessage = "That doesn't look like a complete nsec. Check you copied the whole key and try again."
            return false
        }
        return true
    }
}

#Preview {
    NavigationStack {
        SettingsView()
            .environmentObject(WalletManager())
    }
}
