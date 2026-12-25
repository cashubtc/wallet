package com.cashu.me.mints

import com.cashu.me.model.MintInfo
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.requests.PaymentRequestDecodeResult

/** The NUT-05 rail a locked melt pays over (iOS `meltPaymentMethod`). */
internal fun meltPaymentMethod(decoded: PaymentRequestDecodeResult): PaymentMethodKind? = when (decoded) {
    is PaymentRequestDecodeResult.Bolt11,
    is PaymentRequestDecodeResult.LightningAddress -> PaymentMethodKind.Bolt11
    is PaymentRequestDecodeResult.Bolt12 -> PaymentMethodKind.Bolt12
    is PaymentRequestDecodeResult.Onchain -> PaymentMethodKind.Onchain
    is PaymentRequestDecodeResult.CashuPaymentRequest,
    PaymentRequestDecodeResult.Unrecognized -> null
}

internal fun compatibleMintsForMeltPayment(
    mints: List<MintInfo>,
    paymentMethod: PaymentMethodKind,
    amountless: Boolean = false,
): List<MintInfo> =
    mints.filter { it.canMelt(paymentMethod, amountless) }

internal fun selectMintForMeltPayment(
    mints: List<MintInfo>,
    selectedMintUrl: String?,
    activeMintUrl: String?,
    paymentMethod: PaymentMethodKind,
    minimumAmount: Long?,
    amountless: Boolean = false,
): MintInfo? {
    val compatible = compatibleMintsForMeltPayment(mints, paymentMethod, amountless)
    val candidates = affordableOrAll(compatible, minimumAmount)
    val selected = normalizedMintUrlForSelection(selectedMintUrl)
    val active = normalizedMintUrlForSelection(activeMintUrl)
    return candidates.firstOrNull { normalizedMintUrlForSelection(it.url) == selected }
        ?: candidates.firstOrNull { normalizedMintUrlForSelection(it.url) == active }
        ?: candidates.sortedWith(mintBalanceNameComparator()).firstOrNull()
}

internal fun mintBalanceNameComparator(): Comparator<MintInfo> =
    compareByDescending<MintInfo> { it.balance }
        .thenBy { it.name.lowercase() }

private fun affordableOrAll(mints: List<MintInfo>, minimumAmount: Long?): List<MintInfo> {
    val amount = minimumAmount?.takeIf { it > 0 } ?: return mints
    val affordable = mints.filter { it.balance >= amount }
    return affordable.ifEmpty { mints }
}
