package com.cashu.me.wallet

import com.cashu.me.model.SagaTransactionId
import com.cashu.me.model.TransactionStatus
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException
import org.cashudevkit.FfiException
import org.cashudevkit.PreparedPaymentRequest

class CashuRequestDeliveryReturned : Exception(
    "The payment couldn't be delivered. Unclaimed ecash was returned to your wallet. Mint fees may apply.",
)

internal suspend fun performRecoverablePaymentRequest(
    context: PendingSendRecovery,
    inspect: suspend (List<String>) -> PendingSendRecovery,
    recover: suspend () -> Unit,
    prepare: suspend () -> PreparedPaymentRequest,
    reclaim: suspend (String) -> Unit,
) {
    var deliveryFailed = false
    try {
        performRecoverableSend(context, inspect, recover) { remember ->
            val prepared = prepare()
            val operationId = prepared.operationId()
            remember(operationId)
            try {
                prepared.confirm()
            } catch (error: FfiException.PaymentRequestDeliveryFailed) {
                if (error.operationId != operationId) throw error
                deliveryFailed = true
                // Revoke only this attempt; the mint arbitrates a concurrent recipient claim.
                try { reclaim(operationId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Resolve through the normal recovery snapshot below. */ }
                throw error
            }
        }
    } catch (error: FfiException.PaymentRequestDeliveryFailed) {
        // The send wrapper rethrows this only once no funds remain pending.
        if (deliveryFailed) throw CashuRequestDeliveryReturned()
        throw error
    }
}

data class PendingSend(val id: String, val amount: Long, val token: String?)

enum class SendRecoveryOutcome { Pending, Unverified, Completed, Returned }

class PendingSendRecovery(
    val mintUrl: String,
    val unit: String,
    val operationIds: List<String> = emptyList(),
    val sends: List<PendingSend> = emptyList(),
    val outcome: SendRecoveryOutcome = SendRecoveryOutcome.Unverified,
    /**
     * Set only when the preflight check stopped a send before anything was
     * prepared, so leaving this screen can return to the entered payment. After
     * a real attempt it stays false: that attempt may have left its own token.
     */
    val preventedNewSend: Boolean = false,
) : Exception(when (outcome) {
    SendRecoveryOutcome.Pending -> "Ecash is still pending. Check its status or reclaim it back to your wallet."
    SendRecoveryOutcome.Unverified -> "The send outcome couldn't be verified. Check its status before sending again."
    SendRecoveryOutcome.Completed -> "The ecash was claimed. This payment is complete."
    SendRecoveryOutcome.Returned -> "No ecash remains pending. Your available balance has been refreshed."
})

internal suspend fun <T> performRecoverableSend(
    context: PendingSendRecovery,
    inspect: suspend (List<String>) -> PendingSendRecovery,
    recover: suspend () -> Unit,
    send: suspend (remember: (String) -> Unit) -> T,
): T {
    // A send interrupted before its token existed (proofs_reserved, rolling_back)
    // is compensated once here instead of blocking every later send.
    val before = try {
        inspect(emptyList()).let { first ->
            if (first.outcome != SendRecoveryOutcome.Unverified) first else {
                recover()
                inspect(emptyList())
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { throw context.preventingNewSend() }
    if (before.outcome != SendRecoveryOutcome.Returned) throw before.preventingNewSend()
    val operationIds = mutableListOf<String>()
    try {
        return send { operationIds += it }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (original: Exception) {
        try {
            recover()
            val resolved = inspect(operationIds)
            if (resolved.outcome != SendRecoveryOutcome.Returned) throw resolved
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (resolved: PendingSendRecovery) {
            throw resolved
        } catch (_: Exception) {
            throw PendingSendRecovery(context.mintUrl, context.unit, operationIds.toList())
        }
        throw original
    }
}


private fun PendingSendRecovery.preventingNewSend() =
    PendingSendRecovery(mintUrl, unit, operationIds, sends, outcome, preventedNewSend = true)

internal fun resolvePendingSendRecovery(
    context: PendingSendRecovery,
    mintUrl: String,
    sagaJson: List<String>,
    pendingIds: List<String>,
    operationIds: List<String> = context.operationIds,
    transactions: Map<String, TransactionStatus>,
): PendingSendRecovery {
    val pending = pendingIds.toSet()
    val allRecords = sagaJson.map { Json.parseToJsonElement(it).jsonObject }
    val records = allRecords.filter {
        it.getValue("kind").jsonPrimitive.content == "send" &&
            it.getValue("mint_url").jsonPrimitive.content == mintUrl &&
            it.getValue("unit").jsonPrimitive.content == context.unit
    }
    val tokenCreatedRecords = records.filter {
        it.getValue("state").jsonObject.getValue("type").jsonPrimitive.content == "send" &&
            it.getValue("state").jsonObject.getValue("state").jsonPrimitive.content == "token_created" &&
            it.getValue("id").jsonPrimitive.content in pending
    }
    val explicitIds = operationIds.toSet()
    // Explicit IDs (a failed attempt, or History's chosen token) are judged on
    // their own sagas: an unrelated stuck send at this mint must not mark the
    // chosen token unverified. Without them, healthy unclaimed tokens
    // (`token_created` in `pending`) do not block new sends; only unfinished
    // or inconsistent sagas enter recovery.
    val scopedRecords = if (explicitIds.isEmpty()) records else records.filter {
        it.getValue("id").jsonPrimitive.content in explicitIds
    }
    val scopedTokenCreated = if (explicitIds.isEmpty()) tokenCreatedRecords else tokenCreatedRecords.filter {
        it.getValue("id").jsonPrimitive.content in explicitIds
    }
    val trackedRecords = scopedRecords.filter { record ->
        val id = record.getValue("id").jsonPrimitive.content
        id in explicitIds ||
            record.getValue("state").jsonObject.getValue("type").jsonPrimitive.content != "send" ||
            record.getValue("state").jsonObject.getValue("state").jsonPrimitive.content != "token_created" ||
            id !in pending
    }
    val ids = (operationIds + trackedRecords.map { it.getValue("id").jsonPrimitive.content }).distinct()
    val sends = tokenCreatedRecords
        .filter { it.getValue("id").jsonPrimitive.content in explicitIds }
        .map {
            PendingSend(
                id = it.getValue("id").jsonPrimitive.content,
                amount = it.getValue("amount").jsonPrimitive.long,
                token = it.getValue("data").jsonObject.getValue("data").jsonObject["token"]?.jsonPrimitive?.contentOrNull,
            )
        }
    val statuses = ids.mapNotNull(SagaTransactionId::transactionIdHex).mapNotNull(transactions::get)
    val outcome = when {
        !allRecords.map { it.getValue("id").jsonPrimitive.content }.containsAll(pending) -> SendRecoveryOutcome.Unverified
        scopedRecords.size != scopedTokenCreated.size -> SendRecoveryOutcome.Unverified
        sends.isNotEmpty() -> SendRecoveryOutcome.Pending
        TransactionStatus.Pending in statuses -> SendRecoveryOutcome.Unverified
        TransactionStatus.Completed in statuses -> SendRecoveryOutcome.Completed
        else -> SendRecoveryOutcome.Returned
    }
    return PendingSendRecovery(context.mintUrl, context.unit, ids, sends, outcome)
}
