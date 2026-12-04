package com.cashu.me.ui.receive

import com.cashu.me.Core.TimeLock
import com.cashu.me.Models.TokenInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The receive review of time-locked ecash (iOS ReceiveTokenDetailView parity). */
class ReceiveTimeLockReviewTest {
    @Test
    fun lockRunOutIsClaimableThoughLockedToAKeyNobodyHolds() {
        val review = review(timeLock = TimeLock.Open)
        assertTrue(review.canClaim)
    }

    @Test
    fun stillLockedCanOnlyBeKept() {
        val review = review(timeLock = TimeLock.Until(UnlocksAt))
        assertFalse(review.canClaim)
    }

    @Test
    fun notTimeLockedKeepsTheUsualKeyRule() {
        assertFalse(review(timeLock = TimeLock.None).canClaim)
    }

    @Test
    fun keptTokenCarriesItsUnlockMoment() {
        val kept = pendingReceiveTokenFrom(review(timeLock = TimeLock.Until(UnlocksAt)))
        assertEquals(UnlocksAt, kept.unlocksAtEpochMillis)
        assertEquals("Slot Money win", kept.memo)
        assertEquals("eur", kept.unit)
    }

    @Test
    fun receiveLaterOfOrdinaryEcashHasNoUnlockMoment() {
        assertNull(pendingReceiveTokenFrom(review(timeLock = TimeLock.Open)).unlocksAtEpochMillis)
        assertNull(pendingReceiveTokenFrom(review(timeLock = TimeLock.None)).unlocksAtEpochMillis)
    }

    private fun review(timeLock: TimeLock) = TokenReview(
        token = "cashuBtimelocked",
        info = TokenInfo(
            amount = 1_000,
            mint = "https://mint.example.com",
            unit = "eur",
            memo = "Slot Money win",
            proofCount = 2,
        ),
        fee = 0,
        // Locked to a key nobody holds: unclaimable by the usual P2PK rule.
        p2pkLock = P2PKLockState.Locked(targets = listOf(Nobody), claimable = false),
        timeLock = timeLock,
    )

    private companion object {
        const val Nobody = "02f0f27f710c79ade73873120146fe0b4c9a32dd34895f6571905470d59246c730"
        const val UnlocksAt = 1_800_259_320_000L
    }
}
