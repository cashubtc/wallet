package com.cashu.me.ui.send

import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.CashuPaymentRequestSummary
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Models.MeltFeeAccounting
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.send.SendFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendPaymentDetailsTest {
    @Test
    fun everyMeltRailKeepsItsDocumentedRowsThroughProcessingSuccessAndFailure() {
        val rails = listOf(
            MeltCase(
                rail = LockedRail.Melt(
                    raw = "lnbc1invoice",
                    decoded = PaymentRequestDecodeResult.Bolt11(21, "Coffee"),
                    knownAmount = 21,
                ),
                method = PaymentMethodKind.Bolt11,
                expectedKeys = StandardMeltKeys,
                expectedMethod = "BOLT11",
            ),
            MeltCase(
                rail = LockedRail.Melt(
                    raw = "lno1offer",
                    decoded = PaymentRequestDecodeResult.Bolt12(21, "Coffee"),
                    knownAmount = 21,
                ),
                method = PaymentMethodKind.Bolt12,
                expectedKeys = StandardMeltKeys,
                expectedMethod = "BOLT12",
            ),
            MeltCase(
                rail = LockedRail.Melt(
                    raw = "alice@example.com",
                    decoded = PaymentRequestDecodeResult.LightningAddress("alice@example.com"),
                    knownAmount = null,
                ),
                method = PaymentMethodKind.Bolt11,
                expectedKeys = StandardMeltKeys,
                expectedMethod = "BOLT11",
            ),
            MeltCase(
                rail = LockedRail.Melt(
                    raw = "bitcoin:bc1qrecipient?amount=0.00000021",
                    decoded = PaymentRequestDecodeResult.Onchain("bc1qrecipient"),
                    knownAmount = null,
                ),
                method = PaymentMethodKind.Onchain,
                expectedKeys = listOf(
                    SendPaymentDetailKey.Method,
                    SendPaymentDetailKey.Destination,
                    SendPaymentDetailKey.Amount,
                    SendPaymentDetailKey.NetworkFee,
                    SendPaymentDetailKey.Total,
                    SendPaymentDetailKey.Mint,
                ),
                expectedMethod = "On-chain",
            ),
        )

        rails.forEachIndexed { index, case ->
            val quote = meltQuote(method = case.method, id = "quote-$index")
            val details = buildSendPaymentDetails(
                rail = case.rail,
                cashuRoute = null,
                amountSats = 21,
                mint = Mint,
                meltQuote = quote,
            )
            val result = meltResult(method = case.method)

            assertStableTerminalKeys(
                processing = Step.Sending(details),
                success = Step.Sent(details.withMeltResult(result), result),
                failure = Step.Failed(details.resolvingFailed(), SendFailure(WalletMessage("Mint unavailable."))),
                expected = case.expectedKeys,
            )
            assertEquals(
                SendPaymentDetailValue.Text(case.expectedMethod),
                details.value(SendPaymentDetailKey.Method),
            )
            assertEquals(SendPaymentDetailValue.Sats(21), details.value(SendPaymentDetailKey.Amount))
            assertEquals(
                SendPaymentDetailValue.Sats(3, isUpperBound = true),
                details.value(SendPaymentDetailKey.NetworkFee),
            )
            assertEquals(
                SendPaymentDetailValue.Text("Minibits"),
                details.value(SendPaymentDetailKey.Mint),
            )
        }

        val onchain = buildSendPaymentDetails(
            rail = rails.last().rail,
            cashuRoute = null,
            amountSats = 21,
            mint = Mint,
            meltQuote = meltQuote(PaymentMethodKind.Onchain),
        )
        assertEquals(
            SendPaymentDetailValue.Text("bc1qrecipient"),
            onchain.value(SendPaymentDetailKey.Destination),
        )
    }

    @Test
    fun cashuRequestKeepsAmountMethodMintInputFeeAndMemoThroughErrors() {
        val rail = cashuRail(memo = "Dinner")
        val route = CashuPaymentRequestRoute.PayWithEcash(Mint, amountSats = 21)
        val details = buildSendPaymentDetails(
            rail = rail,
            cashuRoute = route,
            amountSats = 21,
            mint = Mint,
            meltQuote = null,
            cashuInputFeeSats = 2,
        )
        val expected = listOf(
            SendPaymentDetailKey.Method,
            SendPaymentDetailKey.Amount,
            SendPaymentDetailKey.InputFee,
            SendPaymentDetailKey.Mint,
            SendPaymentDetailKey.Memo,
        )

        assertStableTerminalKeys(
            processing = Step.Sending(details),
            success = Step.Sent(details, null),
            failure = Step.Failed(details.resolvingFailed(), SendFailure(WalletMessage("Request rejected."))),
            expected = expected,
        )
        assertEquals(
            SendPaymentDetailValue.Text("Cashu Request"),
            details.value(SendPaymentDetailKey.Method),
        )
        assertEquals(SendPaymentDetailValue.Sats(2), details.value(SendPaymentDetailKey.InputFee))
        assertEquals(SendPaymentDetailValue.Text("Dinner"), details.value(SendPaymentDetailKey.Memo))
    }

    @Test
    fun unknownCashuInputFeeIsUnavailableInsteadOfZero() {
        val details = buildSendPaymentDetails(
            rail = cashuRail(),
            cashuRoute = CashuPaymentRequestRoute.PayWithEcash(Mint, amountSats = 21),
            amountSats = 21,
            mint = Mint,
            meltQuote = null,
        )

        assertEquals(
            SendPaymentDetailValue.Unavailable,
            details.value(SendPaymentDetailKey.InputFee),
        )
        assertTrue(details.rows.none { it.value == SendPaymentDetailValue.Sats(0) })
    }

    @Test
    fun pendingAndZeroCashuInputFeesMapCorrectly() {
        val pendingDetails = buildSendPaymentDetails(
            rail = cashuRail(),
            cashuRoute = CashuPaymentRequestRoute.PayWithEcash(Mint, amountSats = 21),
            amountSats = 21,
            mint = Mint,
            meltQuote = null,
            cashuInputFeePending = true,
        )
        assertEquals(SendPaymentDetailValue.Pending, pendingDetails.value(SendPaymentDetailKey.InputFee))

        val zeroDetails = buildSendPaymentDetails(
            rail = cashuRail(),
            cashuRoute = CashuPaymentRequestRoute.PayWithEcash(Mint, amountSats = 21),
            amountSats = 21,
            mint = Mint,
            meltQuote = null,
            cashuInputFeeSats = 0L,
        )
        assertEquals(SendPaymentDetailValue.Sats(0L), zeroDetails.value(SendPaymentDetailKey.InputFee))
        assertTrue(zeroDetails.rows.first { it.key == SendPaymentDetailKey.InputFee }.isZeroFee)
    }

    @Test
    fun cashuLightningFallbackReservesFeeAndRouteRowsAcrossQuoteFailureAndSuccess() {
        val initial = buildSendPaymentDetails(
            rail = cashuRail(memo = "Dinner"),
            cashuRoute = CashuPaymentRequestRoute.PayBolt11Fallback("lnbc1fallback"),
            amountSats = 21,
            mint = Mint,
            meltQuote = null,
        )
        val quoted = initial
            .withNetworkFeeUpperBound(4)
            .withMintName("Minibits")
        val result = meltResult(PaymentMethodKind.Bolt11, feePaid = 2)
        val settled = quoted.withMeltResult(result)
        val expected = listOf(
            SendPaymentDetailKey.Method,
            SendPaymentDetailKey.Amount,
            SendPaymentDetailKey.NetworkFee,
            SendPaymentDetailKey.Mint,
            SendPaymentDetailKey.Memo,
            SendPaymentDetailKey.Route,
        )

        assertStableTerminalKeys(
            processing = Step.Sending(initial),
            success = Step.Sent(settled, result),
            failure = Step.Failed(initial.resolvingFailed(), SendFailure(WalletMessage("Quote failed."))),
            expected = expected,
        )
        assertEquals(SendPaymentDetailValue.Pending, initial.value(SendPaymentDetailKey.NetworkFee))
        assertEquals(SendPaymentDetailValue.Pending, initial.value(SendPaymentDetailKey.Mint))
        assertEquals(
            SendPaymentDetailValue.Unavailable,
            initial.resolvingFailed().value(SendPaymentDetailKey.NetworkFee),
        )
        assertEquals(
            SendPaymentDetailValue.Unavailable,
            initial.resolvingFailed().value(SendPaymentDetailKey.Mint),
        )
        assertEquals(SendPaymentDetailValue.Sats(2), settled.value(SendPaymentDetailKey.NetworkFee))
        assertEquals(SendPaymentDetailValue.Text("Minibits"), settled.value(SendPaymentDetailKey.Mint))
        assertEquals(
            SendPaymentDetailValue.Text("Lightning fallback"),
            initial.value(SendPaymentDetailKey.Route),
        )
    }

    @Test
    fun cashuTopUpRouteUsesRequestedMintIdentityWithoutClaimingAnUnknownName() {
        val details = buildSendPaymentDetails(
            rail = cashuRail(),
            cashuRoute = CashuPaymentRequestRoute.AcquireThenPay(
                mintUrls = listOf("https://requested.example/path"),
                targetMintUrl = "https://requested.example/path",
                amountSats = 21,
                addsNewMint = true,
            ),
            amountSats = 21,
            mint = Mint,
            meltQuote = null,
        )

        assertEquals(
            SendPaymentDetailValue.Text("requested.example"),
            details.value(SendPaymentDetailKey.Mint),
        )
        assertEquals(
            SendPaymentDetailValue.Text("Add requested mint"),
            details.value(SendPaymentDetailKey.Route),
        )
        assertEquals(
            SendPaymentDetailValue.Pending,
            details.value(SendPaymentDetailKey.NetworkFee),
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
            meltResult(
                method = PaymentMethodKind.Onchain,
                feePaid = 3,
                settlement = MeltSettlement.Pending,
            ),
        )

        assertEquals(
            SendPaymentDetailValue.Sats(3, isUpperBound = true),
            pending.value(SendPaymentDetailKey.NetworkFee),
        )
    }

    @Test
    fun meltUsesTheQuotedMintInsteadOfMislabelingARejectedPreference() {
        val details = buildSendPaymentDetails(
            rail = LockedRail.Melt(
                raw = "lnbc1invoice",
                decoded = PaymentRequestDecodeResult.Bolt11(21, null),
                knownAmount = 21,
            ),
            cashuRoute = null,
            amountSats = 21,
            mint = Mint,
            meltQuote = meltQuote(
                method = PaymentMethodKind.Bolt11,
                mintUrl = "https://selected.example/path",
            ),
        )

        assertEquals(
            SendPaymentDetailValue.Text("selected.example"),
            details.value(SendPaymentDetailKey.Mint),
        )
    }

    private fun assertStableTerminalKeys(
        processing: Step.Status,
        success: Step.Status,
        failure: Step.Status,
        expected: List<SendPaymentDetailKey>,
    ) {
        assertEquals(expected, processing.details.keys)
        assertEquals(expected, success.details.keys)
        assertEquals(expected, failure.details.keys)
        assertEquals(
            processing.details.rows.filter { it.key != SendPaymentDetailKey.Total }.map { it.label },
            success.details.rows.filter { it.key != SendPaymentDetailKey.Total }.map { it.label },
        )
        assertEquals(
            processing.details.rows.filter { it.key != SendPaymentDetailKey.Total }.map { it.label },
            failure.details.rows.filter { it.key != SendPaymentDetailKey.Total }.map { it.label },
        )
    }

    private fun SendPaymentDetails.value(key: SendPaymentDetailKey): SendPaymentDetailValue? =
        rows.firstOrNull { it.key == key }?.value

    private fun cashuRail(memo: String? = null) = LockedRail.Creq(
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
    )

    @Test
    fun settledMeltReplacesReserveWithActualFeeAndDebitIncludingZeroFee() {
        val details = meltDetails()
        assertEquals("Amount + fee reserve", details.rows.first { it.key == SendPaymentDetailKey.Total }.label)
        assertEquals(SendPaymentDetailValue.Sats(24, excludesMintFees = true), details.value(SendPaymentDetailKey.Total))
        for (fee in listOf(0L, 2L)) {
            val settled = details.withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = fee))
            assertEquals(SendPaymentDetailValue.Sats(fee), settled.value(SendPaymentDetailKey.NetworkFee))
            assertEquals(SendPaymentDetailValue.Sats(21 + fee), settled.value(SendPaymentDetailKey.Total))
            assertEquals("Total", settled.rows.first { it.key == SendPaymentDetailKey.Total }.label)
        }
    }

    @Test
    fun onlyAFeeKnownToBeZeroIsLeftOut() {
        fun row(key: SendPaymentDetailKey, value: SendPaymentDetailValue) =
            SendPaymentDetailRow(key, "Fee", value).isZeroFee
        // Settled at zero, or a Cashu Request input fee of zero: no row.
        assertTrue(row(SendPaymentDetailKey.NetworkFee, SendPaymentDetailValue.Sats(0)))
        assertTrue(row(SendPaymentDetailKey.InputFee, SendPaymentDetailValue.Sats(0)))
        // A bound, a fee still pending or unavailable, or a real fee keeps its row.
        assertFalse(row(SendPaymentDetailKey.NetworkFee, SendPaymentDetailValue.Sats(0, isUpperBound = true)))
        assertFalse(row(SendPaymentDetailKey.NetworkFee, SendPaymentDetailValue.Pending))
        assertFalse(row(SendPaymentDetailKey.NetworkFee, SendPaymentDetailValue.Unavailable))
        assertFalse(row(SendPaymentDetailKey.InputFee, SendPaymentDetailValue.Sats(2)))
        // Only fee rows: a zero amount is not a fee.
        assertFalse(row(SendPaymentDetailKey.Amount, SendPaymentDetailValue.Sats(0)))
        // A melt that settles with no fee keeps the row in its facts; the screen leaves it out.
        val settled = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = 0))
        assertTrue(settled.rows.single { it.key == SendPaymentDetailKey.NetworkFee }.isZeroFee)
        assertFalse(meltDetails().rows.single { it.key == SendPaymentDetailKey.NetworkFee }.isZeroFee)
    }

    @Test
    fun pendingMeltUsesReturnedBoundAndTotalIncludingInputFees() {
        val pending = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, 5, MeltSettlement.Pending))
        assertEquals(SendPaymentDetailValue.Sats(5, true), pending.value(SendPaymentDetailKey.NetworkFee))
        assertEquals(SendPaymentDetailValue.Sats(26, true), pending.value(SendPaymentDetailKey.Total))
        assertEquals("Total", pending.rows.first { it.key == SendPaymentDetailKey.Total }.label)
    }

    @Test
    fun recoveredSettledPaymentWithUnknownFeeDoesNotReuseReserveOrInventTotal() {
        val settled = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, feePaid = null))
        assertEquals(SendPaymentDetailValue.Unavailable, settled.value(SendPaymentDetailKey.NetworkFee))
        assertEquals(SendPaymentDetailValue.Unavailable, settled.value(SendPaymentDetailKey.Total))
        assertEquals("Total", settled.rows.first { it.key == SendPaymentDetailKey.Total }.label)
    }

    @Test
    fun receiptUsesReturnedAmountAndRejectsTotalOverflow() {
        val result = meltResult(PaymentMethodKind.Bolt11, feePaid = 2).copy(amount = 20)
        val settled = meltDetails().withMeltResult(result)
        assertEquals(SendPaymentDetailValue.Sats(20), settled.value(SendPaymentDetailKey.Amount))
        assertEquals(SendPaymentDetailValue.Sats(22), settled.value(SendPaymentDetailKey.Total))
        val overflow = meltDetails().withMeltResult(result.copy(amount = Long.MAX_VALUE))
        assertEquals(SendPaymentDetailValue.Unavailable, overflow.value(SendPaymentDetailKey.Total))
    }

    @Test
    fun paymentDebitIncludesSwapFeeAndPendingBoundIncludesAllPreparationFees() {
        val fee = MeltFeeAccounting.adding(3, 2)
        val settled = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, fee))
        assertEquals(SendPaymentDetailValue.Sats(26), settled.value(SendPaymentDetailKey.Total))
        val bound = MeltFeeAccounting.adding(3, 4)
        val pending = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, bound, MeltSettlement.Pending))
        assertEquals(SendPaymentDetailValue.Sats(28, true), pending.value(SendPaymentDetailKey.Total))
        assertEquals(3L, MeltFeeAccounting.adding(3, 0))
    }

    @Test
    fun unknownPreparationFeeAndOverflowDoNotInventDebits() {
        for (fee in listOf(MeltFeeAccounting.adding(2, null), MeltFeeAccounting.adding(null, 2),
            MeltFeeAccounting.adding(Long.MAX_VALUE, 1), MeltFeeAccounting.adding(-1, 2))) {
            val recovered = meltDetails().withMeltResult(meltResult(PaymentMethodKind.Bolt11, fee))
            assertEquals(SendPaymentDetailValue.Unavailable, recovered.value(SendPaymentDetailKey.Total))
        }
    }

    private fun meltDetails() = buildSendPaymentDetails(
        rail = LockedRail.Melt("lnbc1invoice", PaymentRequestDecodeResult.Bolt11(21, null), 21),
        cashuRoute = null,
        amountSats = 21,
        mint = Mint,
        meltQuote = meltQuote(PaymentMethodKind.Bolt11),
    )

    private fun meltQuote(
        method: PaymentMethodKind,
        id: String = "quote",
        mintUrl: String = Mint.url,
    ) = MeltQuoteInfo(
        id = id,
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

    private data class MeltCase(
        val rail: LockedRail.Melt,
        val method: PaymentMethodKind,
        val expectedKeys: List<SendPaymentDetailKey>,
        val expectedMethod: String,
    )

    private companion object {
        val Mint = MintInfo(
            url = "https://mint.example",
            name = "Minibits",
            balance = 100,
        )
        val StandardMeltKeys = listOf(
            SendPaymentDetailKey.Method,
            SendPaymentDetailKey.Amount,
            SendPaymentDetailKey.NetworkFee,
            SendPaymentDetailKey.Total,
            SendPaymentDetailKey.Mint,
        )
    }
}
