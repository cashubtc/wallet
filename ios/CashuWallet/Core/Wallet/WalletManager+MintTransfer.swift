import Foundation

extension WalletManager {
    // MARK: - Transfers between held mints

    /// Quote moving `amount` from one held mint to another. `amount` is what
    /// arrives; the source pays it plus the fee reserve.
    ///
    /// The quotes exist at both mints from here on. Pass the plan to
    /// `executeMintTransfer`, or to `discardMintTransferPlan` if the user backs
    /// out — never just drop it.
    func prepareMintTransfer(
        from sourceMintURL: String,
        to destinationMintURL: String,
        amount: UInt64
    ) async throws -> MintTransferPlan {
        // One lease for both quotes and the record, so a history load cannot
        // run in between and read the destination quote as a stray invoice.
        try await operationCoordinator.perform(kind: .transferQuote, resourceID: sourceMintURL) { lease in
            try await self.mintTransferEngine(holding: lease)
                .prepare(from: sourceMintURL, to: destinationMintURL, amount: amount)
        }
    }

    /// Quote the largest amount the source can move to the destination in one
    /// payment. Makes several quotes at both mints to find it, so call it for
    /// an explicit request only.
    func prepareMaxMintTransfer(
        from sourceMintURL: String,
        to destinationMintURL: String
    ) async throws -> MintTransferPlan {
        try await operationCoordinator.perform(kind: .transferQuote, resourceID: sourceMintURL) { lease in
            try await self.mintTransferEngine(holding: lease)
                .prepareMax(from: sourceMintURL, to: destinationMintURL)
        }
    }

    /// Run a prepared transfer: pay the destination's invoice from the source,
    /// then issue the ecash at the destination.
    ///
    /// Returns `.settling` when either leg is slow. Nothing more is needed from
    /// the caller then: the pending-quote sweeps finish it, across relaunches.
    func executeMintTransfer(
        _ plan: MintTransferPlan,
        onStage: (MintTransferStage) -> Void = { _ in }
    ) async throws -> MintTransferOutcome {
        mintTransfersInFlight.insert(plan.id)
        defer { mintTransfersInFlight.remove(plan.id) }
        do {
            // The two legs take separate leases; the assertion covers the gap.
            let outcome = try await withBackgroundWriteAssertion("mint-transfer") {
                try await self.mintTransferEngine().execute(plan, onStage: onStage)
            }
            SentryService.breadcrumb("Mint transfer \(outcome.breadcrumb)", category: "wallet.transfer")
            return outcome
        } catch {
            // A failed transfer may have removed its quotes or changed its row.
            await loadTransactions(includeRemoteObservations: false)
            throw error
        }
    }

    /// Forget a plan the user backed out of. Safe to call at any point: once
    /// the melt has started it removes nothing.
    func discardMintTransferPlan(_ plan: MintTransferPlan) async {
        await mintTransferEngine().discard(plan)
    }

    // MARK: - Maintenance hooks

    /// Whether `quoteID` is the destination quote of a transfer or the deposit
    /// quote of a move to Spending. Its issuance moves the user's own money,
    /// so it is never announced as a payment received.
    func isOwnMoneyMintQuote(_ quoteID: String) -> Bool {
        ownMoneyMintQuoteIDs.contains(quoteID)
    }

    /// The mint quotes whose issuance is the user's own money arriving:
    /// transfers between mints and moves from Savings.
    var ownMoneyMintQuoteIDs: Set<String> {
        walletStore.loadMintTransfers().ownedMintQuoteIDs
            .union(walletStore.loadSavingsMoves().ownedMintQuoteIDs)
    }

    func noteMintTransferIssued(holding lease: borrowing WalletLease, quoteID: String) {
        mintTransferEngine(holding: lease).noteIssued(quoteID: quoteID)
    }

    /// Drafts left by a previous launch have no review screen any more.
    func discardAbandonedMintTransferDrafts(holding lease: borrowing WalletLease) async {
        await mintTransferEngine(holding: lease).discardAbandonedDrafts(before: startedAt)
    }

    func failEndedMintTransfers(holding lease: borrowing WalletLease) async {
        await mintTransferEngine(holding: lease).failEndedTransfers(excluding: mintTransfersInFlight)
    }

    /// The engine for work that is not inside a wallet operation: executing or
    /// discarding a plan. Every step takes its own lease.
    private func mintTransferEngine() -> MintTransferEngine {
        mintTransferEngine { mintQuoteID, meltQuoteID in
            (try? await self.operationCoordinator.perform(kind: .transferQuote) { _ in
                await self.lightningService.removeUnusedQuotes(
                    mintQuoteID: mintQuoteID,
                    meltQuoteID: meltQuoteID
                )
            }) ?? false
        }
    }

    /// The engine for one step inside a wallet operation: preparing a plan or
    /// maintaining the records. It must not `execute`, because melting and
    /// issuing take their own lease.
    private func mintTransferEngine(holding lease: borrowing WalletLease) -> MintTransferEngine {
        mintTransferEngine { mintQuoteID, meltQuoteID in
            await self.lightningService.removeUnusedQuotes(
                mintQuoteID: mintQuoteID,
                meltQuoteID: meltQuoteID
            )
        }
    }

    private func mintTransferEngine(
        removeUnusedQuotes: @escaping (_ mintQuoteID: String, _ meltQuoteID: String?) async -> Bool
    ) -> MintTransferEngine {
        MintTransferEngine(
            mints: { self.mints },
            createMintQuote: { amount, mintURL in
                try await self.lightningService.createMintQuote(
                    amount: amount,
                    method: .bolt11,
                    targetMintURL: mintURL
                )
            },
            createMeltQuote: { request, mintURL in
                try await self.lightningService.createMeltQuote(request: request, preferredMintURL: mintURL)
            },
            createMaxQuotes: { sourceMintURL, destinationMintURL in
                try await self.lightningService.createMaxCrossMintQuotes(
                    sourceMintURL: sourceMintURL,
                    destinationMintURL: destinationMintURL
                )
            },
            melt: { quoteID, mintURL, selection in
                try await self.meltTokens(quoteId: quoteID, mintUrl: mintURL, selection: selection)
            },
            issue: { mintQuoteID in
                await self.refreshPendingMintQuote(
                    quoteId: mintQuoteID, confirmationOwner: nil, force: true
                )?.hasSettledPayment == true
            },
            removeUnusedQuotes: removeUnusedQuotes,
            meltEndedUnpaid: { meltQuoteID in
                await self.lightningService.meltEndedUnpaid(quoteID: meltQuoteID)
            },
            loadRecords: { self.walletStore.loadMintTransfers() },
            saveRecords: { self.walletStore.saveMintTransfers($0) }
        )
    }
}

private extension MintTransferOutcome {
    var breadcrumb: String {
        switch self {
        case .completed: "completed"
        case .settling(.payment): "payment settling"
        case .settling(.issuance): "issuance settling"
        }
    }
}
