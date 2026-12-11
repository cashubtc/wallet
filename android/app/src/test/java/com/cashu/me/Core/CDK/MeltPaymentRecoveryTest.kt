package com.cashu.me.Core.CDK

import com.cashu.me.Core.Wallet.walletMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.cashudevkit.QuoteState
import org.junit.Assert.*
import org.junit.Test

class MeltPaymentRecoveryTest {
    @Test fun lostConfirmResponseResolvesPaidOrPendingWithoutRetry() = runBlocking {
        for (state in listOf(QuoteState.PAID, QuoteState.ISSUED, QuoteState.PENDING)) {
            assertEquals(state, resolveAmbiguousMelt("quote", "operation", { state },
                { fail("No recovery needed") }, { it }, { error("Must not release proofs") }))
        }
    }

    @Test fun statusFailureRunsSagaRecoveryThenChecksAgain() = runBlocking {
        var checks = 0
        var recoveries = 0
        val state = resolveAmbiguousMelt("quote", "operation",
            { if (++checks == 1) error("Lost response") else QuoteState.PAID },
            { recoveries++ }, { it }, { false })
        assertEquals(QuoteState.PAID, state)
        assertEquals(1, recoveries)
        assertEquals(2, checks)
    }

    @Test fun offlineMintBlocksRetryAndDoesNotClaimFailure() = runBlocking {
        try {
            resolveAmbiguousMelt<QuoteState>("quote", "operation", { error("offline") }, {}, { it }, { true })
            fail("Unknown status must block retry")
        } catch (error: MeltPaymentRecoveryException) {
            assertTrue(error.unresolved)
            assertTrue(error.walletMessage.isTerminal)
            assertEquals("Waiting for mint", error.walletMessage.title)
            // Held, not failed: the UI shows the waiting face and says the funds are held.
            assertTrue(error.walletMessage.awaitsMintConfirmation)
            assertTrue(error.walletMessage.text.contains("held"))
        }
    }

    @Test fun unpaidIsNotRetryableUntilAllReservationReadsSucceed() = runBlocking {
        for (reserved in listOf(true, false)) {
            try {
                resolveAmbiguousMelt("quote", "operation", { QuoteState.UNPAID }, {}, { it }, { !reserved })
                fail("UNPAID must require a fresh quote or further recovery")
            } catch (error: MeltPaymentRecoveryException) {
                assertEquals(reserved, error.unresolved)
                assertEquals(reserved, error.walletMessage.awaitsMintConfirmation)
                // Held funds leave nothing to retry; refunded funds retry on a
                // fresh quote only, never the old one.
                assertEquals(reserved, error.walletMessage.isTerminal)
                assertEquals(!reserved, error.walletMessage.retryNeedsFreshQuote)
            }
        }
        try {
            resolveAmbiguousMelt("quote", "operation", { QuoteState.UNPAID }, {}, { it }, { error("database unavailable") })
            fail("A failed read is not compensation")
        } catch (error: MeltPaymentRecoveryException) { assertTrue(error.unresolved) }
    }

    @Test fun refundedPaymentReadsAsAPlainFailure() {
        val message = MeltPaymentRecoveryException("quote", "operation", unresolved = false).walletMessage
        assertEquals("Payment failed", message.title)
        assertEquals("The payment didn't go through, and your funds are back in your wallet.", message.text)
        assertEquals(com.cashu.me.Core.Wallet.WalletMessageSeverity.Error, message.severity)
        assertFalse(message.isTerminal)
        assertFalse(message.awaitsMintConfirmation)
        assertTrue(message.retryNeedsFreshQuote)
    }

    @Test fun heldPaymentKeepsTheWaitingFace() {
        val message = MeltPaymentRecoveryException("quote", "operation", unresolved = true).walletMessage
        assertEquals("Waiting for mint", message.title)
        assertEquals(
            "The mint hasn't confirmed this payment yet. Your funds are held until it's paid or refunded.",
            message.text,
        )
        assertEquals(com.cashu.me.Core.Wallet.WalletMessageSeverity.Caution, message.severity)
        assertTrue(message.isTerminal)
        assertFalse(message.retryNeedsFreshQuote)
    }

    @Test fun cancellationPreservesCoroutineCancellation() = runBlocking {
        try {
            resolveAmbiguousMelt<QuoteState>("quote", "operation", { throw CancellationException() }, {}, { it }, { true })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }
}
