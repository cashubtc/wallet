package com.cashu.me.Core

import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenHistoryTransactionsTest {
    @Test
    fun mapsPendingReceiveTokensToIncomingPendingRows() {
        val rows = pendingReceiveTokenTransactions(
            listOf(
                PendingReceiveToken(
                    tokenId = "receive",
                    token = "cashu-receive",
                    amount = 21,
                    dateEpochMillis = 200,
                    mintUrl = MintUrl,
                    unit = "eur",
                    memo = "Coffee from Alice",
                ),
            ),
        )

        val row = rows.single()
        assertEquals("receive", row.id)
        assertEquals(TransactionType.Incoming, row.type)
        assertEquals(TransactionKind.Ecash, row.kind)
        assertEquals(TransactionStatus.Pending, row.status)
        assertEquals("Not claimed yet", row.statusNote)
        assertEquals("cashu-receive", row.token)
        assertEquals(0L, row.fee)
        assertEquals("eur", row.unit)
        assertEquals("Coffee from Alice", row.memo)
        assertTrue(row.isPendingReceiveToken)
    }

    @Test
    fun pendingReceiveRowsKeepCashuRequestAttribution() {
        val rows = pendingReceiveTokenTransactions(
            listOf(
                PendingReceiveToken(
                    tokenId = "receive",
                    token = "cashu-receive",
                    amount = 21,
                    dateEpochMillis = 200,
                    mintUrl = MintUrl,
                    cashuRequestId = "request-1",
                ),
            ),
        )

        assertEquals("request-1", rows.single().cashuRequestId)
    }

    @Test
    fun pendingReceiveRowsCarryNoSagaId() {
        val rows = pendingReceiveTokenTransactions(
            listOf(
                PendingReceiveToken(
                    tokenId = "receive",
                    token = "cashu-receive",
                    amount = 21,
                    dateEpochMillis = 200,
                    mintUrl = MintUrl,
                ),
            ),
        )

        assertNull(rows.single().sagaId)
    }

    @Test
    fun timeLockedEcashStillLockedSaysWhenItArrives() {
        val now = 1_800_000_000_000L
        val rows = pendingReceiveTokenTransactions(
            listOf(
                PendingReceiveToken(
                    tokenId = "locked",
                    token = "cashu-locked",
                    amount = 1_000,
                    dateEpochMillis = now - 60_000,
                    mintUrl = MintUrl,
                    unit = "eur",
                    unlocksAtEpochMillis = now + 3 * 86_400_000,
                ),
                PendingReceiveToken(
                    tokenId = "unlocked",
                    token = "cashu-unlocked",
                    amount = 1_000,
                    dateEpochMillis = now - 4 * 86_400_000,
                    mintUrl = MintUrl,
                    unit = "eur",
                    unlocksAtEpochMillis = now - 1,
                ),
            ),
            nowEpochMillis = now,
            arrivalText = { if (it == now + 3 * 86_400_000) "Tuesday 8 December" else "unexpected" },
        )

        assertEquals("Available Tuesday 8 December", rows[0].statusNote)
        // Unlocked but not claimed yet (its claim failed, or awaits consent).
        assertEquals("Not claimed yet", rows[1].statusNote)
        assertTrue(rows.all { it.isPendingReceiveToken })
        // Still locked: an hourglass row that says when, instead of when it came.
        assertEquals(now + 3 * 86_400_000, rows[0].unlocksAtEpochMillis)
        assertEquals("Available Tuesday 8 December", TransactionDisplay.rowSubtitle(rows[0], "1 min ago"))
        assertEquals(null, rows[1].unlocksAtEpochMillis)
        assertEquals("4 days ago", TransactionDisplay.rowSubtitle(rows[1], "4 days ago"))
    }

    private companion object {
        const val MintUrl = "https://mint.example.com"
    }

    @Test
    fun aRowBuiltWhileLockedIsStaleOnceTheLockRunsOut() {
        val now = 1_800_000_000_000L
        val unlocksAt = now + 60_000
        val kept = PendingReceiveToken(
            tokenId = "locked",
            token = "cashu-locked",
            amount = 21,
            dateEpochMillis = 200,
            mintUrl = MintUrl,
            unlocksAtEpochMillis = unlocksAt,
        )
        val builtWhileLocked = pendingReceiveTokenTransactions(listOf(kept), nowEpochMillis = now) { "later" }

        assertEquals("Ecash on its way", TransactionDisplay.title(builtWhileLocked.single()))
        // Before the unlock the hourglass row is right; after it, History must be rebuilt.
        assertEquals(false, hasRunOutLocks(builtWhileLocked, nowEpochMillis = unlocksAt - 1))
        assertTrue(hasRunOutLocks(builtWhileLocked, nowEpochMillis = unlocksAt))

        // Rebuilt after the unlock (the claim failed, or waits for consent): ecash to claim.
        val rebuilt = pendingReceiveTokenTransactions(listOf(kept), nowEpochMillis = unlocksAt) { "later" }
        assertEquals("Not claimed yet", rebuilt.single().statusNote)
        assertEquals("Ecash to claim", TransactionDisplay.title(rebuilt.single()))
        assertNull(rebuilt.single().unlocksAtEpochMillis)
        assertEquals(false, hasRunOutLocks(rebuilt, nowEpochMillis = unlocksAt))
    }
}
