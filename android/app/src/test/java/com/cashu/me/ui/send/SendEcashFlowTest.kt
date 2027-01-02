package com.cashu.me.ui.send

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.model.MintInfo
import com.cashu.me.model.SendTokenResult
import com.cashu.me.ui.RecordingHaptics
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.send.SendEcashFlow.Step
import com.cashu.me.wallet.PendingSendRecovery
import com.cashu.me.wallet.PendingTokenClaimCheckResult
import com.cashu.me.wallet.SendEcashFlowWallet
import com.cashu.me.wallet.WalletState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sending ecash driven without its screen: what is sent, what a late answer may touch, and the claim. */
@OptIn(ExperimentalCoroutinesApi::class)
class SendEcashFlowTest {
    private val alpha = MintInfo(url = "https://alpha.example", name = "Alpha", balance = 1_000, units = listOf("sat", "usd"))
    private val beta = MintInfo(url = "https://beta.example", name = "Beta", balance = 50)
    private val key = "02" + "a".repeat(64)

    // The screen's scope: closing the screen cancels it.
    private val screen = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val wallet = FakeWallet()
    private val haptics = RecordingHaptics()
    private val announced = mutableListOf<String>()
    private var state = WalletState(mints = listOf(alpha, beta), activeMint = alpha)

    private fun flow(draft: SendEcashDraft? = null) = SendEcashFlow(
        wallet = wallet,
        scope = screen,
        walletState = { state },
        display = AmountDisplayContext(),
        draft = draft,
        haptics = haptics::perform,
        announce = { announced += it },
    )

    private fun generated(token: String = "token-1", amount: Long = 21) =
        Step.Generated(SentEcash(token, 0, alpha.url, "sat", amount))

    @After
    fun closeScreen() = screen.cancel()

    // Send

    @Test
    fun sendingCreatesTheEnteredAmountAndTheReceiptKeepsIt() {
        val flow = flow()
        flow.type("21")
        flow.send()

        assertEquals(listOf("21 sat alpha null"), wallet.sent)
        assertEquals(generated(), flow.step)
        assertEquals("The entry starts over; the receipt does not", "", flow.amount.raw)
        assertFalse(flow.isSending)
    }

    @Test
    fun aSecondTapDoesNotSendTwice() {
        val pending = CompletableDeferred<SendTokenResult>()
        wallet.send = { pending.await() }
        val flow = flow()
        flow.type("21")
        flow.send()
        flow.send()
        assertTrue(flow.isSending)
        assertEquals(1, wallet.sent.size)
        pending.complete(SendTokenResult("token-1", 0))
        assertEquals(generated(), flow.step)
    }

    @Test
    fun aSendThatEndsLateDoesNotTouchTheOneAfterIt() {
        val late = CompletableDeferred<SendTokenResult>()
        val latest = CompletableDeferred<SendTokenResult>()
        wallet.send = { late.await() }
        val flow = flow()
        flow.type("21")
        flow.send()
        flow.recoveryIsWorking(false)
        wallet.send = { latest.await() }
        flow.type("22")
        flow.send()

        late.complete(SendTokenResult("late", 0))
        assertEquals(Step.Input, flow.step)
        assertEquals("22", flow.amount.raw)
        assertTrue(flow.isSending)

        latest.complete(SendTokenResult("latest", 0))
        assertEquals(generated("latest", 22), flow.step)
        assertFalse(flow.isSending)
    }

    @Test
    fun whatCannotBeSentIsSaidUnderTheAmount() {
        val flow = flow()
        flow.send()
        assertEquals("Enter an amount.", flow.inputError)
        flow.type("1")
        assertNull(flow.inputError)

        state = WalletState()
        flow.send()
        assertEquals("Add a mint first.", flow.inputError)
        assertTrue(wallet.sent.isEmpty())
    }

    @Test
    fun aFailureReturnsToTheEnteredAmount() {
        wallet.send = { error("offline") }
        val flow = flow()
        flow.type("21")
        flow.send()

        val failure = (flow.step as Step.Failed).failure
        assertEquals("Couldn't reach the mint. Check your connection and try again.", failure.message)
        assertNull(failure.recovery)
        assertFalse(flow.isSending)

        flow.returnToInput()
        assertEquals(Step.Input, flow.step)
        assertEquals("21", flow.amount.raw)
    }

    @Test
    fun aBalanceThatCoversTheAmountButNotTheSwapFeeSuggestsMax() {
        wallet.send = { error("insufficient funds") }
        val flow = flow()
        flow.type("1000")
        flow.send()
        assertEquals(
            "Not enough balance to cover the mint fee. Try Send Max.",
            (flow.step as Step.Failed).failure.message,
        )

        flow.returnToInput()
        flow.type("1001")
        flow.send()
        assertFalse("Try Send Max" in (flow.step as Step.Failed).failure.message)
    }

    @Test
    fun ecashStillOutKeepsItsRecovery() {
        val recovery = PendingSendRecovery(alpha.url, "sat", preventedNewSend = true)
        wallet.send = { throw recovery }
        val flow = flow()
        flow.type("21")
        flow.send()
        assertEquals(recovery, (flow.step as Step.Failed).failure.recovery)

        flow.recoveryIsWorking(true)
        assertTrue("The sheet stays while ecash is reclaimed", flow.isSending)
        flow.recoveryIsWorking(false)
        flow.returnToInput()
        assertEquals("21", flow.amount.raw)
    }

    @Test
    fun leavingMidSendReportsNothing() {
        wallet.send = { CompletableDeferred<SendTokenResult>().await() }
        val flow = flow()
        flow.type("21")
        flow.send()
        screen.cancel()
        assertEquals(Step.Input, flow.step)
    }

    // Mint and unit

    @Test
    fun aWalletWithOnlyDollarsOpensOnDollars() = runTest {
        state = WalletState(
            mints = listOf(alpha.copy(balance = 0)),
            activeMint = alpha.copy(balance = 0),
            balancesByUnit = mapOf("usd" to 500L),
        )
        wallet.balances["usd"] = CompletableDeferred(500L)
        val flow = flow()
        assertEquals("usd", flow.unit)
        assertEquals("usd", flow.amount.unit)
        assertTrue(flow.isBalanceLoading)
        flow.loadUnitBalance()
        assertEquals(500L, flow.balance)

        flow.useMax()
        flow.send()
        assertEquals(listOf("500 usd alpha null"), wallet.sent)
    }

    @Test
    fun theBalanceOfAUnitLeftBehindDoesNotLand() = runTest {
        val dollars = CompletableDeferred<Long?>()
        wallet.balances["usd"] = dollars
        val flow = flow()
        flow.selectUnit("usd")
        val load = launch { flow.loadUnitBalance() }
        runCurrent()

        // The screen's effect is keyed on the mint and unit, so it is replaced.
        flow.selectUnit("sat")
        load.cancel()
        flow.loadUnitBalance()
        dollars.complete(500L)
        runCurrent()

        assertEquals(1_000L, flow.balance)
        flow.selectUnit("usd")
        assertTrue(flow.isBalanceLoading)
    }

    @Test
    fun anotherMintOrUnitStartsTheAmountOver() {
        val flow = flow()
        flow.type("21")
        flow.selectUnit("sat")
        assertEquals("The same unit keeps the amount", "21", flow.amount.raw)

        flow.selectUnit("usd")
        assertEquals("", flow.amount.raw)

        flow.selectMint(beta)
        assertEquals(beta, flow.mint)
        assertEquals("sat", flow.unit)
        assertEquals(50L, flow.balance)
    }

    // Lock

    @Test
    fun aKeyLocksTheTokenAndAnythingElseIsRefused() {
        val flow = flow()
        flow.lockTo("npub1nonsense")
        assertEquals(LockEcashCopy.InvalidRecipientKey, flow.inputError)
        assertNull(flow.lockKey)

        flow.lockTo("a".repeat(64))
        assertEquals("Bare keys get their prefix", key, flow.lockKey)
        assertNull(flow.inputError)
        assertEquals(listOf(WalletHaptic.Error, WalletHaptic.Success), haptics.outcomes)

        flow.type("21")
        flow.send()
        assertEquals(listOf("21 sat alpha $key"), wallet.sent)
    }

    @Test
    fun aLockWithoutAKeySendsNothing() {
        val flow = flow(SendEcashDraft(flow().amount.withRaw("21"), alpha.url, "sat", p2pkOn = true, p2pkInput = "junk"))
        assertFalse(flow.isLockReady)
        flow.send()
        assertEquals(LockEcashCopy.InvalidRecipientKey, flow.inputError)
        assertTrue(wallet.sent.isEmpty())

        flow.removeLock()
        flow.send()
        assertEquals(1, wallet.sent.size)
    }

    @Test
    fun theEntrySurvivesTheKeyScanner() {
        val before = flow()
        before.selectMint(beta)
        before.type("21")
        before.lockTo(key)

        val after = flow(before.draft())
        assertEquals("21", after.amount.raw)
        assertEquals(beta, after.mint)
        assertEquals(key, after.lockKey)
    }

    // Claim

    @Test
    fun theWatchBacksOffFromFiveToFifteenSecondsUntilTheClaim() = runTest {
        val flow = flow()
        flow.type("21")
        flow.send()
        val checkedAt = mutableListOf<Long>()
        wallet.claimed = {
            checkedAt += currentTime / 1_000
            if (checkedAt.size == 2) error("offline")
            checkedAt.size == 13
        }
        flow.watchClaim(polls = true)

        assertEquals(listOf(5L, 11, 18, 26, 35, 45, 56, 68, 81, 95, 110, 125, 140), checkedAt)
        assertEquals(Step.Claimed(generated().sent), flow.step)
        assertFalse(flow.isCheckingClaim)
    }

    @Test
    fun turningTheWatchOffTakesTheSpinnerAway() = runTest {
        val flow = flow()
        flow.type("21")
        flow.send()
        val watch = launch { flow.watchClaim(polls = true) }
        runCurrent()
        assertTrue(flow.isCheckingClaim)

        watch.cancel()
        flow.watchClaim(polls = false)
        assertFalse(flow.isCheckingClaim)
        advanceTimeBy(60_000)
        assertEquals("Nothing asks any more", 0, wallet.claimChecks)
        assertEquals(generated(), flow.step)
    }

    @Test
    fun checkStatusSaysAnUnchangedAnswerAgain() {
        val flow = flow()
        flow.type("21")
        flow.send()

        flow.checkClaimNow()
        assertEquals(PendingTokenClaimCheckResult.NotClaimed, flow.claimCheckResult)
        assertFalse(flow.isCheckingClaim)
        assertTrue("The new notice speaks for itself", announced.isEmpty())

        flow.checkClaimNow()
        assertEquals(listOf("Status checked. This token has not been claimed yet."), announced)

        wallet.claimed = { true }
        flow.checkClaimNow()
        assertEquals(Step.Claimed(generated().sent), flow.step)
    }

    @Test
    fun aLateNotYetDoesNotTakeTheReceiptBack() = runTest {
        val flow = flow()
        flow.type("21")
        flow.send()
        val late = CompletableDeferred<Boolean>()
        wallet.claimed = { late.await() }
        flow.checkClaimNow()

        wallet.claimed = { true }
        flow.watchClaim(polls = true)
        late.complete(false)

        assertEquals(Step.Claimed(generated().sent), flow.step)
    }

    private class FakeWallet : SendEcashFlowWallet {
        val sent = mutableListOf<String>()
        var claimChecks = 0
        val balances = mutableMapOf<String, CompletableDeferred<Long?>>()
        var send: suspend () -> SendTokenResult = { SendTokenResult("token-1", 0) }
        var claimed: suspend () -> Boolean = { false }

        override suspend fun unitBalance(mintUrl: String, unit: String): Long? = balances[unit]?.await()

        override suspend fun sendTokens(
            amount: Long,
            memo: String?,
            p2pkPubkey: String?,
            mintUrl: String?,
            unit: String,
        ): SendTokenResult {
            assertNull(memo)
            sent += "$amount $unit ${mintUrl?.removePrefix("https://")?.removeSuffix(".example")} $p2pkPubkey"
            return send()
        }

        override suspend fun checkSentTokenClaim(token: String, mintUrl: String, unit: String): Boolean {
            claimChecks += 1
            return claimed()
        }
    }
}
