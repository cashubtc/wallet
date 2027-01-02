package com.cashu.me.wallet

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Identifies which surface owns confirmation feedback for a successful
 * incoming payment.
 *
 * Receive flows render their own success terminal (and therefore its haptic).
 * Passive receipts have no such terminal, so Home owns the success haptic.
 */
enum class ReceiveConfirmationOwner {
    InFlow,
    Home,
}

data class ReceivedPaymentEvent(
    val amount: Long,
    val unit: String,
    val confirmationOwner: ReceiveConfirmationOwner,
) {
    val homeOwnsSuccessHaptic: Boolean
        get() = confirmationOwner == ReceiveConfirmationOwner.Home
}

/**
 * Build a presentation event only from a confirmed, positive credit.
 *
 * Balance refreshes deliberately have no path through this function: callers
 * invoke it at the successful mint/redeem boundary instead.
 */
internal fun confirmedReceivedPaymentEvent(
    amount: Long,
    unit: String,
    confirmationOwner: ReceiveConfirmationOwner,
): ReceivedPaymentEvent? = amount
    .takeIf { it > 0L }
    ?.let {
        ReceivedPaymentEvent(
            amount = it,
            unit = unit.ifBlank { "sat" }.lowercase(),
            confirmationOwner = confirmationOwner,
        )
    }

/** Payments the wallet has been credited with, for whoever confirms them. */
internal class ReceivedPayments {
    private val mutableEvents = MutableSharedFlow<ReceivedPaymentEvent>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ReceivedPaymentEvent> = mutableEvents.asSharedFlow()

    fun publishReceivedPayment(
        amount: Long,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ) {
        confirmedReceivedPaymentEvent(amount, unit, confirmationOwner)?.let {
            mutableEvents.tryEmit(it)
        }
    }
}
