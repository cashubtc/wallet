package com.cashu.me.quotes

import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.AmountParts
import com.cashu.me.model.MintQuoteRetryState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnchainDepositStatusTest {
    private val formatter = AmountFormatter(Locale.US)
    private val sats: (Long) -> AmountParts = { formatter.satsParts(it, useBitcoinSymbol = false) }

    private fun resolve(
        paid: Long = 0,
        issued: Long = 0,
        observation: OnchainPaymentObservation? = null,
        retry: MintQuoteRetryState = MintQuoteRetryState.None,
        expired: Boolean = false,
    ) = OnchainDepositStatus.resolve(paid, issued, observation, retry, expired)

    @Test
    fun walksFromWaitingToReceived() {
        assertEquals(OnchainDepositStatus.Waiting, resolve())
        val mempool = OnchainPaymentObservation("tx", 2_317, confirmed = false, confirmations = null)
        assertEquals(OnchainDepositStatus.InMempool(2_317), resolve(observation = mempool))
        val confirmed = OnchainPaymentObservation("tx", 2_317, confirmed = true, confirmations = 3)
        assertEquals(OnchainDepositStatus.Confirming(2_317, 3), resolve(observation = confirmed))
        val countless = OnchainPaymentObservation("tx", 2_317, confirmed = true, confirmations = null)
        assertEquals(OnchainDepositStatus.Confirming(2_317, 1), resolve(observation = countless))
        // The mint's credit outranks the explorer.
        assertEquals(OnchainDepositStatus.Adding(2_317), resolve(paid = 2_317, observation = confirmed))
        assertEquals(OnchainDepositStatus.Received(2_317), resolve(paid = 2_317, issued = 2_317, observation = confirmed))
    }

    @Test
    fun retryStatesAndASecondDepositShowTheOutstandingDelta() {
        assertEquals(
            OnchainDepositStatus.Retrying(500, needsAttention = false),
            resolve(paid = 500, retry = MintQuoteRetryState.RetryScheduled),
        )
        assertTrue(resolve(paid = 500, retry = MintQuoteRetryState.NeedsAttention).needsAttention)
        assertFalse(resolve(paid = 500).needsAttention)
        assertEquals(OnchainDepositStatus.Adding(1_000), resolve(paid = 3_000, issued = 2_000))
    }

    @Test
    fun aLateDepositBeatsExpiry() {
        assertEquals(OnchainDepositStatus.Expired, resolve(expired = true))
        val late = OnchainPaymentObservation("tx", 21, confirmed = false, confirmations = null)
        assertEquals(OnchainDepositStatus.InMempool(21), resolve(observation = late, expired = true))
    }

    @Test
    fun sheetValuesCarryTheAmountAndHistoryTextNeverDoes() {
        assertEquals("Waiting for deposit", OnchainDepositStatus.Waiting.sheetValue(sats).text)
        assertEquals("Expired", OnchainDepositStatus.Expired.sheetValue(sats).text)
        assertEquals("2,317 sat, in mempool", OnchainDepositStatus.InMempool(2_317).sheetValue(sats).text)
        assertEquals("2,317 sat, 1 confirmation", OnchainDepositStatus.Confirming(2_317, 1).sheetValue(sats).text)
        assertEquals("2,317 sat, 2 confirmations", OnchainDepositStatus.Confirming(2_317, 2).sheetValue(sats).text)
        assertEquals("Adding 2,317 sat to wallet…", OnchainDepositStatus.Adding(2_317).sheetValue(sats).text)
        assertEquals("2,317 sat, retrying", OnchainDepositStatus.Retrying(2_317, false).sheetValue(sats).text)
        val attention = OnchainDepositStatus.Retrying(2_317, true).sheetValue(sats)
        assertEquals("2,317 sat, not added yet", attention.text)
        // The reassurance the screen leaves to the retry glyph is spoken.
        assertEquals("2,317 sat, not added to your wallet yet. It's safe and we'll keep trying.", attention.spoken)

        val symbol = OnchainDepositStatus.InMempool(2_317).sheetValue { formatter.satsParts(it, useBitcoinSymbol = true) }
        assertEquals("₿2,317, in mempool", symbol.text)
        // TalkBack never reads a bare ₿.
        assertEquals("2,317 sats, in mempool", symbol.spoken)

    }

    @Test
    fun historyRowsSayPendingUntilTheEcashIsInTheWallet() {
        assertEquals("Waiting for deposit", OnchainDepositStatus.Waiting.historyText)
        assertEquals("Pending", OnchainDepositStatus.InMempool(2_317).historyText)
        assertEquals("Pending", OnchainDepositStatus.Confirming(2_317, 1).historyText)
        assertEquals("Pending", OnchainDepositStatus.Adding(2_317).historyText)
        assertEquals("Pending", OnchainDepositStatus.Retrying(2_317, false).historyText)
        assertEquals("Couldn’t add it yet", OnchainDepositStatus.Retrying(2_317, true).historyText)
        assertNull(OnchainDepositStatus.Expired.historyText)
        assertNull(OnchainDepositStatus.Received(2_317).historyText)
    }

    @Test
    fun progressLineAndSpinnerFollowTheStage() {
        assertNull(OnchainDepositStatus.Waiting.progressLine)
        assertNull(OnchainDepositStatus.Expired.progressLine)
        assertEquals("Pending", OnchainDepositStatus.InMempool(1).progressLine)
        assertEquals("Pending", OnchainDepositStatus.Confirming(1, 2).progressLine)
        assertEquals("Adding to wallet…", OnchainDepositStatus.Adding(1).progressLine)
        assertEquals("Retrying", OnchainDepositStatus.Retrying(1, false).progressLine)
        assertEquals("Couldn’t add it yet", OnchainDepositStatus.Retrying(1, true).progressLine)
        assertEquals("Received", OnchainDepositStatus.Received(1).progressLine)

        assertTrue(OnchainDepositStatus.InMempool(1).showsProgress)
        assertTrue(OnchainDepositStatus.Confirming(1, 1).showsProgress)
        assertTrue(OnchainDepositStatus.Adding(1).showsProgress)
        assertTrue(OnchainDepositStatus.Retrying(1, false).showsProgress)
        // Once it needs the person, it stops spinning.
        assertFalse(OnchainDepositStatus.Retrying(1, true).showsProgress)
        assertFalse(OnchainDepositStatus.Received(1).showsProgress)

        assertFalse(OnchainDepositStatus.Waiting.isSeen)
        assertFalse(OnchainDepositStatus.Expired.isSeen)
        assertTrue(OnchainDepositStatus.InMempool(1).isSeen)
        assertTrue(OnchainDepositStatus.Received(1).isSeen)
    }

    @Test
    fun confirmationLineCountsAgainstWhatTheMintAsksFor() {
        assertEquals("0 of 3 confirmations", OnchainDepositStatus.InMempool(1).confirmationLine(3))
        assertEquals("1 of 3 confirmations", OnchainDepositStatus.Confirming(1, 1).confirmationLine(3))
        // A count past the requirement while the mint catches up stays at the requirement.
        assertEquals("3 of 3 confirmations", OnchainDepositStatus.Confirming(1, 5).confirmationLine(3))
        assertEquals("1 of 1 confirmation", OnchainDepositStatus.Confirming(1, 1).confirmationLine(1))
        assertEquals("0 of 1 confirmation", OnchainDepositStatus.InMempool(1).confirmationLine(1))
        // A mint that does not say keeps the plain count, and nothing in the mempool.
        assertNull(OnchainDepositStatus.InMempool(1).confirmationLine(null))
        assertEquals("1 confirmation", OnchainDepositStatus.Confirming(1, 1).confirmationLine(null))
        assertEquals("2 confirmations", OnchainDepositStatus.Confirming(1, 2).confirmationLine(null))
        assertNull(OnchainDepositStatus.Adding(1).confirmationLine(3))
        assertNull(OnchainDepositStatus.Waiting.confirmationLine(3))
    }
}
