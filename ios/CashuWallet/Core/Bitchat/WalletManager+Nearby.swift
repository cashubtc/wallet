import Cdk
import Foundation

struct NearbyDirectSettlement: Sendable {
    let amountReceived: UInt64
    let transactionId: String?
    let mintURL: String?
}

struct NearbyForeignSettlement: Sendable, Equatable {
    let amountReceived: UInt64
    let transactionId: String
    let feePaid: UInt64
    let sourceMintURL: String
    let settlementMintURL: String
}

/// A foreign-mint payment whose ecash this wallet has already claimed at its own mint.
struct NearbyClaimedPayment: Sendable, Equatable {
    let amount: UInt64
    let transactionId: String
    let fee: UInt64
    let sourceMintURL: String

    /// Moves a claimed payment to the settlement mint with `convert`, which calls its argument with
    /// the amount on its way once the source mint has paid.
    ///
    /// Claiming is the payment: from then on the payer cannot take the ecash back, so a conversion
    /// that fails changes where the money is, never whether it was received. Reporting it as failed
    /// would ask the payer to pay twice.
    func settled(
        at settlementMintURL: String,
        convert: (_ onSourcePaid: (UInt64) -> Void) async throws -> NearbyForeignSettlement
    ) async -> NearbyForeignSettlement {
        var amountOnItsWay: UInt64?
        do {
            return try await convert { amountOnItsWay = $0 }
        } catch {
            AppLogger.wallet.error("Claimed payment was not moved to the settlement mint: \(String(describing: error))")
            return NearbyForeignSettlement(
                amountReceived: amountOnItsWay ?? amount,
                transactionId: transactionId,
                feePaid: fee,
                sourceMintURL: sourceMintURL,
                settlementMintURL: amountOnItsWay == nil ? sourceMintURL : settlementMintURL
            )
        }
    }
}

enum NearbyForeignSettlementError: Error, LocalizedError {
    case sameMint
    case satOnly
    case tooSmallToConvert
    case feeExceedsLimit
    case requiresMoreThanReceived
    case foreignDidNotSettle
    case quoteNotCreditedYet
    case missingTransactionRecord

    var errorDescription: String? {
        switch self {
        case .sameMint:
            return "Source and settlement mint are the same."
        case .satOnly:
            return "Foreign-mint conversion supports sat tokens only."
        case .tooSmallToConvert:
            return "Payment is too small after conversion fees."
        case .feeExceedsLimit:
            return "Foreign mint fee exceeds the 5% safety limit."
        case .requiresMoreThanReceived:
            return "Foreign mint requires more ecash than was received."
        case .foreignDidNotSettle:
            return "Foreign mint did not settle the payment."
        case .quoteNotCreditedYet:
            return "Settlement mint has not credited the paid quote yet."
        case .missingTransactionRecord:
            return "CDK did not record the settlement transaction."
        }
    }
}

extension WalletManager {
    /// Redeems an incoming Nearby token directly at its mint and returns the
    /// credited amount and transaction ID so the coordinator can attach it to
    /// the Cashu Request and reply with an encrypted receipt.
    func receiveNearbyDirectToken(tokenString: String) async throws -> NearbyDirectSettlement {
        let outcome = try await performTokenReceive(tokenString: tokenString)
        if let transactionID = outcome.transactionID {
            transactionService.saveToken(txId: transactionID, token: tokenString)
        }
        await refreshBalance()
        await loadTransactions(includeRemoteObservations: false)
        SentryService.breadcrumb("Nearby token received", category: "wallet.token")
        return NearbyDirectSettlement(
            amountReceived: outcome.amount,
            transactionId: outcome.transactionID,
            mintURL: outcome.mintURL
        )
    }

    /// Converts an incoming sat token from a foreign mint into `settlementMintURL`
    /// via a Lightning melt/mint swap, matching Android `settleForeignNfcTokenWithCdk`.
    func settleForeignNearbyToken(
        tokenString: String,
        settlementMintURL: String
    ) async throws -> NearbyForeignSettlement {
        guard let repository = walletRepository, let database = db else {
            throw WalletError.notInitialized
        }

        let result: NearbyForeignSettlement = try await operationCoordinator.perform(
            kind: .receive,
            resourceID: settlementMintURL,
            protectsBackgroundExecution: true,
            defaultFailureOutcome: .ambiguousFailure
        ) { _ in
            let token = try Token.decode(encodedToken: tokenString)
            let sourceMint = BitchatReceiveTerms.normalizeMint(try token.mintUrl().url)
            let targetMint = BitchatReceiveTerms.normalizeMint(settlementMintURL)
            guard sourceMint != targetMint else {
                throw NearbyForeignSettlementError.sameMint
            }
            try BitchatReceiveTerms.validateForeignMintURL(
                sourceMint,
                allowLocalTestHost: BitchatReceiveTerms.isLocalTestMintURL(targetMint)
            )
            guard (token.unit() ?? .sat) == .sat else {
                throw NearbyForeignSettlementError.satOnly
            }
            let gross = try token.value().value
            guard gross > 1 else {
                throw NearbyForeignSettlementError.tooSmallToConvert
            }

            try await repository.createWallet(mintUrl: MintUrl(url: sourceMint), unit: .sat, targetProofCount: nil)
            let sourceWallet = try await repository.getWallet(mintUrl: MintUrl(url: sourceMint), unit: .sat)
            let targetWallet = try await repository.getWallet(mintUrl: MintUrl(url: targetMint), unit: .sat)

            let receiveOptions = ReceiveOptions(
                amountSplitTarget: SplitTarget.none,
                p2pkSigningKeys: [],
                preimages: [],
                metadata: [:]
            )
            let earlierClaims = Set(
                try await sourceWallet.listTransactions(direction: .incoming).map { $0.id.hex }
            )
            let received = try await sourceWallet.receive(token: token, options: receiveOptions).value
            let claimed = NearbyClaimedPayment(
                amount: received,
                transactionId: (try? await sourceWallet.listTransactions(direction: .incoming))?
                    .first { !earlierClaims.contains($0.id.hex) }?.id.hex
                    // Only the record is missing: the ecash is here all the same.
                    ?? "claim-\(UUID().uuidString)",
                fee: gross >= received ? (gross - received) : 0,
                sourceMintURL: sourceMint
            )
            return await claimed.settled(at: targetMint) { onSourcePaid in
                try await Self.convert(
                    claimed,
                    gross: gross,
                    from: sourceWallet,
                    to: targetWallet,
                    targetMint: targetMint,
                    database: database,
                    onSourcePaid: onSourcePaid
                )
            }
        }

        await refreshBalance()
        await loadTransactions(includeRemoteObservations: false)
        SentryService.breadcrumb("Nearby foreign token settled", category: "wallet.token")
        return result
    }

    private static func convert(
        _ claimed: NearbyClaimedPayment,
        gross: UInt64,
        from sourceWallet: Wallet,
        to targetWallet: Wallet,
        targetMint: String,
        database: WalletSqliteDatabase,
        onSourcePaid: (UInt64) -> Void
    ) async throws -> NearbyForeignSettlement {
        let received = claimed.amount
        let receiveFee = claimed.fee
        let existingTxIds = Set(
            try await targetWallet.listTransactions(direction: .incoming).map { $0.id.hex }
        )
        let maximumFee = max(UInt64(ceil(Double(gross) * 0.05)), 1)
        guard gross > maximumFee else {
            throw NearbyForeignSettlementError.tooSmallToConvert
        }
        let estimateAmount = gross - maximumFee

        let estimateQuote = try await targetWallet.mintQuote(
            paymentMethod: .bolt11,
            amount: Amount(value: estimateAmount),
            description: nil,
            extra: nil
        )
        let estimateMelt: MeltQuote
        do {
            estimateMelt = try await sourceWallet.meltQuote(
                method: .bolt11,
                request: estimateQuote.request,
                options: nil,
                extra: nil
            )
        } catch {
            try? await database.removeMintQuote(quoteId: estimateQuote.id)
            throw error
        }
        let reserve = estimateMelt.feeReserve.value
        try? await database.removeMintQuote(quoteId: estimateQuote.id)
        let (totalEstimateFee, estimateOverflow) = receiveFee.addingReportingOverflow(reserve)
        guard !estimateOverflow && totalEstimateFee <= maximumFee else {
            throw NearbyForeignSettlementError.feeExceedsLimit
        }

        let minimumOverhead = max(UInt64(ceil(Double(gross) * 0.005)), 1)
        let (requiredHeadroom, headroomOverflow) = reserve.addingReportingOverflow(minimumOverhead)
        guard !headroomOverflow && received > requiredHeadroom else {
            throw NearbyForeignSettlementError.tooSmallToConvert
        }
        let targetAmount = received - requiredHeadroom

        let targetQuote = try await targetWallet.mintQuote(
            paymentMethod: .bolt11,
            amount: Amount(value: targetAmount),
            description: nil,
            extra: nil
        )
        let prepared: PreparedMelt
        do {
            let meltQuote = try await sourceWallet.meltQuote(
                method: .bolt11,
                request: targetQuote.request,
                options: nil,
                extra: nil
            )
            let (totalMeltNeeded, meltOverflow) = meltQuote.amount.value.addingReportingOverflow(meltQuote.feeReserve.value)
            guard !meltOverflow && totalMeltNeeded <= received else {
                throw NearbyForeignSettlementError.requiresMoreThanReceived
            }

            prepared = try await sourceWallet.prepareMelt(quoteId: meltQuote.id)
            guard maximumFee >= receiveFee else {
                try? await prepared.cancel()
                throw NearbyForeignSettlementError.feeExceedsLimit
            }
            let feeBudget = min(received - meltQuote.amount.value, maximumFee - receiveFee)
            let reserveCost = meltQuote.feeReserve.value
            if reserveCost > feeBudget || prepared.inputFeeWithoutSwap().value > (feeBudget - reserveCost) {
                try? await prepared.cancel()
                throw NearbyForeignSettlementError.feeExceedsLimit
            }
        } catch {
            // Nobody will pay this invoice: don't leave it behind as a pending receive.
            try? await database.removeMintQuote(quoteId: targetQuote.id)
            throw error
        }

        let finalized = try await prepared.confirmWithOptions(options: MeltConfirmOptions(skipSwap: true))
        guard finalized.state == .paid else {
            throw NearbyForeignSettlementError.foreignDidNotSettle
        }
        onSourcePaid(targetAmount)

        var checked = try await targetWallet.checkMintQuote(quoteId: targetQuote.id)
        for _ in 0..<20 {
            if checked.state == .paid || checked.state == .issued { break }
            try await Task.sleep(nanoseconds: 500_000_000)
            checked = try await targetWallet.checkMintQuote(quoteId: targetQuote.id)
        }

        let credited: UInt64
        switch checked.state {
        case .paid:
            let mintedProofs = try await targetWallet.mintUnified(
                quoteId: targetQuote.id,
                amountSplitTarget: SplitTarget.none,
                spendingConditions: nil
            )
            credited = try proofsTotalAmount(proofs: mintedProofs).value
        case .issued:
            credited = targetAmount
        default:
            throw NearbyForeignSettlementError.quoteNotCreditedYet
        }

        let txs = try await targetWallet.listTransactions(direction: .incoming)
        guard let transactionId = txs.first(where: { !existingTxIds.contains($0.id.hex) && $0.quoteId == targetQuote.id })?.id.hex else {
            throw NearbyForeignSettlementError.missingTransactionRecord
        }

        let (totalFeePaid, feePaidOverflow) = receiveFee.addingReportingOverflow(finalized.feePaid.value)
        return NearbyForeignSettlement(
            amountReceived: credited,
            transactionId: transactionId,
            feePaid: feePaidOverflow ? UInt64.max : totalFeePaid,
            sourceMintURL: claimed.sourceMintURL,
            settlementMintURL: targetMint
        )
    }
}
