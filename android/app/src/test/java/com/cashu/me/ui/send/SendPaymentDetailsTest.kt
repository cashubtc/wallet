package com.cashu.me.ui.send

import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.CashuPaymentRequestSummary
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Models.MeltFeeAccounting
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltPaymentSummary
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.DetailFee
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SendPaymentDetailsTest {
    @Test
    fun everyMeltRailNamesItsPayeeAndMintThroughProcessingSuccessAndFailure() {
        val rails = listOf(
            MeltCase(
                LockedRail.Melt("lnbc1invoice", PaymentRequestDecodeResult.Bolt11(21, "Coffee"), knownAmount = 21),
                PaymentMethodKind.Bolt11,
                // An invoice names nobody: its code is on Details.
                payee = null,
            ),
            MeltCase(
                LockedRail.Melt("lno1offer", PaymentRequestDecodeResult.Bolt12(21, "Coffee"), knownAmount = 21),
                PaymentMethodKind.Bolt12,
                payee = null,
            ),
            MeltCase(
                LockedRail.Melt(
                    "alice@example.com",
                    PaymentRequestDecodeResult.LightningAddress("alice@example.com"),
                    knownAmount = null,
                ),
                PaymentMethodKind.Bolt11,
                payee = "alice@example.com",
            ),
            MeltCase(
                LockedRail.Melt(
                    "bitcoin:bc1qrecipient?amount=0.00000021",
                    PaymentRequestDecodeResult.Onchain("bc1qrecipient"),
                    knownAmount = null,
                ),
                PaymentMethodKind.Onchain,
                payee = "bc1qrecipient",
            ),
        )

        rails.forEach { case ->
            val details = buildSendPaymentDetails(
                rail = case.rail,
                cashuRoute = null,
                amountSats = 21,
                mint = Mint,
                meltQuote = meltQuote(case.method),
            )
            val payee = listOfNotNull(case.payee?.let { "To $it" })

            assertEquals(
                payee + "From Minibits, up to 3 sat network fee",
                details.lines(),
            )
            assertEquals(
                payee + "From Minibits, 1 sat network fee",
                details.withMeltResult(meltResult(case.method)).lines(),
            )
            // The amount leads the first line under a failure, which cost nothing.
            val failed = details.resolvingFailed().facts(::sats).lines(amountIsShown = false, failed = true)
            assertEquals(
                case.payee?.let { listOf("21 sat to $it", "From Minibits") } ?: listOf("21 sat from Minibits"),
                failed,
            )
        }
    }

    @Test
    fun cashuRequestKeepsItsAmountMintFeeAndMemoThroughErrors() {
        val details = cashuDetails(
            memo = "Dinner",
            route = CashuPaymentRequestRoute.PayWithEcash(Mint, amountSats = 21),
            estimate = CashuRequestFeeEstimate.Amount(EstimateKey, 2),
        )

        // The mint's own charge, so not a network fee.
        assertEquals(listOf("From Minibits, 2 sat fee"), details.lines())
        assertEquals("21 sat", details.facts(::sats).amount)
        assertEquals("Dinner", details.facts(::sats).memo)
        assertEquals(details, details.resolvingFailed())
    }

    @Test
    fun unknownCashuFeeIsUnavailableInsteadOfZero() {
        for (estimate in listOf(CashuRequestFeeEstimate.Unrequested, CashuRequestFeeEstimate.Unavailable(EstimateKey))) {
            val details = cashuDetails(estimate = estimate)
            assertEquals(SendPaymentFee.Unavailable, details.fee)
            assertEquals(listOf("From Minibits, fee unavailable"), details.lines())
        }
    }

    @Test
    fun aCashuFeeStillLoadingSettlesOnWhatTheEstimateFound() {
        val paying = cashuDetails(estimate = CashuRequestFeeEstimate.Loading(EstimateKey))
        assertEquals(listOf("From Minibits, checking the fee…"), paying.lines())

        assertEquals(
            listOf("From Minibits, 2 sat fee"),
            paying.settlingMintFee(CashuRequestFeeEstimate.Amount(EstimateKey, 2)).lines(),
        )
        // Paid before the estimate came back: unknown, never "no fee".
        assertEquals(
            listOf("From Minibits, fee unavailable"),
            paying.settlingMintFee(CashuRequestFeeEstimate.Loading(EstimateKey)).lines(),
        )
        assertEquals(SendPaymentFee.Unavailable, paying.resolvingFailed().fee)
        // Anything already known stays as it is.
        val known = cashuDetails(estimate = CashuRequestFeeEstimate.Amount(EstimateKey, 2))
        assertEquals(known, known.settlingMintFee(CashuRequestFeeEstimate.Loading(EstimateKey)))
    }

    @Test
    fun aCashuFeeKnownToBeZeroIsNotSaid() {
        val details = cashuDetails(estimate = CashuRequestFeeEstimate.NoFee(EstimateKey))
        assertEquals(SendPaymentFee.Sats(0, isNetwork = false), details.fee)
        assertEquals(listOf("From Minibits"), details.lines())
    }

    @Test
    fun lightningFallbackResolvesItsFeeAndMintAcrossQuoteFailureAndSuccess() {
        val initial = cashuDetails(
            memo = "Dinner",
            route = CashuPaymentRequestRoute.PayBolt11Fallback("lnbc1fallback"),
        )
        assertEquals(listOf("Plus a network fee", "Paid over Lightning"), initial.lines())

        val quoted = initial.withNetworkFeeUpperBound(4).withMintName("Minibits")
        assertEquals(listOf("From Minibits, up to 4 sat network fee", "Paid over Lightning"), quoted.lines())

        val settled = quoted.withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = 2))
        assertEquals(listOf("From Minibits, 2 sat network fee", "Paid over Lightning"), settled.lines())
        // The request asked for 21, whatever the melt that paid it moved.
        val moved = quoted.withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = 2).copy(amount = 25))
        assertEquals(21L, moved.amountSats)

        assertEquals(SendPaymentFee.Unavailable, initial.resolvingFailed().fee)
        assertNull(initial.resolvingFailed().mintName)
    }

    @Test
    fun topUpNamesTheRequestedMintWithoutClaimingAnUnknownName() {
        val details = cashuDetails(
            route = CashuPaymentRequestRoute.AcquireThenPay(
                mintUrls = listOf("https://requested.example/path"),
                targetMintUrl = "https://requested.example/path",
                amountSats = 21,
                addsNewMint = true,
            ),
        )

        assertEquals("requested.example", details.mintName)
        assertEquals(SendPaymentFee.ToFollow, details.fee)
        assertEquals(
            listOf("From requested.example, plus a network fee", "Added to your wallet first"),
            details.lines(),
        )
    }

    @Test
    fun pendingOnchainSettlementKeepsTheFeeMarkedAsAnUpperBound() {
        val details = buildSendPaymentDetails(
            rail = LockedRail.Melt(
                raw = "bc1qrecipient",
                decoded = PaymentRequestDecodeResult.Onchain("bc1qrecipient"),
                knownAmount = null,
            ),
            cashuRoute = null,
            amountSats = 21,
            mint = Mint,
            meltQuote = meltQuote(PaymentMethodKind.Onchain),
        )
        val pending = details.withMeltResult(
            meltResult(PaymentMethodKind.Onchain, feePaid = 3, settlement = MeltSettlement.Pending),
        )

        assertEquals(SendPaymentFee.Sats(3, isUpperBound = true), pending.fee)
        assertEquals(listOf("To bc1qrecipient", "From Minibits, up to 3 sat network fee"), pending.lines())
    }

    @Test
    fun meltUsesTheQuotedMintInsteadOfMislabelingARejectedPreference() {
        val details = buildSendPaymentDetails(
            rail = LockedRail.Melt("lnbc1invoice", PaymentRequestDecodeResult.Bolt11(21, null), knownAmount = 21),
            cashuRoute = null,
            amountSats = 21,
            mint = Mint,
            meltQuote = meltQuote(PaymentMethodKind.Bolt11, mintUrl = "https://selected.example/path"),
        )

        assertEquals("selected.example", details.mintName)
    }

    @Test
    fun settledMeltReplacesTheReserveWithTheFeeItPaid() {
        assertEquals(SendPaymentFee.Sats(3, isUpperBound = true), meltDetails().fee)
        val settled = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = 2))
        assertEquals(SendPaymentFee.Sats(2), settled.fee)
        // Settled at zero, nothing is said of it; the facts still know it.
        val free = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = 0))
        assertEquals(SendPaymentFee.Sats(0), free.fee)
        assertEquals(listOf("From Minibits"), free.lines())
    }

    @Test
    fun onlyAFeeKnownToBeZeroIsLeftOut() {
        assertNull(SendPaymentFee.Sats(0).words(::sats))
        assertNull(SendPaymentFee.Sats(0, isNetwork = false).words(::sats))
        // A bound, a fee still pending or unavailable, or a real fee is said.
        assertEquals(DetailFee.UpTo("0 sat"), SendPaymentFee.Sats(0, isUpperBound = true).words(::sats))
        assertEquals(DetailFee.Checking, SendPaymentFee.Checking.words(::sats))
        assertEquals(DetailFee.ToFollow, SendPaymentFee.ToFollow.words(::sats))
        assertEquals(DetailFee.Unavailable, SendPaymentFee.Unavailable.words(::sats))
        assertEquals(
            DetailFee.Amount("2 sat", isNetwork = false),
            SendPaymentFee.Sats(2, isNetwork = false).words(::sats),
        )
    }

    @Test
    fun recoveredSettledPaymentWithUnknownFeeDoesNotReuseTheReserve() {
        val settled = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = null))
        assertEquals(SendPaymentFee.Unavailable, settled.fee)
        assertEquals(listOf("From Minibits, fee unavailable"), settled.lines())
    }

    @Test
    fun receiptUsesTheReturnedAmount() {
        val result = meltResult(PaymentMethodKind.Bolt11, feePaid = 2).copy(amount = 20)
        assertEquals("20 sat", meltDetails().withMeltResult(result).facts(::sats).amount)
    }

    // What the review adds up, and what a settled payment took

    @Test
    fun aTotalIsTheAmountAndTheFeeAndNeverInvented() {
        assertEquals(24L, MeltPaymentSummary(meltQuote(PaymentMethodKind.Bolt11)).total)
        assertEquals(23L, MeltPaymentSummary(meltResult(PaymentMethodKind.Bolt11, feePaid = 2)).total)
        assertEquals(21L, MeltPaymentSummary(meltResult(PaymentMethodKind.Bolt11, feePaid = 0)).total)
        assertNull(MeltPaymentSummary(meltResult(PaymentMethodKind.Bolt11, feePaid = null)).total)
        val overflow = meltResult(PaymentMethodKind.Bolt11, feePaid = 2).copy(amount = Long.MAX_VALUE)
        assertNull(MeltPaymentSummary(overflow).total)
    }

    @Test
    fun paymentDebitIncludesSwapFeeAndPendingBoundIncludesAllPreparationFees() {
        fun total(fee: Long?, settlement: MeltSettlement = MeltSettlement.Settled) =
            MeltPaymentSummary(meltResult(PaymentMethodKind.Bolt11, fee, settlement)).total
        assertEquals(26L, total(MeltFeeAccounting.adding(3, 2)))
        assertEquals(28L, total(MeltFeeAccounting.adding(3, 4), MeltSettlement.Pending))
        assertEquals(3L, MeltFeeAccounting.adding(3, 0))
        for (fee in listOf(
            MeltFeeAccounting.adding(2, null), MeltFeeAccounting.adding(null, 2),
            MeltFeeAccounting.adding(Long.MAX_VALUE, 1), MeltFeeAccounting.adding(-1, 2),
        )) {
            assertNull(total(fee))
            assertEquals(
                SendPaymentFee.Unavailable,
                meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, fee)).fee,
            )
        }
    }

    private fun SendPaymentDetails.lines(): List<String> = facts(::sats).lines(amountIsShown = true, failed = false)

    private fun sats(amount: Long) = "$amount sat"

    private fun cashuDetails(
        memo: String? = null,
        route: CashuPaymentRequestRoute = CashuPaymentRequestRoute.PayWithEcash(Mint, amountSats = 21),
        estimate: CashuRequestFeeEstimate = CashuRequestFeeEstimate.Unrequested,
    ) = buildSendPaymentDetails(
        rail = LockedRail.Creq(
            raw = "creqArequest",
            decoded = PaymentRequestDecodeResult.CashuPaymentRequest(
                CashuPaymentRequestSummary(
                    encoded = "creqArequest",
                    amount = 21,
                    unit = "sat",
                    description = memo,
                    mints = listOf(Mint.url),
                ),
            ),
            knownAmount = 21,
        ),
        cashuRoute = route,
        amountSats = 21,
        mint = Mint,
        meltQuote = null,
        cashuFeeEstimate = estimate,
    )

    private fun meltDetails() = buildSendPaymentDetails(
        rail = LockedRail.Melt("lnbc1invoice", PaymentRequestDecodeResult.Bolt11(21, null), 21),
        cashuRoute = null,
        amountSats = 21,
        mint = Mint,
        meltQuote = meltQuote(PaymentMethodKind.Bolt11),
    )

    private fun meltQuote(method: PaymentMethodKind, mintUrl: String = Mint.url) = MeltQuoteInfo(
        id = "quote",
        mintUrl = mintUrl,
        amount = 21,
        feeReserve = 3,
        paymentMethod = method,
        state = MeltQuoteState.Unpaid,
        expiryEpochSeconds = null,
    )

    private fun meltResult(
        method: PaymentMethodKind,
        feePaid: Long? = 1,
        settlement: MeltSettlement = MeltSettlement.Settled,
    ) = MeltPaymentResult(
        preimage = "preimage",
        amount = 21,
        feePaid = feePaid,
        mintUrl = Mint.url,
        paymentMethod = method,
        settlement = settlement,
    )

    private data class MeltCase(val rail: LockedRail.Melt, val method: PaymentMethodKind, val payee: String?)

    private companion object {
        val Mint = MintInfo(url = "https://mint.example", name = "Minibits", balance = 100)
        val EstimateKey = CashuRequestFeeEstimateKey("creqArequest", 21, Mint.url)
    }
}
