package com.cashu.me.Core.CDK

import com.cashu.me.Core.toDomainUnit
import com.cashu.me.Models.Bolt11SatCapability
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.AdvertisedPaymentMethod
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.Nuts as CdkNuts
import org.cashudevkit.PaymentMethod as CdkPaymentMethod

/** Preserve reported-empty directions and method/unit identity. */
internal fun CdkNuts.reportedMintMethods(): List<PaymentMethodKind> =
    PaymentMethodKind.ordered(reportedMintSettings().map { it.method })

internal fun CdkNuts.reportedMintSettings(): List<AdvertisedPaymentMethod> =
    if (nut04.disabled) emptyList() else nut04.methods.mapNotNull { entry ->
        entry.method.toKnownPaymentMethodKind()?.let { method ->
            AdvertisedPaymentMethod(method, entry.unit.toDomainUnit(), entry.methodName,
                entry.minAmount?.value?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong(),
                entry.maxAmount?.value?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong())
        }
    }.distinctBy { it.method to it.unit }

internal fun CdkNuts.reportedMeltSettings(): List<AdvertisedPaymentMethod> =
    if (nut05.disabled) emptyList() else nut05.methods.mapNotNull { entry ->
        entry.method.toKnownPaymentMethodKind()?.let { method ->
            AdvertisedPaymentMethod(method, entry.unit.toDomainUnit(), entry.methodName,
                entry.minAmount?.value?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong(),
                entry.maxAmount?.value?.coerceAtMost(Long.MAX_VALUE.toULong())?.toLong())
        }
    }.distinctBy { it.method to it.unit }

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

/** Built-in payments remain sat-only; custom methods carry their advertised unit. */
internal fun CdkNuts.reportedMeltMethods(): List<PaymentMethodKind> =
    PaymentMethodKind.ordered(reportedMeltSettings().filter { it.unit == "sat" || it.method.isCustom }.map { it.method })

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

private fun CdkPaymentMethod.toKnownPaymentMethodKind(): PaymentMethodKind? = when (this) {
    CdkPaymentMethod.Bolt11 -> PaymentMethodKind.Bolt11
    CdkPaymentMethod.Bolt12 -> PaymentMethodKind.Bolt12
    CdkPaymentMethod.Onchain -> PaymentMethodKind.Onchain
    is CdkPaymentMethod.Custom -> PaymentMethodKind.fromRaw(method)
}
