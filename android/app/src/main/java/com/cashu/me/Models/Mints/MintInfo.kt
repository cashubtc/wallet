package com.cashu.me.Models

import kotlinx.serialization.Serializable

@Serializable
data class MintInfo(
    val url: String,
    val name: String = "Unknown Mint",
    val description: String? = null,
    val isActive: Boolean = true,
    val balance: Long = 0,
    val iconUrl: String? = null,
    val units: List<String> = listOf("sat"),
    // NUT-04 mintable units. Empty for records stored before multi-unit landed;
    // effectiveMintUnits falls back to the full unit set until the next refresh.
    val mintUnits: List<String> = emptyList(),
    // NUT-04/NUT-05 rails, tri-state: null = never fetched (unknown — the
    // compatibility default applies), empty = the live mint reported none
    // (absent — hide the direction), non-empty = the reported methods.
    val supportedMintMethods: List<PaymentMethodKind>? = null,
    val supportedMeltMethods: List<PaymentMethodKind>? = null,
    val mintMethodSettings: List<AdvertisedPaymentMethod>? = null,
    val meltMethodSettings: List<AdvertisedPaymentMethod>? = null,
    // NUT-04 bolt12 MintMethodSettings.description. Default false so records
    // persisted before this landed, and mints that omit the field, fail closed
    // (the Description row stays hidden until a live fetch advertises true).
    val supportsBolt12MintDescription: Boolean = false,
    // NUT-05 bolt11 `amountless` option for the sat unit: the mint can pay an
    // invoice that leaves the amount to the payer. Null until a live fetch has
    // read it — records persisted before this landed stay eligible and let the
    // mint decide, since mint info only refreshes from the Mints screen.
    val supportsAmountlessBolt11Melt: Boolean? = null,
    val onchainMintConfirmations: Int? = null,
    // What the mint advertises for BOLT11 in sat. Null until a live NUT-06
    // fetch reports it, so records persisted before this landed stay unknown
    // rather than reading as "unsupported".
    val bolt11Sat: Bolt11SatCapability? = null,
    // NUT-06 self-reported metadata (contact / terms / software). Empty or null
    // when the mint did not report it — the UI never invents placeholders.
    val contacts: List<MintContact> = emptyList(),
    val tosUrl: String? = null,
    val software: MintSoftware? = null,
    val descriptionLong: String? = null,
    val motd: String? = null,
    val nutSupport: NutSupport = NutSupport(),
    val lastUpdatedEpochMillis: Long = System.currentTimeMillis(),
) {
    val id: String get() = url

    fun mintMethods(unit: String): List<PaymentMethodKind> = mintMethodSettings?.let { settings ->
        PaymentMethodKind.ordered(settings.filter { it.unit == unit }.map { it.method })
    } ?: effectiveMintMethods

    fun methodName(method: PaymentMethodKind, unit: String, melt: Boolean = false): String =
        (if (melt) meltMethodSettings else mintMethodSettings)
            ?.firstOrNull { it.method == method && it.unit == unit }?.displayName ?: method.friendlyTitle


    /**
     * Compares every persisted field except [lastUpdatedEpochMillis], so an
     * unchanged NUT-06 refresh does not rewrite storage or re-emit wallet state.
     */
    fun hasSameContentAs(other: MintInfo): Boolean =
        copy(lastUpdatedEpochMillis = other.lastUpdatedEpochMillis) == other

    /**
     * Mint (receive) rails with the pre-fetch compatibility default: a mint whose
     * NUT-06 metadata was never fetched is assumed BOLT11; a mint that reported
     * an empty list stays empty.
     */
    val effectiveMintMethods: List<PaymentMethodKind>
        get() = supportedMintMethods ?: listOf(PaymentMethodKind.Bolt11)

    /** Melt (send) rails with the pre-fetch compatibility default (see [effectiveMintMethods]). */
    val effectiveMeltMethods: List<PaymentMethodKind>
        get() = supportedMeltMethods ?: listOf(PaymentMethodKind.Bolt11)

    /**
     * Whether this mint can pay a request of [method]. A BOLT11 invoice that
     * leaves the amount to the payer also needs the mint's NUT-05 `amountless`
     * option; BOLT12 offers are amountless by design and need nothing extra.
     */
    fun canMelt(method: PaymentMethodKind, amountless: Boolean = false): Boolean =
        method in effectiveMeltMethods &&
            (!amountless || method != PaymentMethodKind.Bolt11 || supportsAmountlessBolt11Melt != false)

    val effectiveMintUnits: List<String> get() = mintUnits.ifEmpty { units }

    /** Ecash units this mint holds/advertises (send-side gating). */
    val supportsMultipleUnits: Boolean get() = units.size > 1
    val defaultUnit: String get() = defaultOf(units)
    fun resolvedUnit(unit: String?): String =
        if (unit != null && units.contains(unit)) unit else defaultUnit

    /** Units mintable over Lightning per NUT-04 (receive-side gating). */
    val supportsMultipleMintUnits: Boolean get() = effectiveMintUnits.size > 1
    val defaultMintUnit: String get() = defaultOf(effectiveMintUnits)
    fun resolvedMintUnit(unit: String?): String =
        if (unit != null && effectiveMintUnits.contains(unit)) unit else defaultMintUnit

    private fun defaultOf(candidates: List<String>): String = when {
        candidates.contains("sat") -> "sat"
        else -> candidates.sorted().firstOrNull() ?: "sat"
    }
}

/**
 * The (bolt11, sat) pair as advertised under NUT-04 and NUT-05 — the rail a
 * transfer between two held mints runs on. The method lists on [MintInfo]
 * cannot answer this: mint methods are not unit-filtered and neither list
 * carries the NUT's `disabled` flag or its amount limits.
 */
@Serializable
data class Bolt11SatCapability(
    /** NUT-04 lists (bolt11, sat) and minting is not disabled. */
    val canMint: Boolean,
    /** NUT-05 lists (bolt11, sat) and melting is not disabled. */
    val canMelt: Boolean,
    val mintMin: Long? = null,
    val mintMax: Long? = null,
    val meltMin: Long? = null,
    val meltMax: Long? = null,
)

/**
 * One contact channel the mint self-reports via NUT-06 (`method` is e.g.
 * "email", "nostr", "twitter"; `info` the address/handle/URL).
 */
@Serializable
data class MintContact(
    val method: String,
    val info: String,
)

/** Mint implementation name + version self-reported via NUT-06. */
@Serializable
data class MintSoftware(
    val name: String,
    val version: String,
)

/**
 * Per-NUT capability flags reported by the mint (NUT-06 info). All default false so
 * records persisted before this landed deserialize cleanly; only the live fetch
 * populates them.
 */
@Serializable
data class NutSupport(
    val tokenStateCheck: Boolean = false,    // NUT-07
    val lightningFeeReturn: Boolean = false, // NUT-08
    val restoreFromSeed: Boolean = false,    // NUT-09
    val spendingConditions: Boolean = false, // NUT-10
    val p2pk: Boolean = false,               // NUT-11
    val dleq: Boolean = false,               // NUT-12
    val htlc: Boolean = false,               // NUT-14
    val webSocket: Boolean = false,          // NUT-20
)

/** A method belongs to one mint, direction, and unit; its label is never its identity. */
@Serializable
data class AdvertisedPaymentMethod(
    val method: PaymentMethodKind,
    val unit: String,
    val name: String? = null,
    val minAmount: Long? = null,
    val maxAmount: Long? = null,
) {
    val displayName: String get() = if (!method.isCustom) method.friendlyTitle else
        name?.trim()?.takeIf { it.isNotEmpty() && it.length <= 30 && it.none(Char::isISOControl) }
            ?: method.displayName

    fun accepts(amount: Long): Boolean =
        amount > 0 && amount >= (minAmount ?: 0) && amount <= (maxAmount ?: Long.MAX_VALUE)
}
