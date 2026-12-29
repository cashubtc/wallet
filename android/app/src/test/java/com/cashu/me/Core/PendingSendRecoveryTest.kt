package com.cashu.me.Core

import com.cashu.me.Models.SagaTransactionId
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Core.Wallet.walletMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PendingSendRecoveryTest {
    private val context = PendingSendRecovery("https://mint.example", "sat")
    private fun snapshot(outcome: SendRecoveryOutcome, ids: List<String> = emptyList()) = PendingSendRecovery(
        context.mintUrl, context.unit, ids,
        if (outcome == SendRecoveryOutcome.Pending) listOf(PendingSend("send-1", 21, "test-token")) else emptyList(), outcome,
    )

    @Test fun pendingSendBlocksPreparationAndPreservesToken() = runBlocking {
        var prepares = 0
        val failure = runCatching {
            performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Pending, listOf("send-1")) }, { fail("Must not reclaim") }) {
                prepares++; 21
            }
        }.exceptionOrNull() as PendingSendRecovery
        assertEquals(0, prepares)
        assertEquals("test-token", failure.sends.single().token)
        assertFalse(failure.toString().contains("test-token"))
        assertEquals(listOf("send-1"), failure.operationIds)
        assertTrue(failure.preventedNewSend)
    }

    @Test fun failureAfterTokenCreationAndRepeatedRetryPrepareOnlyOnce() = runBlocking {
        var pending = false
        var prepares = 0
        repeat(2) {
            val failure = runCatching {
                performRecoverableSend(context, {
                    snapshot(if (pending) SendRecoveryOutcome.Pending else SendRecoveryOutcome.Returned, if (pending) listOf("send-1") else it)
                }, {}) { remember ->
                    prepares++
                    remember("send-1")
                    pending = true
                    error("delivery failed")
                }
            }.exceptionOrNull() as PendingSendRecovery
            assertEquals(SendRecoveryOutcome.Pending, failure.outcome)
            assertEquals(listOf("send-1"), failure.operationIds)
            // The second round is stopped by the preflight; only the first attempted a send.
            assertEquals(it == 1, failure.preventedNewSend)
        }
        assertEquals(1, prepares)
    }

    @Test fun compensatedProofReservationAllowsFreshAttempt() = runBlocking {
        var prepares = 0
        var recovered = false
        val failure = runCatching {
            performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Returned) }, { recovered = true }) { remember ->
                prepares++; remember("reserved"); error("transport")
            }
        }.exceptionOrNull()
        assertEquals("transport", failure?.message)
        assertTrue(recovered)
        val result = performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Returned) }, {}) { prepares++; 21 }
        assertEquals(21, result)
        assertEquals(2, prepares)
    }

    @Test fun claimedOperationIsTerminalAfterDeliveryError() = runBlocking {
        var attempted = false
        val failure = runCatching {
            performRecoverableSend(context, {
                snapshot(if (attempted) SendRecoveryOutcome.Completed else SendRecoveryOutcome.Returned, it)
            }, {}) { remember -> remember("delivered"); attempted = true; error("delivery") }
        }.exceptionOrNull() as PendingSendRecovery
        assertEquals(SendRecoveryOutcome.Completed, failure.outcome)
        assertEquals(listOf("delivered"), failure.operationIds)
        assertTrue(failure.walletMessage.isTerminal)
        assertFalse(failure.preventedNewSend)
    }

    @Test fun failedPreflightReadNeverPrepares() = runBlocking {
        val failure = runCatching {
            performRecoverableSend(context, { error("database") }, {}) { fail("Must not prepare") }
        }.exceptionOrNull() as PendingSendRecovery
        assertEquals(SendRecoveryOutcome.Unverified, failure.outcome)
        assertTrue(failure.preventedNewSend)
    }

    @Test fun recoveryFailureRetainsPreparedOperation() = runBlocking {
        val failure = runCatching {
            performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Returned) }, { error("database") }) { remember ->
                remember("uncertain"); error("transport")
            }
        }.exceptionOrNull() as PendingSendRecovery
        assertEquals(SendRecoveryOutcome.Unverified, failure.outcome)
        assertEquals(listOf("uncertain"), failure.operationIds)
        assertFalse(failure.preventedNewSend)
    }

    @Test fun failedPostRecoveryReadRetainsPreparedOperation() = runBlocking {
        var attempted = false
        val failure = runCatching {
            performRecoverableSend(context, { if (attempted) error("database") else snapshot(SendRecoveryOutcome.Returned) }, {}) { remember ->
                remember("uncertain"); attempted = true; error("transport")
            }
        }.exceptionOrNull() as PendingSendRecovery
        assertEquals(SendRecoveryOutcome.Unverified, failure.outcome)
        assertEquals(listOf("uncertain"), failure.operationIds)
        assertFalse(failure.preventedNewSend)
    }

    @Test fun successfulSendDoesNotRunRecovery() = runBlocking {
        assertEquals(21, performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Returned) }, { fail("Successful send") }) { 21 })
    }

    @Test fun cancellationIsNotConvertedToRetryableFailure() = runBlocking {
        val failure = runCatching {
            performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Returned) }, { fail("Cancelled task") }) {
                throw CancellationException("cancelled")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }
    private val operationId = "11111111-1111-4111-8111-111111111111"
    private val secondOperationId = "22222222-2222-4222-8222-222222222222"
    private fun saga(id: String = operationId, unit: String = "sat", state: String = "token_created", token: String = "\"test-token\"") =
        """{"id":"$id","kind":"send","mint_url":"https://mint.example","unit":"$unit",
           "amount":21,"state":{"type":"send","state":"$state"},"data":{"kind":"send","data":{"token":$token}}}"""

    @Test fun persistedPendingTokenIsRecoveredAfterReopening() {
        val targeted = PendingSendRecovery(context.mintUrl, context.unit, listOf(operationId))
        val result = resolvePendingSendRecovery(targeted, context.mintUrl, listOf(saga()), listOf(operationId), transactions = emptyMap())
        assertEquals(SendRecoveryOutcome.Pending, result.outcome)
        assertEquals(listOf(PendingSend(operationId, 21, "test-token")), result.sends)
    }

    @Test fun otherCurrencyDoesNotBlockThisAccount() {
        val result = resolvePendingSendRecovery(context, context.mintUrl, listOf(saga(unit = "usd")), listOf(operationId), transactions = emptyMap())
        assertEquals(SendRecoveryOutcome.Returned, result.outcome)
        assertTrue(result.sends.isEmpty())
    }

    @Test fun unfinishedReservationAndRollbackRemainUnverified() {
        listOf("proofs_reserved", "rolling_back").forEach { state ->
            val result = resolvePendingSendRecovery(context, context.mintUrl, listOf(saga(state = state)), emptyList(), transactions = emptyMap())
            assertEquals(SendRecoveryOutcome.Unverified, result.outcome)
            assertTrue(result.sends.isEmpty())
        }
    }

    @Test fun missingTokenPreviewStillOffersReclaim() {
        val targeted = PendingSendRecovery(context.mintUrl, context.unit, listOf(operationId))
        val result = resolvePendingSendRecovery(targeted, context.mintUrl, listOf(saga(token = "null")), listOf(operationId), transactions = emptyMap())
        assertEquals(SendRecoveryOutcome.Pending, result.outcome)
        assertEquals(operationId, result.sends.single().id)
        assertNull(result.sends.single().token)
    }

    @Test fun claimedAndReclaimedTransactionsRemainDistinct() {
        val known = PendingSendRecovery(context.mintUrl, context.unit, listOf(operationId))
        val txId = requireNotNull(SagaTransactionId.transactionIdHex(operationId))
        listOf(TransactionStatus.Completed to SendRecoveryOutcome.Completed,
            TransactionStatus.Failed to SendRecoveryOutcome.Returned, TransactionStatus.Pending to SendRecoveryOutcome.Unverified).forEach { (status, expected) ->
            val result = resolvePendingSendRecovery(known, context.mintUrl, emptyList(), emptyList(), transactions = mapOf(txId to status))
            assertEquals(expected, result.outcome)
        }
    }

    @Test fun unclaimedPendingSendAllowsNewSendOnPreflight() {
        val txId = requireNotNull(SagaTransactionId.transactionIdHex(operationId))
        val result = resolvePendingSendRecovery(
            context, context.mintUrl,
            listOf(saga()), listOf(operationId),
            transactions = mapOf(txId to TransactionStatus.Pending),
        )
        assertEquals(SendRecoveryOutcome.Returned, result.outcome)
        assertTrue(result.sends.isEmpty())
        assertTrue(result.operationIds.isEmpty())
    }

    @Test fun unclaimedPendingSendDoesNotMaskUnverifiedSaga() {
        val result = resolvePendingSendRecovery(
            context, context.mintUrl,
            listOf(saga(id = operationId), saga(id = secondOperationId, state = "proofs_reserved")),
            listOf(operationId),
            transactions = emptyMap(),
        )
        assertEquals(SendRecoveryOutcome.Unverified, result.outcome)
        assertEquals(listOf(secondOperationId), result.operationIds)
        assertTrue(result.sends.isEmpty())
    }

    @Test fun explicitlyTargetedPendingSendIsolatesFromOtherPendingSends() {
        val targeted = PendingSendRecovery(context.mintUrl, context.unit, listOf(operationId))
        val result = resolvePendingSendRecovery(
            targeted, context.mintUrl,
            listOf(saga(id = operationId, token = "\"token-1\""), saga(id = secondOperationId, token = "\"token-2\"")),
            listOf(operationId, secondOperationId),
            transactions = emptyMap(),
        )
        assertEquals(SendRecoveryOutcome.Pending, result.outcome)
        assertEquals(listOf(PendingSend(operationId, 21, "token-1")), result.sends)
        assertEquals(listOf(operationId), result.operationIds)
    }

    @Test fun missingOrCorruptSagaCannotAuthorizeRetry() {
        val result = resolvePendingSendRecovery(context, context.mintUrl, emptyList(), listOf(operationId), transactions = emptyMap())
        assertEquals(SendRecoveryOutcome.Unverified, result.outcome)
        assertTrue(runCatching {
            resolvePendingSendRecovery(context, context.mintUrl, listOf("invalid"), emptyList(), transactions = emptyMap())
        }.isFailure)
    }

    @Test fun interruptedPreparationIsRecoveredBeforeANewSend() = runBlocking {
        // A send saga left in proofs_reserved or rolling_back by a killed app.
        var recovers = 0
        var inspections = 0
        val result = performRecoverableSend(context, {
            inspections++
            assertTrue(it.isEmpty())
            snapshot(if (recovers == 0) SendRecoveryOutcome.Unverified else SendRecoveryOutcome.Returned, listOf("stuck"))
        }, { recovers++ }) { 21 }
        assertEquals(21, result)
        assertEquals(1, recovers)
        assertEquals(2, inspections)
    }

    @Test fun preflightStillUnresolvedAfterRecoveryShowsTheRecheckedState() = runBlocking {
        var recovers = 0
        var inspections = 0
        val failure = runCatching {
            performRecoverableSend(context, {
                inspections++
                if (inspections == 1) snapshot(SendRecoveryOutcome.Unverified, listOf("stuck"))
                else snapshot(SendRecoveryOutcome.Pending, listOf("send-1"))
            }, { recovers++ }) { fail("Must not prepare") }
        }.exceptionOrNull() as PendingSendRecovery
        assertEquals(1, recovers)
        assertEquals(SendRecoveryOutcome.Pending, failure.outcome)
        assertEquals(listOf("send-1"), failure.operationIds)
        assertTrue(failure.preventedNewSend)
    }

    @Test fun preflightRecoveryOrRecheckFailureFailsClosed() = runBlocking {
        for (step in listOf("recover", "inspect")) {
            var inspections = 0
            val failure = runCatching {
                performRecoverableSend(context, {
                    inspections++
                    if (inspections > 1) error("database")
                    snapshot(SendRecoveryOutcome.Unverified, listOf("stuck"))
                }, { if (step == "recover") error("offline") }) { fail("Must not prepare") }
            }.exceptionOrNull() as PendingSendRecovery
            assertEquals(step, SendRecoveryOutcome.Unverified, failure.outcome)
            assertEquals(step, context.mintUrl, failure.mintUrl)
            assertTrue(step, failure.preventedNewSend)
        }
    }

    @Test fun preflightRecoveryCancellationIsNotConverted() = runBlocking {
        val failure = runCatching {
            performRecoverableSend(context, { snapshot(SendRecoveryOutcome.Unverified) }, { throw CancellationException("cancelled") }) {
                fail("Must not prepare")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }

    @Test fun explicitTokenIsNotMaskedByAnUnrelatedStuckSend() {
        val targeted = PendingSendRecovery(context.mintUrl, context.unit, listOf(operationId))
        val txId = requireNotNull(SagaTransactionId.transactionIdHex(secondOperationId))
        val result = resolvePendingSendRecovery(
            targeted, context.mintUrl,
            listOf(saga(id = operationId), saga(id = secondOperationId, state = "proofs_reserved")),
            listOf(operationId),
            transactions = mapOf(txId to TransactionStatus.Pending),
        )
        assertEquals(SendRecoveryOutcome.Pending, result.outcome)
        assertEquals(listOf(PendingSend(operationId, 21, "test-token")), result.sends)
        assertEquals(listOf(operationId), result.operationIds)
    }

    @Test fun explicitIdsStillRequireEveryPendingSendToHaveASaga() {
        val targeted = PendingSendRecovery(context.mintUrl, context.unit, listOf(operationId))
        val result = resolvePendingSendRecovery(
            targeted, context.mintUrl, listOf(saga(id = operationId)), listOf(operationId, secondOperationId), transactions = emptyMap(),
        )
        assertEquals(SendRecoveryOutcome.Unverified, result.outcome)
    }

    @Test fun explicitlyChosenStuckSendStaysUnverified() {
        val targeted = PendingSendRecovery(context.mintUrl, context.unit, listOf(secondOperationId))
        val result = resolvePendingSendRecovery(
            targeted, context.mintUrl,
            listOf(saga(id = operationId), saga(id = secondOperationId, state = "rolling_back")),
            listOf(operationId),
            transactions = emptyMap(),
        )
        assertEquals(SendRecoveryOutcome.Unverified, result.outcome)
        assertEquals(listOf(secondOperationId), result.operationIds)
        assertTrue(result.sends.isEmpty())
    }
}
