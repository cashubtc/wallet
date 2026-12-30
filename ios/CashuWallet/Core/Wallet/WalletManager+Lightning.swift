import Foundation
import Cdk

extension WalletManager {
    // MARK: - Lightning Operations (Delegate to LightningService)

    func createMintQuote(
        amount: UInt64?,
        method: PaymentMethodKind = .bolt11,
        targetMintURL: String? = nil,
        unit: String = "sat",
        description: String? = nil
    ) async throws -> MintQuoteInfo {
        try await createMintQuote(
            amount: amount,
            method: method,
            targetMintURL: targetMintURL,
            unit: unit,
            description: description,
            onCreated: nil
        )
    }

    /// `onCreated` sees the quote before History reloads, so a quote made
    /// only to read the mint's network (on-chain rail activation) is marked
    /// before it could list.
    func createMintQuote(
        amount: UInt64?,
        method: PaymentMethodKind,
        targetMintURL: String?,
        unit: String = "sat",
        description: String? = nil,
        onCreated: ((MintQuoteInfo) -> Void)?
    ) async throws -> MintQuoteInfo {
        try await operationCoordinator.perform(
            kind: .mintQuote,
            resourceID: targetMintURL
        ) { lease in
            let quote = try await self.lightningService.createMintQuote(
                amount: amount,
                method: method,
                targetMintURL: targetMintURL,
                unit: PaymentRequestDecoder.currencyUnit(from: unit),
                description: description
            )
            onCreated?(quote)
            self.rememberMintQuoteForScheduling(quote)
            await self.loadTransactions(holding: lease, includeRemoteObservations: false)
            return quote
        }
    }

    func existingAmountlessOffer(
        mintURL: String,
        unit: String,
        description: String? = nil
    ) async throws -> MintQuoteInfo? {
        try await operationCoordinator.perform(kind: .mintQuote, resourceID: mintURL) { _ in
            let quote = try await self.lightningService.existingAmountlessOffer(
                mintURL: mintURL,
                unit: PaymentRequestDecoder.currencyUnit(from: unit),
                description: description
            )
            if let quote { self.rememberMintQuoteForScheduling(quote) }
            return quote
        }
    }

    func existingOnchainMintQuote(mintURL: String? = nil) async throws -> MintQuoteInfo? {
        try await operationCoordinator.perform(kind: .mintQuote) { _ in
            // A move's deposit quote is never shown as an address to pay.
            let quote = try await self.lightningService.existingOnchainMintQuote(
                mintURL: mintURL,
                excluding: self.walletStore.loadSavingsMoves().ownedMintQuoteIDs
            )
            if let quote { self.rememberMintQuoteForScheduling(quote) }
            return quote
        }
    }

    /// One explorer look at the deposit address on screen. No wallet lease:
    /// it never touches CDK, only the block explorer and local evidence.
    func observeOnchainDeposit(quote: MintQuoteInfo) async -> OnchainPaymentObservation? {
        guard quote.paymentMethod == .onchain else { return nil }
        return await transactionService.observeOnchainDeposit(
            quoteId: quote.id,
            address: quote.request,
            mintURL: quote.mintURL,
            createdAt: quote.updatedAt ?? Date()
        )
    }

    func storedOnchainObservation(quoteId: String) -> OnchainPaymentObservation? {
        transactionService.storedOnchainObservation(quoteId: quoteId)
    }

    func createMeltQuote(
        request: String,
        amount: UInt64? = nil,
        preferredMintURL: String? = nil
    ) async throws -> MeltQuoteInfo {
        try await operationCoordinator.perform(
            kind: .meltQuote,
            resourceID: preferredMintURL
        ) { _ in
            try await self.lightningService.createMeltQuote(
                request: request,
                amount: amount,
                preferredMintURL: preferredMintURL
            )
        }
    }

    func createHumanReadableMeltQuote(
        address: String,
        amount: UInt64,
        preferredMintURL: String? = nil
    ) async throws -> MeltQuoteInfo {
        try await operationCoordinator.perform(
            kind: .meltQuote,
            resourceID: preferredMintURL
        ) { _ in
            try await self.lightningService.createHumanReadableMeltQuote(
                address: address,
                amount: amount,
                preferredMintURL: preferredMintURL
            )
        }
    }

    func createOnchainMeltQuote(
        address: String,
        amount: UInt64,
        preferredMintURL: String? = nil
    ) async throws -> MeltQuoteInfo {
        try await createOnchainMeltQuote(
            address: address, amount: amount, preferredMintURL: preferredMintURL, feeTier: nil
        )
    }

    /// `feeTier` picks one of the mint's confirmation targets; nil takes its default.
    func createOnchainMeltQuote(
        address: String,
        amount: UInt64,
        preferredMintURL: String?,
        feeTier: FeeTier?
    ) async throws -> MeltQuoteInfo {
        try await operationCoordinator.perform(
            kind: .meltQuote,
            resourceID: preferredMintURL
        ) { _ in
            try await self.lightningService.createOnchainMeltQuote(
                address: address,
                amount: amount,
                preferredMintURL: preferredMintURL,
                feeTier: feeTier
            )
        }
    }

    /// The input and swap fees melting `quoteId` would charge on top of its fee
    /// reserve, learned by preparing the melt and releasing it again; nothing
    /// is sent. Pass them back as `.reviewed` so the melt pays only what was reviewed.
    func reviewMeltPreparation(quoteId: String, mintUrl: String? = nil) async throws -> MeltPreparationFees {
        try await operationCoordinator.perform(
            kind: .melt,
            resourceID: quoteId,
            protectsBackgroundExecution: true
        ) { _ in
            try await self.lightningService.reviewMeltPreparation(quoteId: quoteId, mintUrl: mintUrl)
        }
    }

    func meltTokens(
        quoteId: String,
        mintUrl: String? = nil,
        selection: MeltProofSelection = .automatic
    ) async throws -> MeltPaymentResult {
        let confirmation: LightningService.MeltConfirmation
        do {
            confirmation = try await operationCoordinator.perform(
                kind: .melt,
                resourceID: quoteId,
                protectsBackgroundExecution: true,
                defaultFailureOutcome: .ambiguousFailure
            ) { lease in
                do {
                    return try await self.lightningService.meltTokens(
                        quoteId: quoteId,
                        mintUrl: mintUrl,
                        selection: selection
                    )
                } catch {
                    await self.captureWalletFailureDiagnostics(
                        holding: lease,
                        kind: .melt,
                        operationID: (error as? MeltPaymentRecoveryError)?.operationID,
                        quoteID: quoteId
                    )
                    throw error
                }
            }
        } catch let recoveryError as MeltPaymentRecoveryError {
            // CDK persists the melt saga and its Pending transaction, so an
            // unresolved outcome needs no local record: startup recovery and
            // the foreground poll reconcile it. Refresh so held funds leave the
            // balance and the pending payment shows in History (Android parity).
            await refreshBalance()
            await loadTransactions(includeRemoteObservations: false)
            throw recoveryError
        }
        let result = confirmation.result
        if result.settlement == .pending {
            // Mint accepted the payment for asynchronous NUT-05 settlement and
            // it outlived the in-lane lightning wait (or is on-chain). CDK
            // tracks the pending transaction; the coordinated foreground poll
            // and startup recovery drive terminal reconciliation, including
            // after relaunch.
            SentryService.breadcrumb("Melt accepted for async settlement", category: "wallet.lightning")

            // A capped lightning wait hands back the still-running settlement
            // watcher. Observe it so balance/history refresh the moment the
            // melt lands, instead of waiting for the next poll tick. The lease is
            // long gone by then, so each refresh takes its own.
            if let deferred = confirmation.deferredSettlement {
                Task { [weak self] in
                    guard (try? await deferred.value) != nil else { return }
                    await self?.refreshBalance()
                    await self?.loadTransactions(includeRemoteObservations: false)
                }
            }
        } else {
            SentryService.breadcrumb("Lightning payment sent", category: "wallet.lightning")
        }
        await refreshBalance()
        await loadTransactions(includeRemoteObservations: false)
        return result
    }
}
