import Foundation
import Cdk

/// How a scanned/pasted Cashu payment request should be paid, decided against
/// what the wallet currently holds. Shared by the home scanner, the Send flow,
/// and NFC so all three route identically.
enum CashuRequestRoute {
    /// A held mint can satisfy the request now — land on the creq pay screen.
    case payWithEcash(CashuPaymentRequestSummary)
    /// Can't pay from ecash, but a BIP-321 bolt11 fallback rides along — hand the
    /// normalized invoice to the existing Lightning melt flow (the recipient
    /// offered it for exactly this).
    case payBolt11Fallback(String)
    /// Can't pay from ecash and no bolt11 fallback — land on the creq screen so
    /// the user can add the required mint and fund it ("Add & pay").
    case acquireThenPay(CashuPaymentRequestSummary)
}

/// User-visible explanation for a Cashu Request route that materially changes
/// rails or requires recovery. The ordinary compatible-mint path intentionally
/// maps to nil so confirmations do not repeat the mint selector as "Pay from".
enum CashuRequestRouteExplanation: Equatable, Sendable {
    enum State: Equatable, Sendable {
        case compatibleMint
        case lightningFallback
        case addRequestedMint(targetMintURL: String?)
        case topUpTargetMint(targetMintURL: String?)
        case unavailable
    }

    case lightningFallback
    case addRequestedMint(target: String?)
    case topUpTargetMint(target: String?)

    init?(state: State) {
        switch state {
        case .compatibleMint, .unavailable:
            return nil
        case .lightningFallback:
            self = .lightningFallback
        case .addRequestedMint(let targetMintURL):
            self = .addRequestedMint(target: Self.displayTarget(from: targetMintURL))
        case .topUpTargetMint(let targetMintURL):
            self = .topUpTargetMint(target: Self.displayTarget(from: targetMintURL))
        }
    }

    /// Localized row value shared by confirmation and terminal status screens.
    var localizedValue: String {
        switch self {
        case .lightningFallback:
            return String(localized: "Lightning fallback")
        case .addRequestedMint(let target):
            if let target {
                return String(localized: "Add requested mint: \(target)")
            }
            return String(localized: "Add requested mint")
        case .topUpTargetMint(let target):
            if let target {
                return String(localized: "Top up target mint: \(target)")
            }
            return String(localized: "Top up target mint")
        }
    }

    private static func displayTarget(from rawURL: String?) -> String? {
        guard let rawURL else { return nil }
        let trimmed = rawURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        guard let components = URLComponents(string: trimmed) else {
            return trimmed
        }
        if let host = components.host, !host.isEmpty {
            if let port = components.port {
                return "\(host):\(port)"
            }
            return host
        }
        // A malformed absolute URL is not useful payment context. A bare mint
        // name remains useful and is kept as a safe fallback.
        return components.scheme == nil ? trimmed : nil
    }
}

/// Progress checkpoints for the "Add mint & pay" flow, driven back to the
/// confirm screen's overlay so the user sees what's happening.
enum AddMintPayStage: Equatable {
    case addingMint, preparingTransfer, waitingForPayment, minting, paying
}

/// Thrown by the acquire-then-pay flow when no held mint can bankroll the
/// transfer. Carries the already-created target mint quote so the caller can
/// present a Lightning top-up QR and finish once it's paid.
struct NeedsExternalTopUp: Error {
    let targetQuote: MintQuoteInfo
    let targetMintURL: String
    let mintAmount: UInt64
}

/// Thrown when the Lightning payment landed but the mint hasn't issued proofs
/// yet — a soft, self-healing state (History refresh / claim retries finish it).
/// `funding` is the transfer that paid the top-up, when a held mint paid it, so
/// the failure face can still show what that transfer cost.
struct MintSettling: Error {
    var funding: MeltPaymentResult?
}

/// The fee row for a request paid by funding its mint first. The fee is the
/// Lightning transfer that funded the mint, known only once it has run.
enum CashuRequestFundingFee {
    /// The funding transfer is still running.
    case awaiting
    /// The attempt is over. Nil when no held mint paid the transfer (an
    /// external top-up) or the transfer's result was lost to a later failure.
    case finished(MeltPaymentResult?)

    /// The transfer is over and cost nothing, exactly: the row is left out,
    /// as on the melt receipts. An upper bound is never free.
    var isFree: Bool {
        guard case .finished(let result?) = self else { return false }
        return result.settlement == .settled && result.feePaid == 0
    }

    /// Nil while awaiting, so the row keeps its spinner. Matches the melt
    /// receipts: an upper bound while the mint settles, the fee paid, and
    /// "Unavailable" when the fee is not known. Callers leave the row out
    /// when `isFree`.
    func text(format: (UInt64) -> String) -> String? {
        switch self {
        case .awaiting:
            return nil
        case .finished(let result):
            guard let result, let fee = result.feePaid else { return "Unavailable" }
            if result.settlement == .pending { return "Up to \(format(fee))" }
            return format(fee)
        }
    }
}

/// How much to mint at a request's target mint before paying it. A mint the
/// wallet already holds only needs what its balance is missing, so the top-up
/// covers the shortfall, not the whole request. The buffer covers the target's
/// input fee across a bounded number of proofs; virtually all mints charge none.
enum CashuRequestTopUp {
    static let maximumInputProofs: UInt64 = 32

    /// Returns the shortfall that must be minted at the target mint, or `0`
    /// when `heldBalance` already covers `requested` plus the input-fee buffer.
    static func shortfall(requested: UInt64, inputFeePpk: UInt64, heldBalance: UInt64) -> UInt64 {
        // Saturating arithmetic: a mint's advertised fee must never trap the app.
        let totalPpk = inputFeePpk.multipliedReportingOverflow(by: maximumInputProofs)
        let feeBuffer: UInt64 = inputFeePpk == 0 ? 0
            : totalPpk.overflow ? .max : max(1, totalPpk.partialValue / 1000 + (totalPpk.partialValue % 1000 == 0 ? 0 : 1))
        let sum = requested.addingReportingOverflow(feeBuffer)
        let needed = sum.overflow ? UInt64.max : sum.partialValue
        return needed > heldBalance ? needed - heldBalance : 0
    }

    static func mintAmount(requested: UInt64, inputFeePpk: UInt64, heldBalance: UInt64) -> UInt64 {
        // A mint can't issue zero, and the route only funds a mint whose
        // balance falls short, so at least one sat is always minted.
        return max(1, shortfall(requested: requested, inputFeePpk: inputFeePpk, heldBalance: heldBalance))
    }
}

extension WalletManager {
    // MARK: - Cashu Payment Requests

    /// Whether a held mint can satisfy `summary` from ecash right now. Mirrors the
    /// candidate selection in `selectMint(forCashuPaymentRequest:...)`: filter
    /// held mints to the requested hosts (empty = any mint), then check balance.
    /// Amountless requests are fulfillable as long as some candidate is held —
    /// the pay screen enforces per-mint affordability once an amount is entered.
    func canFulfillFromEcash(_ summary: CashuPaymentRequestSummary) -> Bool {
        guard summary.isSatUnit else { return false }

        let candidates = MintSelection.matching(mints, requestedURLs: summary.mints)

        guard !candidates.isEmpty else { return false }

        if let amount = summary.amount, amount > 0 {
            return candidates.contains { $0.balance >= amount }
        }
        return true
    }

    /// The single routing decision: prefer ecash when a held mint can pay; else
    /// fall back to a bundled bolt11; else offer to add the mint and fund it.
    func routeForCashuPaymentRequest(
        _ summary: CashuPaymentRequestSummary,
        rawContent: String
    ) -> CashuRequestRoute {
        if canFulfillFromEcash(summary) {
            return .payWithEcash(summary)
        }
        if let bolt11 = PaymentRequestDecoder.encodedLightningRequest(from: rawContent) {
            return .payBolt11Fallback(bolt11)
        }
        return .acquireThenPay(summary)
    }

    func payCashuPaymentRequest(
        encoded: String,
        customAmountSats: UInt64? = nil,
        preferredMintURL: String? = nil
    ) async throws {
        let request = try PaymentRequestDecoder.parseCashuPaymentRequest(encoded)
        try await payCashuPaymentRequest(
            request,
            customAmountSats: customAmountSats,
            preferredMintURL: preferredMintURL
        )
    }

    func payCashuPaymentRequest(
        _ request: Cdk.PaymentRequest,
        customAmountSats: UInt64? = nil,
        preferredMintURL: String? = nil
    ) async throws {
        guard let walletRepository else {
            throw WalletError.notInitialized
        }

        if let unit = request.unit() {
            guard case .sat = unit else {
                throw NFCPaymentError.unsupportedUnit(PaymentRequestDecoder.unitDescription(unit))
            }
        }

        let requestedAmount = request.amount()?.value ?? customAmountSats
        guard let amount = requestedAmount, amount > 0 else {
            throw NFCPaymentError.noAmountSpecified
        }

        let selectedMint = try selectMint(
            forCashuPaymentRequest: request,
            amount: amount,
            preferredMintURL: preferredMintURL
        )
        try await operationCoordinator.perform(
            kind: .send,
            resourceID: selectedMint.url,
            protectsBackgroundExecution: true,
            defaultFailureOutcome: .ambiguousFailure
        ) { lease in
            let wallet = try await walletRepository.getWallet(
                mintUrl: MintUrl(url: selectedMint.url), unit: .sat
            )
            let context = PendingSendRecovery(mintURL: selectedMint.url, unit: "sat")
            do {
                try await performRecoverablePaymentRequest(
                    context: context,
                    inspect: { ids in
                        var current = context
                        current.operationIDs = ids
                        return try await self.sendRecoverySnapshot(holding: lease, wallet: wallet, context: current)
                    },
                    recover: { _ = try await wallet.recoverIncompleteSagas() },
                    prepare: {
                        try await wallet.preparePayRequest(
                            paymentRequest: request,
                            customAmount: request.amount() == nil ? Amount(value: amount) : nil
                        )
                    },
                    reclaim: { _ = try await wallet.revokeSend(operationId: $0) }
                )
            } catch {
                await self.refreshBalance(holding: lease)
                await self.loadTransactions(holding: lease, includeRemoteObservations: false)
                throw error
            }
            await self.refreshBalance(holding: lease)
            await self.loadTransactions(holding: lease, includeRemoteObservations: false)
        }
    }

    // MARK: - Fee estimation (for the pay-request screen)

    /// The active keyset's input fee (parts per thousand proofs) for `mintURL`,
    /// or nil if it can't be read. A value of 0 means the mint charges no swap
    /// fee, so paying a request from it is always free regardless of amount —
    /// the common case, which the UI can resolve without a `prepareSend`.
    func mintInputFeePpk(mintURL: String) async -> UInt64? {
        guard let walletRepository else { return nil }
        do {
            return try await operationCoordinator.perform(
                kind: .feeEstimate,
                resourceID: mintURL,
                defaultFailureOutcome: .ambiguousFailure
            ) { _ in
                let wallet = try await walletRepository.getWallet(mintUrl: MintUrl(url: mintURL), unit: .sat)
                let keysets = try await wallet.keysets(policy: .refresh)
                let active = keysets.first(where: { $0.active == true }) ?? keysets.first
                return active?.inputFeePpk
            }
        } catch {
            return nil
        }
    }

    /// Exact total fee (sats) to pay `amountSats` from `mintURL`, or nil if it
    /// can't be determined. Used only for the rare fee-charging mint, where the
    /// fee depends on coin selection: we `prepareSend` to read the real fee and
    /// immediately `cancel()` so no proofs stay reserved.
    ///
    /// Must mirror CDK's `pay_request`, which prepares with `includeFee: true`
    /// (the token carries the recipient's redeem fee on top of the requested
    /// amount). Estimating with `includeFee: false` here previously reported
    /// only the swap fee — "No fee" while the actual pay debited amount + fee.
    func estimateCashuPaymentFee(amountSats: UInt64, mintURL: String) async -> UInt64? {
        guard let walletRepository, amountSats > 0 else { return nil }
        do {
            return try await operationCoordinator.perform(
                kind: .feeEstimate,
                resourceID: mintURL
            ) { lease in
                do {
                    let wallet = try await walletRepository.getWallet(mintUrl: MintUrl(url: mintURL), unit: .sat)
                    let options = SendOptions(
                        memo: nil,
                        conditions: nil,
                        amountSplitTarget: SplitTarget.none,
                        sendKind: SendKind.onlineExact,
                        includeFee: true,
                        useP2bk: false,
                        maxProofs: nil,
                        metadata: [:],
                        p2pkSigningKeys: [],
                        p2pkLockedProofSendMode: .swap
                    )
                    let prepared = try await wallet.prepareSend(amount: Amount(value: amountSats), options: options)
                    let fee = prepared.fee().value
                    try await prepared.cancel()
                    return fee
                } catch {
                    await self.captureWalletFailureDiagnostics(holding: lease, kind: .feeEstimate)
                    await self.recoverWalletStateAfterFailure(
                        holding: lease,
                        kind: .feeEstimate,
                        preferredMintURL: mintURL
                    )
                    await self.captureWalletFailureDiagnostics(holding: lease, kind: .feeEstimate)
                    throw error
                }
            }
        } catch {
            return nil
        }
    }

    private func selectMint(
        forCashuPaymentRequest request: Cdk.PaymentRequest,
        amount: UInt64,
        preferredMintURL: String?
    ) throws -> MintInfo {
        try MintSelection.select(from: mints, requestedURLs: request.mints(), amount: amount, preferredURL: preferredMintURL, activeURL: activeMint?.url, requiresPreferredBalance: true)
    }

    // MARK: - Add mint & pay (acquire ecash at an unheld mint, then pay)

    /// A held mint (other than the target) that can bankroll a Lightning transfer
    /// of `amount` into the target mint. Highest balance first; final
    /// affordability (incl. the melt fee reserve) is confirmed by `createMeltQuote`.
    private func fundingSourceMint(excluding targetMintURL: String, amount: UInt64) -> MintInfo? {
        let targetHost = MintURLIdentity.normalized(targetMintURL)
        return mints
            .filter { MintURLIdentity.normalized($0.url) != targetHost }
            .filter { $0.supportedMeltMethods.contains(.bolt11) }
            .filter { $0.balance >= amount }
            .max { $0.balance < $1.balance }
    }

    /// Whether some held mint could fund an `amount`-sat transfer into `targetMintURL`.
    /// Lets the confirm screen choose between the cross-mint path and a top-up QR
    /// (and word the fee row) before committing.
    func hasFundingSource(excluding targetMintURL: String, amount: UInt64) -> Bool {
        fundingSourceMint(excluding: targetMintURL, amount: amount) != nil
    }

    /// Add the required mint, acquire `amount` sats of ecash there, then pay the
    /// request. Funds the target by transferring from a held mint over Lightning
    /// (cross-mint swap). If no held mint can fund it, throws `NeedsExternalTopUp`
    /// carrying the target mint quote so the caller can show a top-up QR instead.
    /// `onStage` drives the caller's progress UI.
    /// Returns the funding transfer's result so the receipt can show its fee.
    @discardableResult
    func addMintAndPayCashuRequest(
        _ summary: CashuPaymentRequestSummary,
        amount: UInt64,
        targetMintURL: String,
        onStage: (AddMintPayStage) -> Void
    ) async throws -> MeltPaymentResult? {
        // 1. Commit the mint to the wallet so the final pay can select it.
        onStage(.addingMint)
        try await operationCoordinator.perform(
            kind: .addMint,
            resourceID: targetMintURL
        ) { _ in
            await self.mintService.ensureMintTracked(url: targetMintURL)
        }

        // 2. Refresh live balances before computing the shortfall so we neither
        //    under-fund from a stale-high cache nor mint an unnecessary 1 sat
        //    if the target mint already received enough funds.
        await refreshBalance()
        let ppk = await mintInputFeePpk(mintURL: targetMintURL) ?? 0
        let target = MintURLIdentity.normalized(targetMintURL)
        let heldBalance = mints.first { MintURLIdentity.normalized($0.url) == target }?.balance ?? 0
        let shortfall = CashuRequestTopUp.shortfall(
            requested: amount, inputFeePpk: ppk, heldBalance: heldBalance
        )
        if shortfall == 0 {
            try await payCashuPaymentRequest(
                encoded: summary.encoded,
                customAmountSats: summary.amount == nil ? amount : nil,
                preferredMintURL: targetMintURL
            )
            return nil
        }
        let mintAmount = shortfall

        // 3. Mint quote at the TARGET mint → the bolt11 we must pay.
        onStage(.preparingTransfer)
        let targetQuote = try await createMintQuote(
            amount: mintAmount, method: .bolt11, targetMintURL: targetMintURL
        )

        // 4-5. Fund it from a held mint, or hand off to an external top-up.
        guard let source = fundingSourceMint(excluding: targetMintURL, amount: mintAmount) else {
            throw NeedsExternalTopUp(targetQuote: targetQuote, targetMintURL: targetMintURL, mintAmount: mintAmount)
        }

        let meltQuote: MeltQuoteInfo
        do {
            meltQuote = try await createMeltQuote(request: targetQuote.request, preferredMintURL: source.url)
        } catch let error as NFCPaymentError {
            // Source can't actually cover amount + fee reserve → top up externally.
            if case .insufficientBalance = error {
                throw NeedsExternalTopUp(targetQuote: targetQuote, targetMintURL: targetMintURL, mintAmount: mintAmount)
            }
            throw error
        }

        // 6. Pay the target's invoice from the source mint.
        onStage(.waitingForPayment)
        let funding = try await meltTokens(quoteId: meltQuote.id, mintUrl: source.url)

        // 7-9. Mint the proofs at the target and pay the request (shared tail).
        onStage(.minting)
        do {
            try await finishTopUpAndPayCashuRequest(
                summary,
                amount: amount,
                targetMintURL: targetMintURL,
                targetQuoteId: targetQuote.id
            )
        } catch is MintSettling {
            throw MintSettling(funding: funding)
        }
        return funding
    }

    /// Mint the proofs for a now-paid target quote and pay the request. Shared by
    /// the cross-mint path and the external top-up (`CashuTopUpInvoiceSheet`). If
    /// the mint hasn't issued proofs in time, the pay fails with insufficient
    /// balance → surfaced as `MintSettling` so the caller shows a soft "settling"
    /// state rather than a hard error (the pending quote mints later).
    func finishTopUpAndPayCashuRequest(
        _ summary: CashuPaymentRequestSummary,
        amount: UInt64,
        targetMintURL: String,
        targetQuoteId: String
    ) async throws {
        let minted = await mintWithRetries(quoteId: targetQuoteId)
        do {
            try await payCashuPaymentRequest(
                encoded: summary.encoded,
                customAmountSats: summary.amount == nil ? amount : nil,
                preferredMintURL: targetMintURL
            )
        } catch {
            // Only report "still settling" when minting hasn't issued proofs yet.
            // Once proofs are issued, an insufficient-balance error won't heal
            // on its own and retrying would double-melt from the source mint.
            if !minted, error.isInsufficientBalanceError { throw MintSettling() }
            throw error
        }
    }

    /// Mint proofs for a paid quote, retrying so a slow/settling mint doesn't fail
    /// the whole flow. Returns false if all attempts are exhausted (the pending
    /// quote stays in the durable reconciliation ledger and is minted by the
    /// foreground/startup sweep or an explicit History refresh).
    private func mintWithRetries(quoteId: String) async -> Bool {
        for attempt in 0..<8 {
            guard !Task.isCancelled else { return false }
            do {
                _ = try await mintTokens(quoteId: quoteId)
                return true
            } catch {
                if attempt < 7 {
                    do { try await Task.sleep(for: .milliseconds(2500)) }
                    catch { return false }
                }
            }
        }
        return false
    }
}
