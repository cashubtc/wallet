package com.cashu.me.ui.send

import com.cashu.me.mints.CashuPaymentRequestRoute
import com.cashu.me.mints.normalizedMintUrlForSelection
import com.cashu.me.mints.selectMintForCashuPaymentRequest
import com.cashu.me.model.MintInfo
import com.cashu.me.requests.CashuPaymentRequestSummary

/** Select the mint shown by Send, including before an amount has been entered. */
internal fun cashuRequestDisplayMint(
    route: CashuPaymentRequestRoute?,
    request: CashuPaymentRequestSummary?,
    mints: List<MintInfo>,
    selectedMintUrl: String?,
    activeMintUrl: String?,
    fallbackMint: MintInfo?,
): MintInfo? = when (route) {
    is CashuPaymentRequestRoute.PayWithEcash -> route.mint
    is CashuPaymentRequestRoute.AcquireThenPay -> route.targetMintUrl?.let { target ->
        mints.firstOrNull { normalizedMintUrlForSelection(it.url) == normalizedMintUrlForSelection(target) }
    }
    CashuPaymentRequestRoute.MissingAmount -> request?.let {
        selectMintForCashuPaymentRequest(it, mints, selectedMintUrl, activeMintUrl, amountSats = null)
    }
    else -> fallbackMint
}
