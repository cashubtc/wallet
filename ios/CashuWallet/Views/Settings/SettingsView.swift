import SwiftUI

struct SettingsView: View {
    @EnvironmentObject var walletManager: WalletManager
    /// Settings → Savings exists only while the on-chain rail is available.
    @EnvironmentObject private var rails: PaymentRailRegistry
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
                    navRow("Contactless", icon: "wave.3.right") {
                        ContactlessSettingsView()
                    }
                    navRow("Lightning", icon: "bolt.fill") {
                        lightningDetailView
                    }
                    savingsRow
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

    /// Settings → Savings (onchain-wallet.md §5): a plain row like its
    /// neighbours; the Savings switch lives inside.
    private var savingsRow: some View {
        navRow(PaymentSourceCopy.savings, icon: "bitcoinsign.circle") {
            BitcoinSettingsView()
        }
        .accessibilityIdentifier("settings-savings-row")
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
                .wallet(walletManager)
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

#if DEBUG
#Preview {
    NavigationStack {
        SettingsView()
            .wallet(WalletManager())
            .environmentObject(PaymentRailRegistry.preview())
    }
}
#endif
