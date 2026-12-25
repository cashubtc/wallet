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
        performICloudBackup()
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
                    guard let db = self.db else { throw WalletError.notInitialized }
                    // Re-adding a mint whose unclaimed ecash is still on this
                    // device must not reset that token's proofs.
                    try await MintRestoreSafety.restore(database: db, wallet: wallet, mintURL: url)
                    ICloudRestoreState.removePendingMint(url)
                }

                guard self.mintService.isMintTracked(url: url) else { return }

                await self.refreshBalance()
                await self.loadTransactions(includeRemoteObservations: false)
                self.performICloudBackup()
                await NostrMintBackupService.shared.backupCurrentMintsIfEnabled()
                SentryService.breadcrumb("Mint restore completed", category: "wallet.mint")
            } catch {
                // Restore waits for the mint's unclaimed ecash; show the
                // balance this device already holds there meanwhile.
                if error is MintRestoreBlocked, self.mintService.isMintTracked(url: url) {
                    await self.refreshBalance()
                }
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
        await refreshBalance()
        performICloudBackup()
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

    #if DEBUG
    /// The debug component catalog's stand-in for a mint's NUT-06 info, so the
    /// mint detail screen renders fixture metadata with no wallet or network.
    /// Nil everywhere else.
    static var catalogMintInfo: ((String) throws -> Cdk.MintInfo?)?
    /// The catalog's balances for a mint's extra units (msat, usd), so the
    /// mint detail screen shows its per-unit rows with no wallet. Nil
    /// everywhere else.
    static var catalogUnitBalances: [String: UInt64]?
    #endif

    /// The mint info CashuDevKit saved at its last fetch, read from the
    /// wallet's own database with no network call, so the mint detail screen
    /// can show it at once. Nil when nothing was saved yet.
    func storedFullMintInfo(mintUrl: String) async -> Cdk.MintInfo? {
        #if DEBUG
        if Self.catalogMintInfo != nil { return nil }
        #endif
        guard let db else { return nil }
        return try? await db.getMint(mintUrl: MintUrl(url: mintUrl))
    }

    /// Fetch full mint info from the mint's API via CashuDevKit
    func fetchFullMintInfo(mintUrl: String) async throws -> Cdk.MintInfo? {
        #if DEBUG
        if let fixture = Self.catalogMintInfo { return try fixture(mintUrl) }
        #endif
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

    /// Internal form for a higher-level workflow that already owns the shared
    /// repository lease. Never call this from an uncoordinated task.
    func refreshBalanceAssumingWalletOperationLease() async {
        guard let walletRepository = walletRepository else { return }
        let mintUrls = trackedMintUrlsForWalletAccess()
        
        guard !mintUrls.isEmpty else {
            balance = 0
            balancesByUnit = [:]
            walletStore.saveBalancesByUnit([:])
            return
        }

        guard let db else { return }
        let projection: StoredBalanceProjection
        let payouts = await readBitcoinPayoutSettlements(database: db)
        do {
            let accounts = try await StoredWalletAccount.discover(database: db, repository: walletRepository)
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
        balance = unitTotals["sat"] ?? 0
        balancesByUnit = unitTotals
        if let payouts, !projection.failedAccounts.contains(where: { $0.unit == .sat }) {
            // Publish the lower ecash balance and release payout outputs together.
            bitcoinPayoutSettlements = payouts
        }
        walletStore.saveBalancesByUnit(unitTotals)
    }

    private func readBitcoinPayoutSettlements(database: WalletSqliteDatabase) async -> [String: BitcoinWallet.PayoutSettlement]? {
        guard canReceiveBitcoin else { return nil }
        guard let attempts = try? await database.listTransactions(mintUrl: nil, direction: .outgoing, unit: .sat) else { return nil }
        var settlements: [String: BitcoinWallet.PayoutSettlement] = [:]
        for attempt in attempts where attempt.paymentMethod.flatMap(PaymentMethodKind.from) == .onchain {
            guard let id = attempt.quoteId, settlements[id]?.status != .completed else { continue }
            switch attempt.status {
            case .completed:
                settlements[id] = .init(status: .completed, proof: attempt.paymentProof, fee: attempt.fee.value)
            case .failed:
                settlements[id] = .init(status: .failed, proof: nil, fee: attempt.fee.value)
            default:
                break
            }
        }
        for payout in rawBitcoinSnapshot?.payouts ?? [] where settlements[payout.quoteID] == nil {
            if await lightningService.meltEndedUnpaid(quoteID: payout.quoteID) {
                settlements[payout.quoteID] = .init(status: .failed, proof: nil, fee: 0)
            }
        }
        return settlements
    }
}
