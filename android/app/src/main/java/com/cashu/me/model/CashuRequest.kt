package com.cashu.me.model

import java.util.UUID
import kotlinx.serialization.Serializable
import com.cashu.me.requests.PaymentRequestDecoder

@Serializable
data class CashuRequestPayment(
    val transactionId: String,
    val amount: Long,
    val receivedAtEpochMillis: Long,
    /**
     * Mint the payment was credited to, recorded as it is attached. Nostr
     * payments are keyed by their event id, so the receipt cannot find the
     * mint through the transaction list. Null for payments stored before this.
     */
    val mintUrl: String? = null,
)

@Serializable
data class CashuRequest(
    val id: String = newId(),
    val encoded: String,
    val amount: Long? = null,
    val unit: String = "sat",
    val mints: List<String> = emptyList(),
    val memo: String? = null,
    val createdAtEpochMillis: Long = System.currentTimeMillis(),
    val lastPresentedAtEpochMillis: Long? = null,
    val quoteId: String? = null,
    val quoteKind: String? = null,
    val receivedPayments: List<CashuRequestPayment> = emptyList(),
    val receivedPaymentIds: List<String> = emptyList(),
) {
    val displayDescription: String?
        get() = memo?.takeIf(String::isNotBlank) ?: PaymentRequestDecoder.description(encoded)

    val totalReceived: Long get() = receivedPayments.sumOf { it.amount }

    /**
     * When this intent last saw money: its latest payment, dated by the
     * wallet's transaction when known and otherwise by when it was linked, or
     * its creation while it has none. History sorts and dates the row by it,
     * so a request that just got paid moves to the top.
     */
    fun lastActivityEpochMillis(transactionDates: Map<String, Long>): Long =
        receivedPayments.maxOfOrNull { transactionDates[it.transactionId] ?: it.receivedAtEpochMillis }
            ?: createdAtEpochMillis

    val isEcashRequest: Boolean get() = quoteKind == null

    val isReusable: Boolean get() = isEcashRequest || quoteKind.equals("bolt12", ignoreCase = true)

    val displayTitle: String
        get() = when (quoteKind?.lowercase()) {
            "bolt12" -> "Reusable Invoice"
            "bolt11" -> if (receivedPayments.isEmpty()) "Lightning invoice" else "Lightning received"
            "onchain" -> if (receivedPayments.isEmpty()) "Bitcoin Address" else "Bitcoin received"
            else -> "Cashu Request"
        }

    fun withLegacyPaymentFallback(): CashuRequest {
        if (receivedPayments.isNotEmpty() || receivedPaymentIds.isEmpty()) return this
        return copy(
            receivedPayments = receivedPaymentIds.map { id ->
                CashuRequestPayment(
                    transactionId = id,
                    amount = 0,
                    receivedAtEpochMillis = createdAtEpochMillis,
                )
            },
            receivedPaymentIds = emptyList(),
        )
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString().substringBefore("-")
    }
}
