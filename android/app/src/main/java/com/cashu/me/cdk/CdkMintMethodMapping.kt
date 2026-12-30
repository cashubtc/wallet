package com.cashu.me.cdk

import com.cashu.me.model.Bolt11SatCapability
import com.cashu.me.model.OnchainSatLimits
import com.cashu.me.model.PaymentMethodKind
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.Nuts as CdkNuts
import org.cashudevkit.PaymentMethod as CdkPaymentMethod

/**
 * NUT-04 mint rails exactly as reported by the mint: an empty list stays empty
 * (reported-absent — the detail screen hides the direction). The unknown /
 * never-fetched compatibility default lives on `MintInfo.effectiveMintMethods`,
 * not here. Unknown custom rails are dropped, never remapped (iOS `compactMap`).
 */
internal fun CdkNuts.reportedMintMethods(): List<PaymentMethodKind> =
    nut04.methods
        .mapNotNull { it.method.toKnownPaymentMethodKind() }
        .distinct()
        .sortedBy { it.sortOrder }

/**
 * True when any NUT-04 bolt12 method advertises `description: true`. Null or
 * false on every bolt12 method (or no bolt12 method at all) fails closed —
 * the Receive Description row must not appear unless the mint said so.
 */
internal fun CdkNuts.reportsBolt12MintDescription(): Boolean =
    nut04.methods.any {
        it.method.toKnownPaymentMethodKind() == PaymentMethodKind.Bolt12 &&
            it.description == true
    }

/**
 * True when a sat-unit NUT-05 bolt11 method advertises `amountless: true`.
 * Null or false on every such method (or none at all) fails closed.
 */
internal fun CdkNuts.reportsAmountlessBolt11Melt(): Boolean =
    nut05.methods.any {
        it.unit == CdkCurrencyUnit.Sat &&
            it.method.toKnownPaymentMethodKind() == PaymentMethodKind.Bolt11 &&
            it.amountless == true
    }

/**
 * NUT-05 melt rails exactly as reported, sat-only (pay-side non-sat is
 * deferred). Same reported-empty semantics as [reportedMintMethods].
 */
internal fun CdkNuts.reportedMeltMethods(): List<PaymentMethodKind> =
    nut05.methods
        .filter { it.unit == CdkCurrencyUnit.Sat }
        .mapNotNull { it.method.toKnownPaymentMethodKind() }
        .distinct()
        .sortedBy { it.sortOrder }

/**
 * The (bolt11, sat) pair under NUT-04 and NUT-05. A disabled NUT turns the
 * direction off even when the method is listed; limits are kept either way so
 * the capability records what was reported.
 */
internal fun CdkNuts.reportedBolt11SatCapability(): Bolt11SatCapability {
    val mintMethod = nut04.methods.firstOrNull {
        it.method == CdkPaymentMethod.Bolt11 && it.unit == CdkCurrencyUnit.Sat
    }
    val meltMethod = nut05.methods.firstOrNull {
        it.method == CdkPaymentMethod.Bolt11 && it.unit == CdkCurrencyUnit.Sat
    }
    return Bolt11SatCapability(
        canMint = mintMethod != null && !nut04.disabled,
        canMelt = meltMethod != null && !nut05.disabled,
        mintMin = mintMethod?.minAmount?.value?.toLong(),
        mintMax = mintMethod?.maxAmount?.value?.toLong(),
        meltMin = meltMethod?.minAmount?.value?.toLong(),
        meltMax = meltMethod?.maxAmount?.value?.toLong(),
    )
}

/**
 * The (onchain, sat) amount limits under NUT-04 and NUT-05, for moves between
 * Spending and Savings. Null when the mint lists neither (iOS
 * `OnchainSatLimits.reported`).
 */
internal fun CdkNuts.reportedOnchainSatLimits(): OnchainSatLimits? {
    val mintMethod = nut04.methods.firstOrNull {
        it.method == CdkPaymentMethod.Onchain && it.unit == CdkCurrencyUnit.Sat
    }
    val meltMethod = nut05.methods.firstOrNull {
        it.method == CdkPaymentMethod.Onchain && it.unit == CdkCurrencyUnit.Sat
    }
    if (mintMethod == null && meltMethod == null) return null
    return OnchainSatLimits(
        mintMin = mintMethod?.minAmount?.value?.toLong(),
        mintMax = mintMethod?.maxAmount?.value?.toLong(),
        meltMin = meltMethod?.minAmount?.value?.toLong(),
        meltMax = meltMethod?.maxAmount?.value?.toLong(),
    )
}

private fun CdkPaymentMethod.toKnownPaymentMethodKind(): PaymentMethodKind? = when (this) {
    CdkPaymentMethod.Bolt11 -> PaymentMethodKind.Bolt11
    CdkPaymentMethod.Bolt12 -> PaymentMethodKind.Bolt12
    CdkPaymentMethod.Onchain -> PaymentMethodKind.Onchain
    is CdkPaymentMethod.Custom -> PaymentMethodKind.fromRaw(method)
}
