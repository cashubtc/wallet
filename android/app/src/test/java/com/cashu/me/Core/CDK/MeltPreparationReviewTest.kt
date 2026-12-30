package com.cashu.me.Core.CDK

import com.cashu.me.Core.Wallet.WalletErrorMessages
import com.cashu.me.Models.MeltPreparationFees
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The melt hardening around preparation (iOS WalletAuditRegressionTests
 * parity): reviewed fees are re-checked, a preparation interrupted before it
 * returned is recovered instead of leaving proofs reserved, and an on-chain
 * quote must be for the address and amount asked for.
 */
class MeltPreparationReviewTest {
    private val address = "tb1q6rz28mcfaxtmd6v789l9rrlrusdprr9pqcpvkl"
    private val owner = "6f1c1f9e-3f39-4a55-9b0e-2c1d4b6a7e10"

    @Test fun anOnchainQuoteMustBeForTheRequestedAddressAndAmount() {
        assertTrue(onchainQuoteMatches(address, 1_000, address, 1_000))
        assertTrue(onchainQuoteMatches(address.uppercase(), 1_000, address, 1_000))
        assertFalse(onchainQuoteMatches("tb1qsomeoneelse0000000000000000000000000000", 1_000, address, 1_000))
        assertFalse(onchainQuoteMatches(address, 999, address, 1_000))
        assertFalse(onchainQuoteMatches(null, 1_000, address, 1_000))
        // Base58 addresses are case-sensitive.
        val legacy = "mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn"
        assertTrue(onchainQuoteMatches(legacy, 1_000, legacy, 1_000))
        assertFalse(onchainQuoteMatches(legacy.lowercase(), 1_000, legacy, 1_000))
    }

    @Test fun aMismatchedOnchainOptionStopsTheQuoteWithItsOwnMessage() {
        data class Option(val request: String, val amount: Long)
        requireMatchingOnchainQuotes(listOf(Option(address, 1_000), Option(address, 1_000)), address, 1_000, { it.request }, { it.amount })
        for (options in listOf(
            listOf(Option(address, 1_000), Option("tb1qattacker000000000000000000000000000000", 1_000)),
            listOf(Option(address, 2_000)),
        )) {
            try {
                requireMatchingOnchainQuotes(options, address, 1_000, { it.request }, { it.amount })
                fail("Expected a mismatch")
            } catch (mismatch: CdkGatewayUnavailable) {
                assertEquals("The mint quote doesn't match the requested Bitcoin payout.", mismatch.message)
                assertEquals(ONCHAIN_QUOTE_MISMATCH_MESSAGE, WalletErrorMessages.classify(mismatch).text)
            }
        }
    }

    @Test fun onlyAPreparationThatChargesOtherFeesThanReviewedIsAChange() {
        val reviewed = MeltPreparationFees(input = 2, swap = 1)
        assertNull(reviewedFeeChange(null, MeltPreparationFees(input = 9, swap = 9)))
        assertNull(reviewedFeeChange(reviewed, MeltPreparationFees(input = 2, swap = 1)))
        val change = reviewedFeeChange(reviewed, MeltPreparationFees(input = 3, swap = 1))!!
        assertEquals(3L, change.expected)
        assertEquals(4L, change.actual)
        // A different split is a different preparation, even at the same total.
        assertTrue(reviewedFeeChange(reviewed, MeltPreparationFees(input = 3, swap = 0)) != null)
    }

    @Test fun reviewingPreparesReleasesAndReturnsTheFees() = runBlocking {
        val released = mutableListOf<String>()
        val fees = previewMeltPreparation(
            quoteId = "onchain-melt",
            prepare = { "operation" },
            fees = { MeltPreparationFees(input = 4, swap = 2) },
            operationId = { it },
            release = { released += it },
            reservationOwner = { fail("Nothing to recover"); null },
            recoverReservation = { fail("Nothing to recover") },
        )
        assertEquals(MeltPreparationFees(input = 4, swap = 2), fees)
        assertEquals(listOf("operation"), released)
    }

    /** iOS `testPayoutReviewRetainsPreparationOwnerForForegroundRecovery`. */
    @Test fun anInterruptedReviewPreparationHandsItsReservationToRecovery() = runBlocking {
        val recovered = mutableListOf<String>()
        val lost = IOException("connection lost")
        try {
            previewMeltPreparation<String>(
                quoteId = "onchain-melt",
                prepare = { throw lost },
                fees = { fail("Never prepared"); MeltPreparationFees(0, 0) },
                operationId = { it },
                release = { fail("Never prepared") },
                reservationOwner = { owner },
                recoverReservation = { recovered += it },
            )
            fail("Expected interrupted preparation")
        } catch (failure: IOException) {
            assertEquals(lost, failure)
        }
        assertEquals(listOf(owner), recovered)
    }

    @Test fun aReleaseThatFailsHandsTheOperationToRecovery() = runBlocking {
        val recovered = mutableListOf<String>()
        try {
            previewMeltPreparation(
                quoteId = "onchain-melt",
                prepare = { "operation" },
                fees = { MeltPreparationFees(0, 0) },
                operationId = { it },
                release = { throw IOException("database busy") },
                reservationOwner = { null },
                recoverReservation = { recovered += it },
            )
            fail("Expected the release failure")
        } catch (_: IOException) { }
        assertEquals(listOf("operation"), recovered)
    }

    @Test fun anUnreservedQuoteNeedsNoRecoveryAndAnUnreadableOneIsUnresolved() = runBlocking {
        assertNull(recoverInterruptedMeltPreparation("q", { null }, { fail("Nothing reserved") }))
        val recovered = mutableListOf<String>()
        assertEquals(owner, recoverInterruptedMeltPreparation("q", { owner }, { recovered += it }))
        assertEquals(listOf(owner), recovered)
        try {
            recoverInterruptedMeltPreparation("q", { throw IOException("database closed") }, { fail("Unknown owner") })
            fail("A failed read can't show the quote is free")
        } catch (unresolved: MeltPaymentRecoveryException) {
            assertTrue(unresolved.unresolved)
            assertEquals("q", unresolved.quoteId)
        }
    }
}
