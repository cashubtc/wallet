package com.cashu.me.cdk

import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.rails.FeeTier

/** Paying from ecash: melt quotes, payments, and settling the ones whose outcome is unclear. */
interface MeltGateway {
    suspend fun createMeltQuote(request: String, amountSats: Long? = null, preferredMintURL: String? = null): MeltQuoteInfo

    /**
     * An on-chain melt quote at the fee option of [feeTier] (§8: the mint's
     * `fee_options` mapped by `estimated_blocks`); null takes the mint's
     * first option, as [createMeltQuote] does.
     */
    suspend fun createOnchainMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        feeTier: FeeTier?,
    ): MeltQuoteInfo = createMeltQuote(request, amountSats, preferredMintURL)
    suspend fun listMeltQuotes(): List<MeltQuoteInfo>

    /** Re-check a melt quote against the mint (NUT-05 async settlement follow-up). */
    suspend fun checkMeltQuoteStatus(quoteId: String, mintUrl: String? = null): MeltQuoteInfo

    /**
     * Melt [quoteId]. With [reviewedFees], the preparation must charge exactly
     * those input and swap fees: when it doesn't, the reservation is released
     * and [MeltInputFeeChangedException] is thrown, having spent nothing.
     */
    suspend fun meltTokens(
        quoteId: String,
        mintUrl: String? = null,
        reviewedFees: MeltPreparationFees? = null,
    ): MeltConfirmation

    /**
     * Prepare [quoteId] to learn the input and swap fees it will charge, then
     * release the reservation. Nothing is sent. A reservation a failed
     * preparation left behind is handed to recovery before the failure is thrown.
     */
    suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?): MeltPreparationFees =
        MeltPreparationFees(input = 0, swap = 0)

    /**
     * Quote the largest amount [sourceMintUrl] can move to [destinationMintUrl]
     * in one Lightning payment: a BOLT11 mint quote at the destination and the
     * melt quote at the source that pays it.
     *
     * CDK probes to find that amount, and every probe leaves a quote at both
     * mints that cannot be cancelled. Call this once for an explicit request,
     * never speculatively. CDK keeps only the returned pair locally.
     */
    suspend fun createMaxCrossMintQuotes(sourceMintUrl: String, destinationMintUrl: String): CrossMintQuotes

    /**
     * Melt every unspent sat proof at [mintUrl] directly, with no pre-melt swap.
     * A max cross-mint quote sizes its amount on the input fee of exactly this
     * proof set, so a swap would charge a second fee the balance no longer
     * covers. Throws [MeltInputFeeChangedException], having spent nothing, when
     * the proofs on hand no longer cost [expectedInputFee].
     */
    suspend fun meltAllUnspentSkippingSwap(quoteId: String, mintUrl: String, expectedInputFee: Long): MeltConfirmation

    /**
     * Forget a quote pair the user backed out of, so the destination quote
     * stops reading as an invoice awaiting payment. Returns false, and removes
     * nothing, once there is any local evidence the melt started: from then on
     * the destination quote is the only handle on money that may be in flight.
     * A failed or compensated melt still counts as started — the wallet can
     * believe a payment failed that the mint went on to make.
     */
    suspend fun removeUnusedQuotes(mintQuoteId: String, meltQuoteId: String? = null): Boolean

    /**
     * Whether local state shows a melt is over and did not pay: the quote is
     * unpaid, no operation holds it, and no attempt is still pending. False
     * whenever that cannot be established.
     */
    suspend fun meltEndedUnpaid(meltQuoteId: String?): Boolean

    /**
     * Ask CDK to complete or compensate interrupted wallet sagas for a mint
     * (e.g. a melt the process never saw the outcome of). iOS startup
     * maintenance parity.
     */
    suspend fun recoverIncompleteSagas(mintUrl: String): SagaRecoveryReport
}
