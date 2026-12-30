package com.cashu.me.ui.send

import com.cashu.me.cdk.MeltPaymentRecoveryException
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.mints.CashuPaymentRequestRoute
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltQuoteState
import com.cashu.me.model.MeltSettlement
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.quotes.WatchedMintQuote
import com.cashu.me.requests.DecodedInvoiceSnapshot
import com.cashu.me.requests.PaymentRequestBuilder
import com.cashu.me.requests.PaymentRequestDecoder
import com.cashu.me.ui.FlowEffects
import com.cashu.me.ui.awaitUninterrupted
import com.cashu.me.ui.send.SendFlow.Face
import com.cashu.me.ui.send.SendFlow.Step
import com.cashu.me.wallet.CashuRequestAcquireResult
import com.cashu.me.wallet.CashuRequestMintSettling
import com.cashu.me.wallet.PendingSendRecovery
import com.cashu.me.wallet.ReceiveConfirmationOwner
import com.cashu.me.wallet.SendFlowWallet
import com.cashu.me.wallet.WalletMessageSeverity
import com.cashu.me.wallet.WalletState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A payment driven without its screen: what is quoted, what is paid, and what a late answer may touch. */
@OptIn(ExperimentalCoroutinesApi::class)
class SendFlowTest {
    private val alpha = MintInfo(url = "https://alpha.example", name = "Alpha", balance = 1_000)
    private val beta = MintInfo(url = "https://beta.example", name = "Beta", balance = 500)
    private val wallet = FakeWallet()
    private val tokens = mutableListOf<String>()
    private var state = WalletState(mints = listOf(alpha, beta), activeMint = alpha)

    @Before
    fun decodeTestInvoices() = PaymentRequestDecoder.setInvoiceDecoderForTesting { invoice ->
        when (invoice) {
            Invoice -> DecodedInvoiceSnapshot(PaymentMethodKind.Bolt11, amountMsat = 100_000, description = null)
            else -> null
        }
    }

    @After
    fun decodeInvoices() = PaymentRequestDecoder.setInvoiceDecoderForTesting(null)

    /** The screen: its scope, its effects and its flow. */
    private inner class Screen(private val test: TestScope) {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(test.testScheduler))
        var sheetClosing = false
        var topUpClosed = 0
        val flow = SendFlow(
            wallet = wallet,
            scope = scope,
            walletState = { state },
            display = AmountDisplayContext(),
            unsupportedUnitMessage = "unsupported unit",
            openReceiveToken = { tokens += it },
        )
        private val effects = FlowEffects(test, scope).apply {
            launchedEffect({ flow.destination to sheetClosing }) { flow.settleDestination(sheetClosing) }
            launchedEffect({ Triple(flow.face, flow.activeMintUrl, flow.amountlessBlock) }) { flow.cancelMax() }
            launchedEffect({ flow.quoteKey }) { flow.loadQuote() }
            launchedEffect({ flow.face to flow.feeKey }) { flow.loadFee() }
            launchedEffect({ flow.isChoosingTargetMint to flow.requestedMintUrls }) { flow.loadTargetMintPreviews() }
            launchedEffect({ flow.step to state.transactions }) { flow.applyLedger() }
            launchedEffect({ flow.awaitedQuoteId }) { flow.followSettlement() }
            launchedEffect({ flow.topUp?.let { it.quote.id to flow.topUpAttempt } }) {
                if (flow.topUp != null && flow.followTopUp()) topUpClosed += 1
            }
        }

        fun act(action: SendFlow.() -> Unit = {}) {
            flow.action()
            effects.settle()
        }

        fun pass(millis: Long) {
            test.advanceTimeBy(millis)
            effects.settle()
        }

        fun close() = scope.cancel()
    }

    private fun screenTest(body: suspend Screen.() -> Unit) = runTest {
        val screen = Screen(this)
        screen.act()
        try {
            screen.body()
        } finally {
            screen.close()
        }
    }

    private val Screen.failure get() = (flow.step as Step.Failed).failure

    /** A Lightning address at [sats], on the review. */
    private fun Screen.reviewAddress(sats: String = "100") {
        act { paste(Address) }
        act { type(sats) }
        act { continueToReview() }
    }

    // Destination

    @Test
    fun typingWaitsForAPauseAndPastingDoesNot() = screenTest {
        act { typeDestination("alice@example.co") }
        pass(399)
        act { typeDestination(Address) }
        pass(399)
        assertEquals("Each keystroke starts the pause over", Step.Input, flow.step)
        pass(2)
        assertEquals(Step.Amount, flow.step)

        act { back() }
        act { typeDestination("") }
        act { paste(Address) }
        assertEquals(Step.Amount, flow.step)
    }

    @Test
    fun onlyACompleteInputIsCalledUnrecognized() = screenTest {
        act { typeDestination("not a destination") }
        pass(1_000)
        assertNull("A paused keystroke is not a submit", flow.inputHint)

        act { paste("still not one") }
        assertNotNull(flow.inputHint)
        pass(1_000)
        assertNotNull("The field's own echo keeps it", flow.inputHint)
        act { typeDestination("still not one!") }
        assertNull(flow.inputHint)
    }

    @Test
    fun aClosingSheetHoldsATypedDestinationUntilItIsCaught() = screenTest {
        act { typeDestination(Address) }
        pass(200)
        sheetClosing = true
        act()
        pass(1_000)
        assertEquals(Step.Input, flow.step)

        sheetClosing = false
        act()
        pass(401)
        assertEquals(Step.Amount, flow.step)
    }

    @Test
    fun aRecipientBackedOutOfDoesNotBounceForward() = screenTest {
        act { typeDestination(Address) }
        pass(401)
        act { type("100") }
        act { back() }
        assertEquals(Step.Input, flow.step)
        assertEquals("", flow.amount.raw)
        assertNull(flow.locked)
        pass(1_000)
        assertEquals(Step.Input, flow.step)

        act { typeDestination("bob@example.com") }
        pass(401)
        act { back() }
        act { typeDestination(Address) }
        pass(401)
        assertEquals("Edited since, it is a new recipient", Step.Amount, flow.step)
    }

    @Test
    fun aPastedTokenIsHandedToReceive() = screenTest {
        act { paste("cashuAeyJ0b2tlbiI6W119") }
        assertEquals(1, tokens.size)
        assertEquals(Step.Input, flow.step)
    }

    @Test
    fun aScannedInvoiceOpensOnItsReviewWithNoAmountToGoBackTo() = screenTest {
        act { open(Invoice) }
        assertEquals(Face.Confirm, flow.face)
        assertFalse(flow.canChangeAmount)
        assertEquals("The invoice carries the amount", listOf("quote $Invoice null alpha"), wallet.calls)
        assertEquals(100L, flow.confirmAmount)
        act { back() }
        assertEquals(Step.Input, flow.step)
        assertEquals(Invoice, flow.destination)
    }

    // Max

    @Test
    fun maxFillsWhatTheMintCanPayAndTheReviewReusesItsQuote() = screenTest {
        wallet.fee = 10
        act { paste(Address) }
        act { useMax() }
        assertEquals("990", flow.amount.raw)
        assertEquals("Amount adjusted for the network fee.", flow.maxFeedback)
        assertFalse(flow.isFindingMax)

        act { continueToReview() }
        assertEquals(990L, flow.meltQuote?.amount)
        assertEquals("1000 is too much, 990 fits, and it is not asked twice", 2, wallet.calls.size)
        act { back() }
        act { type("990") }
        act { continueToReview() }
        assertEquals("A typed amount is quoted afresh", 3, wallet.calls.size)
    }

    @Test
    fun typingWhileMaxIsSearchedWins() = screenTest {
        val late = CompletableDeferred<MeltQuoteInfo>()
        wallet.quote = { _, _, _ -> late.awaitUninterrupted() }
        act { paste(Address) }
        act { useMax() }
        assertTrue(flow.isFindingMax)
        act { continueToReview() }
        assertEquals("Continue waits for Max", Step.Amount, flow.step)

        act { type("7") }
        assertFalse(flow.isFindingMax)
        late.complete(wallet.meltQuote(1_000))
        act()
        assertEquals("7", flow.amount.raw)
        assertNull(flow.maxFeedback)
        assertNull(flow.maxNotice)
    }

    @Test
    fun aPriceArrivingWhileMaxIsSearchedWins() = screenTest {
        wallet.fee = 0
        val late = CompletableDeferred<MeltQuoteInfo>()
        wallet.quote = { _, _, _ -> late.await() }
        act { paste(Address) }
        act { type("100000") }
        act { useMax() }
        act { displayChanged(AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 100_000.0)) }
        late.complete(wallet.meltQuote(1_000))
        act()
        assertEquals("100", flow.amount.raw)
        assertFalse(flow.isFindingMax)
    }

    @Test
    fun aSupersededMaxDoesNotStopTheNextOnesSpinner() = screenTest {
        wallet.fee = 0
        val first = CompletableDeferred<MeltQuoteInfo>()
        val second = CompletableDeferred<MeltQuoteInfo>()
        wallet.quote = { _, _, _ -> first.awaitUninterrupted() }
        act { paste(Address) }
        act { useMax() }
        wallet.quote = { _, _, _ -> second.await() }
        act { selectMint(beta.url) }
        act { useMax() }

        first.completeExceptionally(IllegalStateException("late"))
        act()
        assertTrue(flow.isFindingMax)
        assertNull(flow.maxNotice)

        second.complete(wallet.meltQuote(500, beta.url))
        act()
        assertEquals("500", flow.amount.raw)
        assertFalse(flow.isFindingMax)
    }

    @Test
    fun aBalanceUnderTheFeeSaysSo() = screenTest {
        wallet.fee = 2_000
        act { paste(Address) }
        act { useMax() }
        assertEquals(
            "This mint's balance can't cover the network fee for this payment. Choose another mint.",
            flow.maxNotice,
        )
        assertEquals("", flow.amount.raw)
    }

    @Test
    fun maxForACashuRequestIsTheWholeBalance() = screenTest {
        act { paste(request(amount = null)) }
        act { useMax() }
        assertEquals("1000", flow.amount.raw)
        assertTrue(wallet.calls.isEmpty())
    }

    @Test
    fun theAmountFollowsTheDisplay() = screenTest {
        act { paste(Address) }
        act { type("1000") }
        act { displayChanged(AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 100_000.0)) }
        assertEquals("1", flow.amount.raw)
        assertEquals(1_000L, flow.amount.baseUnits)
    }

    // Quote

    @Test
    fun aQuoteAskedForBeforeBackDoesNotLand() = screenTest {
        val late = CompletableDeferred<MeltQuoteInfo>()
        wallet.quote = { _, _, _ -> late.await() }
        reviewAddress()
        assertTrue(flow.isQuotePending)
        act { back() }
        assertEquals(Step.Amount, flow.step)
        late.complete(wallet.meltQuote(100))
        act()
        assertNull(flow.meltQuote)

        wallet.quote = { _, amount, _ -> wallet.meltQuote(amount!!) }
        act { type("50") }
        act { continueToReview() }
        assertEquals(50L, flow.meltQuote?.amount)
    }

    @Test
    fun aRefusalForBalanceOffersAnotherMintAndPickingOneQuotesThere() = screenTest {
        wallet.quote = { _, _, _ -> error("insufficient funds") }
        reviewAddress()
        assertEquals(true, flow.quoteFailure?.showsMintAction)

        wallet.quote = { _, amount, mint -> wallet.meltQuote(amount!!, mint!!) }
        act { selectMint(beta.url) }
        assertNull(flow.quoteFailure)
        assertEquals(beta.url, flow.meltQuote?.mintUrl)
        assertEquals(beta, flow.mint)
    }

    @Test
    fun retryQuoteAsksAgain() = screenTest {
        wallet.quote = { _, _, _ -> error("offline") }
        reviewAddress()
        assertEquals("Couldn't reach the mint. Check your connection and try again.", flow.quoteFailure?.message?.text)
        assertEquals(false, flow.quoteFailure?.showsMintAction)

        wallet.quote = { _, amount, _ -> wallet.meltQuote(amount!!) }
        act { retryQuote() }
        assertNull(flow.quoteFailure)
        assertEquals(100L, flow.meltQuote?.amount)
    }

    // Lightning payment

    @Test
    fun payingSendsTheReviewedQuoteOnce() = screenTest {
        val paid = CompletableDeferred<MeltPaymentResult>()
        wallet.melt = { paid.await() }
        reviewAddress()
        wallet.calls.clear()
        act {
            pay()
            pay()
        }
        assertTrue(flow.isPaying)
        act { back() }
        assertTrue("Back does nothing under a payment", flow.step is Step.Sending)

        paid.complete(wallet.result())
        act()
        assertEquals(listOf("melt quote-1 alpha"), wallet.calls)
        assertEquals(wallet.result(), (flow.step as Step.Sent).result)
        assertFalse(flow.isPaying)
        assertNull(flow.awaitedQuoteId)
    }

    @Test
    fun aRetryPaysTheSameQuoteAgain() = screenTest {
        wallet.melt = { error("offline") }
        reviewAddress()
        act { pay() }
        assertFalse(failure.needsFreshQuote)
        act { retryPayment() }
        assertEquals(Step.Confirm, flow.step)

        wallet.melt = { wallet.result() }
        act { pay() }
        assertEquals(listOf("quote $Address 100 alpha", "melt quote-1 alpha", "melt quote-1 alpha"), wallet.calls)
    }

    @Test
    fun aRefundedPaymentIsRetriedOnAFreshQuote() = screenTest {
        wallet.melt = { throw MeltPaymentRecoveryException(it, null, unresolved = false) }
        reviewAddress()
        act { pay() }
        assertTrue(failure.needsFreshQuote)

        val fresh = CompletableDeferred<MeltQuoteInfo>()
        wallet.quote = { _, _, _ -> fresh.await() }
        act {
            retryPayment()
            assertNull("The spent quote is gone at once, before the screen asks for another", meltQuote)
        }
        fresh.complete(wallet.meltQuote(100, id = "fresh"))
        act()
        wallet.melt = { wallet.result() }
        act { pay() }
        assertEquals("melt fresh alpha", wallet.calls.last())
    }

    @Test
    fun closingMidPaymentReportsNothingBack() = screenTest {
        val paid = CompletableDeferred<MeltPaymentResult>()
        wallet.melt = { paid.await() }
        reviewAddress()
        act { pay() }
        close()
        paid.complete(wallet.result())
        act()
        assertTrue(flow.step is Step.Sending)
    }

    @Test
    fun aPaymentTheMintIsSettlingIsFollowedToItsEnd() = screenTest {
        wallet.melt = { wallet.result().copy(settlement = MeltSettlement.Pending) }
        reviewAddress()
        act { pay() }
        assertEquals("quote-1", flow.awaitedQuoteId)
        pass(20_001)
        assertEquals(2, wallet.syncs)

        state = state.copy(transactions = listOf(outgoing(TransactionStatus.Completed)))
        act()
        assertEquals(MeltSettlement.Settled, (flow.step as Step.Sent).result?.settlement)
        pass(60_000)
        assertEquals("Final: nothing asks any more", 2, wallet.syncs)
    }

    @Test
    fun aPaymentTheMintNeverConfirmedMovesToItsRealOutcome() = screenTest {
        wallet.melt = { throw MeltPaymentRecoveryException(it, null, unresolved = true) }
        reviewAddress()
        act { pay() }
        assertEquals("quote-1", flow.awaitedQuoteId)

        state = state.copy(transactions = listOf(outgoing(TransactionStatus.Failed)))
        act()
        assertNull(flow.awaitedQuoteId)
        assertTrue(failure.needsFreshQuote)
    }

    @Test
    fun ecashStillOutBlocksOnlyThePaymentItStopped() = screenTest {
        wallet.payRequest = { throw PendingSendRecovery(alpha.url, "sat", preventedNewSend = true) }
        act { paste(request(amount = 21)) }
        act { pay() }
        assertEquals(true, failure.recovery?.preventedNewSend)
        act { recoveryIsWorking(true) }
        assertTrue("The sheet stays while ecash is reclaimed", flow.isPaying)
        act { recoveryIsWorking(false) }
        act { returnToReview() }
        assertEquals(Step.Confirm, flow.step)
        assertFalse(flow.isPaying)
    }

    // Cashu Request

    @Test
    fun aRequestIsPaidFromTheMintAndAmountOnTheReview() = screenTest {
        act { paste(request(amount = null)) }
        assertEquals(Step.Amount, flow.step)
        act { type("21") }
        assertTrue(flow.displayedFeeEstimate is CashuRequestFeeEstimate.Loading)
        pass(251)
        assertEquals(3L, (flow.displayedFeeEstimate as CashuRequestFeeEstimate.Amount).sats)
        act { continueToReview() }
        assertEquals("Continue keeps the fee", listOf("fee 21 alpha"), wallet.calls)
        act { pay() }
        assertEquals("pay 21 alpha", wallet.calls.last())
        assertNull((flow.step as Step.Sent).result)
    }

    @Test
    fun theFeeOfAnOlderAmountDoesNotLand() = screenTest {
        val late = CompletableDeferred<Long>()
        wallet.estimate = { late.awaitUninterrupted() }
        act { paste(request(amount = null)) }
        act { type("21") }
        pass(251)
        wallet.estimate = { 0L }
        act { type("22") }
        late.complete(9)
        act()
        assertTrue(flow.displayedFeeEstimate is CashuRequestFeeEstimate.Loading)
        pass(251)
        assertTrue(flow.displayedFeeEstimate is CashuRequestFeeEstimate.NoFee)
    }

    @Test
    fun aFailedFeeIsAskedForAgainOnTheReview() = screenTest {
        wallet.estimate = { error("offline") }
        act { paste(request(amount = null)) }
        act { type("21") }
        pass(251)
        assertTrue(flow.displayedFeeEstimate is CashuRequestFeeEstimate.Unavailable)
        wallet.estimate = { 2L }
        act { continueToReview() }
        assertEquals(2L, (flow.displayedFeeEstimate as CashuRequestFeeEstimate.Amount).sats)
    }

    @Test
    fun aMintOnTheWayIsAddedAndPaysTheRequest() = screenTest {
        act { paste(request(amount = 21, mints = listOf(Gamma, Delta))) }
        assertNull((flow.cashuRoute as CashuPaymentRequestRoute.AcquireThenPay).targetMintUrl)
        act { pay() }
        assertTrue("Several mints to add: the user picks one", flow.isChoosingTargetMint)
        assertEquals(listOf("Live gamma", "delta.example"), flow.targetMintPreviews.map { it.name })
        assertTrue(wallet.payments.isEmpty())

        wallet.acquire = { CashuRequestAcquireResult.Paid(fundingResult = null) }
        act { payThrough(Gamma) }
        act { closeTargetMints() }
        assertEquals(listOf("acquire 21 $Gamma"), wallet.payments)
        assertTrue(flow.step is Step.Sent)
    }

    @Test
    fun aTopUpFromAnotherWalletPaysTheRequestOnce() = screenTest {
        val invoice = MutableSharedFlow<WatchedMintQuote>()
        wallet.watch = { invoice }
        openTopUp()
        assertEquals("The review waits under the invoice", Step.Confirm, flow.step)
        assertEquals(SendTopUp.Phase.AwaitingPayment, flow.topUp?.phase)

        val finish = CompletableDeferred<Unit>()
        wallet.finishTopUp = { finish.await() }
        invoice.emit(WatchedMintQuote(topUpQuote()))
        act()
        assertEquals(SendTopUp.Phase.AwaitingPayment, flow.topUp?.phase)
        invoice.emit(WatchedMintQuote(topUpQuote(paid = 21)))
        act()
        assertEquals(SendTopUp.Phase.PayingRequest, flow.topUp?.phase)
        finish.complete(Unit)
        act()

        assertTrue(flow.step is Step.Sent)
        assertEquals(1, topUpClosed)
        act { closeTopUp() }
        assertNull(flow.topUp)
        assertTrue(flow.step is Step.Sent)
        assertEquals(listOf("acquire 21 $Gamma", "finish 21 $Gamma top-up"), wallet.payments)
    }

    @Test
    fun tryAgainOnATopUpUsesTheInvoiceThatWasPaid() = screenTest {
        wallet.watch = { flowOf(WatchedMintQuote(topUpQuote(paid = 21))) }
        wallet.finishTopUp = { throw CashuRequestMintSettling() }
        openTopUp()
        val failed = flow.topUp?.phase as SendTopUp.Phase.Failed
        assertEquals(WalletMessageSeverity.Caution, failed.failure.message.severity)
        assertEquals(Step.Confirm, flow.step)

        wallet.finishTopUp = {}
        act { retryTopUp() }
        assertTrue(flow.step is Step.Sent)
        assertEquals(
            listOf("acquire 21 $Gamma", "finish 21 $Gamma top-up", "finish 21 $Gamma top-up"),
            wallet.payments,
        )
    }

    @Test
    fun aTopUpThatCanNoLongerBePaidSaysSo() = screenTest {
        wallet.watch = { emptyFlow() }
        openTopUp()
        val failed = flow.topUp?.phase as SendTopUp.Phase.Failed
        assertEquals("This top-up quote is no longer payable. Close it and try again.", failed.failure.message.text)
        act { closeTopUp() }
        assertEquals(Step.Confirm, flow.step)
        assertEquals(1, wallet.payments.size)
    }

    @Test
    fun aMintStillSettlingIsNoLostPayment() = screenTest {
        wallet.acquire = { throw CashuRequestMintSettling() }
        act { paste(request(amount = 21, mints = listOf(Gamma))) }
        act { pay() }
        assertEquals(WalletMessageSeverity.Caution, failure.message.severity)
        assertNull("The funding melt is not the payment", flow.awaitedQuoteId)
    }

    @Test
    fun aFundingMeltTheMintHasNotConfirmedIsNotFollowedAsThePayment() = screenTest {
        wallet.acquire = { throw MeltPaymentRecoveryException("funding", null, unresolved = true) }
        act { paste(request(amount = 21, mints = listOf(Gamma))) }
        act { pay() }
        assertNull(failure.awaitedQuoteId)
        assertNull(flow.awaitedQuoteId)
    }

    @Test
    fun aRequestInAnotherUnitIsNotPaid() = screenTest {
        act { paste(request(amount = 21, unit = "usd")) }
        act { pay() }
        assertEquals(0, wallet.payments.size)
        assertTrue(flow.step is Step.Failed)
    }

    private fun Screen.openTopUp() {
        wallet.acquire = { CashuRequestAcquireResult.NeedsExternalTopUp(topUpQuote(), Gamma, 21) }
        act { paste(request(amount = 21, mints = listOf(Gamma))) }
        act { pay() }
    }

    private fun request(amount: Long?, mints: List<String> = emptyList(), unit: String = "sat") =
        PaymentRequestBuilder.buildNfc(id = "id", amount = amount, unit = unit, mints = mints, description = null)

    private fun topUpQuote(paid: Long = 0) = MintQuoteInfo(
        id = "top-up",
        request = Invoice,
        amount = 21,
        paymentMethod = PaymentMethodKind.Bolt11,
        state = MintQuoteState.Pending,
        expiryEpochSeconds = null,
        mintUrl = Gamma,
        amountPaid = paid,
    )

    private fun outgoing(status: TransactionStatus) = WalletTransaction(
        id = "tx",
        amount = 100,
        type = TransactionType.Outgoing,
        kind = TransactionKind.Lightning,
        dateEpochMillis = 0,
        status = status,
        mintUrl = alpha.url,
        quoteId = "quote-1",
    )

    private inner class FakeWallet : SendFlowWallet {
        val calls = mutableListOf<String>()
        val payments = mutableListOf<String>()
        var syncs = 0
        var fee = 1L
        var quote: suspend (String, Long?, String?) -> MeltQuoteInfo =
            { _, amount, mint -> meltQuote(amount ?: 100, mint ?: alpha.url) }
        var melt: suspend (String) -> MeltPaymentResult = { result() }
        var estimate: suspend (Long) -> Long = { 3 }
        var payRequest: suspend () -> Unit = {}
        var acquire: suspend () -> CashuRequestAcquireResult = { error("not expected") }
        var finishTopUp: suspend () -> Unit = {}
        var watch: () -> Flow<WatchedMintQuote> = { emptyFlow() }

        fun meltQuote(amount: Long, mintUrl: String = alpha.url, id: String = "quote-1") = MeltQuoteInfo(
            id = id,
            mintUrl = mintUrl,
            amount = amount,
            feeReserve = fee,
            paymentMethod = PaymentMethodKind.Bolt11,
            state = MeltQuoteState.Unpaid,
            expiryEpochSeconds = null,
        )

        fun result() = MeltPaymentResult(preimage = "preimage", amount = 100, feePaid = 1, mintUrl = alpha.url)

        private fun name(url: String?) = url?.removePrefix("https://")?.removeSuffix(".example")

        override suspend fun createMeltQuote(request: String, amountSats: Long?, preferredMintURL: String?): MeltQuoteInfo {
            calls += "quote $request $amountSats ${name(preferredMintURL)}"
            return quote(request, amountSats, preferredMintURL)
        }

        override suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?) = MeltPreparationFees(input = 0, swap = 0)

        override suspend fun meltTokens(quoteId: String, mintUrl: String?): MeltPaymentResult {
            calls += "melt $quoteId ${name(mintUrl)}"
            return melt(quoteId)
        }

        override suspend fun syncPendingMeltQuotes() {
            syncs += 1
            if (syncs == 1) error("offline")
        }

        override suspend fun loadTransactions(includeRemoteObservations: Boolean) = Unit

        override suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long {
            calls += "fee $amountSats ${name(mintUrl)}"
            return estimate(amountSats)
        }

        override suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) {
            calls += "pay $customAmountSats ${name(preferredMintURL)}"
            payRequest()
        }

        override suspend fun fetchLiveMintInfo(mintUrl: String): MintInfo? =
            if (mintUrl == Gamma) MintInfo(url = Gamma, name = "Live gamma") else error("offline")

        override suspend fun acquireAndPayCashuPaymentRequest(
            encoded: String,
            amountSats: Long,
            targetMintUrl: String,
        ): CashuRequestAcquireResult {
            payments += "acquire $amountSats $targetMintUrl"
            return acquire()
        }

        override suspend fun finishCashuRequestTopUpAndPay(
            encoded: String,
            amountSats: Long,
            targetMintUrl: String,
            quoteId: String,
        ) {
            payments += "finish $amountSats $targetMintUrl $quoteId"
            finishTopUp()
        }

        override fun watchMintQuote(quoteId: String, confirmationOwner: ReceiveConfirmationOwner?): Flow<WatchedMintQuote> {
            assertNull(confirmationOwner)
            return watch()
        }
    }

    private companion object {
        const val Address = "alice@example.com"
        const val Invoice = "lnbc1u1sendflowtestinvoice"
        const val Gamma = "https://gamma.example"
        const val Delta = "https://delta.example"
    }
}
