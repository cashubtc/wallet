import Foundation

/// Pays a Cashu Request at a mint that holds too little ecash for it: a BOLT11
/// mint quote there for what is missing, a melt at another held mint that pays
/// it, issuance, then the request.
///
/// A request has one top-up per mint at a time, kept until its ecash is issued.
/// Trying again takes that top-up on from where it stands, so money already on
/// its way is waited for and never sent a second time.
///
/// The wallet operations are injected, so these rules are testable without a
/// CDK runtime (Android `CashuRequestTopUpEngine.kt` parity).
@MainActor
struct CashuRequestTopUpEngine {
    fileprivate struct Key: Hashable {
        let encoded: String
        let targetMintURL: String
    }

    fileprivate struct TopUp {
        let quote: MintQuoteInfo
        var fundingQuoteID: String?
        var funding: MeltPaymentResult?
    }

    /// The top-ups of one wallet. A replaced wallet leaves its own behind.
    final class TopUps {
        fileprivate var byRequest: [Key: TopUp] = [:]
    }

    let topUps: TopUps
    /// What the mint is missing to pay this amount, or 0 when it can.
    var shortfall: (_ amount: UInt64, _ targetMintURL: String) async -> UInt64
    var createTopUpQuote: (_ amount: UInt64, _ targetMintURL: String) async throws -> MintQuoteInfo
    var fundingSource: (_ amount: UInt64, _ targetMintURL: String) -> MintInfo?
    var createFundingQuote: (_ request: String, _ sourceMintURL: String) async throws -> MeltQuoteInfo
    var fund: (_ meltQuoteID: String, _ sourceMintURL: String) async throws -> MeltPaymentResult
    /// True only once the melt is over and is known not to have paid.
    var fundingEndedUnpaid: (_ meltQuoteID: String) async -> Bool
    /// Check the top-up quote and issue what has been paid. Nil when its state
    /// is not known.
    var issue: (_ quoteID: String, _ force: Bool) async -> MintQuoteInfo?
    var pay: (_ encoded: String, _ amount: UInt64, _ targetMintURL: String) async throws -> Void
    var pause: (Duration) async throws -> Void = { try await Task.sleep(for: $0) }

    static let issuanceAttempts = 8
    static let issuanceInterval: Duration = .milliseconds(2_500)

    /// Acquire ecash at the requested mint, then pay the Cashu Request.
    ///
    /// A different held mint funds the target over BOLT11 when possible. If no
    /// held mint can fund it, throws `NeedsExternalTopUp` carrying the target
    /// quote, so the caller can show a top-up QR instead.
    /// Returns the funding transfer's result so the receipt can show its fee.
    func acquireAndPay(
        encoded: String,
        amount: UInt64,
        targetMintURL: String,
        onStage: (AddMintPayStage) -> Void = { _ in }
    ) async throws -> MeltPaymentResult? {
        let key = Key(encoded: encoded, targetMintURL: MintURLIdentity.normalized(targetMintURL))
        var earlierFunding: MeltPaymentResult?
        if let earlier = topUps.byRequest[key] {
            onStage(.minting)
            let quote = await issue(earlier.quote.id, true) ?? earlier.quote
            if quote.hasSettledPayment {
                // Its ecash is in the balance the shortfall is measured against.
                earlierFunding = earlier.funding
                topUps.byRequest[key] = nil
            } else if await (quote.mintableAmount > 0 ? true : isStillFunding(earlier)) {
                try await finishAndPay(
                    encoded: encoded, amount: amount, targetMintURL: targetMintURL, quoteID: earlier.quote.id
                )
                return earlier.funding
            } else if quote.isExpired {
                topUps.byRequest[key] = nil
            } else {
                // Nobody has paid this invoice, so it can still be the one that is.
                topUps.byRequest[key] = TopUp(quote: earlier.quote)
            }
        }

        let missing = await shortfall(amount, targetMintURL)
        if missing == 0 {
            try await pay(encoded, amount, targetMintURL)
            return earlierFunding
        }

        onStage(.preparingTransfer)
        let quote: MintQuoteInfo
        if let unpaid = topUps.byRequest[key]?.quote, unpaid.amount == missing {
            quote = unpaid
        } else {
            quote = try await createTopUpQuote(missing, targetMintURL)
            topUps.byRequest[key] = TopUp(quote: quote)
        }
        let needsExternalTopUp = NeedsExternalTopUp(
            targetQuote: quote, targetMintURL: targetMintURL, mintAmount: missing
        )

        guard let source = fundingSource(missing, targetMintURL) else { throw needsExternalTopUp }
        let fundingQuote: MeltQuoteInfo
        do {
            fundingQuote = try await createFundingQuote(quote.request, source.url)
        } catch NFCPaymentError.insufficientBalance {
            // Source can't actually cover amount + fee reserve → top up externally.
            throw needsExternalTopUp
        }

        // Noted before any money moves, so a payment whose outcome is lost is
        // still looked up before another one is made.
        topUps.byRequest[key] = TopUp(quote: quote, fundingQuoteID: fundingQuote.id)
        onStage(.waitingForPayment)
        let funding: MeltPaymentResult
        do {
            funding = try await fund(fundingQuote.id, source.url)
        } catch MeltPaymentRecoveryError.compensated(let operationID) {
            topUps.byRequest[key] = TopUp(quote: quote)
            throw MeltPaymentRecoveryError.compensated(operationID: operationID)
        }
        topUps.byRequest[key] = TopUp(quote: quote, fundingQuoteID: fundingQuote.id, funding: funding)

        onStage(.minting)
        try await finishAndPay(encoded: encoded, amount: amount, targetMintURL: targetMintURL, quoteID: quote.id)
        return funding
    }

    /// Issue a top-up that has been paid for, then pay the request. Throws
    /// `MintSettling` while the mint has not issued its ecash.
    func finishAndPay(encoded: String, amount: UInt64, targetMintURL: String, quoteID: String) async throws {
        guard try await waitForIssuance(quoteID: quoteID) else {
            throw MintSettling(funding: topUps.byRequest.values.first { $0.quote.id == quoteID }?.funding)
        }
        // Issued: from here the ecash is balance. Forgetting the top-up first
        // keeps a later failure from being mistaken for one still settling.
        topUps.byRequest = topUps.byRequest.filter { $0.value.quote.id != quoteID }
        try await pay(encoded, amount, targetMintURL)
    }

    private func isStillFunding(_ topUp: TopUp) async -> Bool {
        guard let fundingQuoteID = topUp.fundingQuoteID else { return false }
        return await !fundingEndedUnpaid(fundingQuoteID)
    }

    /// The user is waiting, so the first and the last attempt are made even when
    /// an earlier failure has put the next one off. The ones between leave a
    /// failing mint its backoff.
    private func waitForIssuance(quoteID: String) async throws -> Bool {
        for attempt in 1...Self.issuanceAttempts {
            let force = attempt == 1 || attempt == Self.issuanceAttempts
            if await issue(quoteID, force)?.hasSettledPayment == true { return true }
            if attempt < Self.issuanceAttempts { try await pause(Self.issuanceInterval) }
        }
        return false
    }
}
