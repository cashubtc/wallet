package com.cashu.me.ui.send

import com.cashu.me.mints.compatibleMintsForCashuPaymentRequest
import com.cashu.me.model.MintInfo
import com.cashu.me.requests.PaymentRequestDecodeResult
import com.cashu.me.requests.PaymentRequestDecoder
import com.cashu.me.requests.TokenParser

internal sealed interface SendDestinationResolution {
    data class Melt(
        val request: String,
        val decoded: PaymentRequestDecodeResult,
        val knownAmount: Long?,
        val requiresAmountEntry: Boolean,
        /**
         * A BIP21 `amount`: fills the amount keypad, which stays editable
         * (unlike [knownAmount], which skips the amount step).
         */
        val prefillAmountSats: Long? = null,
    ) : SendDestinationResolution
    data class CashuRequest(
        val request: String,
        val decoded: PaymentRequestDecodeResult.CashuPaymentRequest,
        val knownAmount: Long?,
        val requiresAmountEntry: Boolean,
    ) : SendDestinationResolution
    data class EcashToken(val token: String) : SendDestinationResolution
    data object Unrecognized : SendDestinationResolution
}

internal fun resolveSendDestination(
    raw: String,
    walletMints: List<MintInfo>,
): SendDestinationResolution {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return SendDestinationResolution.Unrecognized
    var decoded = PaymentRequestDecoder.decode(
        trimmed,
        includeCashuPaymentRequests = true,
        preferCashuPaymentRequests = true,
    )
    var request = trimmed
    if (decoded is PaymentRequestDecodeResult.CashuPaymentRequest &&
        compatibleMintsForCashuPaymentRequest(decoded.summary, walletMints).isEmpty()
    ) {
        val fallback = PaymentRequestDecoder.decode(trimmed)
        if (fallback !is PaymentRequestDecodeResult.Unrecognized) {
            decoded = fallback
            request = PaymentRequestDecoder.encodedLightningRequest(trimmed) ?: trimmed
        }
    }
    return when (decoded) {
        is PaymentRequestDecodeResult.Bolt11 -> {
            // An amountless invoice opens amount entry, like a BOLT12 offer.
            // When no held mint can pay one, that step says so
            // (`amountlessMeltBlock`) instead of a hint here (iOS parity).
            val known = decoded.amountSats?.takeIf { it > 0L }
            SendDestinationResolution.Melt(
                request = PaymentRequestDecoder.encodedLightningRequest(request) ?: request,
                decoded = decoded,
                knownAmount = known,
                requiresAmountEntry = known == null,
            )
        }
        is PaymentRequestDecodeResult.Bolt12 -> {
            val known = decoded.amountSats?.takeIf { it > 0L }
            SendDestinationResolution.Melt(
                request = PaymentRequestDecoder.encodedLightningRequest(request) ?: request,
                decoded = decoded,
                knownAmount = known,
                requiresAmountEntry = known == null,
            )
        }
        is PaymentRequestDecodeResult.LightningAddress,
        is PaymentRequestDecodeResult.Onchain -> SendDestinationResolution.Melt(
            request = request,
            decoded = decoded,
            knownAmount = null,
            requiresAmountEntry = true,
            prefillAmountSats = if (decoded is PaymentRequestDecodeResult.Onchain) {
                com.cashu.me.rails.Bip21.parse(request)?.amountSat
            } else {
                null
            },
        )
        is PaymentRequestDecodeResult.CashuPaymentRequest -> {
            val known = decoded.summary.amount?.takeIf { it > 0 }
            SendDestinationResolution.CashuRequest(
                request = request,
                decoded = decoded,
                knownAmount = known,
                requiresAmountEntry = decoded.summary.isSatUnit && known == null,
            )
        }
        PaymentRequestDecodeResult.Unrecognized -> {
            TokenParser.extractToken(trimmed)
                ?.let(SendDestinationResolution::EcashToken)
                ?: SendDestinationResolution.Unrecognized
        }
    }
}
