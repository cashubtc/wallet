import Foundation
import Cdk

extension WalletManager {
    /// Stored accounts remain authoritative even if a mint stops advertising
    /// a currency. Include every tracked account in recovery and settlement.
    func trackedWalletsAssumingWalletOperationLease() async -> [Wallet] {
        guard let walletRepository else { return [] }
        let tracked = trackedMintUrlsForWalletAccess().map(MintURLIdentity.normalized)
        return await walletRepository.getWallets()
            .filter { tracked.contains(MintURLIdentity.normalized($0.mintUrl().url)) }
            .sorted {
                (tracked.firstIndex(of: MintURLIdentity.normalized($0.mintUrl().url)) ?? .max)
                    < (tracked.firstIndex(of: MintURLIdentity.normalized($1.mintUrl().url)) ?? .max)
            }
    }

    // MARK: - Mint Operations (Delegate to MintService)

    func addMint(url: String) async throws {
        let mint = try await operationCoordinator.perform(
            kind: .addMint,
            resourceID: url
        ) {
            try await self.mintService.addMint(url: url)
        }
        cachedDiscoveredAccounts = nil
        performICloudBackupInBackground()
        Task { await NostrMintBackupService.shared.backupCurrentMintsIfEnabled() }
        restoreAddedMintInBackground(url: mint.url)
        SentryService.breadcrumb("Mint added", category: "wallet.mint")
    }

    /// NUT-09 can take noticeably longer than connecting to a mint. Keep that
    /// recovery alive after the add sheet closes, then publish the recovered
    /// balance and history together. The second tracked-mint check prevents a
    /// completed restore from updating a mint the user removed meanwhile.
    private func restoreAddedMintInBackground(url: String) {
        Task { [weak self] in
            guard let self,
                  self.mintService.isMintTracked(url: url),
                  let walletRepository = self.walletRepository else {
                return
            }

            do {
                try await self.operationCoordinator.perform(
                    kind: .restore,
                    priority: .maintenance,
                    resourceID: url,
                    protectsBackgroundExecution: true
                ) {
                    let wallet = try await walletRepository.getWallet(
                        mintUrl: MintUrl(url: url),
                        unit: .sat
                    )
                    _ = try await wallet.restore()
                    ICloudRestoreState.removePendingMint(url)
                }

                guard self.mintService.isMintTracked(url: url) else { return }
                self.cachedDiscoveredAccounts = nil

                await self.refreshBalance()
                await self.loadTransactions()
                self.performICloudBackupInBackground()
                await NostrMintBackupService.shared.backupCurrentMintsIfEnabled()
                SentryService.breadcrumb("Mint restore completed", category: "wallet.mint")
            } catch {
                AppLogger.wallet.error(
                    "background restore failed resource=\(WalletOperationCoordinator.privacySafeIdentifier(url), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }
    }

    @discardableResult
    func removeMint(_ mint: MintInfo) async -> Bool {
        errorMessage = nil
        do {
            try await operationCoordinator.perform(kind: .removeMint) {
                // An unfinished transfer stays recorded and resumes when the
                // mint is added again; the remove sheet says so.
                try await self.mintService.removeMint(mint)
                ICloudRestoreState.removePendingMint(mint.url)
            }
        } catch is CancellationError {
            return false
        } catch {
            errorMessage = error.userFacingWalletMessage
            AppLogger.wallet.error(
                "remove mint failed error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            return false
        }
        cachedDiscoveredAccounts = nil
        await refreshBalance()
        performICloudBackupInBackground()
        Task { await NostrMintBackupService.shared.backupCurrentMintsIfEnabled() }
        SentryService.breadcrumb("Mint removed", category: "wallet.mint")
        return true
    }

    /// A transfer into or out of the mint has been paid for and not finished.
    func hasUnfinishedMintTransfer(mintURL: String) -> Bool {
        walletStore.loadMintTransfers().hasUnfinishedTransfer(referencing: mintURL)
    }

    func setActiveMint(_ mint: MintInfo) async throws {
        // Switching the default mint only updates local metadata and does not
        // alter balances or touch CDK/SQLite, so it does not need the
        // repository coordinator lease or a balance refresh.
        try await mintService.setActiveMint(mint)
    }

    /// Whether the given mint URL is already tracked by the wallet.
    func isMintKnown(url: String) -> Bool {
        mintService.isMintTracked(url: url)
    }


    func refreshOnchainConfirmations(mintURL: String) async {
        await mintService.refreshOnchainConfirmations(mintURL: mintURL)
    }

    func refreshMintInfo(force: Bool = false) async {
        guard mintService.hasStaleMintInfo(force: force) else { return }
        do {
            try await operationCoordinator.perform(
                kind: .mintInfo,
                priority: force ? .userInitiated : .maintenance
            ) {
                await self.mintService.refreshMintInfo(force: force)
            }
        } catch {
            // Cancellation is expected when the owning view disappears.
        }
    }

    /// Fetch full mint info from the mint's API via CashuDevKit
    func fetchFullMintInfo(mintUrl: String) async throws -> Cdk.MintInfo? {
        guard let walletRepository = walletRepository else {
            throw WalletError.notInitialized
        }
        return try await operationCoordinator.perform(kind: .mintInfo, resourceID: mintUrl) {
            let mintUrlObj = MintUrl(url: mintUrl)
            let wallet = try await walletRepository.getWallet(mintUrl: mintUrlObj, unit: .sat)
            return try await wallet.fetchMintInfo()
        }
    }

    /// Best-effort preview of a mint's identity (name, icon, payment methods),
    /// fetched through CashuDevKit. CDK requires a wallet entry before
    /// `fetchMintInfo()`, so this may prepare the mint in the CDK repository,
    /// but it does not add the mint to the app's saved mint list.
    func fetchMintPreviewInfo(url: String) async -> MintPreviewInfo? {
        guard let walletRepository else {
            return nil
        }

        let normalized = normalizePreviewMintUrl(url)
        let mintUrl = MintUrl(url: normalized)
        do {
            return try await operationCoordinator.perform(
                kind: .mintInfo,
                resourceID: normalized
            ) {
                if await !walletRepository.hasMint(mintUrl: mintUrl) {
                    try await walletRepository.createWallet(mintUrl: mintUrl, unit: .sat, targetProofCount: nil)
                }
                let wallet = try await walletRepository.getWallet(mintUrl: mintUrl, unit: .sat)
                guard let info = try await wallet.fetchMintInfo() else {
                    return nil
                }
                let mintMethods = info.nuts.nut04.methods.compactMap { PaymentMethodKind.from($0.method) }
                let meltMethods = info.nuts.nut05.methods.compactMap { PaymentMethodKind.from($0.method) }
                let methods = PaymentMethodKind.allCases.filter {
                    mintMethods.contains($0) || meltMethods.contains($0)
                }
                return MintPreviewInfo(name: info.name, iconUrl: info.iconUrl, methods: methods)
            }
        } catch is CancellationError {
            return nil
        } catch {
            AppLogger.wallet.error(
                "mint preview failed resource=\(WalletOperationCoordinator.privacySafeIdentifier(normalized), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            return nil
        }
    }

    private func normalizePreviewMintUrl(_ url: String) -> String {
        MintURLIdentity.fromUserInput(url)
    }

    // MARK: - Balance Operations
    func refreshBalance() async {
        do {
            try await operationCoordinator.perform(kind: .balance) {
                await self.refreshBalanceAssumingWalletOperationLease()
            }
        } catch {
            // Balance refresh is best effort. The coordinator already records
            // cancellation and timing without exposing wallet identifiers.
        }
    }

    /// Returns cached discovered accounts merged with live repository wallets,
    /// running the full SQLite scan only once per repository session (or when
    /// explicitly invalidated/forced).
    func discoverAccountsAssumingLease(forceRefresh: Bool = false) async throws -> [StoredWalletAccount] {
        guard let db, let walletRepository else { return [] }
        if !forceRefresh, let cached = cachedDiscoveredAccounts {
            var merged = Set(cached)
            var changed = false
            for wallet in await walletRepository.getWallets() {
                let account = StoredWalletAccount(mintURL: wallet.mintUrl().url, unit: wallet.unit())
                if merged.insert(account).inserted {
                    changed = true
                }
            }
            if changed {
                let sorted = merged.sorted { ($0.mintURL, $0.unitName) < ($1.mintURL, $1.unitName) }
                cachedDiscoveredAccounts = sorted
                return sorted
            }
            return cached
        }
        let discovered = try await StoredWalletAccount.discover(database: db, repository: walletRepository)
        cachedDiscoveredAccounts = discovered
        return discovered
    }

    /// Internal form for a higher-level workflow that already owns the shared
    /// repository lease. Never call this from an uncoordinated task.
    func refreshBalanceAssumingWalletOperationLease() async {
        guard walletRepository != nil else { return }
        let mintUrls = trackedMintUrlsForWalletAccess()
        
        guard !mintUrls.isEmpty else {
            if balance != 0 { balance = 0 }
            if !balancesByUnit.isEmpty { balancesByUnit = [:] }
            walletStore.saveBalancesByUnit([:])
            return
        }

        guard let db else { return }
        let projection: StoredBalanceProjection
        do {
            let accounts = try await discoverAccountsAssumingLease()
                .filter { account in mintUrls.contains { account.matches(mintURL: $0) } }
            projection = try await StoredBalanceProjection.load(accounts: accounts, previousTotals: balancesByUnit) { account in
                try await db.getBalance(mintUrl: MintUrl(url: account.mintURL), unit: account.unit, state: [.unspent])
            }
        } catch {
            AppLogger.wallet.error("Unable to discover stored currency accounts")
            return
        }
        guard !Task.isCancelled else { return }
        let unitTotals = projection.totals
        let balancesByMintURL = Dictionary(uniqueKeysWithValues: mintUrls.map { url in
            (url, projection.balance(mintURL: url, unit: .sat) ?? mints.first { $0.url == url }?.balance ?? 0)
        })
        mintService.updateMintBalances(balancesByMintURL)
        let newSatBalance = unitTotals["sat"] ?? 0
        if balance != newSatBalance { balance = newSatBalance }
        if balancesByUnit != unitTotals { balancesByUnit = unitTotals }
        walletStore.saveBalancesByUnit(unitTotals)
    }
}
