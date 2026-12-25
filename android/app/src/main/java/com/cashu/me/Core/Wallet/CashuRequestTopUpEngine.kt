package com.cashu.me.Core

import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Pays a Cashu Request at a mint that holds too little ecash for it: a BOLT11
 * mint quote there for what is missing, a melt at another held mint that pays
 * it, issuance, then the request.
 *
 * A request has one top-up per mint at a time, kept here until its ecash is
 * issued. Trying again takes that top-up on from where it stands, so money
 * already on its way is waited for and never sent a second time.
 *
 * The wallet operations are injected, so these rules are testable without a
 * CDK runtime (iOS `CashuRequestTopUpEngine.swift` parity).
 */
internal class CashuRequestTopUpEngine(
    // What the mint is missing to pay this amount, or 0 when it can.
    private val shortfall: suspend (amountSats: Long, targetMintUrl: String) -> Long,
    private val createTopUpQuote: suspend (amountSats: Long, targetMintUrl: String) -> MintQuoteInfo,
    private val fundingSource: (amountSats: Long, targetMintUrl: String) -> MintInfo?,
    private val createFundingQuote: suspend (request: String, sourceMintUrl: String) -> MeltQuoteInfo,
    private val fund: suspend (meltQuoteId: String, sourceMintUrl: String) -> MeltPaymentResult,
    // True only once the melt is over and is known not to have paid.
    private val fundingEndedUnpaid: suspend (meltQuoteId: String) -> Boolean,
    // Check the top-up quote and issue what has been paid. Null when its state
    // is not known.
    private val issue: suspend (quoteId: String, force: Boolean) -> MintQuoteInfo?,
    private val pay: suspend (encoded: String, amountSats: Long, targetMintUrl: String) -> Unit,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private data class Key(val encoded: String, val targetMintUrl: String?)

    private data class TopUp(
        val quote: MintQuoteInfo,
        /** The amount of the request it was made for. */
        val amountSats: Long,
        val fundingQuoteId: String? = null,
        val funding: MeltPaymentResult? = null,
    )

    private val topUps = ConcurrentHashMap<Key, TopUp>()

    /** The top-ups belong to the current wallet. */
    fun reset() = topUps.clear()

    /**
     * Acquire ecash at the requested mint, then pay the Cashu Request.
     *
     * A different held mint funds the target over BOLT11 when possible. If no
     * held mint can cover the transfer and its fee reserve, return the already
     * created target quote so the UI can collect an explicit external top-up.
     */
    suspend fun acquireAndPay(encoded: String, amountSats: Long, targetMintUrl: String): CashuRequestAcquireResult {
        val key = Key(encoded, normalizedMintUrlForSelection(targetMintUrl))
        var earlierFunding: MeltPaymentResult? = null
        topUps[key]?.let { earlier ->
            val quote = issue(earlier.quote.id, true) ?: earlier.quote
            when {
                // Its ecash is in the balance the shortfall is measured against.
                quote.hasSettledPayment -> {
                    earlierFunding = earlier.funding
                    topUps -= key
                }
                quote.mintableAmount > 0 || isStillFunding(earlier) -> {
                    if (amountSats <= earlier.amountSats) {
                        // Made for this, so there is nothing to measure.
                        finishAndPay(encoded, amountSats, targetMintUrl, earlier.quote.id)
                        return CashuRequestAcquireResult.Paid(earlier.funding)
                    }
                    // The request's amount was raised: its ecash is part of it.
                    waitUntilIssued(earlier.quote.id)
                    earlierFunding = earlier.funding
                }
            }
        }

        val missing = shortfall(amountSats, targetMintUrl)
        if (missing == 0L) {
            pay(encoded, amountSats, targetMintUrl)
            return CashuRequestAcquireResult.Paid(earlierFunding)
        }

        // Until there is a new invoice the old one stays on record: when the mint
        // could not be asked, it may have been paid after all.
        val quote = topUps[key]?.quote?.takeIf { it.amount == missing && !it.isExpired }
            ?: createTopUpQuote(missing, targetMintUrl)
        val topUp = TopUp(quote, amountSats)
        topUps[key] = topUp
        val needsExternalTopUp = CashuRequestAcquireResult.NeedsExternalTopUp(
            quote = quote,
            targetMintUrl = targetMintUrl,
            requestedAmountSats = amountSats,
        )

        val source = fundingSource(missing, targetMintUrl) ?: return needsExternalTopUp
        val fundingQuote = try {
            createFundingQuote(quote.request, source.url)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            if (failure.isInsufficientBalance) return needsExternalTopUp
            throw failure
        }
        if (fundingQuote.totalAmount > source.balance) return needsExternalTopUp

        // Noted before any money moves, so a payment whose outcome is lost is
        // still looked up before another one is made.
        topUps[key] = topUp.copy(fundingQuoteId = fundingQuote.id)
        val funding = try {
            fund(fundingQuote.id, source.url)
        } catch (recovery: MeltPaymentRecoveryException) {
            if (!recovery.unresolved) topUps[key] = topUp
            throw recovery
        }
        topUps[key] = topUp.copy(fundingQuoteId = fundingQuote.id, funding = funding)

        finishAndPay(encoded, amountSats, targetMintUrl, quote.id)
        return CashuRequestAcquireResult.Paid(funding)
    }

    /**
     * Issue a top-up that has been paid for, then pay the request. Throws
     * [CashuRequestMintSettling] while the mint has not issued its ecash.
     */
    suspend fun finishAndPay(encoded: String, amountSats: Long, targetMintUrl: String, quoteId: String) {
        waitUntilIssued(quoteId)
        pay(encoded, amountSats, targetMintUrl)
    }

    /**
     * The top-up is forgotten once it is issued, before anything else can fail:
     * its ecash is balance now, and a later failure is not one still settling.
     */
    private suspend fun waitUntilIssued(quoteId: String) {
        if (!issueWithRetries(quoteId)) {
            throw CashuRequestMintSettling(topUps.values.firstOrNull { it.quote.id == quoteId }?.funding)
        }
        topUps.values.removeAll { it.quote.id == quoteId }
    }

    private suspend fun isStillFunding(topUp: TopUp): Boolean =
        topUp.fundingQuoteId != null && !fundingEndedUnpaid(topUp.fundingQuoteId)

    /**
     * The user is waiting, so the first and the last attempt are made even when
     * an earlier failure has put the next one off. The ones between leave a
     * failing mint its backoff.
     */
    private suspend fun issueWithRetries(quoteId: String): Boolean {
        for (attempt in 1..ISSUANCE_ATTEMPTS) {
            val force = attempt == 1 || attempt == ISSUANCE_ATTEMPTS
            if (issue(quoteId, force)?.hasSettledPayment == true) return true
            if (attempt < ISSUANCE_ATTEMPTS) pause(ISSUANCE_INTERVAL_MS)
        }
        return false
    }

    companion object {
        const val ISSUANCE_ATTEMPTS = 8
        const val ISSUANCE_INTERVAL_MS = 2_500L
    }
}
