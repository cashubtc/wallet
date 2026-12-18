import Foundation
import Cdk

/// Asynchronous melt settlement (NUT-05).
///
/// When a mint accepts a melt with `Prefer: respond-async` — on-chain payments
/// especially can take minutes to settle — `confirmPreferAsync()` hands back a
/// `PendingMelt` instead of a final result. Lightning melts await its `wait()`
/// *inside* the melt lease for a bounded window (see
/// `LightningService.MeltSettlementWait`), so they normally return settled. A
/// wait that outlives the cap keeps running as a detached settlement watcher —
/// the Swift bindings cannot cancel the native future, and CDK's docs direct
/// foreign callers to run `wait()` in a background task — whose only lane
/// re-entry is the coordinated balance/history refresh once it lands.
///
/// CDK 0.18 persists the melt as a Pending transaction backed by a durable
/// saga, so no app-side quote tracking is needed: `recoverIncompleteSagas()`
/// re-checks in-flight melts with their mints and flips the transactions to
/// completed/failed when settlement resolves — the safety net behind both the
/// watcher and an app relaunch.
extension WalletManager {
    /// Reconcile melts still recorded as pending — e.g. after a relaunch killed
    /// the in-process waiter. Cheap no-op when no saga is incomplete.
    func syncPendingMeltQuotes() async {
        guard walletRepository != nil else { return }

        do {
            try await operationCoordinator.performIfIdle(kind: .pendingMeltPoll) {
                var settledAny = false
                for wallet in await self.trackedWalletsAssumingWalletOperationLease() {
                    guard !Task.isCancelled else { break }
                    do {
                        let report = try await wallet.recoverIncompleteSagas()
                        let returnedFunds = try await self.lightningService.recoverAbandonedReservations(wallet: wallet)
                        settledAny = settledAny || returnedFunds || report.recovered > 0 || report.compensated > 0
                    } catch is CancellationError {
                        break
                    } catch {
                        AppLogger.wallet.error(
                            "pending operation reconciliation failed error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                        )
                    }
                    if await self.operationCoordinator.hasWaitingUserOperation() { break }
                }

                let hasUnresolvedPayout = self.rawBitcoinSnapshot?.payouts.contains {
                    self.bitcoinPayoutSettlements[$0.quoteID] == nil
                } ?? false
                if settledAny || hasUnresolvedPayout {
                    await self.refreshBalanceAssumingWalletOperationLease()
                    await self.loadTransactionsAssumingWalletOperationLease(includeRemoteObservations: false)
                }
            }
        } catch {
            // Passive settlement polling will retry on the next foreground tick.
        }
    }
}

/// Where a payment the wallet is still waiting on has ended up.
enum MeltFinalOutcome: Equatable {
    case paid(amount: UInt64, fee: UInt64)
    case failed
}

extension WalletManager {
    /// The final outcome of the outgoing payment for `quoteID`, read from the
    /// same ledger History shows, or nil while it is still pending or not yet
    /// listed. Rows are newest-first, so a retried quote resolves to its
    /// latest attempt.
    nonisolated static func meltFinalOutcome(
        quoteID: String,
        in transactions: [WalletTransaction]
    ) -> MeltFinalOutcome? {
        guard let row = transactions.first(where: { $0.type == .outgoing && $0.quoteId == quoteID }) else {
            return nil
        }
        switch row.status {
        case .pending: return nil
        case .completed: return .paid(amount: row.amount, fee: row.fee)
        case .failed, .expired: return .failed
        }
    }

    /// Follow a payment the mint hasn't confirmed until its outcome is final,
    /// so a status screen left open moves on by itself instead of waiting
    /// forever. Each pass asks the mint through the shared pending-melt
    /// reconciliation and reloads the ledger, because a saga settled during
    /// the payment's own recovery is already final in the database while
    /// the in-memory list still says pending. Returns nil when cancelled.
    func awaitMeltFinalOutcome(
        quoteID: String,
        pollInterval: TimeInterval = 5
    ) async -> MeltFinalOutcome? {
        while !Task.isCancelled {
            if let outcome = Self.meltFinalOutcome(quoteID: quoteID, in: transactions) {
                return outcome
            }
            try? await Task.sleep(nanoseconds: UInt64(pollInterval * 1_000_000_000))
            guard !Task.isCancelled else { return nil }
            await syncPendingMeltQuotes()
            guard !Task.isCancelled else { return nil }
            await loadTransactions(includeRemoteObservations: false)
        }
        return nil
    }
}
