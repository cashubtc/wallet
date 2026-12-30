package com.cashu.me.rails

import com.cashu.me.requests.PaymentRequestDecodeResult
import com.cashu.me.requests.PaymentRequestParser
import kotlinx.coroutines.flow.StateFlow

/** A rail's identity. An open set: a new rail is a new id, not a new enum case. */
@JvmInline
value class PaymentRailID(val raw: String) {
    companion object {
        val Cashu = PaymentRailID("cashu")
        val Onchain = PaymentRailID("onchain")
    }
}

/** Where a payment goes, as routing sees it. */
sealed interface PaymentDestination {
    /** [amountSat] is the invoice's own amount; null for an amountless invoice. */
    data class LightningInvoice(val request: String, val amountSat: Long? = null) : PaymentDestination {
        val isAmountless: Boolean get() = amountSat == null || amountSat <= 0L
    }
    data class LightningOffer(val request: String) : PaymentDestination
    data class LightningAddress(val address: String) : PaymentDestination
    data class CashuRequest(val request: String, val unit: String?) : PaymentDestination
    data class EcashToken(val token: String) : PaymentDestination

    /** A bare address or a BIP21 URI without a Lightning fallback. */
    data class BitcoinAddress(
        val address: String,
        val amountSat: Long? = null,
        val unit: String = "sat",
        /** What was entered (a BIP21 URI keeps its parameters); the mint is quoted with it. */
        val raw: String = address,
    ) : PaymentDestination

    companion object {
        /** The routing view of a decoded Send destination. */
        fun from(raw: String, decoded: PaymentRequestDecodeResult): PaymentDestination? = when (decoded) {
            is PaymentRequestDecodeResult.Bolt11 -> LightningInvoice(raw, decoded.amountSats)
            is PaymentRequestDecodeResult.Bolt12 -> LightningOffer(raw)
            is PaymentRequestDecodeResult.LightningAddress -> LightningAddress(decoded.address)
            is PaymentRequestDecodeResult.CashuPaymentRequest -> CashuRequest(raw, decoded.summary.unit)
            is PaymentRequestDecodeResult.Onchain -> BitcoinAddress(
                address = PaymentRequestParser.normalizeBitcoinRequest(decoded.address),
                amountSat = Bip21.parse(raw)?.amountSat,
                raw = raw,
            )
            PaymentRequestDecodeResult.Unrecognized -> null
        }
    }
}

/** What a Receive surface asks a rail for. */
enum class ReceiveKind { Ecash, Lightning, Onchain }

/**
 * A way to move money (docs/product/onchain-wallet.md §3, §7). Screens depend
 * on rails through [PaymentRouter], never on a rail, BDK or CDK: the router
 * quotes every rail that [canPay] a destination, picks one, and pays its quote.
 */
interface PaymentRail {
    val id: PaymentRailID
    val privacy: PaymentPrivacy
    val isAvailable: StateFlow<Boolean>
    val balance: StateFlow<RailBalance>

    /** Normalized history, newest first. */
    val activity: StateFlow<List<RailActivity>>

    /** How the amount step names this rail's balance: "Spending" or "Savings" (§1). */
    val sourceLabel: String

    /** Capability only: method, unit and network. Balances are for [quote]. */
    fun canPay(destination: PaymentDestination): Boolean
    fun canReceive(kind: ReceiveKind): Boolean
    suspend fun refresh()

    /**
     * §7 step 2: a rail whose quote would reveal the destination to a third
     * party (the mint) answers here from what it holds, locally, while it is
     * not selected: within its spendable balance it is quoted with an unknown
     * fee, otherwise unaffordable. Null (the default) means [quote] reveals
     * nothing and is asked straight away.
     */
    fun estimate(request: RailQuoteRequest): RailQuoteResult? = null

    /** Prices [request] from what this rail holds. Never throws but for cancellation. */
    suspend fun quote(request: RailQuoteRequest): RailQuoteResult

    /** Runs [quote] exactly as priced. Never throws but for cancellation. */
    suspend fun pay(quote: RailQuote): RailPaymentResult

    /** Asks again about a [RailPaymentResult.Pending] payment; the same pending while still unclear. */
    suspend fun recheck(pending: RailPaymentResult.Pending): RailPaymentResult = pending
}

interface ReceivingRail : PaymentRail {
    suspend fun receiveRequest(amountSat: Long?): RailReceiveRequest
}
