package com.cashu.me.ui.mints

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.mints.MintTransferEntry
import com.cashu.me.mints.MintTransferRoute.Slot
import com.cashu.me.model.MeltProofSelection
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintTransferException
import com.cashu.me.model.MintTransferOutcome
import com.cashu.me.model.MintTransferPlan
import com.cashu.me.model.MintTransferStage
import com.cashu.me.ui.RecordingHaptics
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.mints.MintTransferFlow.Step
import com.cashu.me.wallet.MintTransferFlowWallet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A transfer driven without its screen: what is quoted, what is paid, and what a late answer may touch. */
class MintTransferFlowTest {
    private val alpha = MintInfo(url = "https://alpha.example", name = "Alpha", balance = 1_000)
    private val beta = MintInfo(url = "https://beta.example", name = "Beta", balance = 10)
    private val gamma = MintInfo(url = "https://gamma.example", name = "Gamma", balance = 500)

    // The screen's scope: closing the screen cancels it.
    private val screen = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val wallet = FakeWallet()
    private val haptics = RecordingHaptics()
    private var mints = listOf(alpha, beta, gamma)

    private fun flow(display: AmountDisplayContext = AmountDisplayContext()) = MintTransferFlow(
        wallet = wallet,
        scope = screen,
        mints = { mints },
        display = display,
        formatSats = { "$it sat" },
        tapHaptics = haptics,
        haptics = haptics::perform,
    ).apply { openRoute(activeMintUrl = beta.url, openedFromMintUrl = alpha.url) }

    @After
    fun closeScreen() = screen.cancel()

    // Review

    @Test
    fun reviewQuotesTheTypedAmountAndTransferPaysThatQuote() {
        val flow = flow()
        assertFalse("Nothing is typed", flow.review())

        flow.type("100")
        assertTrue(flow.review())
        assertEquals(Step.Review, flow.step)
        val plan = flow.plan!!
        assertEquals(listOf("prepare alpha>beta 100"), wallet.calls)

        flow.transfer()
        assertEquals(Step.Done(MintTransferOutcome.Completed(100, 1)), flow.step)
        assertEquals(listOf(plan), wallet.executed)
        assertTrue(wallet.discarded.isEmpty())
    }

    @Test
    fun aQuoteThatArrivesAfterBackIsForgotten() {
        val late = CompletableDeferred<MintTransferPlan>()
        wallet.prepare = { withContext(NonCancellable) { late.await() } }
        val flow = flow()
        flow.type("100")
        flow.review()

        flow.backToEntry()
        val quoted = plan("late", 100)
        late.complete(quoted)

        assertEquals(Step.Entry, flow.step)
        assertNull(flow.plan)
        assertEquals(listOf(quoted), wallet.discarded)
    }

    @Test
    fun aQuoteThatArrivesDuringTheNextReviewIsNotShownThere() {
        val late = CompletableDeferred<MintTransferPlan>()
        val next = CompletableDeferred<MintTransferPlan>()
        wallet.prepare = { amount -> if (amount == 100L) late.await() else next.await() }
        val flow = flow()
        flow.type("100")
        flow.review()
        flow.backToEntry()
        flow.type("200")
        flow.review()

        late.complete(plan("late", 100))
        assertNull(flow.plan)

        val wanted = plan("wanted", 200)
        next.complete(wanted)
        assertEquals(wanted, flow.plan)
    }

    @Test
    fun aShortfallSaysWhatTheMintHoldsAndAsksForASmallerAmount() {
        wallet.prepare = { throw MintTransferException.InsufficientBalance(required = 1_020, available = 1_000) }
        val flow = flow()
        flow.type("999")
        flow.review()

        val failure = flow.reviewFailure!!
        assertEquals("Not enough balance.", failure.message)
        assertEquals("This mint holds 1000 sat; the transfer reserves up to 1020 sat.", failure.detail)
        assertTrue(failure.isShortfall)
    }

    @Test
    fun retryQuoteAsksAgainForTheSameAmount() {
        wallet.prepare = { error("offline") }
        val flow = flow()
        flow.type("100")
        flow.review()
        assertFalse(flow.reviewFailure!!.isShortfall)

        wallet.prepare = { plan("second", it) }
        flow.retryQuote()

        assertNull(flow.reviewFailure)
        assertEquals("second", flow.plan?.id)
        assertEquals(listOf("prepare alpha>beta 100", "prepare alpha>beta 100"), wallet.calls)
    }

    @Test
    fun lapsedQuotesAreReplacedAndNeverPaid() {
        val lapsed = plan("lapsed", 100, expiresAt = 1)
        wallet.prepare = { lapsed }
        val flow = flow()
        flow.type("100")
        flow.review()

        val replacement = CompletableDeferred<MintTransferPlan>()
        wallet.prepare = { replacement.await() }
        flow.transfer()

        // The review holds still with its fee pending, and says so when it lands.
        assertEquals(Step.Review, flow.step)
        assertEquals(lapsed, flow.lapsedPlan)
        assertEquals(listOf(lapsed), wallet.discarded)
        flow.transfer()
        assertTrue("There is no quote to pay yet", wallet.executed.isEmpty())

        val fresh = plan("fresh", 100)
        replacement.complete(fresh)
        assertNull(flow.lapsedPlan)
        assertTrue(flow.requoted)
        assertEquals(listOf(WalletHaptic.Warning), haptics.outcomes)

        flow.transfer()
        assertEquals(listOf(fresh), wallet.executed)
    }

    // Max

    @Test
    fun aMaxQuoteIsReusedByReviewAndDroppedByAKeystroke() {
        val flow = flow()
        flow.useMax()
        val max = flow.maxPlan!!
        assertEquals("990", flow.amount.raw)
        assertEquals(990L, flow.amountSats)

        flow.review()
        assertEquals(max, flow.plan)
        flow.backToEntry()
        assertEquals("Continue stays instant", max, flow.maxPlan)
        assertTrue(wallet.discarded.isEmpty())

        flow.type("99")
        assertNull(flow.maxPlan)
        assertEquals(listOf(max), wallet.discarded)
        assertEquals(listOf("max alpha>beta"), wallet.calls)
    }

    @Test
    fun aMaxAmountIsTheQuotesWhileFiatIsTyped() {
        val display = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 50_000.0)
        val flow = flow(display)
        wallet.prepareMax = { plan("max", 991, mode = MintTransferPlan.Mode.Max) }
        flow.useMax()
        assertEquals("0.50", flow.amount.raw)
        assertEquals(991L, flow.amountSats)

        flow.displayChanged(display.copy(preferredPrimary = AmountDisplayPrimary.Sats))
        assertEquals("991", flow.amount.raw)
    }

    @Test
    fun aMaxThatLandsAfterTheMintsChangedIsForgotten() {
        val late = CompletableDeferred<MintTransferPlan>()
        wallet.prepareMax = { withContext(NonCancellable) { late.await() } }
        val flow = flow()
        flow.useMax()
        assertTrue(flow.isFindingMax)

        flow.choose(gamma.url, Slot.Destination)
        assertFalse("The new pair has asked for nothing", flow.isFindingMax)

        val quoted = plan("late", 990, mode = MintTransferPlan.Mode.Max)
        late.complete(quoted)
        assertNull(flow.maxPlan)
        assertEquals("", flow.amount.raw)
        assertEquals(listOf(quoted), wallet.discarded)
    }

    @Test
    fun aSupersededMaxDoesNotStopTheSpinnerOfTheNext() {
        val first = CompletableDeferred<MintTransferPlan>()
        wallet.prepareMax = { withContext(NonCancellable) { first.await() } }
        val flow = flow()
        flow.useMax()
        flow.choose(gamma.url, Slot.Destination)
        wallet.prepareMax = { CompletableDeferred<MintTransferPlan>().await() }
        flow.useMax()

        first.complete(plan("late", 990))

        assertTrue(flow.isFindingMax)
        flow.useMax()
        assertEquals("One search at a time", listOf("max alpha>beta", "max alpha>gamma"), wallet.calls)
    }

    @Test
    fun changingTheMintsKeepsATypedAmountButNotAMaximum() {
        val flow = flow()
        flow.type("100")
        flow.swap()
        assertEquals("100", flow.amount.raw)
        assertEquals(beta, flow.sourceMint)
        assertEquals(MintTransferEntry.OverBalance, flow.entryState)

        flow.swap()
        flow.useMax()
        flow.swap()
        assertEquals("", flow.amount.raw)
        assertEquals(1, wallet.discarded.size)
    }

    @Test
    fun aMintTooSmallToPayTheFeeSaysSoUntilItsBalanceChanges() {
        wallet.prepareMax = { throw MintTransferException.NothingToTransfer() }
        val flow = flow()
        flow.useMax()

        assertEquals("too little to cover the fee", flow.sourceProblem)
        assertEquals(listOf(WalletHaptic.Warning), haptics.outcomes)
        assertNull(flow.entryNotice)

        mints = listOf(alpha.copy(balance = 5_000), beta, gamma)
        assertNull(flow.sourceProblem)
    }

    @Test
    fun aFailedMaxIsSaidUnderTheAmountUntilTheNextKeystroke() {
        wallet.prepareMax = { error("offline") }
        val flow = flow()
        flow.useMax()
        assertFalse(flow.isFindingMax)
        assertEquals("Couldn't reach the mint.", flow.entryNotice?.text)
        assertEquals("Couldn't reach the mint. Check your connection and try again.", flow.entryNotice?.spoken)

        flow.type("1")
        assertNull(flow.entryNotice)
    }

    @Test
    fun theWholeBalanceTypedByHandAsksForMax() {
        val flow = flow()
        flow.type("1000")
        assertTrue(flow.isWholeBalance)
        flow.type("999")
        assertFalse(flow.isWholeBalance)
    }

    // Transfer

    @Test
    fun aSecondTapDoesNotTransferTwice() {
        val payment = CompletableDeferred<MintTransferOutcome>()
        wallet.execute = { payment.await() }
        val flow = flow()
        flow.type("100")
        flow.review()

        flow.transfer()
        flow.transfer()

        assertEquals(Step.Transferring, flow.step)
        assertEquals(1, wallet.executed.size)
        payment.complete(MintTransferOutcome.Settling(MintTransferOutcome.Leg.Issuance))
        assertEquals(Step.Done(MintTransferOutcome.Settling(MintTransferOutcome.Leg.Issuance)), flow.step)
        flow.transfer()
        assertEquals(1, wallet.executed.size)
    }

    @Test
    fun theLegTheTransferReachedIsShown() {
        val payment = CompletableDeferred<MintTransferOutcome>()
        wallet.execute = { onStage ->
            onStage(MintTransferStage.Issuing)
            payment.await()
        }
        val flow = flow()
        flow.type("100")
        flow.review()
        assertNull(flow.stage)
        flow.transfer()
        assertEquals(MintTransferStage.Issuing, flow.stage)
    }

    @Test
    fun retryingATypedTransferQuotesItsAmountAgain() {
        wallet.execute = { throw MintTransferException.PaymentReturned() }
        val flow = flow()
        flow.type("100")
        flow.review()
        val failed = flow.plan
        flow.transfer()
        assertTrue(flow.step is Step.Failed)

        wallet.prepare = { plan("second", it) }
        wallet.execute = { MintTransferOutcome.Completed(100, 0) }
        flow.retryTransfer()
        assertEquals(Step.Review, flow.step)
        assertEquals("The failed plan is never sent again", "second", flow.plan?.id)
        flow.transfer()
        assertEquals(listOf(failed, flow.plan), wallet.executed)
    }

    @Test
    fun retryingAMaximumStartsOverAtTheAmount() {
        wallet.execute = { throw MintTransferException.PaymentReturned() }
        val flow = flow()
        flow.useMax()
        flow.review()
        flow.transfer()
        assertNull("The plan is spent whatever happens next", flow.maxPlan)

        flow.retryTransfer()
        assertEquals(Step.Entry, flow.step)
        assertEquals("", flow.amount.raw)
        assertEquals(listOf("max alpha>beta"), wallet.calls)
    }

    // Leaving

    @Test
    fun leavingForgetsEveryQuoteOnce() {
        val flow = flow()
        flow.useMax()
        flow.review()
        val held = flow.maxPlan!!
        flow.abandonQuotes()
        assertEquals(listOf(held), wallet.discarded)
    }

    @Test
    fun leavingMidTransferStopsTheWaitAndReportsNothing() {
        wallet.execute = { CompletableDeferred<MintTransferOutcome>().await() }
        val flow = flow()
        flow.type("100")
        flow.review()
        flow.transfer()

        screen.cancel()

        assertEquals(Step.Transferring, flow.step)
    }

    @Test
    fun tapsAnswerWithTheSameHapticsAsBefore() {
        val flow = flow()
        flow.type("100")
        flow.review()
        flow.backToEntry()
        flow.swap()
        flow.swap()
        flow.useMax()
        assertEquals(
            listOf(
                HapticFeedbackType.ContextClick,
                HapticFeedbackType.SegmentTick,
                HapticFeedbackType.SegmentTick,
                HapticFeedbackType.SegmentTick,
                HapticFeedbackType.ContextClick,
            ),
            haptics.taps,
        )
    }

    private fun plan(
        id: String,
        amount: Long,
        mode: MintTransferPlan.Mode = MintTransferPlan.Mode.Exact,
        expiresAt: Long? = null,
    ) = MintTransferPlan(
        id = id,
        mode = mode,
        sourceMintUrl = alpha.url,
        destinationMintUrl = beta.url,
        mintQuoteId = "mint-$id",
        meltQuoteId = "melt-$id",
        amount = amount,
        feeReserve = 5,
        inputFee = 0,
        selection = MeltProofSelection.Automatic,
        expiresAtEpochSeconds = expiresAt,
    )

    private inner class FakeWallet : MintTransferFlowWallet {
        val calls = mutableListOf<String>()
        val executed = mutableListOf<MintTransferPlan?>()
        val discarded = mutableListOf<MintTransferPlan>()

        var prepare: suspend (Long) -> MintTransferPlan = { plan("exact", it) }
        var prepareMax: suspend () -> MintTransferPlan = { plan("max", 990, mode = MintTransferPlan.Mode.Max) }
        var execute: suspend ((MintTransferStage) -> Unit) -> MintTransferOutcome = {
            MintTransferOutcome.Completed(100, 1)
        }

        private fun name(url: String) = url.removePrefix("https://").removeSuffix(".example")

        override suspend fun prepareMintTransfer(
            sourceMintUrl: String,
            destinationMintUrl: String,
            amount: Long,
        ): MintTransferPlan {
            calls += "prepare ${name(sourceMintUrl)}>${name(destinationMintUrl)} $amount"
            return prepare(amount)
        }

        override suspend fun prepareMaxMintTransfer(sourceMintUrl: String, destinationMintUrl: String): MintTransferPlan {
            calls += "max ${name(sourceMintUrl)}>${name(destinationMintUrl)}"
            return prepareMax()
        }

        override suspend fun executeMintTransfer(
            plan: MintTransferPlan,
            onStage: (MintTransferStage) -> Unit,
        ): MintTransferOutcome {
            executed += plan
            return execute(onStage)
        }

        override fun discardMintTransferPlan(plan: MintTransferPlan) {
            discarded += plan
        }
    }
}
