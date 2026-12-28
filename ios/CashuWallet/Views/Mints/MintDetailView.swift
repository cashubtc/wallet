import SwiftUI
import Cdk

struct MintDetailView: View {
    @EnvironmentObject var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @Environment(\.dismiss) private var dismiss

    let mint: MintInfo

    /// Navigation carries a stable URL, while balances and metadata keep
    /// following WalletManager publications after this screen is open.
    private var liveMint: MintInfo {
        walletManager.mints.first(where: { $0.url == mint.url }) ?? mint
    }

    @State private var infoLoader = MintDetailInfoLoader<Cdk.MintInfo>()
    @State private var refreshID = UUID()

    @State private var showRemoveConfirmation = false
    @State private var showTechnicalDetails = false
    @State private var showNavTitle = false
    @State private var isSettingDefault = false
    @State private var isRemovingMint = false
    @State private var actionError: String?
    /// Balances for the mint's non-sat units, loaded on demand (the sat balance
    /// is the cached `mint.balance`). Where a freshly-minted eur/usd shows up.
    @State private var unitBalances: [String: UInt64] = [:]
    @State private var storedUnits: [String] = []

    private var cdkInfo: Cdk.MintInfo? { infoLoader.info }
    private var isLoading: Bool { infoLoader.isLoading }
    private var showsConnectionRecovery: Bool { infoLoader.errorMessage != nil }
    /// Nothing saved and the first fetch still running: the line every mint
    /// has (its software) holds its place, unseen, so the buttons below don't
    /// drop when the answer lands. Contacts can't: how many there are isn't
    /// known until then.
    private var showsPlaceholders: Bool {
        cdkInfo == nil && isCheckingConnection
    }

    /// The mint's non-sat units (sat is the balance shown large).
    private var nonSatUnits: [String] {
        Set(liveMint.units + storedUnits).filter { $0.lowercased() != "sat" }.sorted()
    }

    private var isDefaultMint: Bool {
        walletManager.activeMint?.url == liveMint.url
    }

    private var showFiat: Bool {
        settings.showFiatBalance && priceService.btcPriceUSD > 0
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                header
                    .padding(.top, 8)
                    .padding(.bottom, 24)

                // Available immediately from local mint data.
                balance
                    .padding(.bottom, 24)

                // Saved metadata remains visible during initial loading and retries.
                about
                chips
                    .padding(.top, DetailLineMetrics.chipsGap)
                    .padding(.bottom, 24)
                motdSection

                footerNote

                actions
            }
            .padding(.horizontal)
            .padding(.bottom, 24)
        }
        .onScrollGeometryChange(for: Bool.self) { geometry in
            geometry.contentOffset.y > 120
        } action: { _, newValue in
            showNavTitle = newValue
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                Text(liveMint.name)
                    .font(.headline)
                    .opacity(showNavTitle ? 1 : 0)
                    .animation(CashuMotion.crossFade, value: showNavTitle)
            }
            ToolbarItem(placement: .topBarTrailing) {
                ShareLink(item: liveMint.url) {
                    Image(systemName: "square.and.arrow.up")
                        .toolbarIconTapTarget()
                }
                .accessibilityLabel("Share mint")
            }
        }
        .navigationDestination(isPresented: $showTechnicalDetails) {
            MintTechnicalDetailsView(
                mint: liveMint,
                info: cdkInfo,
                receiveMethods: receiveMethods,
                sendMethods: sendMethods
            )
        }
        .task(id: refreshID) { await loadMintInfo() }
        .task { await loadUnitBalances() }
        .backdropSheet(isPresented: $showRemoveConfirmation) {
            ActionConfirmationSheet(
                title: "Remove mint?",
                message: MintRemovalPolicy.confirmationMessage(
                    mintName: liveMint.name,
                    hasUnfinishedTransfer: walletManager.hasUnfinishedMintTransfer(mintURL: liveMint.url)
                ),
                actionLabel: "Remove",
                destructive: true,
                action: removeMint
            )
        }
        .bottomSheetBackdropHost()
    }

    // MARK: - Header

    private var header: some View {
        VStack(spacing: 12) {
            mintIcon
                .overlay(alignment: .bottomTrailing) {
                    if isDefaultMint { defaultDot }
                }
            Text(liveMint.name)
                .font(.title3.weight(.semibold))
                .multilineTextAlignment(.center)
            copyUrlChip
            if isDefaultMint { defaultBadge }
        }
        .frame(maxWidth: .infinity)
    }

    // Default-mint indicator on the mint icon. Green here is a documented
    // One Green Rule carve-out (DESIGN.md): it marks the user's selected
    // default mint, matching the dot in MintsListView.
    private var defaultDot: some View {
        Circle()
            .fill(.green)
            .frame(width: 18, height: 18)
            .overlay(Circle().stroke(Color(.systemBackground), lineWidth: 3))
            .offset(x: 3, y: 3)
    }

    private var defaultBadge: some View {
        Text("Default mint")
            .font(.caption.weight(.medium))
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(Color.accentColor.opacity(0.12), in: Capsule())
            .foregroundStyle(.primary)
            .accessibilityLabel("This is your default mint")
    }

    @ViewBuilder
    private var mintIcon: some View {
        // Prefer live CDK info, but fall back to the persisted mint icon so the
        // header doesn't blank while `loadMintInfo()` is in flight.
        let iconURLString = cdkInfo?.iconUrl ?? liveMint.iconUrl
        if let iconURLString, let url = URL(string: iconURLString) {
            CachedAsyncImage(url: url) { image in
                image
                    .resizable()
                    .aspectRatio(contentMode: .fill)
            } placeholder: {
                mintIconPlaceholder
            }
            .frame(width: 72, height: 72)
            .clipShape(RoundedRectangle(cornerRadius: 16))
        } else {
            mintIconPlaceholder
        }
    }

    private var copyUrlChip: some View {
        Button(action: copyUrl) {
            HStack(spacing: 4) {
                Text(liveMint.url)
                    .font(.caption)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Image(systemName: "doc.on.doc")
                    .font(.caption2)
            }
            .foregroundStyle(.secondary)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Copy mint URL")
    }

    // MARK: - Balance

    /// The mint's balance as the page's one figure, with its fiat worth, then
    /// any money held here in another unit.
    private var balance: some View {
        VStack(spacing: AmountPairMetrics.spacing) {
            AmountLockup(
                parts: AmountFormatter.satsParts(liveMint.balance, useBitcoinSymbol: settings.useBitcoinSymbol),
                role: .amountCompact,
                value: Double(liveMint.balance),
                accessibilityPrefix: "Balance"
            )
            if showFiat, let fiatBalance = priceService.formatSatsAsFiat(liveMint.balance) {
                otherBalance(fiatBalance)
            }
            ForEach(nonSatUnits.filter { (unitBalances[$0] ?? 0) > 0 }, id: \.self) { unit in
                otherBalance("and " + CurrencyAmount(
                    value: unitBalances[unit] ?? 0,
                    currency: CurrencyRegistry.currency(forMintUnit: unit)
                ).formatted())
            }
        }
    }

    private func otherBalance(_ text: String) -> some View {
        Text(text)
            .cashuText(.bodyEmphasis)
            .monospacedDigit()
            .foregroundStyle(.secondary)
            .modifier(WholeAmountLine(fitted: true))
    }

    // MARK: - About

    /// The mint in its own words, then whether it answers, how money gets in
    /// and out, and what it runs.
    private var about: some View {
        DetailLines {
            if let description {
                DetailQuote(description.short, more: description.more)
            }
            DetailLine(
                DetailWords.mint(connectionWords, receives: receiveMethods, pays: sendMethods),
                isPending: isCheckingConnection
            )
            if let version = cdkInfo?.version {
                DetailLine("Runs \(version.name) \(version.version).")
            } else if showsPlaceholders {
                DetailLine(" ")
                    .hidden()
                    .accessibilityHidden(true)
            }
        }
        .onChange(of: infoLoader.connection) { _, connection in
            if connection == .offline {
                AccessibilityNotification.Announcement(
                    "Mint unreachable. Couldn't refresh mint information. Showing saved information."
                ).post()
            } else if connection == .online {
                AccessibilityNotification.Announcement("Mint online.").post()
            }
        }
    }

    /// The mint's short description, and the long one to read on when it has
    /// both.
    private var description: (short: String, more: String?)? {
        let texts = [cdkInfo?.description ?? liveMint.description, cdkInfo?.descriptionLong]
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard let first = texts.first else { return nil }
        return (first, texts.count > 1 && texts[1] != first ? texts[1] : nil)
    }

    /// The page asks as soon as it opens, so "not checked" is only ever its
    /// first frame.
    private var isCheckingConnection: Bool {
        infoLoader.connection == .checking || infoLoader.connection == .notChecked
    }

    /// About as long as each other, so the line keeps its height, and the page
    /// below it holds still, when the answer lands and when Retry is tapped.
    private var connectionWords: String {
        switch infoLoader.connection {
        case .notChecked, .checking: "Checking…"
        case .online: "Online."
        case .offline: "Offline."
        }
    }

    // MARK: - Chips

    /// The ways to reach whoever runs the mint, its terms, and what only
    /// support or a developer needs.
    private var chips: some View {
        DetailChips {
            ForEach(Array((cdkInfo?.contact ?? []).enumerated()), id: \.offset) { _, contact in
                contactChip(method: contact.method, info: contact.info)
            }
            if let tosUrl = cdkInfo?.tosUrl.flatMap({ URL(string: $0) }) {
                DetailLinkChip(title: "Terms of Service", url: tosUrl)
            }
            DetailChip(title: "Technical details", symbol: "chevron.right") { showTechnicalDetails = true }
        }
    }

    /// Opens what the phone can open (mail, a site, a profile); anything else,
    /// such as a Nostr key, is copied.
    @ViewBuilder
    private func contactChip(method: String, info: String) -> some View {
        let label = "\(method.capitalized), \(info)"
        if let url = contactURL(method: method, info: info) {
            DetailLinkChip(title: info, symbol: contactIcon(method), label: label, url: url)
        } else {
            DetailChip(title: info, symbol: "doc.on.doc", spokenTitle: label, hint: "Copies it to clipboard") {
                Clipboard.copy(info, confirmation: "Copied contact")
            }
        }
    }

    // MARK: - Connection recovery

    /// "Couldn't refresh" and Retry. It sits under the action buttons, so
    /// arriving after a failed fetch it moves nothing on the page.
    private var connectionRecovery: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .center, spacing: 12) {
                connectionRecoveryText.fixedSize()
                Spacer(minLength: 0)
                connectionRetryButton(labelAlignment: .trailing)
            }
            VStack(alignment: .leading, spacing: 4) {
                connectionRecoveryText
                connectionRetryButton(labelAlignment: .leading)
            }
        }
        .padding(.horizontal, 4)
    }

    private var connectionRecoveryText: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("Couldn't refresh mint information.")
            Text("Showing saved information.")
        }
        .font(.caption)
        .foregroundStyle(.secondary)
        .fixedSize(horizontal: false, vertical: true)
    }

    /// Both states share one frame as wide as the wider one, so the tap that
    /// starts a retry doesn't widen the button, re-wrap the text beside it or
    /// tip the row into its stacked layout. The label keeps to the edge it sat
    /// on before: the trailing edge beside the text, the leading edge stacked.
    private func connectionRetryButton(labelAlignment: Alignment) -> some View {
        Button { refreshID = UUID() } label: {
            ZStack(alignment: labelAlignment) {
                connectionRetryLabel(checking: true).hidden()
                connectionRetryLabel(checking: false).hidden()
                connectionRetryLabel(checking: isLoading)
            }
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        // A text link like every other retry, so it also dims while the
        // check runs.
        .textLinkButton()
        .disabled(isLoading)
        .accessibilityLabel(isLoading ? "Checking mint connection" : "Retry mint connection")
    }

    private func connectionRetryLabel(checking: Bool) -> some View {
        HStack(spacing: 6) {
            if checking {
                ProgressView().controlSize(.small).accessibilityHidden(true)
            }
            Text(checking ? "Checking…" : "Retry")
        }
    }

    // MARK: - Message

    /// The mint's notice to its users: prose, so it reads as a paragraph.
    @ViewBuilder
    private var motdSection: some View {
        if let motd = cdkInfo?.motd, !motd.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                SectionHeader(title: "Message from the mint")
                    .accessibilityAddTraits(.isHeader)
                Text(motd)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, 4)
            .padding(.bottom, 24)
        }
    }

    // MARK: - Footer + actions

    private var footerNote: some View {
        Text("Information reported by the mint.")
            .font(.caption)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 4)
            .padding(.top, 4)
            .padding(.bottom, 20)
    }

    /// Errors sit under the buttons: arriving after a tap, they move nothing
    /// the finger is on.
    private var actions: some View {
        VStack(spacing: 4) {
            if !isDefaultMint {
                Button {
                    guard !isSettingDefault else { return }
                    isSettingDefault = true
                    actionError = nil
                    Task {
                        do {
                            try await walletManager.setActiveMint(liveMint)
                            ConfirmationToast.show("Default mint updated")
                        } catch {
                            actionError = error.userFacingWalletMessage
                        }
                        isSettingDefault = false
                    }
                } label: {
                    // The spinner stands in for the words at their size, so
                    // the label doesn't slide over to make room for it.
                    LoadingButtonLabel(title: "Set as Default", isLoading: isSettingDefault)
                        .tint(.primary)
                }
                .glassButton()
                .disabled(isSettingDefault)
                .accessibilityLabel("Set as Default")
                .accessibilityValue(isSettingDefault ? "In progress" : "")
            }
            Button(role: .destructive) {
                showRemoveConfirmation = true
            } label: {
                LoadingButtonLabel(title: "Remove mint", isLoading: isRemovingMint)
                    .tint(.red)
                    .font(.body)
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
            }
            .buttonStyle(.plain)
            .disabled(isRemovingMint)
            .accessibilityLabel("Remove mint")
            .accessibilityValue(isRemovingMint ? "In progress" : "")

            if let actionError {
                InlineNotice(message: actionError, severity: .error)
                    .padding(.top, 8)
            }

            if showsConnectionRecovery {
                connectionRecovery
                    .padding(.top, 8)
            }
        }
    }

    // MARK: - Contacts

    private func contactIcon(_ method: String) -> String {
        switch method.lowercased() {
        case "email": return "envelope"
        case "twitter", "x": return "at"
        case "nostr": return "key"
        case "website", "url", "web": return "globe"
        case "telegram": return "paperplane"
        default: return "person"
        }
    }

    private func contactURL(method: String, info: String) -> URL? {
        let trimmed = info.trimmingCharacters(in: .whitespacesAndNewlines)
        switch method.lowercased() {
        case "email":
            return URL(string: "mailto:\(trimmed)")
        case "website", "url", "web":
            return URL(string: trimmed.hasPrefix("http") ? trimmed : "https://\(trimmed)")
        case "twitter", "x":
            if trimmed.hasPrefix("http") { return URL(string: trimmed) }
            let handle = trimmed.hasPrefix("@") ? String(trimmed.dropFirst()) : trimmed
            return URL(string: "https://twitter.com/\(handle)")
        case "telegram":
            if trimmed.hasPrefix("http") { return URL(string: trimmed) }
            let handle = trimmed.hasPrefix("@") ? String(trimmed.dropFirst()) : trimmed
            return URL(string: "https://t.me/\(handle)")
        default:
            return trimmed.hasPrefix("http") ? URL(string: trimmed) : nil
        }
    }

    // MARK: - Payment method helpers

    private var mintIconPlaceholder: some View {
        Image(systemName: "bitcoinsign.bank.building.fill")
            .font(.title)
            .foregroundStyle(.secondary)
            .frame(width: 72, height: 72)
            .background(.quaternary)
            .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    /// Deduped receive rails. The live CDK info advertises one entry per
    /// (method, unit) pair, so collapse by method — the same canonical dedup
    /// used by `MintService.supportedMintPaymentMethods`.
    private var receiveMethods: [PaymentMethodKind] {
        let kinds = cdkInfo?.nuts.nut04.methods.compactMap { PaymentMethodKind.from($0.method) }
            ?? liveMint.supportedMintMethods
        return PaymentMethodKind.allCases.filter { kinds.contains($0) }
    }

    /// Deduped send rails (see `receiveMethods`).
    private var sendMethods: [PaymentMethodKind] {
        let kinds = cdkInfo?.nuts.nut05.methods.compactMap { PaymentMethodKind.from($0.method) }
            ?? liveMint.supportedMeltMethods
        return PaymentMethodKind.allCases.filter { kinds.contains($0) }
    }

    // MARK: - Actions

    private func copyUrl() {
        Clipboard.copy(liveMint.url, confirmation: "Copied mint URL")
    }

    private func loadMintInfo() async {
        await infoLoader.load(saved: {
            await walletManager.storedFullMintInfo(mintUrl: mint.url)
        }) {
            try await walletManager.fetchFullMintInfo(mintUrl: mint.url)
        }
    }

    /// Durable account units remain visible when metadata removes a payment unit.
    private func loadUnitBalances() async {
        if let units = await walletManager.storedAccountUnits(mintURL: liveMint.url) { storedUnits = units }
        for unit in nonSatUnits {
            if let balance = await walletManager.unitBalance(mintURL: liveMint.url, unit: unit) {
                unitBalances[unit] = balance
            }
        }
    }

    private func removeMint() {
        Task {
            isRemovingMint = true
            actionError = nil
            let removed = await walletManager.removeMint(mint)
            isRemovingMint = false
            if removed {
                dismiss()
            } else if !Task.isCancelled {
                actionError = walletManager.errorMessage
                    ?? "The mint could not be removed. Keep it connected and try again."
            }
        }
    }
}

#Preview {
    NavigationStack {
        MintDetailView(mint: MintInfo(
            url: "https://mint.example.com",
            name: "Example Mint",
            description: "A test mint",
            isActive: true,
            balance: 1000
        ))
        .environmentObject(WalletManager())
    }
}
