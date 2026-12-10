package com.cashu.me.Core.Rails

import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.PaymentRequestParser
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
    data class LightningInvoice(val request: String) : PaymentDestination
    data class LightningOffer(val request: String) : PaymentDestination
    data class LightningAddress(val address: String) : PaymentDestination
    data class CashuRequest(val request: String, val unit: String?) : PaymentDestination
    data class EcashToken(val token: String) : PaymentDestination

    /** A bare address or a BIP21 URI without a Lightning fallback. */
    data class BitcoinAddress(
        val address: String,
        val amountSat: Long? = null,
        val unit: String = "sat",
    ) : PaymentDestination

    companion object {
        /** The routing view of a decoded Send destination. */
        fun from(raw: String, decoded: PaymentRequestDecodeResult): PaymentDestination? = when (decoded) {
            is PaymentRequestDecodeResult.Bolt11 -> LightningInvoice(raw)
            is PaymentRequestDecodeResult.Bolt12 -> LightningOffer(raw)
            is PaymentRequestDecodeResult.LightningAddress -> LightningAddress(decoded.address)
            is PaymentRequestDecodeResult.CashuPaymentRequest -> CashuRequest(raw, decoded.summary.unit)
            is PaymentRequestDecodeResult.Onchain -> BitcoinAddress(
                address = PaymentRequestParser.normalizeBitcoinRequest(decoded.address),
                amountSat = Bip21.parse(raw)?.amountSat,
            )
            PaymentRequestDecodeResult.Unrecognized -> null
        }
    }
}

/** What a Receive surface asks a rail for. */
enum class ReceiveKind { Ecash, Lightning, Onchain }

/**
 * A way to move money (docs/product/onchain-wallet.md §3). Screens depend on
 * rails through this interface and [PaymentRouter], never on BDK or CDK.
 */
interface PaymentRail {
    val id: PaymentRailID
    val privacy: PaymentPrivacy
    val isAvailable: StateFlow<Boolean>
    val balance: StateFlow<RailBalance>

    /** Normalized history, newest first. */
    val activity: StateFlow<List<RailActivity>>

    fun canPay(destination: PaymentDestination): Boolean
    fun canReceive(kind: ReceiveKind): Boolean
    suspend fun refresh()
}

interface SendingRail : PaymentRail {
    suspend fun prepareSend(request: RailSendRequest): RailSendQuote
    suspend fun send(quote: RailSendQuote): RailSendResult
}

interface ReceivingRail : PaymentRail {
    suspend fun receiveRequest(amountSat: Long?): RailReceiveRequest
}
