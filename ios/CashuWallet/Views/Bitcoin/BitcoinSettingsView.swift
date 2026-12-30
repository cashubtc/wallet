import SwiftUI

/// Settings → Savings: the wallet's own on-chain Bitcoin. A "Savings" switch
/// (on by default; hidden while Savings holds Bitcoin, which keeps it on),
/// then balance and last update, the Pay from / Receive to defaults, the
/// chain server and coins, and backup (public descriptor, rescan). No
/// footers: every row says what it is.
struct BitcoinSettingsView: View {
    @EnvironmentObject private var rails: PaymentRailRegistry

    var body: some View {
        BitcoinSettingsContent(rail: rails.onchain)
    }
}

private struct BitcoinSettingsContent: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject var rail: OnchainPaymentRail
    @ObservedObject private var settings = SettingsManager.shared
    @State private var showRescanConfirm = false
    @State private var isRescanning = false
    @State private var rescanError: String?
    @State private var moving: SavingsMoveDirection?

    private var hasFunds: Bool {
        (rail.balance.spendableSat + rail.balance.pendingIncomingSat) > 0
            || !OnchainRailSettings.shared.fundedNetworks.isEmpty
    }

    private var launchForced: OnchainNetwork? {
        OnchainRailSettings.shared.debugLaunchForcedNetwork
    }

    /// The switch shows only when it can be changed: Savings holding Bitcoin
    /// stays on, and a debug launch argument forces it on.
    private var showsSwitch: Bool {
        !(rail.isAvailable && hasFunds) && launchForced == nil
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                savingsSection
                if rail.isAvailable {
                    moveSection
                    defaultsSection
                    walletSection
                    backupSection
                }
                #if DEBUG
                BitcoinDeveloperSection(rail: rail)
                #endif
            }
            .padding(.horizontal)
            .padding(.bottom, 32)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
            .animation(CashuMotion.crossFade, value: rail.isAvailable)
        }
        .refreshable { await rails.refreshOnchain() }
        .navigationTitle(PaymentSourceCopy.savings)
        .toolbarBackground(.hidden, for: .navigationBar)
        .accessibilityIdentifier("settings-savings-screen")
        .backdropSheet(isPresented: $showRescanConfirm) {
            ActionConfirmationSheet(
                title: BitcoinSettingsCopy.rescanTitle,
                message: BitcoinSettingsCopy.rescanMessage,
                actionLabel: BitcoinSettingsCopy.rescan,
                secondaryActionLabel: BitcoinSettingsCopy.deepRescan,
                secondaryAction: { rescan(stopGap: OnchainStopGap.deep) }
            ) {
                rescan(stopGap: OnchainStopGap.standard)
            }
        }
        .bottomSheetBackdropHost()
        .sheet(item: $moving) { direction in
            SavingsMoveView(direction: direction, service: rails.moves)
                .wallet(walletManager)
                .environmentObject(rails)
        }
    }

    // MARK: Savings

    /// The screen is titled Savings: its first section needs no header.
    @ViewBuilder
    private var savingsSection: some View {
        SettingsSectionGroup {
            if showsSwitch {
                Toggle(isOn: Binding(
                    get: { rail.isAvailable },
                    set: { value in
                        if !value && hasFunds { return }
                        OnchainRailSettings.shared.savingsEnabled = value
                        rails.reevaluate()
                    }
                )) {
                    HStack(spacing: 14) {
                        SettingsRowIcon(systemName: "bitcoinsign.circle")
                        Text(PaymentSourceCopy.savings)
                    }
                }
                .accessibilityLabel(PaymentSourceCopy.savings)
                .padding(.horizontal, 4)
                .padding(.vertical, 14)
                .accessibilityIdentifier("settings-savings-enable")
            }

            if rail.isAvailable {
                BitcoinValueRow(
                    title: "Balance",
                    icon: "creditcard",
                    value: AmountFormatter.sats(rail.balance.spendableSat, useBitcoinSymbol: settings.useBitcoinSymbol)
                )
                .accessibilityIdentifier("settings-savings-balance")
                if rail.balance.pendingIncomingSat > 0 {
                    BitcoinValueRow(
                        title: "Incoming",
                        icon: "clock",
                        value: AmountFormatter.sats(rail.balance.pendingIncomingSat, useBitcoinSymbol: settings.useBitcoinSymbol)
                    )
                }
                lastUpdatedRow
            }
        }
    }

    /// "Last updated": a short relative time, "Updating…", or, after a
    /// failed sync, "Couldn't update" with a tap to try again.
    @ViewBuilder
    private var lastUpdatedRow: some View {
        if rail.syncError != nil, !rail.isSyncing {
            Button {
                HapticFeedback.selection()
                Task { await rails.refreshOnchain() }
            } label: {
                HStack(spacing: 14) {
                    SettingsRowIcon(systemName: "arrow.triangle.2.circlepath")
                    Text(BitcoinSettingsCopy.lastUpdated)
                        .foregroundStyle(.primary)
                    Spacer(minLength: 8)
                    Text(BitcoinSettingsCopy.couldNotUpdate)
                        .foregroundStyle(.secondary)
                    Image(systemName: "arrow.clockwise")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
                .font(.body)
                .padding(.horizontal, 4)
                .padding(.vertical, 14)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(BitcoinSettingsCopy.lastUpdated)
            .accessibilityValue(BitcoinSettingsCopy.couldNotUpdate)
            .accessibilityHint("Tries again")
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("settings-savings-last-updated")
        } else {
            TimelineView(.periodic(from: .now, by: 30)) { context in
                BitcoinValueRow(
                    title: BitcoinSettingsCopy.lastUpdated,
                    icon: "arrow.triangle.2.circlepath",
                    value: BitcoinSettingsCopy.lastUpdatedValue(
                        isUpdating: rail.isSyncing || rail.isFullScanning || !rail.isLoaded,
                        lastSyncedAt: rail.lastSyncedAt,
                        now: context.date
                    )
                )
            }
            .accessibilityIdentifier("settings-savings-last-updated")
        }
    }

    // MARK: Move

    /// "Move": money between Savings and Spending (onchain-wallet.md §10),
    /// right after the balance. A direction is listed when a mint can take
    /// part; a source holding nothing leaves its row disabled.
    @ViewBuilder
    private var moveSection: some View {
        let directions = rails.moves.offeredDirections
        if !directions.isEmpty {
            SettingsSectionGroup("Move") {
                ForEach(directions, id: \.self) { direction in
                    SavingsMoveRow(direction: direction, isEnabled: rails.moves.hasSourceFunds(direction)) {
                        moving = direction
                    }
                }
            }
        }
    }

    // MARK: Defaults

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

    private var defaultsSection: some View {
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
    }

    // MARK: Wallet

    private var walletSection: some View {
        SettingsSectionGroup("Wallet") {
            BitcoinNavRow(title: "Server", icon: "server.rack", value: rail.server?.host ?? "None") {
                BitcoinServerSettingsView(rail: rail)
            }
            .accessibilityIdentifier("settings-savings-server")
            BitcoinNavRow(title: "Coins", icon: "circle.grid.2x2", value: nil) {
                BitcoinCoinsView(rail: rail)
            }
            .accessibilityIdentifier("settings-savings-coins")
        }
    }

    // MARK: Backup

    @ViewBuilder
    private var backupSection: some View {
        SettingsSectionGroup("Backup") {
            BitcoinNavRow(title: BitcoinSettingsCopy.publicDescriptor, icon: "eye", value: nil) {
                BitcoinDescriptorExportView(rail: rail)
            }
            .accessibilityIdentifier("settings-savings-descriptor")
            Button {
                HapticFeedback.selection()
                showRescanConfirm = true
            } label: {
                HStack(spacing: 14) {
                    SettingsRowIcon(systemName: "arrow.clockwise")
                    Text(BitcoinSettingsCopy.rescan)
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
            .accessibilityIdentifier("settings-savings-rescan")
        }

        if let rescanError {
            InlineNotice(message: rescanError, severity: .error)
                .padding(.top, 12)
        }
    }

    private func rescan(stopGap: UInt32) {
        isRescanning = true
        rescanError = nil
        Task { @MainActor in
            defer { isRescanning = false }
            do {
                try await rail.rescan(stopGap: stopGap)
            } catch {
                rescanError = OnchainPaymentRail.message(for: error)
            }
        }
    }
}

enum BitcoinSettingsCopy {
    static let lastUpdated = "Last updated"
    static let updating = "Updating…"
    static let couldNotUpdate = "Couldn't update"
    static let publicDescriptor = "Public descriptor"
    static let rescan = "Rescan"
    static let deepRescan = "Deep rescan"
    static let rescanTitle = "Rescan wallet?"
    static let rescanMessage = "Checks the blockchain again for this wallet's payments."
    static let noCoins = "No coins yet"
    static let invalidServer = "That server address isn't valid."

    static func connected(height: UInt32) -> String {
        "Connected · block \(height.formatted())"
    }

    /// "Last updated"'s value: "Updating…", "Just now", "2 min ago",
    /// "3 hr ago", "2 days ago", or "Not yet" before the first sync.
    static func lastUpdatedValue(isUpdating: Bool, lastSyncedAt: Date?, now: Date) -> String {
        if isUpdating { return updating }
        guard let lastSyncedAt else { return "Not yet" }
        let minutes = Int(max(0, now.timeIntervalSince(lastSyncedAt)) / 60)
        if minutes < 1 { return "Just now" }
        if minutes < 60 { return "\(minutes) min ago" }
        let hours = minutes / 60
        if hours < 24 { return "\(hours) hr ago" }
        let days = hours / 24
        return days == 1 ? "1 day ago" : "\(days) days ago"
    }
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

/// One "Move" row: icon, title, chevron, as its neighbours. Disabled while
/// the source holds nothing to move.
private struct SavingsMoveRow: View {
    let direction: SavingsMoveDirection
    let isEnabled: Bool
    let action: () -> Void

    var body: some View {
        Button {
            HapticFeedback.selection()
            action()
        } label: {
            HStack(spacing: 14) {
                SettingsRowIcon(systemName: direction == .toSpending ? "arrow.up.to.line" : "arrow.down.to.line")
                Text(direction.actionTitle)
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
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
        .disabled(!isEnabled)
        .opacity(isEnabled ? 1 : 0.4)
        .accessibilityIdentifier(direction == .toSpending ? "settings-savings-move-to-spending" : "settings-savings-move-to-savings")
    }
}

extension SavingsMoveDirection: Identifiable {
    var id: String { rawValue }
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
                        Text(rail.server?.url ?? "No server")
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
                        actionRow("Use default", systemImage: "arrow.counterclockwise", disabled: false) {
                            Task { await rail.setCustomServer(nil) }
                            input = ""
                            test = .idle
                        }
                    }
                }

                if case .reachable(let height) = test {
                    InlineNotice(message: BitcoinSettingsCopy.connected(height: height), severity: .success)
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
        guard let server = rail.server else { return "None" }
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
            inputError = BitcoinSettingsCopy.invalidServer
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
            inputError = BitcoinSettingsCopy.invalidServer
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

/// Settings → Savings → Coins: every unspent coin, each with a lock toggle
/// ("Freeze" / "Frozen"). A frozen coin is never spent until it is unfrozen.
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
                Text(BitcoinSettingsCopy.noCoins)
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("settings-savings-coins-empty")
            } else {
                Section {
                    ForEach(coins) { coin in
                        HStack(spacing: 12) {
                            OnchainCoinSummary(coin: coin, tipHeight: rail.snapshot.tipHeight)
                            Spacer(minLength: 8)
                            Toggle(isOn: Binding(
                                get: { coin.isFrozen },
                                set: { frozen in setFrozen(frozen, coin: coin) }
                            )) {
                                Label(
                                    coin.isFrozen ? "Frozen" : "Freeze",
                                    systemImage: coin.isFrozen ? "lock.fill" : "lock.open"
                                )
                                .font(.subheadline.weight(.medium))
                            }
                            .toggleStyle(.button)
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                            .fixedSize()
                            .accessibilityLabel("Freeze coin of \(AmountFormatter.satsParts(coin.amount, useBitcoinSymbol: false).spoken)")
                        }
                    }
                }
            }
            if let errorMessage, !coins.isEmpty {
                Section {
                    InlineNotice(message: errorMessage, severity: .error)
                }
            }
        }
        .navigationTitle("Coins")
        .canvasSheetBackground()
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
        .navigationTitle(BitcoinSettingsCopy.publicDescriptor)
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
            .cashuText(.monoCaption)
            .textSelection(.enabled)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 4)
            .padding(.vertical, 12)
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

// MARK: - Developer (DEBUG only)

#if DEBUG
/// Debug builds only: lets developers switch Savings to Signet (mutinynet),
/// Testnet, or Regtest without rebuilding. Release builds always default to
/// Bitcoin mainnet (or follow an on-chain mint) and omit this section.
struct BitcoinDeveloperSection: View {
    @EnvironmentObject private var rails: PaymentRailRegistry
    @ObservedObject var rail: OnchainPaymentRail
    @State private var networkOverride: OnchainNetwork? = OnchainRailSettings.shared.networkOverride
    private let launchForced = OnchainRailSettings.shared.debugLaunchForcedNetwork

    private var automaticLabel: String {
        "Automatic (\(OnchainRailSettings.shared.defaultNetwork.displayName))"
    }

    private var displayedNetworkValue: String {
        if let launchForced { return launchForced.displayName }
        if let networkOverride { return networkOverride.displayName }
        return automaticLabel
    }

    var body: some View {
        SettingsSectionGroup("Developer") {
            SettingsMenuPickerRow(
                title: "Network",
                icon: "network",
                value: displayedNetworkValue,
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
                Text(automaticLabel).tag(OnchainNetwork?.none)
                ForEach(OnchainNetwork.allCases) { network in
                    Text(network.displayName).tag(Optional(network))
                }
            }
            .disabled(launchForced != nil)
        }
    }
}
#endif
