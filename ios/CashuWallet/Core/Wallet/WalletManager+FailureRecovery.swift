import Cdk
import Foundation

extension WalletManager {
    /// Read-only state capture at a failed-operation boundary. This method is
    /// called while the coordinator lease is still held so the snapshot cannot
    /// race a second CDK writer. It logs counts and hashes only—never tokens,
    /// invoices, preimages, URLs, or saga JSON.
    func captureWalletFailureDiagnostics(
        holding lease: borrowing WalletLease,
        kind: WalletOperationCoordinator.Kind,
        operationID: String? = nil,
        quoteID: String? = nil
    ) async {
        var incompleteSagaCount = -1
        var knownSagaExists = false
        var reservedProofCount = -1
        var quoteReserved = false
        var quoteOperationHash = "none"

        if let db {
            incompleteSagaCount = (try? await db.getIncompleteSagas().count) ?? -1
            if let operationID {
                knownSagaExists = ((try? await db.getSaga(id: operationID)) ?? nil) != nil
                reservedProofCount = (try? await db.getReservedProofs(operationId: operationID).count) ?? -1
            }
            if let quoteID,
               let quote = try? await db.getMeltQuote(quoteId: quoteID) {
                quoteReserved = quote.usedByOperation != nil
                if let usedByOperation = quote.usedByOperation {
                    quoteOperationHash = WalletOperationCoordinator.privacySafeIdentifier(usedByOperation)
                }
            }
        }

        var inspectedWalletCount = 0
        var totalReservedBalance: UInt64 = 0
        var pendingSendCount = 0
        if let walletRepository {
            for mintURL in trackedMintUrlsForWalletAccess() {
                guard let wallet = try? await walletRepository.getWallet(
                    mintUrl: MintUrl(url: mintURL),
                    unit: .sat
                ) else { continue }
                inspectedWalletCount += 1
                if let reserved = try? await wallet.totalReservedBalance().value {
                    totalReservedBalance &+= reserved
                }
                pendingSendCount += (try? await wallet.getPendingSends().count) ?? 0
            }
        }

        let operationHash = operationID.map(WalletOperationCoordinator.privacySafeIdentifier) ?? "none"
        let quoteHash = quoteID.map(WalletOperationCoordinator.privacySafeIdentifier) ?? "none"
        AppLogger.wallet.info(
            "wallet-op failure-state kind=\(kind.rawValue, privacy: .public) operation=\(operationHash, privacy: .public) quote=\(quoteHash, privacy: .public) incomplete_sagas=\(incompleteSagaCount, privacy: .public) known_saga=\(knownSagaExists, privacy: .public) quote_reserved=\(quoteReserved, privacy: .public) quote_operation=\(quoteOperationHash, privacy: .public) reserved_proofs=\(reservedProofCount, privacy: .public) reserved_balance=\(totalReservedBalance, privacy: .public) pending_sends=\(pendingSendCount, privacy: .public) wallets=\(inspectedWalletCount, privacy: .public)"
        )
    }

    /// Ask CDK to reconcile any saga left by a failed interactive operation.
    /// Recovery is status-aware and may deliberately leave an externally
    /// ambiguous saga in place; this method never releases proofs, quotes, or
    /// saga rows directly.
    func recoverWalletStateAfterFailure(
        holding lease: borrowing WalletLease,
        kind: WalletOperationCoordinator.Kind,
        preferredMintURL: String?,
        unit: Cdk.CurrencyUnit = .sat
    ) async {
        guard let walletRepository else { return }

        let mintURLs: [String]
        if let preferredMintURL, !preferredMintURL.isEmpty {
            mintURLs = [preferredMintURL]
        } else {
            mintURLs = trackedMintUrlsForWalletAccess()
        }

        for mintURL in mintURLs {
            do {
                let wallet = try await walletRepository.getWallet(
                    mintUrl: MintUrl(url: mintURL),
                    unit: unit
                )
                let sagasBefore = (try? await db?.getIncompleteSagas().count) ?? -1
                let reservedBefore = (try? await wallet.totalReservedBalance().value) ?? UInt64.max
                let pendingBefore = (try? await wallet.getPendingSends().count) ?? -1

                // A successful zero count is positive evidence that this
                // operation did not leave a recoverable saga. A failed read
                // (-1) still warrants a best-effort CDK recovery attempt.
                guard sagasBefore != 0 else {
                    AppLogger.wallet.info(
                        "wallet-op foreground recovery kind=\(kind.rawValue, privacy: .public) resource=\(WalletOperationCoordinator.privacySafeIdentifier(mintURL), privacy: .public) skipped=no-incomplete-sagas reserved_before=\(reservedBefore, privacy: .public) pending_before=\(pendingBefore, privacy: .public)"
                    )
                    continue
                }

                let report = try await wallet.recoverIncompleteSagas()
                let sagasAfter = (try? await db?.getIncompleteSagas().count) ?? -1
                let reservedAfter = (try? await wallet.totalReservedBalance().value) ?? UInt64.max
                let pendingAfter = (try? await wallet.getPendingSends().count) ?? -1
                AppLogger.wallet.info(
                    "wallet-op foreground recovery kind=\(kind.rawValue, privacy: .public) resource=\(WalletOperationCoordinator.privacySafeIdentifier(mintURL), privacy: .public) recovered=\(report.recovered, privacy: .public) compensated=\(report.compensated, privacy: .public) skipped=\(report.skipped, privacy: .public) failed=\(report.failed, privacy: .public) sagas_before=\(sagasBefore, privacy: .public) sagas_after=\(sagasAfter, privacy: .public) reserved_before=\(reservedBefore, privacy: .public) reserved_after=\(reservedAfter, privacy: .public) pending_before=\(pendingBefore, privacy: .public) pending_after=\(pendingAfter, privacy: .public)"
                )
            } catch {
                AppLogger.wallet.warning(
                    "wallet-op foreground recovery failed kind=\(kind.rawValue, privacy: .public) resource=\(WalletOperationCoordinator.privacySafeIdentifier(mintURL), privacy: .public) error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }
    }
}
