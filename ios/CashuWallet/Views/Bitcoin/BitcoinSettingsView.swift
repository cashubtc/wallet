import SwiftUI

/// Settings → Savings: the wallet's own on-chain Bitcoin. Shown only while
/// Savings is available (debug builds also show it without, for the debug
/// switch). Balance, the Pay from / Receive to defaults, the chain server,
/// coins, the watch-only descriptor, and Advanced (onchain-wallet.md §5).
struct BitcoinSettingsView: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @ObservedObject private var settings = SettingsManager.shared

    var body: some View {
        BitcoinSettingsContent(rail: rails.onchain)
    }
}

private struct BitcoinSettingsContent: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @ObservedObject var rail: OnchainPaymentRail
    @ObservedObject private var settings = SettingsManager.shared

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                if rail.isAvailable {
                    availableSections
                }
                #if DEBUG
                BitcoinDebugSection()
                #endif
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .refreshable { await rails.refreshOnchain() }
        .navigationTitle(PaymentSourceCopy.savings)
        .toolbarBackground(.hidden, for: .navigationBar)
        .accessibilityIdentifier("settings-savings-screen")
        .bottomSheetBackdropHost()
    }

    /// One direction's remembered source: a settings row (icon, title, value)
    /// that opens a native menu with the two sources.
    private func sourcePreferencePicker(
        title: String,
        icon: String,
        preference: Binding<PaymentPrivacy>,
        identifier: String
    ) -> some View {
        SettingsMenuPickerRow(
            title: title,
            icon: icon,
            value: PaymentSourceCopy.name(preference.wrappedValue),
            selection: preference,
            identifier: identifier
        ) {
            Text(PaymentSourceCopy.spending).tag(PaymentPrivacy.private)
            Text(PaymentSourceCopy.savings).tag(PaymentPrivacy.standard)
        }
    }

    @ViewBuilder
    private var availableSections: some View {
        SettingsSectionGroup(PaymentSourceCopy.savings) {
            BitcoinValueRow(
                title: "Savings balance",
                icon: "bitcoinsign.circle",
                value: AmountFormatter.sats(rail.balance.spendableSat, useBitcoinSymbol: settings.useBitcoinSymbol)
            )
            if rail.balance.pendingIncomingSat > 0 {
                BitcoinValueRow(
                    title: "Incoming",
                    icon: "clock",
                    value: AmountFormatter.sats(rail.balance.pendingIncomingSat, useBitcoinSymbol: settings.useBitcoinSymbol)
                )
            }
            BitcoinValueRow(title: "Status", icon: "arrow.triangle.2.circlepath", value: syncStatus)
        }

        SettingsSectionGroup("Defaults") {
            sourcePreferencePicker(
                title: PaymentSourceCopy.listTitle(.send),
                icon: "arrow.up.right",
                preference: $settings.sendPrivacyPreference,
                identifier: "settings-savings-pay-from"
            )
            sourcePreferencePicker(
                title: PaymentSourceCopy.listTitle(.receive),
                icon: "arrow.down.left",
                preference: $settings.receivePrivacyPreference,
                identifier: "settings-savings-receive-to"
            )
        }
        SettingsSectionFooter {
            Text(BitcoinSettingsCopy.defaultsFooter)
        }

        SettingsSectionGroup("Server") {
            BitcoinNavRow(title: "Server", icon: "server.rack", value: rail.server?.host ?? "None") {
                BitcoinServerSettingsView(rail: rail)
            }
        }
        SettingsSectionFooter {
            Text(BitcoinSettingsCopy.serverPrivacyFooter)
        }

        SettingsSectionGroup("Coins") {
            BitcoinNavRow(title: "Coins", icon: "circle.grid.2x2", value: nil) {
                BitcoinCoinsView(rail: rail)
            }
            BitcoinNavRow(title: "Export public descriptor", icon: "eye", value: nil) {
                BitcoinDescriptorExportView(rail: rail)
            }
        }
        SettingsSectionFooter {
            Text(BitcoinSettingsCopy.descriptorFooter)
        }

        SettingsSectionGroup("Advanced") {
            BitcoinNavRow(title: "Advanced", icon: "gearshape.2", value: rail.network?.displayName) {
                BitcoinAdvancedSettingsView(rail: rail)
            }
        }
    }

    private var syncStatus: String {
        if rail.isFullScanning { return "Scanning the chain…" }
        if rail.isSyncing { return "Syncing…" }
        if let error = rail.syncError { return error }
        guard let last = rail.lastSyncedAt else { return rail.isLoaded ? "Not synced yet" : "Opening…" }
        return "Synced \(last.formatted(.relative(presentation: .named)))"
    }
}

enum BitcoinSettingsCopy {
    /// The Settings row's supporting text.
    static let rowSupportingText = "Your own Bitcoin: server, coins, backup"
    static let defaultsFooter = "Spending pays through your mint. Savings uses your own Bitcoin; its payments are public on the Bitcoin network. You can change it on each payment."
    static let serverPrivacyFooter = "Your Bitcoin addresses and balance are visible to this server. Use your own for full privacy."
    static let descriptorFooter = "Lets apps watch this wallet. It can't spend."
}

// MARK: - Rows

private struct BitcoinValueRow: View {
    let title: String
    let icon: String
    let value: String

    var body: some View {
        HStack(spacing: 14) {
            SettingsRowIcon(systemName: icon)
            Text(title)
                .foregroundStyle(.primary)
            Spacer(minLength: 8)
            Text(value)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.trailing)
                .monospacedDigit()
        }
        .font(.body)
        .padding(.horizontal, 4)
        .padding(.vertical, 14)
        .accessibilityElement(children: .combine)
    }
}

private struct BitcoinNavRow<Destination: View>: View {
    let title: String
    let icon: String
    let value: String?
    @ViewBuilder let destination: () -> Destination

    var body: some View {
        NavigationLink {
            destination()
        } label: {
            HStack(spacing: 14) {
                SettingsRowIcon(systemName: icon)
                Text(title)
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
                if let value {
                    Text(value)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.tertiary)
            }
            .font(.body)
            .padding(.horizontal, 4)
            .padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
    }
}

// MARK: - Server

struct BitcoinServerSettingsView: View {
    @ObservedObject var rail: OnchainPaymentRail
    @State private var input = ""
    @State private var inputError: String?
    @State private var test: TestState = .idle

    private enum TestState: Equatable {
        case idle
        case testing
        case reachable(height: UInt32)
        case failed(String)
    }

    private var network: OnchainNetwork? { rail.network }

    private var customServer: OnchainChainServer? {
        network.flatMap(OnchainRailSettings.shared.customServer(for:))
    }

    private var parsedInput: OnchainChainServer? { OnchainChainServer.parse(input) }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                SettingsSectionGroup("In use") {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(rail.server?.url ?? "No server for this network")
                            .font(.body)
                            .textSelection(.enabled)
                        Text(serverCaption)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 4)
                    .padding(.vertical, 14)
                    .accessibilityElement(children: .combine)
                }
                SettingsSectionFooter {
                    Text(BitcoinSettingsCopy.serverPrivacyFooter)
                }

                SettingsSectionGroup("Your server") {
                    TextField("https://… or ssl://host:port", text: $input)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .submitLabel(.done)
                        .onSubmit(save)
                        .padding(14)
                        .liquidGlass(in: RoundedRectangle(cornerRadius: 14))
                        .accessibilityLabel("Server address")
                        .onChange(of: input) { _, _ in
                            inputError = nil
                            test = .idle
                        }

                    if let inputError {
                        InlineNotice(message: inputError, severity: .error)
                            .padding(.top, 8)
                    }

                    Color.clear.frame(height: 8)

                    actionRow("Save", systemImage: "checkmark.circle", disabled: input.isEmpty, action: save)
                    actionRow(testTitle, systemImage: "network", disabled: test == .testing, action: testConnection)
                    if customServer != nil {
                        actionRow("Use the default server", systemImage: "arrow.counterclockwise", disabled: false) {
                            Task { await rail.setCustomServer(nil) }
                            input = ""
                            test = .idle
                        }
                    }
                }
                SettingsSectionFooter {
                    Text("Esplora: an https:// address. Electrum: ssl://host:port.")
                }

                if case .reachable(let height) = test {
                    InlineNotice(message: "Connected. The chain is at block \(height.formatted()).", severity: .success)
                        .padding(.horizontal, 6)
                } else if case .failed(let message) = test {
                    InlineNotice(message: message, severity: .error)
                        .padding(.horizontal, 6)
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
            .animation(CashuMotion.crossFade, value: test)
        }
        .navigationTitle("Server")
        .toolbarBackground(.hidden, for: .navigationBar)
        .onAppear { input = customServer?.url ?? "" }
    }

    private var serverCaption: String {
        guard let server = rail.server else { return "Set your own below." }
        let kind = server.kindName
        return customServer == nil ? "\(kind) · Default" : "\(kind) · Yours"
    }

    private var testTitle: String {
        test == .testing ? "Testing…" : "Test connection"
    }

    private func actionRow(_ title: String, systemImage: String, disabled: Bool, action: @escaping () -> Void) -> some View {
        Button {
            HapticFeedback.selection()
            action()
        } label: {
            HStack(spacing: 14) {
                SettingsRowIcon(systemName: systemImage)
                Text(title).foregroundStyle(.primary)
                Spacer(minLength: 8)
                if title == testTitle, test == .testing {
                    ProgressView().controlSize(.small)
                }
            }
            .font(.body)
            .padding(.horizontal, 4)
            .padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.5 : 1)
    }

    private func save() {
        guard let server = parsedInput else {
            inputError = "That isn't a server address. Use https://… for Esplora or ssl://host:port for Electrum."
            return
        }
        guard let network, server.isAllowed(on: network) else {
            inputError = OnchainChainServer.cleartextRefusal
            return
        }
        Task {
            await rail.setCustomServer(server)
            ConfirmationToast.show("Server saved")
        }
    }

    private func testConnection() {
        let target: OnchainChainServer?
        if input.trimmingCharacters(in: .whitespaces).isEmpty {
            target = rail.server
        } else {
            target = parsedInput
        }
        guard let target else {
            inputError = "That isn't a server address. Use https://… for Esplora or ssl://host:port for Electrum."
            return
        }
        guard let network, target.isAllowed(on: network) else {
            inputError = OnchainChainServer.cleartextRefusal
            return
        }
        test = .testing
        Task { @MainActor in
            do {
                let height = try await rail.testConnection(target)
                test = .reachable(height: height)
                HapticFeedback.notification(.success)
            } catch {
                test = .failed(OnchainPaymentRail.message(for: error))
                HapticFeedback.notification(.error)
            }
        }
    }
}

// MARK: - Coins

/// Settings → Bitcoin → Coins: every unspent coin, with Freeze. A frozen
/// coin is never spent until it is unfrozen.
struct BitcoinCoinsView: View {
    @ObservedObject var rail: OnchainPaymentRail
    @ObservedObject private var settings = SettingsManager.shared
    @State private var coins: [OnchainCoin] = []
    @State private var isLoading = true
    @State private var errorMessage: String?

    var body: some View {
        List {
            if isLoading && coins.isEmpty {
                ProgressView().frame(maxWidth: .infinity)
            } else if let errorMessage, coins.isEmpty {
                Text(errorMessage).foregroundStyle(.secondary)
            } else if coins.isEmpty {
                Text("No coins yet. Bitcoin you receive to Savings shows up here.")
                    .foregroundStyle(.secondary)
            } else {
                Section {
                    ForEach(coins) { coin in
                        Toggle(isOn: Binding(
                            get: { coin.isFrozen },
                            set: { frozen in setFrozen(frozen, coin: coin) }
                        )) {
                            OnchainCoinSummary(coin: coin, tipHeight: rail.snapshot.tipHeight)
                        }
                        .accessibilityLabel("Freeze coin of \(AmountFormatter.satsParts(coin.amount, useBitcoinSymbol: false).spoken)")
                    }
                } footer: {
                    Text("Switch a coin on to freeze it. Frozen coins are never used to pay, until you unfreeze them.")
                }
            }
            if let errorMessage, !coins.isEmpty {
                Section {
                    InlineNotice(message: errorMessage, severity: .error)
                }
            }
        }
        .navigationTitle("Coins")
        .task { await load() }
        .refreshable { await load() }
    }

    private func load() async {
        isLoading = true
        defer { isLoading = false }
        do {
            coins = try await rail.coins()
            errorMessage = nil
        } catch {
            errorMessage = OnchainPaymentRail.message(for: error)
        }
    }

    private func setFrozen(_ frozen: Bool, coin: OnchainCoin) {
        HapticFeedback.selection()
        Task { @MainActor in
            do {
                try await rail.setFrozen(frozen, coin: coin)
                await load()
            } catch {
                errorMessage = OnchainPaymentRail.message(for: error)
            }
        }
    }
}

// MARK: - Descriptor export

/// The watch-only descriptors (public keys only), to copy or share.
struct BitcoinDescriptorExportView: View {
    @ObservedObject var rail: OnchainPaymentRail
    @State private var descriptors: OnchainPublicDescriptors?
    @State private var errorMessage: String?

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                if let descriptors {
                    SettingsSectionGroup("Receive") {
                        descriptorText(descriptors.external)
                    }
                    SettingsSectionGroup("Change") {
                        descriptorText(descriptors.internal)
                    }
                    SettingsSectionFooter {
                        Text(BitcoinSettingsCopy.descriptorFooter)
                    }
                    HStack(spacing: 12) {
                        Button("Copy") {
                            UIPasteboard.general.string = descriptors.exportText
                            HapticFeedback.notification(.success)
                            ConfirmationToast.show("Copied descriptor")
                        }
                        .flatSheetSecondaryButton()
                        ShareLink(item: descriptors.exportText) {
                            Text("Share")
                        }
                        .flatSheetSecondaryButton()
                    }
                    .padding(.top, 8)
                } else if let errorMessage {
                    InlineNotice(message: errorMessage, severity: .error)
                        .padding(.top, 16)
                } else {
                    ProgressView()
                        .frame(maxWidth: .infinity)
                        .padding(.top, 32)
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .navigationTitle("Public Descriptor")
        .toolbarBackground(.hidden, for: .navigationBar)
        .task {
            do {
                descriptors = try await rail.publicDescriptors()
            } catch {
                errorMessage = OnchainPaymentRail.message(for: error)
            }
        }
    }

    private func descriptorText(_ text: String) -> some View {
        Text(text)
            .font(.footnote)
            .textSelection(.enabled)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 4)
            .padding(.vertical, 12)
    }
}

// MARK: - Advanced

struct BitcoinAdvancedSettingsView: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @ObservedObject var rail: OnchainPaymentRail
    @State private var networkOverride: OnchainNetwork? = OnchainRailSettings.shared.networkOverride
    @State private var showRescanConfirm = false
    @State private var isRescanning = false
    @State private var errorMessage: String?

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                SettingsSectionGroup("Network") {
                    SettingsMenuPickerRow(
                        title: "Network",
                        icon: "network",
                        value: networkOverride?.displayName ?? "Automatic",
                        selection: Binding(
                            get: { networkOverride },
                            set: { value in
                                networkOverride = value
                                OnchainRailSettings.shared.networkOverride = value
                                rails.reevaluate()
                            }
                        ),
                        identifier: "settings-bitcoin-network"
                    ) {
                        Text("Automatic").tag(OnchainNetwork?.none)
                        ForEach(OnchainNetwork.allCases) { network in
                            Text(network.displayName).tag(Optional(network))
                        }
                    }
                }
                SettingsSectionFooter {
                    Text("Automatic follows your mint. Each network keeps its own wallet. Now on \(rail.network?.displayName ?? "none").")
                }

                SettingsSectionGroup("Wallet") {
                    Button {
                        HapticFeedback.selection()
                        showRescanConfirm = true
                    } label: {
                        HStack(spacing: 14) {
                            SettingsRowIcon(systemName: "arrow.clockwise")
                            Text(isRescanning ? "Rescanning…" : "Rescan wallet")
                                .foregroundStyle(.primary)
                            Spacer(minLength: 8)
                            if isRescanning || rail.isFullScanning {
                                ProgressView().controlSize(.small)
                            }
                        }
                        .font(.body)
                        .padding(.horizontal, 4)
                        .padding(.vertical, 14)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(isRescanning || rail.isFullScanning)
                }
                SettingsSectionFooter {
                    Text("Scans the blockchain again from the start, using your server. Use it if a payment is missing.")
                }

                if let errorMessage {
                    InlineNotice(message: errorMessage, severity: .error)
                        .padding(.horizontal, 6)
                }
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .navigationTitle("Advanced")
        .toolbarBackground(.hidden, for: .navigationBar)
        .backdropSheet(isPresented: $showRescanConfirm) {
            ActionConfirmationSheet(
                title: "Rescan wallet?",
                message: "The wallet forgets what it knows about the chain and scans it again. Your Bitcoin stays where it is. This can take a few minutes.",
                actionLabel: "Rescan",
                destructive: false
            ) {
                rescan()
            }
        }
        .bottomSheetBackdropHost()
    }

    private func rescan() {
        isRescanning = true
        errorMessage = nil
        Task { @MainActor in
            defer { isRescanning = false }
            do {
                try await rail.rescan()
            } catch {
                errorMessage = OnchainPaymentRail.message(for: error)
            }
        }
    }
}

// MARK: - Menu picker row

/// A settings row (optional icon, title, current value) that opens a native
/// menu to pick the value. A bare `.menu` `Picker` outside a `List` drops its
/// label and shows only the value, centred; this keeps the row's shape.
struct SettingsMenuPickerRow<Value: Hashable, Options: View>: View {
    let title: String
    var icon: String? = nil
    let value: String
    @Binding var selection: Value
    let identifier: String
    @ViewBuilder let options: () -> Options

    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        Menu {
            Picker(title, selection: $selection, content: options)
        } label: {
            HStack(spacing: 14) {
                if let icon {
                    SettingsRowIcon(systemName: icon)
                }
                Text(title)
                    .foregroundStyle(isEnabled ? .primary : .secondary)
                Spacer(minLength: 8)
                Text(value)
                    .foregroundStyle(.secondary)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.tertiary)
            }
            .font(.body)
            .padding(.horizontal, 4)
            .padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .simultaneousGesture(TapGesture().onEnded { if isEnabled { HapticFeedback.selection() } })
        .accessibilityLabel(title)
        .accessibilityValue(value)
        .accessibilityIdentifier(identifier)
    }
}

// MARK: - Debug

#if DEBUG
/// Debug builds only: turn the on-chain rail on without an on-chain mint, on
/// a chosen network (mutinynet for end-to-end tests). Launch arguments
/// `-onchainDebugForceNetwork` and `-onchainDebugEsploraURL` override it.
struct BitcoinDebugSection: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @State private var enabled = OnchainRailSettings.shared.debugForceEnabled
    @State private var network = OnchainRailSettings.shared.debugForcedNetworkSetting
    /// A launch argument already forces the rail; the switch shows that.
    private let launchForced = OnchainRailSettings.shared.debugLaunchForcedNetwork

    var body: some View {
        VStack(spacing: 0) {
            SettingsSectionGroup("Debug") {
                Toggle(isOn: Binding(
                    get: { enabled || launchForced != nil },
                    set: { value in
                        enabled = value
                        OnchainRailSettings.shared.debugForceEnabled = value
                        rails.reevaluate()
                    }
                )) {
                    HStack(spacing: 14) {
                        SettingsRowIcon(systemName: "ladybug")
                        Text("Use on-chain without an on-chain mint")
                    }
                }
                .accessibilityLabel("Use on-chain without an on-chain mint")
                .padding(.horizontal, 4)
                .padding(.vertical, 14)
                .disabled(launchForced != nil)
                .accessibilityIdentifier("settings-bitcoin-debug-force")

                SettingsMenuPickerRow(
                    title: "Network",
                    icon: "network",
                    value: (launchForced ?? network).displayName,
                    selection: Binding(
                        get: { launchForced ?? network },
                        set: { value in
                            network = value
                            OnchainRailSettings.shared.debugForcedNetworkSetting = value
                            rails.reevaluate()
                        }
                    ),
                    identifier: "settings-bitcoin-debug-network"
                ) {
                    ForEach(OnchainNetwork.allCases) { network in
                        Text(network.displayName).tag(network)
                    }
                }
                .disabled(!enabled || launchForced != nil)
            }
            SettingsSectionFooter {
                Text(debugFooter)
            }
        }
    }

    private var debugFooter: String {
        let settings = OnchainRailSettings.shared
        var lines = ["Debug builds only. Signet uses mutinynet (https://mutinynet.com/api)."]
        if let forced = settings.debugLaunchForcedNetwork {
            lines.append("Launch argument forces \(forced.displayName).")
        }
        if settings.debugLaunchEsploraURL != nil {
            lines.append("Launch argument sets the Esplora server.")
        }
        return lines.joined(separator: " ")
    }
}
#endif
