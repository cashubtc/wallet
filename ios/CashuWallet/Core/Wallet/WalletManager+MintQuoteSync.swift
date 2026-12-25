import Foundation
import Cdk

extension WalletManager {
    /// Cooldown-gated sync for passive triggers (opening History, returning to
    /// foreground, the foreground poll). Skips when a sync ran within
    /// `mintQuoteSyncCooldown`, so a paid offer settles on its own without
    /// re-polling the mint on every tab switch. Pull-to-refresh calls
    /// `syncPendingMintQuotes(force: true)` to bypass the cooldown (explicit
    /// user intent).
    func syncPendingMintQuotesIfStale() async {
        if let last = lastMintQuoteSyncAt,
           Date().timeIntervalSince(last) < mintQuoteSyncCooldown {
            return
        }
        await syncPendingMintQuotes(force: false)
    }

    /// Reconcile one persisted quote against its mint. The returned counters
    /// distinguish "the Lightning payment arrived" from "the ecash was
    /// actually issued"; callers must never present success from the former.
    ///
    /// The caller only waits for it: the check and the issuance are the
    /// wallet's and finish even when the screen that asked has closed.
    /// `confirmationOwner` is nil for a quote the wallet pays itself, which is
    /// never a payment received.
    @discardableResult
    func refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Bool = false
    ) async -> MintQuoteReconciliationResult? {
        await Task {
            try? await operationCoordinator.perform(
                kind: .mintQuote,
                resourceID: quoteId,
                protectsBackgroundExecution: true
            ) { lease in
                await self.refreshPendingMintQuote(
                    holding: lease,
                    quoteId: quoteId,
                    confirmationOwner: confirmationOwner,
                    force: force
                )
            }
        }.value
    }

    private func refreshPendingMintQuote(
        holding lease: borrowing WalletLease,
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Bool
    ) async -> MintQuoteReconciliationResult? {
        guard let result = await reconcileMintQuote(holding: lease, quoteId: quoteId, force: force) else {
            await loadTransactions(holding: lease, includeRemoteObservations: false)
            return nil
        }
        // Another path may already have recovered the saga. Settled receives
        // still need their visible balance read.
        if result.newlyIssued > 0 || result.hasSettledPayment {
            await refreshBalance(holding: lease)
        }
        if shouldReloadTransactionsAfterMintQuoteRefresh(quoteId: quoteId, result: result) {
            await loadTransactions(holding: lease, includeRemoteObservations: false)
        }
        if let confirmationOwner, !isMintTransferQuote(quoteId) {
            postReceivedMintNotification(
                amount: result.newlyIssued, unit: result.quote.unit, confirmationOwner: confirmationOwner
            )
        }
        // Last, so a screen that shows the outcome finds the balance and the
        // history already there.
        focusedMintQuoteMonitor.publish(result.quote, retryStatus: result.retryStatus, isIssuing: false)
        return result
    }

    /// Skip full SQLite + UserDefaults history rebuilds on unchanged unpaid
    /// Lightning ticks while a receive sheet watches its quote. On-chain
    /// quotes still reload so their row keeps the stage of the deposit.
    private func shouldReloadTransactionsAfterMintQuoteRefresh(
        quoteId: String,
        result: MintQuoteReconciliationResult
    ) -> Bool {
        let hasExistingHistoryRow = transactionService.transactions.contains {
            $0.quoteId == quoteId || $0.id == quoteId
        }
        return Self.shouldReloadHistoryAfterMintQuoteRefresh(
            result: result,
            hasExistingHistoryRow: hasExistingHistoryRow
        )
    }

    nonisolated static func shouldReloadHistoryAfterMintQuoteRefresh(
        result: MintQuoteReconciliationResult,
        hasExistingHistoryRow: Bool
    ) -> Bool {
        if result.quote.paymentMethod == .onchain { return true }
        if result.newlyIssued > 0 || result.hasSettledPayment || result.hadOutstandingPayment { return true }
        if result.quote.state != .pending || result.retryStatus.state != .none || result.quote.isExpired {
            return true
        }
        if result.quote.paymentMethod == .bolt11 && !hasExistingHistoryRow { return true }
        return false
    }

    /// Restore the last honest paid-but-unissued state when a receive screen is
    /// reopened. The schedule metadata is advisory only; quote counters remain
    /// authoritative and callers must ignore this status once no amount is
    /// outstanding.
    func mintQuoteRetryStatus(quoteID: String) -> MintQuoteRetryStatus {
        guard let record = walletStore.loadMintQuoteSchedules()[quoteID] else {
            return MintQuoteRetryStatus()
        }
        return MintQuoteSchedulePolicy.retryStatus(for: record)
    }

    // MARK: - Watching a quote on screen

    /// Whether a quote on screen has been paid, and whether it has been minted.
    ///
    /// The quote is watched for as long as the stream is read, and the stream
    /// finishes when nothing more can happen to it: it was paid and issued, or
    /// its Lightning invoice ran out unpaid. A reusable offer never finishes.
    /// What the screen finds paid is issued by the wallet, which finishes that
    /// after the screen has gone. `confirmationOwner` is nil for a quote the
    /// wallet pays itself.
    func watchMintQuote(
        quoteID: String,
        confirmationOwner: ReceiveConfirmationOwner?
    ) -> AsyncStream<WatchedMintQuote> {
        focusedMintQuoteMonitor.watch(
            quoteID: quoteID,
            changes: [mintQuoteUpdates(quoteID: quoteID), onchainDepositSightings(quoteID: quoteID)],
            refresh: { quoteID in
                let result = await self.refreshPendingMintQuote(
                    quoteId: quoteID, confirmationOwner: confirmationOwner
                )
                return result?.wasChecked == true ? result?.quote : nil
            }
        )
    }

    /// The mint's own updates, for wallets that allow websockets.
    private func mintQuoteUpdates(quoteID: String) -> AsyncStream<Void> {
        guard SettingsManager.shared.useWebsockets else { return AsyncStream { $0.finish() } }
        return .mintQuoteUpdates(quoteID: quoteID) {
            // Opening the subscription touches the wallet and is serialized;
            // waiting for its updates is not.
            try await self.operationCoordinator.perform(kind: .mintQuote, resourceID: quoteID) { _ in
                try await self.lightningService.subscribeToMintQuote(quoteId: quoteID)
            }
        }
    }

    /// New block explorer sightings of a deposit to a watched address. Until
    /// the mint credits a deposit, the explorer is the only source for "in
    /// mempool" and confirmations (DESIGN.md → On-chain receive status), and
    /// since the mint credits on its own confirmation threshold, each new
    /// sighting is a reason to ask it.
    private func onchainDepositSightings(quoteID: String) -> AsyncStream<Void> {
        .signals { signal in
            var lastSighting: OnchainPaymentObservation?
            while !Task.isCancelled {
                let stored = try? await self.operationCoordinator.perform(kind: .history, resourceID: quoteID) { _ in
                    await self.lightningService.storedMintQuote(quoteId: quoteID)
                }
                // A quote that cannot be read right now is looked at again.
                if let quote = stored {
                    guard quote.paymentMethod == .onchain, quote.amountPaid == 0 else { return }
                    if let sighting = await self.observeOnchainDeposit(quote: quote), !Task.isCancelled,
                       sighting != lastSighting {
                        lastSighting = sighting
                        self.focusedMintQuoteMonitor.publishDeposit(sighting, for: quote)
                        signal()
                    }
                }
                try? await Task.sleep(for: self.onchainSightingInterval)
            }
        }
    }

    // MARK: - Foreground polling

    /// While the app is active, re-check pending quotes every
    /// `pendingQuotePollInterval` so a payment lands on its own — e.g. a
    /// BOLT12 offer paid from another wallet while Home sits open — instead of
    /// waiting for pull-to-refresh. The mint sync stays cooldown-gated (the
    /// poll interval equals `mintQuoteSyncCooldown`, so this never exceeds one
    /// pass per interval); the melt sync is a cheap no-op unless a NUT-05
    /// async melt is in flight and its in-process waiter died.
    /// Started/stopped from `CashuWalletApp` on scenePhase (Android parity).
    func startPendingQuoteForegroundPolling() {
        guard pendingQuotePollTask == nil else { return }
        pendingQuotePollTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let interval = self?.pendingQuotePollInterval else { break }
                try? await Task.sleep(nanoseconds: UInt64(interval * 1_000_000_000))
                guard !Task.isCancelled else { break }
                await self?.syncPendingMintQuotesIfStale()
                await self?.syncPendingMeltQuotes()
            }
        }
    }

    func stopPendingQuoteForegroundPolling() {
        pendingQuotePollTask?.cancel()
        pendingQuotePollTask = nil
    }

    struct MintQuoteSweepRefreshDecision: Equatable {
        let shouldRefreshBalance: Bool
        let shouldReloadTransactions: Bool
    }

    nonisolated static func sweepRefreshDecision(
        force: Bool,
        mintedAny: Bool,
        recoveredAny: Bool,
        selectedQuoteCount: Int
    ) -> MintQuoteSweepRefreshDecision {
        MintQuoteSweepRefreshDecision(
            shouldRefreshBalance: force || mintedAny || recoveredAny,
            shouldReloadTransactions: force || mintedAny || recoveredAny || selectedQuoteCount > 0
        )
    }

    /// Check every persisted, reconcilable quote and mint its outstanding
    /// counter delta. CDK keeps every BOLT12 quote in this list permanently,
    /// including fully-issued reusable offers, so later payments are still
    /// found after dismissal, app suspension, or relaunch.
    /// - Parameter force: `false` (poll / startup / History open) only runs
    ///   when the repository lane is idle; `true` (pull-to-refresh) preempts.
    func syncPendingMintQuotes(force: Bool = false) async {
        if force {
            // Run in an unstructured task so SwiftUI `.refreshable` cancellation
            // cannot abort a mid-flight mint before balance & history refresh.
            let task = Task { @MainActor [weak self] in
                guard let self else { return }
                var shouldObserveOnchain = false
                do {
                    shouldObserveOnchain = try await self.operationCoordinator.perform(kind: .quotePoll) { lease in
                        await self.mintUnissuedQuotesAcrossWallets(holding: lease, force: true)
                    }
                } catch {
                    // Best-effort: coordinator may reject if the wallet is shutting down.
                }
                if shouldObserveOnchain {
                    await self.refreshOnchainDepositObservations()
                }
            }
            await task.value
            return
        }

        var shouldObserveOnchain = false
        do {
            try await operationCoordinator.performIfIdle(kind: .quotePoll) { lease in
                shouldObserveOnchain = await self.mintUnissuedQuotesAcrossWallets(holding: lease, force: false)
            }
        } catch {
            // Passive maintenance is best effort and will run again next tick.
        }
        if shouldObserveOnchain {
            await refreshOnchainDepositObservations()
        }
    }

    private func mintUnissuedQuotesAcrossWallets(holding lease: borrowing WalletLease, force: Bool) async -> Bool {
        guard walletRepository != nil else { return false }
        lastMintQuoteSyncAt = Date()

        var recoveredAny = false
        if force {
            recoveredAny = await recoverIncompleteSagas(holding: lease)
        }

        await failEndedMintTransfers(holding: lease)
        let transfers = walletStore.loadMintTransfers()
        let transferQuoteIDs = transfers.ownedMintQuoteIDs

        // The CDK database is the durable ledger. Union it with app-level
        // receive intents so an older/migrated BOLT12 row is still explicitly
        // checked and produces a useful missing-quote diagnostic instead of
        // silently disappearing from maintenance.
        var quoteIDs = Set(CashuRequestStore.shared.requests.compactMap(\.quoteId))
        var reopenedQuoteIDs = Set<String>()
        if let db {
            do {
                let quotes = try await db.getUnissuedMintQuotes()
                quoteIDs.formUnion(quotes.map(\.id))
                reopenedQuoteIDs.formUnion(quotes.filter {
                    PaymentMethodKind.from($0.paymentMethod) == .onchain && $0.amountIssued.value == 0
                }.map(\.id))
            } catch {
                AppLogger.wallet.error(
                    "mint quote ledger scan failed error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }

        // CDK drops a quote from its unissued list the moment it issues, which
        // saga recovery can do without passing through this sweep. A committed
        // transfer's quote stays listed until it is seen issued — and past its
        // invoice's expiry, because the payment can still settle after that.
        let awaitingIssuance = transfers.awaitingIssuanceMintQuoteIDs
        quoteIDs.formUnion(awaitingIssuance)
        reopenedQuoteIDs.formUnion(awaitingIssuance)
        // A transfer still under review has an invoice nothing will pay until
        // the user confirms.
        quoteIDs.subtract(transfers.draftMintQuoteIDs)

        let selection = MintQuoteSchedulePolicy.select(
            quoteIDs: quoteIDs,
            existing: walletStore.loadMintQuoteSchedules(),
            now: Date(),
            force: force,
            reopenedQuoteIDs: reopenedQuoteIDs,
            // The screens that show these check them; the rest still get their turn.
            watchedQuoteIDs: force ? [] : focusedMintQuoteMonitor.watchedQuoteIDs
        )
        walletStore.saveMintQuoteSchedules(selection.records)

        var mintedAny = false
        for quoteID in selection.quoteIDs {
            if !force && Task.isCancelled { break }
            guard let result = await reconcileMintQuote(holding: lease, quoteId: quoteID, force: force) else { continue }
            focusedMintQuoteMonitor.publish(result.quote, retryStatus: result.retryStatus, isIssuing: false)
            if result.newlyIssued > 0 {
                mintedAny = true
                // A transfer finishing late is the user's own money arriving,
                // not a payment received.
                if !transferQuoteIDs.contains(quoteID) {
                    postReceivedMintNotification(
                        amount: result.newlyIssued,
                        unit: result.quote.unit,
                        confirmationOwner: .home
                    )
                }
            }
            if await operationCoordinator.hasWaitingUserOperation() { break }
        }

        let decision = Self.sweepRefreshDecision(
            force: force,
            mintedAny: mintedAny,
            recoveredAny: recoveredAny,
            selectedQuoteCount: selection.quoteIDs.count
        )

        if decision.shouldRefreshBalance {
            await refreshBalance(holding: lease)
        }

        if decision.shouldReloadTransactions {
            await loadTransactions(
                holding: lease,
                includeRemoteObservations: false
            )
        }
        return decision.shouldReloadTransactions && !focusedMintQuoteMonitor.isActive
    }

    /// Check → mint → verify one quote.
    /// A follow-up check also resolves the important ambiguous case where the
    /// mint issued ecash but the client lost the response. If another payment
    /// arrives during the attempt, `remainingAmount` stays positive and the
    /// next foreground tick mints that new delta.
    func reconcileMintQuote(holding lease: borrowing WalletLease, quoteId: String, force: Bool) async -> MintQuoteReconciliationResult? {
        let reconciler = MintQuoteReconciler(
            storedQuote: lightningService.storedMintQuote,
            checkQuote: lightningService.checkMintQuote,
            mintQuote: lightningService.mintTokens,
            issuing: { quote in
                self.focusedMintQuoteMonitor.publish(quote, retryStatus: MintQuoteRetryStatus(), isIssuing: true)
            },
            schedule: { self.walletStore.loadMintQuoteSchedules()[$0] },
            observed: recordMintQuoteObservation,
            failed: recordMintQuoteFailure,
            logFailure: { quoteID, error in
                AppLogger.wallet.error(
                    "mint quote reconciliation failed resource=\(WalletOperationCoordinator.privacySafeIdentifier(quoteID), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        )
        let result = await reconciler.reconcile(quoteID: quoteId, force: force)
        if let result, result.hasSettledPayment {
            noteMintTransferIssued(holding: lease, quoteID: quoteId)
        }
        return result
    }

    /// Register a newly-created/discovered quote without postponing an already
    /// due reconciliation. The first sweep sees it immediately.
    func rememberMintQuoteForScheduling(_ quote: MintQuoteInfo) {
        var schedules = walletStore.loadMintQuoteSchedules()
        guard schedules[quote.id] == nil else { return }
        schedules[quote.id] = MintQuoteScheduleRecord(
            firstObservedAt: Date().timeIntervalSince1970,
            isReusable: quote.paymentMethod == .bolt12
        )
        walletStore.saveMintQuoteSchedules(schedules)
    }

    private func recordMintQuoteObservation(_ quote: MintQuoteInfo) {
        var schedules = walletStore.loadMintQuoteSchedules()
        schedules[quote.id] = MintQuoteSchedulePolicy.observed(
            previous: schedules[quote.id],
            quote: quote,
            now: Date()
        )
        walletStore.saveMintQuoteSchedules(schedules)
    }

    @discardableResult
    private func recordMintQuoteFailure(
        quoteID: String,
        quote: MintQuoteInfo?
    ) -> MintQuoteRetryStatus {
        var schedules = walletStore.loadMintQuoteSchedules()
        let record = MintQuoteSchedulePolicy.failed(
            previous: schedules[quoteID],
            now: Date(),
            hadOutstandingPayment: (quote?.mintableAmount ?? 0) > 0,
            isReusable: quote?.paymentMethod == .bolt12
        )
        schedules[quoteID] = record
        walletStore.saveMintQuoteSchedules(schedules)
        return MintQuoteSchedulePolicy.retryStatus(for: record)
    }

    private func postReceivedMintNotification(
        amount: UInt64,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner
    ) {
        guard amount > 0 else { return }
        NotificationCenter.default.post(
            name: .cashuTokenReceived,
            object: nil,
            userInfo: [
                "amount": amount,
                "unit": unit,
                "homeHaptic": confirmationOwner == .home
            ]
        )
    }

    // MARK: - Transaction History

    func loadTransactions(includeRemoteObservations: Bool = true) async {
        do {
            try await operationCoordinator.perform(kind: .history) { lease in
                await self.loadTransactions(
                    holding: lease,
                    includeRemoteObservations: false
                )
            }
        } catch {
            // History refresh is best effort and may be cancelled with its view.
            return
        }
        if includeRemoteObservations {
            await refreshOnchainDepositObservations()
        }
    }

    /// Observe unissued on-chain deposit addresses against the block explorer
    /// without holding the wallet operation lane across network I/O. Reloads
    /// local history only when a sighting or txid changed.
    func refreshOnchainDepositObservations() async {
        guard walletRepository != nil, db != nil else { return }
        let candidates: [TransactionService.OnchainObservationCandidate]
        do {
            candidates = try await operationCoordinator.perform(kind: .history) { _ in
                await self.transactionService.unissuedOnchainQuoteCandidates()
            }
        } catch {
            return
        }
        guard !candidates.isEmpty, !Task.isCancelled else { return }
        let changed = await transactionService.observeOnchainCandidates(candidates)
        guard changed, !Task.isCancelled else { return }
        await loadTransactions(includeRemoteObservations: false)
    }

    /// For a workflow that is already inside a wallet operation, where
    /// `loadTransactions(includeRemoteObservations:)` would wait for its own
    /// caller.
    func loadTransactions(
        holding lease: borrowing WalletLease,
        includeRemoteObservations: Bool = true
    ) async {
        await transactionService.loadTransactions(includeRemoteObservations: includeRemoteObservations)
        reconcileQuoteIntents()
        objectWillChange.send()
    }

    /// Attach freshly-loaded incoming Lightning / on-chain transactions to the
    /// receive-intent backing their mint quote, so a reusable BOLT12 offer (or a
    /// BOLT11 invoice / on-chain address) aggregates its payments into one row
    /// and the duplicate per-payment row is suppressed via the intent's
    /// `receivedPayments` (the same mechanic Cashu Requests already use).
    /// Idempotent: `attachPayment(quoteId:)` skips ids already recorded, so a
    /// steady-state reload does nothing and never re-persists.
    private func reconcileQuoteIntents() {
        let store = CashuRequestStore.shared
        let ownedQuoteIds = Set(store.requests.compactMap(\.quoteId))
        guard !ownedQuoteIds.isEmpty else { return }

        for tx in transactionService.transactions where tx.type == .incoming {
            guard let quoteId = tx.quoteId, ownedQuoteIds.contains(quoteId) else { continue }
            store.attachPayment(quoteId: quoteId, transactionId: tx.id, amount: tx.amount, mintUrl: tx.mintUrl)
        }
    }
}
