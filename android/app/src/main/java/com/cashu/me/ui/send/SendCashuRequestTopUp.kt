package com.cashu.me.ui.send

import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.heldMintName
import com.cashu.me.Models.MintInfo
import java.net.URI

internal fun isCashuRequestPayEnabled(route: CashuPaymentRequestRoute?): Boolean =
    route == null ||
        route is CashuPaymentRequestRoute.PayWithEcash ||
        route is CashuPaymentRequestRoute.PayBolt11Fallback ||
        (route is CashuPaymentRequestRoute.AcquireThenPay &&
            (route.targetMintUrl != null || route.mintUrls.isNotEmpty()))

internal fun cashuRequestPayButtonText(
    route: CashuPaymentRequestRoute?,
    fallback: String,
    heldMints: List<MintInfo> = emptyList(),
): String {
    if (route !is CashuPaymentRequestRoute.AcquireThenPay) return fallback
    if (route.targetMintUrl == null && route.mintUrls.size > 1) return "Add a mint & pay"
    val target = route.targetMintUrl?.let { cashuRequestMintLabel(it, heldMints) }
    return if (route.addsNewMint) {
        target?.let { "Add $it & pay" } ?: "Add mint & pay"
    } else {
        target?.let { "Fund $it & pay" } ?: "Fund mint & pay"
    }
}

/**
 * How a Cashu request's target mint is named on its pay screen: by the name
 * the wallet holds it under, so the button and the line about the mint say the
 * same thing, and by its host only when the wallet doesn't hold it yet.
 */
internal fun cashuRequestMintLabel(url: String, heldMints: List<MintInfo>): String =
    heldMintName(url, heldMints) ?: cashuRequestMintDisplayName(url)

internal fun cashuRequestMintDisplayName(url: String): String =
    runCatching { URI(url).host }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: url
