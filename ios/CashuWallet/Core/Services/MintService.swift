import Foundation
import Cdk

@MainActor
enum MintRemovalPolicy {
    /// Removal keeps an unfinished transfer on this device, where adding the
    /// mint again finishes it. A seed restore cannot recover it, because no
    /// ecash has been issued for it yet.
    nonisolated static func confirmationMessage(mintName: String, hasUnfinishedTransfer: Bool) -> String {
        let message = "Remove \(mintName) from your wallet? Any unspent ecash on this mint will need to be restored from your seed phrase."
        guard hasUnfinishedTransfer else { return message }
        return message + "\n\nA transfer with this mint hasn't finished. Add the mint again on this device to finish it."
    }

    static func normalizedUnits(_ registeredUnits: [String]) -> [String] {
        let units = registeredUnits
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
        var seen = Set<String>()
        let unique = units.filter { seen.insert($0).inserted }
        return unique
    }

    static func matches(_ lhs: String, _ rhs: String) -> Bool {
        MintURLIdentity.normalized(lhs) == MintURLIdentity.normalized(rhs)
    }

    static func removingMint(withURL targetURL: String, from mints: [MintInfo]) -> [MintInfo] {
        mints.filter { !matches($0.url, targetURL) }
    }

    /// Commit local mint metadata only after every registered unit wallet
    /// has been removed natively.
    static func removeBeforeCommit(
        mint: MintInfo,
        registeredUnits: [String],
        removeWallet: @escaping (String, String) async throws -> Void,
        commitMetadata: () -> Void
    ) async throws {
        let units = normalizedUnits(registeredUnits)
        try Task.checkCancellation()
        if !units.isEmpty {
            // An unstructured child does not inherit later cancellation from
            // this caller. Once native removal begins, await its definite
            // result and mirror a success into metadata before cancellation
            // can escape across the commit boundary.
            //
            // CDK's removeWallet only drops the in-memory (mint, unit) entry;
            // proofs stay in the database. Removing units one at a time cannot
            // lose funds, and a failure part-way keeps the mint listed so a
            // retry removes only the units still registered.
            let nativeRemoval = Task { @MainActor in
                for unit in units {
                    try await removeWallet(mint.url, unit)
                }
            }
            try await nativeRemoval.value
        }
        // Native removal is the commit point. Mirror it into local metadata
        // before propagating cancellation that arrived during the native call.
        commitMetadata()
        try Task.checkCancellation()
    }
}

// MARK: - Mint Service

/// Service responsible for mint management operations.
/// Handles adding, removing, and updating mint configurations.
@MainActor
class MintService: ObservableObject {
    
    // MARK: - Published Properties
    
    /// List of configured mints
    @Published var mints: [MintInfo] = []
    
    /// Currently active mint
    @Published var activeMint: MintInfo? {
        didSet {
            persistActiveMint()
        }
    }
    
    /// Whether an operation is in progress
    @Published var isLoading = false
    
    // MARK: - Constants

    /// Minimum interval between passive NUT-06 metadata fetches for a mint.
    static let infoRefreshTTL: TimeInterval = 5 * 60

    static func shouldRefreshMintInfo(
        lastUpdated: Date,
        lastChecked: Date?,
        now: Date,
        force: Bool
    ) -> Bool {
        if force { return true }
        let lastFreshness: Date
        if let lastChecked {
            lastFreshness = max(lastUpdated, lastChecked)
        } else {
            lastFreshness = lastUpdated
        }
        guard lastFreshness <= now else { return true }
        return now.timeIntervalSince(lastFreshness) >= infoRefreshTTL
    }

    // MARK: - Dependencies
    
    private let walletRepository: () -> WalletRepository?
    private let walletStore: WalletStore
    private let now: @MainActor () -> Date
    private let refreshMintFetcher: (@MainActor (MintInfo, Date) async throws -> MintInfo?)?
    private var lastCheckedAtByURL: [String: Date] = [:]
    
    // MARK: - Initialization
    
    init(
        walletRepository: @escaping () -> WalletRepository?,
        walletStore: WalletStore = WalletStore(),
        now: @escaping @MainActor () -> Date = Date.init,
        refreshMintFetcher: (@MainActor (MintInfo, Date) async throws -> MintInfo?)? = nil
    ) {
        self.walletRepository = walletRepository
        self.walletStore = walletStore
        self.now = now
        self.refreshMintFetcher = refreshMintFetcher
    }
    
    // MARK: - Public Methods
    
    /// Add a new mint to the wallet
    /// - Parameter url: The mint URL to add
    /// - Throws: WalletError if already exists or if initialization fails
    func addMint(url: String) async throws -> MintInfo {
        isLoading = true
        defer { isLoading = false }
        
        guard let repo = walletRepository() else {
            throw WalletError.notInitialized
        }
        
        // Normalize URL
        let normalizedUrl = normalizeUrl(url)

        // Validate HTTPS
        if let validationError = validateMintUrl(normalizedUrl) {
            throw WalletError.networkError(validationError)
        }

        // Check if already exists locally
        if isMintTracked(url: normalizedUrl) {
            throw WalletError.mintAlreadyExists
        }
        
        // Parse and add to wallet repository
        let mintUrlObj = MintUrl(url: normalizedUrl)
        
        // Always call createWallet to ensure the unit is set
        try await repo.createWallet(mintUrl: mintUrlObj, unit: .sat, targetProofCount: nil)
        
        // Get wallet and fetch mint info
        let wallet = try await repo.getWallet(mintUrl: mintUrlObj, unit: .sat)
        let info = try await wallet.fetchMintInfo()

        let fetchedAt = now()
        let mintInfo = await makeMintInfo(
            url: normalizedUrl,
            existing: nil,
            fetchedInfo: info,
            now: fetchedAt
        )
        
        walletStore.setMintRemoved(url: normalizedUrl, removed: false)
        lastCheckedAtByURL[normalizedUrl] = fetchedAt
        mints.append(mintInfo)
        saveMints()
        
        // Set as active if first mint
        if activeMint == nil {
            activeMint = mintInfo
        }

        return mintInfo
    }
    
    /// Remove one mint by stable identity. Array offsets can shift while this
    /// operation waits in the repository coordinator.
    func removeMint(_ requestedMint: MintInfo) async throws {
        guard let repo = walletRepository() else {
            throw WalletError.notInitialized
        }

        guard let mint = mints.first(where: {
            MintRemovalPolicy.matches($0.url, requestedMint.url)
        }) else {
            throw WalletError.networkError("Mint is no longer tracked.")
        }
        let registeredWalletUnits = await repo.getWallets()
            .filter { wallet in
                MintRemovalPolicy.matches(wallet.mintUrl().url, mint.url)
            }
            .map { $0.unit() }
        // Policy units are normalized strings; remove by the registered CDK
        // unit so a custom unit's original casing still matches its wallet.
        var walletUnitsByName: [String: CurrencyUnit] = [:]
        for unit in registeredWalletUnits {
            let names = MintRemovalPolicy.normalizedUnits([PaymentRequestDecoder.unitDescription(unit)])
            if let name = names.first, walletUnitsByName[name] == nil {
                walletUnitsByName[name] = unit
            }
        }

        try await MintRemovalPolicy.removeBeforeCommit(
            mint: mint,
            registeredUnits: registeredWalletUnits.map(PaymentRequestDecoder.unitDescription),
            removeWallet: { mintURL, unit in
                try await repo.removeWallet(
                    mintUrl: MintUrl(url: mintURL),
                    currencyUnit: walletUnitsByName[unit]
                        ?? PaymentRequestDecoder.currencyUnit(from: unit)
                )
            },
            commitMetadata: {
                // Persist the exclusion first so a relaunch cannot rediscover
                // retained CDK proofs if metadata removal is interrupted.
                self.walletStore.setMintRemoved(url: mint.url, removed: true)
                self.lastCheckedAtByURL.removeValue(forKey: self.normalizeUrl(mint.url))
                self.mints = MintRemovalPolicy.removingMint(
                    withURL: mint.url,
                    from: self.mints
                )
                if let activeMint = self.activeMint,
                   MintRemovalPolicy.matches(activeMint.url, mint.url) {
                    self.activeMint = self.mints.first
                }
                self.saveMints()
            }
        )
    }
    
    /// Set the active mint
    func setActiveMint(_ mint: MintInfo) async throws {
        guard walletRepository() != nil else {
            throw WalletError.notInitialized
        }
        guard let current = mints.first(where: { MintRemovalPolicy.matches($0.url, mint.url) }) else {
            throw WalletError.networkError("Mint is no longer tracked.")
        }
        activeMint = current
    }
    
    /// Load mints from persistent storage without touching the network-backed wallet repository.
    func loadCachedMints() {
        mints = walletStore.loadMints()
        restoreActiveMint()
    }

    /// Load mints from persistent storage and prepare matching wallet repository entries.
    func loadMints() async {
        loadCachedMints()
        await prepareLoadedMintsInRepository()
    }

    /// Prepare wallet repository entries for the currently loaded mints.
    func prepareLoadedMintsInRepository() async {
        guard let repo = walletRepository() else { return }
        
        // Add each mint to wallet repository (with unit)
        // Always call createWallet to ensure the unit is set, even if mint exists.
        for mint in mints {
            do {
                let mintUrl = MintUrl(url: mint.url)
                try await repo.createWallet(mintUrl: mintUrl, unit: .sat, targetProofCount: nil)
            } catch {
                AppLogger.wallet.error(
                    "add mint failed resource=\(WalletOperationCoordinator.privacySafeIdentifier(mint.url), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }
    }

    func clearState() {
        mints = []
        activeMint = nil
        isLoading = false
        lastCheckedAtByURL.removeAll()
    }

    /// Whether at least one tracked mint is due for a NUT-06 metadata refresh.
    func hasStaleMintInfo(force: Bool = false) -> Bool {
        guard !mints.isEmpty else { return false }
        if force { return true }
        let checkNow = now()
        return mints.contains { mint in
            Self.shouldRefreshMintInfo(
                lastUpdated: mint.lastUpdated,
                lastChecked: lastCheckedAtByURL[normalizeUrl(mint.url)],
                now: checkNow,
                force: false
            )
        }
    }
    
    /// Refresh mint info and payment capabilities for configured mints.
    /// Passive calls (`force == false`) skip mints refreshed or checked within
    /// `infoRefreshTTL`; explicit pull-to-refresh passes `force == true`.
    func refreshMintInfo(force: Bool = false) async {
        let repo = walletRepository()
        guard repo != nil || refreshMintFetcher != nil else { return }
        var updated = false

        for mintURL in mints.map(\.url) {
            guard !Task.isCancelled else { break }
            guard let index = mints.firstIndex(where: { $0.url == mintURL }) else { continue }
            let existing = mints[index]
            let normalizedURL = normalizeUrl(existing.url)
            guard Self.shouldRefreshMintInfo(
                lastUpdated: existing.lastUpdated,
                lastChecked: lastCheckedAtByURL[normalizedURL],
                now: now(),
                force: force
            ) else {
                continue
            }

            do {
                if try await refreshMintInfo(for: existing, normalizedURL: normalizedURL, using: repo) {
                    updated = true
                }
            } catch is CancellationError {
                break
            } catch {
                AppLogger.wallet.error(
                    "mint info refresh failed resource=\(WalletOperationCoordinator.privacySafeIdentifier(existing.url), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }

        if updated {
            if let activeMintUrl = activeMint?.url,
               let refreshed = mints.first(where: { $0.url == activeMintUrl }) {
                activeMint = refreshed
            }
            saveMints()
        }
    }

    /// Update balance for a specific mint
    func updateMintBalance(url: String, balance: UInt64) {
        updateMintBalances([url: balance])
    }

    func updateMintBalances(_ balancesByURL: [String: UInt64]) {
        var normalizedBalances: [String: UInt64] = [:]
        for (url, balance) in balancesByURL {
            normalizedBalances[normalizeUrl(url)] = balance
        }
        var updated = false

        for index in mints.indices {
            let normalizedURL = normalizeUrl(mints[index].url)
            guard let balance = normalizedBalances[normalizedURL],
                  mints[index].balance != balance else {
                continue
            }
            mints[index].balance = balance
            updated = true
        }

        guard updated else { return }

        if let activeMintUrl = activeMint?.url,
           let refreshed = mints.first(where: { normalizeUrl($0.url) == normalizeUrl(activeMintUrl) }) {
            activeMint = refreshed
        }
        saveMints()
    }
    
    /// Whether a mint with the given URL is already tracked.
    func isMintTracked(url: String) -> Bool {
        mints.contains { MintRemovalPolicy.matches($0.url, normalizeUrl(url)) }
    }

    /// Persist receipt evidence before metadata lookup or network recovery.
    func trackReceivedMintLocally(url: String, unit: CurrencyUnit) {
        let normalized = normalizeUrl(url)
        guard !walletStore.isMintRemoved(url: normalized) else { return }
        if let index = mints.firstIndex(where: { MintRemovalPolicy.matches($0.url, normalized) }) {
            let unitName = PaymentRequestDecoder.unitDescription(unit)
            if !mints[index].units.contains(unitName) {
                mints[index].units.append(unitName)
                saveMints()
                if activeMint?.url == mints[index].url { activeMint = mints[index] }
            }
            return
        }
        var placeholder = MintInfo(url: normalized, name: "Unknown Mint", isActive: true, balance: 0)
        placeholder.units = [PaymentRequestDecoder.unitDescription(unit)]
        mints.append(placeholder)
        saveMints()
        if activeMint == nil { activeMint = placeholder }
    }

    /// Ensure a mint discovered via an incoming token or NPC quote is tracked with
    /// full metadata (NUT-04/05 payment methods, on-chain confirmations), not a bare
    /// placeholder. Fetches mint info through the CDK wallet so the send/receive
    /// payment-method choosers reflect the mint's real capabilities.
    ///
    /// - A previously saved broken placeholder (no fetched metadata) is refreshed
    ///   in place rather than skipped.
    /// - The mint is set as active only when no active mint exists; an existing
    ///   user-selected active mint and the mint's balance are preserved.
    func ensureMintTracked(url: String, name: String? = nil) async {
        let normalizedUrl = normalizeUrl(url)
        walletStore.setMintRemoved(url: normalizedUrl, removed: false)
        let existingIndex = mints.firstIndex(where: { MintRemovalPolicy.matches($0.url, normalizedUrl) })

        // Already tracked with real metadata — nothing to do.
        if let existingIndex, !mintNeedsEnrichment(mints[existingIndex]) {
            return
        }

        guard let repo = walletRepository() else {
            // Repository not ready: fall back to a placeholder so the mint is at
            // least visible; it will be enriched on a later receive/refresh.
            if existingIndex == nil {
                appendPlaceholderMint(url: normalizedUrl, name: name)
            }
            return
        }

        do {
            let mintUrlObj = MintUrl(url: normalizedUrl)
            // Only create the CDK wallet if it isn't already present, so we never
            // reset an existing keyset counter mid-flight.
            if await !repo.hasMint(mintUrl: mintUrlObj) {
                try await repo.createWallet(mintUrl: mintUrlObj, unit: .sat, targetProofCount: nil)
            }
            let wallet = try await repo.getWallet(mintUrl: mintUrlObj, unit: .sat)
            let info = try await wallet.fetchMintInfo()
            let fetchedAt = now()
            let enriched = await makeMintInfo(
                url: normalizedUrl,
                existing: existingIndex.map { mints[$0] },
                fetchedInfo: info,
                now: fetchedAt
            )
            lastCheckedAtByURL[normalizedUrl] = fetchedAt

            if let existingIndex {
                mints[existingIndex] = enriched
            } else {
                mints.append(enriched)
            }
            saveMints()

            if activeMint == nil {
                activeMint = enriched
            }
        } catch {
            AppLogger.wallet.error(
                "Failed to enrich token-discovered mint resource=\(WalletOperationCoordinator.privacySafeIdentifier(normalizedUrl), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            if existingIndex == nil {
                appendPlaceholderMint(url: normalizedUrl, name: name)
            }
        }
    }

    /// A mint still carrying the default placeholder name has never had its
    /// metadata fetched and should be enriched.
    private func mintNeedsEnrichment(_ mint: MintInfo) -> Bool {
        mint.name == "Unknown Mint"
    }

    private func appendPlaceholderMint(url: String, name: String?) {
        let placeholder = MintInfo(
            url: url,
            name: name ?? "Unknown Mint",
            description: nil,
            isActive: true,
            balance: 0
        )
        mints.append(placeholder)
        saveMints()
        if activeMint == nil {
            activeMint = placeholder
        }
    }
    
    // MARK: - Private Methods

    private func refreshMintInfo(
        for existing: MintInfo,
        normalizedURL: String,
        using repo: WalletRepository?
    ) async throws -> Bool {
        let refreshedMint: MintInfo
        let checkedAt: Date

        if let refreshMintFetcher {
            let fetchTime = now()
            guard let candidate = try await refreshMintFetcher(existing, fetchTime) else {
                return false
            }
            checkedAt = now()
            refreshedMint = candidate
        } else {
            guard let repo else { return false }
            let mintUrl = MintUrl(url: existing.url)
            let wallet = try await repo.getWallet(mintUrl: mintUrl, unit: .sat)
            guard let info = try await wallet.fetchMintInfo() else {
                return false
            }
            checkedAt = now()
            refreshedMint = await makeMintInfo(
                url: existing.url,
                existing: existing,
                fetchedInfo: info,
                now: checkedAt
            )
        }

        guard !Task.isCancelled else { return false }

        // Record freshness in memory even when semantic fields did not change,
        // so repeated Mints tab visits respect the TTL without dirtying storage.
        lastCheckedAtByURL[normalizedURL] = checkedAt

        guard let currentIndex = mints.firstIndex(where: { $0.url == existing.url }) else {
            return false
        }
        let current = mints[currentIndex]
        // Compare semantic fields ignoring `lastUpdated` before mutating state
        // or writing storage, preserving any live balance update that landed.
        var candidate = refreshedMint
        candidate.balance = current.balance
        candidate.isActive = current.isActive
        guard !candidate.hasSameMetadata(as: current) else { return false }
        candidate.lastUpdated = checkedAt
        mints[currentIndex] = candidate
        return true
    }
    
    /// Normalize a mint URL
    private func normalizeUrl(_ url: String) -> String {
        var normalized = url.trimmingCharacters(in: .whitespacesAndNewlines)
        if explicitUrlScheme(in: normalized) == nil {
            normalized = "https://" + normalized
        }
        return MintURLIdentity.normalized(normalized)
    }

    /// Validate that a mint URL uses http or https
    func validateMintUrl(_ url: String) -> String? {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        if let scheme = explicitUrlScheme(in: trimmed),
           scheme != "https" && scheme != "http" {
            return "Mint URL must use http or https."
        }

        let normalized = normalizeUrl(url)
        guard let components = URLComponents(string: normalized),
              let scheme = components.scheme?.lowercased(),
              let host = components.host,
              !host.isEmpty else {
            return "Invalid URL format."
        }
        guard scheme == "https" || scheme == "http" else {
            return "Mint URL must use http or https."
        }
        guard isValidMintHost(host), !MintURLIdentity.isMistypedSchemeHost(host) else {
            return "Invalid URL format."
        }
        return nil
    }

    private func explicitUrlScheme(in url: String) -> String? {
        guard let schemeSeparator = url.range(of: "://") else {
            return nil
        }

        let scheme = String(url[..<schemeSeparator.lowerBound]).lowercased()
        guard !scheme.isEmpty,
              scheme.range(
                of: #"^[a-z][a-z0-9+.-]*$"#,
                options: .regularExpression
              ) != nil else {
            return nil
        }

        return scheme
    }

    private func isValidMintHost(_ host: String) -> Bool {
        let normalizedHost = host.lowercased()
        if normalizedHost == "localhost" || normalizedHost.contains(":") {
            return true
        }

        if normalizedHost.range(
            of: #"^\d{1,3}(\.\d{1,3}){3}$"#,
            options: .regularExpression
        ) != nil {
            return true
        }

        return normalizedHost.split(separator: ".").count >= 2
    }
    
    /// Mints whose on-chain confirmation requirement was read this session.
    private var onchainConfirmationsChecked: Set<String> = []

    /// Read how many confirmations a mint needs before it credits an on-chain
    /// deposit, once per session, when a deposit at that mint is on screen
    /// (Android `refreshOnchainConfirmations` parity). Mint info refreshes only
    /// from the Mints list, so a stored number could otherwise go stale. A
    /// failed read keeps what is stored; the next deposit on screen tries again.
    func refreshOnchainConfirmations(mintURL: String) async {
        let key = MintURLIdentity.normalized(mintURL)
        guard !onchainConfirmationsChecked.contains(key),
              let mint = mints.first(where: { MintURLIdentity.normalized($0.url) == key }),
              let required = await MintInfo.fetchOnchainMintConfirmations(mintURL: mint.url)
        else { return }
        onchainConfirmationsChecked.insert(key)
        guard let index = mints.firstIndex(where: { MintURLIdentity.normalized($0.url) == key }),
              mints[index].onchainMintConfirmations != required else { return }
        mints[index].onchainMintConfirmations = required
        saveMints()
    }

    /// Save mints to persistent storage
    func saveMints() {
        walletStore.saveMints(mints)
    }

    private func restoreActiveMint() {
        let savedActiveMintUrl = walletStore.activeMintURL
        if let savedActiveMintUrl,
           let savedActiveMint = mints.first(where: { $0.url == savedActiveMintUrl }) {
            activeMint = savedActiveMint
        } else {
            activeMint = mints.first
        }
    }

    private func persistActiveMint() {
        walletStore.activeMintURL = activeMint?.url
    }

    private func makeMintInfo(
        url: String,
        existing: MintInfo?,
        fetchedInfo: Cdk.MintInfo?,
        now: Date
    ) async -> MintInfo {
        var mintInfo = existing ?? MintInfo(
            url: url,
            name: fetchedInfo?.name ?? "Unknown Mint",
            description: fetchedInfo?.description,
            isActive: true,
            balance: 0,
            iconUrl: fetchedInfo?.iconUrl,
            lastUpdated: now
        )

        if let fetchedInfo {
            mintInfo.name = fetchedInfo.name ?? mintInfo.name
            mintInfo.description = fetchedInfo.description ?? mintInfo.description
            mintInfo.iconUrl = fetchedInfo.iconUrl ?? mintInfo.iconUrl

            mintInfo.units = supportedUnits(from: fetchedInfo.nuts)
            mintInfo.mintUnits = mintableUnits(from: fetchedInfo.nuts)

            let mintSettings = advertisedMethods(fetchedInfo.nuts.nut04.disabled,
                fetchedInfo.nuts.nut04.methods.map { ($0.method, $0.unit, $0.methodName, $0.minAmount, $0.maxAmount) })
            let meltSettings = advertisedMethods(fetchedInfo.nuts.nut05.disabled,
                fetchedInfo.nuts.nut05.methods.map { ($0.method, $0.unit, $0.methodName, $0.minAmount, $0.maxAmount) })
            mintInfo.mintMethodSettings = mintSettings
            mintInfo.meltMethodSettings = meltSettings
            mintInfo.supportedMintMethods = PaymentMethodKind.ordered(mintSettings.map(\.method))
            mintInfo.supportedMeltMethods = PaymentMethodKind.ordered(meltSettings
                .filter { $0.unit == "sat" || $0.method.isCustom }.map(\.method))

            // Live NUT-04 advertisement is authoritative, including false.
            mintInfo.supportsBolt12MintDescription = MintQuoteDomain.reportsBolt12MintDescription(
                methods: fetchedInfo.nuts.nut04.methods.map {
                    (PaymentMethodKind.from($0.method), $0.description)
                }
            )

            // Live NUT-05 advertisement is authoritative, including false.
            mintInfo.supportsAmountlessBolt11Melt = MintInfo.reportsAmountlessBolt11Melt(
                methods: fetchedInfo.nuts.nut05.methods.map {
                    (PaymentMethodKind.from($0.method), isSatUnit($0.unit), $0.amountless)
                }
            )

            // Likewise authoritative: a mint that pauses a direction or drops
            // the rail must stop being offered for transfers.
            mintInfo.bolt11Sat = Bolt11SatCapability.reported(
                mint: fetchedInfo.nuts.nut04.methods.map {
                    (PaymentMethodKind.from($0.method), isSatUnit($0.unit), $0.minAmount?.value, $0.maxAmount?.value)
                },
                mintingDisabled: fetchedInfo.nuts.nut04.disabled,
                melt: fetchedInfo.nuts.nut05.methods.map {
                    (PaymentMethodKind.from($0.method), isSatUnit($0.unit), $0.minAmount?.value, $0.maxAmount?.value)
                },
                meltingDisabled: fetchedInfo.nuts.nut05.disabled
            )
            if mintInfo.supportedMintMethods.contains(.onchain) {
                mintInfo.onchainMintConfirmations = await MintInfo.fetchOnchainMintConfirmations(mintURL: url)
                    ?? mintInfo.onchainMintConfirmations
            }
        }

        mintInfo.lastUpdated = now
        return mintInfo
    }

    private func advertisedMethods(
        _ disabled: Bool,
        _ rows: [(Cdk.PaymentMethod, Cdk.CurrencyUnit, String?, Cdk.Amount?, Cdk.Amount?)]
    ) -> [AdvertisedPaymentMethod] {
        guard !disabled else { return [] }
        var seen = Set<String>()
        return rows.compactMap { method, unit, name, minAmount, maxAmount in
            PaymentMethodKind.from(method).map {
                AdvertisedPaymentMethod(method: $0, unit: PaymentRequestDecoder.unitDescription(unit),
                                        name: name, minAmount: minAmount?.value, maxAmount: maxAmount?.value)
            }
        }.filter { seen.insert($0.id).inserted }
    }

    private func supportedUnits(from nuts: Cdk.Nuts) -> [String] {
        let units = (nuts.mintUnits + nuts.meltUnits)
            .map(PaymentRequestDecoder.unitDescription)
        let uniqueUnits = Array(Set(units)).sorted()
        return uniqueUnits.isEmpty ? ["sat"] : uniqueUnits
    }

    /// Units the mint can MINT (NUT-04) — used to gate the Receive unit selector
    /// so we never offer a melt-only unit for minting.
    private func mintableUnits(from nuts: Cdk.Nuts) -> [String] {
        let units = nuts.mintUnits.map(PaymentRequestDecoder.unitDescription)
        let uniqueUnits = Array(Set(units)).sorted()
        return uniqueUnits.isEmpty ? ["sat"] : uniqueUnits
    }

    private func isSatUnit(_ unit: Cdk.CurrencyUnit) -> Bool {
        if case .sat = unit {
            return true
        }
        return false
    }

}
