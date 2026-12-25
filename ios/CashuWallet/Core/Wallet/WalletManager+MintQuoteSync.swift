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
    /// Does not touch the global loading flag.
    @discardableResult
    func refreshPendingMintQuote(
        quoteId: String,
        force: Bool = false,
        observingQuoteID: String? = nil
    ) async -> MintQuoteReconciliationResult? {
        var shouldObserveOnchain = false
        let result: MintQuoteReconciliationResult?
        do {
            result = try await operationCoordinator.perform(
                kind: .mintQuote,
                resourceID: quoteId
            ) { lease in
                guard let result = await self.reconcileMintQuote(holding: lease, quoteId: quoteId, force: force) else {
                    await self.loadTransactions(
                        holding: lease,
                        includeRemoteObservations: false
                    )
                    shouldObserveOnchain = observingQuoteID != nil
                    return nil
                }
                // A previous status observer may already have recovered the
                // saga. Settled receives still need their visible balance read.
                if result.newlyIssued > 0 || result.hasSettledPayment {
                    await self.refreshBalance(holding: lease)
                }
                if self.shouldReloadTransactionsAfterMintQuoteRefresh(
                    quoteId: quoteId,
                    result: result
                ) {
                    await self.loadTransactions(
                        holding: lease,
                        includeRemoteObservations: false
                    )
                    shouldObserveOnchain = observingQuoteID != nil && result.quote.paymentMethod == .onchain
                }
                return result
            }
        } catch {
            return nil
        }

        if shouldObserveOnchain, let observingQuoteID {
            await refreshOnchainDepositObservations(observingQuoteID: observingQuoteID)
        }
        return result
    }

    /// Skip full SQLite + UserDefaults history rebuilds on unchanged unpaid
    /// Lightning ticks while a receive sheet polls every 2 seconds. On-chain
    /// quotes still reload so scoped explorer observations keep updating.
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

    func shouldAttemptMintQuote(quoteID: String) -> Bool {
        MintQuoteSchedulePolicy.shouldAttempt(
            record: walletStore.loadMintQuoteSchedules()[quoteID], now: Date(), force: false
        )
    }

    // MARK: - Foreground polling

    /// Called from a lifecycle-bound detail task. The balance and local receipt
    /// are refreshed before feedback; unrelated quotes/explorers are not polled.
    func monitorDisplayedMintQuote(quoteID: String, homeHaptic: Bool) async {
        await focusedMintQuoteMonitor.monitor(quoteID: quoteID) { quoteID in
            let result = await self.refreshPendingMintQuote(
                quoteId: quoteID, observingQuoteID: quoteID
            )
            if let result, result.newlyIssued > 0, !self.isMintTransferQuote(quoteID) {
                self.postReceivedMintNotification(
                    amount: result.newlyIssued, unit: result.quote.unit, homeHaptic: homeHaptic
                )
            }
            return result?.quote
        }
    }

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
        guard force || !focusedMintQuoteMonitor.isActive else { return }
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
        guard force || !focusedMintQuoteMonitor.isActive else { return false }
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

        guard force || !focusedMintQuoteMonitor.isActive else { return false }
        let selection = MintQuoteSchedulePolicy.select(
            quoteIDs: quoteIDs,
            existing: walletStore.loadMintQuoteSchedules(),
            now: Date(),
            force: force,
            reopenedQuoteIDs: reopenedQuoteIDs
        )
        walletStore.saveMintQuoteSchedules(selection.records)

        var mintedAny = false
        for quoteID in selection.quoteIDs {
            if !force && Task.isCancelled { break }
            guard force || !focusedMintQuoteMonitor.isActive else { break }
            guard let result = await reconcileMintQuote(holding: lease, quoteId: quoteID, force: force) else { continue }
            if result.newlyIssued > 0 {
                mintedAny = true
                // A transfer finishing late is the user's own money arriving,
                // not a payment received.
                if !transferQuoteIDs.contains(quoteID) {
                    postReceivedMintNotification(
                        amount: result.newlyIssued,
                        unit: result.quote.unit,
                        homeHaptic: true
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

    func postReceivedMintNotification(amount: UInt64, unit: String, homeHaptic: Bool) {
        guard amount > 0 else { return }
        NotificationCenter.default.post(
            name: .cashuTokenReceived,
            object: nil,
            userInfo: [
                "amount": amount,
                "unit": unit,
                "homeHaptic": homeHaptic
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
    func refreshOnchainDepositObservations(observingQuoteID: String? = nil) async {
        guard walletRepository != nil, db != nil else { return }
        let candidates: [TransactionService.OnchainObservationCandidate]
        do {
            candidates = try await operationCoordinator.perform(kind: .history) { _ in
                await self.transactionService.unissuedOnchainQuoteCandidates(
                    observingQuoteID: observingQuoteID
                )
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
        includeRemoteObservations: Bool = true,
        observingQuoteID: String? = nil
    ) async {
        await transactionService.loadTransactions(
            includeRemoteObservations: includeRemoteObservations,
            observingQuoteID: observingQuoteID
        )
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

    func isAlreadyIssuedMintError(_ error: Error) -> Bool {
        let errorString = "\(error.localizedDescription) \(String(describing: error))".lowercased()

        if errorString.contains("already being minted")
            || errorString.contains("not issued")
            || errorString.contains("not yet")
            || errorString.contains("unissued") {
            return false
        }

        return errorString.contains("already issued")
            || errorString.contains("already minted")
            || errorString.contains("quote is issued")
            || errorString.contains("state=issued")
    }
}
