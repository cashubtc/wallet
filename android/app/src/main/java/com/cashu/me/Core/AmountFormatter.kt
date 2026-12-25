package com.cashu.me.Core

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import com.cashu.me.Core.Protocols.CurrencyDisplay
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry

class AmountFormatter(
    private val explicitLocale: Locale? = null,
) : CurrencyDisplay {

    private val locale: Locale
        get() = explicitLocale ?: Locale.getDefault()

    /**
     * The locale's decimal separator ("." or ","), used as the keypad's decimal
     * key label and when rendering a partially typed amount. Raw entry strings
     * are always canonical — see [UnitAmountEntry.SEPARATOR].
     */
    val decimalSeparator: String
        get() = decimalSeparator(locale)

    override fun formatSats(amount: Long, includeUnit: Boolean): String {
        return formatSatsValue(amount, includeUnit = includeUnit, useBitcoinSymbol = false)
    }

    fun formatSats(amount: Long, includeUnit: Boolean = true, useBitcoinSymbol: Boolean): String {
        return formatWalletSats(amount, useBitcoinSymbol = useBitcoinSymbol, includeUnit = includeUnit)
    }

    fun formatWalletSats(amount: Long, useBitcoinSymbol: Boolean, includeUnit: Boolean = true): String {
        return formatSatsValue(amount, includeUnit = includeUnit, useBitcoinSymbol = useBitcoinSymbol)
    }

    /**
     * A whole number grouped the way the device's region writes it: "1,337" in
     * the US, "1.337" in Germany and Spain, "1 337" in Sweden. Matches iOS
     * `AmountFormatter.grouped`.
     */
    fun grouped(amount: Long): String = integerFormat(locale).format(amount)

    /**
     * Sats decomposed for typesetting — the canonical source, of which
     * [formatSatsValue] is just the joined form.
     */
    fun satsParts(amount: Long, useBitcoinSymbol: Boolean): AmountParts = AmountParts(
        value = grouped(amount),
        affix = if (useBitcoinSymbol) {
            AmountParts.Affix.Prefix("₿")
        } else {
            AmountParts.Affix.Suffix("sat")
        },
    )

    /**
     * @param includeUnit suppresses the trailing `sat` **word** only. In symbol
     *   mode the `₿` prefix *is* the unit and is kept either way, so a caller
     *   appending its own suffix never renders a doubled unit. Deliberate
     *   contract, mirrored on iOS and pinned by `AmountFormatterTest`.
     */
    private fun formatSatsValue(amount: Long, includeUnit: Boolean, useBitcoinSymbol: Boolean): String {
        val parts = satsParts(amount, useBitcoinSymbol)
        return if (parts.affix is AmountParts.Affix.Suffix && !includeUnit) parts.value else parts.joined
    }

    /** Where this currency's symbol sits in the device's region, and what it is. */
    fun currencyAffix(currencyCode: String): AmountParts.Affix {
        val normalizedCode = currencyCode.uppercase(Locale.US)
        val region = locale
        return currencyAffixCache.computeIfAbsent(region.toLanguageTag() + "|" + normalizedCode) {
            val decimalFormat = currencyFormat(normalizedCode, bare = false, locale = region) as? DecimalFormat
            val prefix = decimalFormat?.positivePrefix?.trim().orEmpty()
            val suffix = decimalFormat?.positiveSuffix?.trim().orEmpty()
            when {
                prefix.isNotEmpty() -> AmountParts.Affix.Prefix(prefix)
                suffix.isNotEmpty() -> AmountParts.Affix.Suffix(suffix)
                else -> AmountParts.Affix.None
            }
        }
    }

    /**
     * Converted fiat decomposed for typesetting. Null on the same terms as
     * [formatFiat] — no price, or a sub-cent dust result.
     *
     * Kept alongside [formatFiat] rather than replacing it: the region decides
     * the spacing between symbol and number ("1.234,56 €", "CHF 60.00"), which
     * the lockup sets with its own gap, so the joined parts match the full
     * string up to that space. `fiatPartsMatchFormatFiat` holds the two
     * together across every currency the app offers.
     */
    fun fiatParts(amountSats: Long, btcPrice: Double?, currencyCode: String): AmountParts? {
        val price = btcPrice ?: return null
        val fiat = amountSats.toDouble() / 100_000_000.0 * price
        if (isFiatDust(fiat, currencyCode)) return null
        val normalizedCode = currencyCode.uppercase(Locale.US)
        val affix = currencyAffix(normalizedCode)
        val format = currencyFormat(normalizedCode, bare = true, locale = locale)
        return AmountParts(value = format.format(fiat), affix = affix)
    }

    /**
     * Inline display string for a *live* amount-entry hero — the unit is baked
     * into the number (`₿1,234` / `1,234 sat`) exactly like iOS
     * `AmountFormatter.entryPrimary`, so entry screens need no separate unit
     * caption. Sats parse-then-format (which adds grouping); non-sat units keep
     * the typed fraction verbatim and append the unit code.
     */
    fun entryDisplay(
        raw: String,
        isSat: Boolean,
        unit: String,
        useBitcoinSymbol: Boolean,
    ): String = entryParts(raw, isSat, unit, useBitcoinSymbol).joined

    /** The live entry hero, decomposed for typesetting. */
    fun entryParts(
        raw: String,
        isSat: Boolean,
        unit: String,
        useBitcoinSymbol: Boolean,
    ): AmountParts {
        if (isSat) return satsParts(raw.toLongOrNull() ?: 0L, useBitcoinSymbol = useBitcoinSymbol)
        return AmountParts(
            value = partialNumber(raw),
            affix = AmountParts.Affix.Suffix(unit.uppercase()),
        )
    }

    /**
     * An amount being typed, decomposed for the entry hero, exactly as typed:
     * a trailing separator and trailing zeroes stay. An untouched pad reads "0"
     * in every unit. Sats and fiat are marked as they are everywhere else; a
     * mint's own unit carries its code.
     */
    fun entryParts(entry: AmountEntry): AmountParts {
        val raw = entry.raw.ifEmpty { "0" }
        return when {
            entry.isFiat -> AmountParts(partialNumber(raw), currencyAffix(entry.display.currencyCode))
            entry.isSat -> satsParts(raw.toLongOrNull() ?: 0L, entry.display.useBitcoinSymbol)
            else -> AmountParts(partialNumber(raw), AmountParts.Affix.Suffix(entry.unit.uppercase()))
        }
    }

    /**
     * The numerals of a partially typed amount, grouped but unwrapped.
     * Partial-aware: a trailing separator and trailing zeroes render exactly as
     * typed, so the hero doesn't jump while the user is still keying.
     *
     * Raw always carries the canonical [UnitAmountEntry.SEPARATOR]; the locale's
     * separator is applied here, at display time. Reading and writing the same
     * character would collide on comma-decimal locales, where the integer
     * grouping of 1234 is itself "1.234".
     */
    private fun partialNumber(raw: String): String {
        val parts = raw.split(UnitAmountEntry.SEPARATOR)
        val intValue = parts.getOrNull(0)?.toLongOrNull() ?: 0L
        val groupedInt = grouped(intValue)
        if (!raw.contains(UnitAmountEntry.SEPARATOR)) return groupedInt
        return groupedInt + decimalSeparator + parts.getOrNull(1).orEmpty()
    }

    /**
     * Partial-aware fiat entry presentation. The keypad owns the decimal
     * fraction, so keep its trailing zeroes while applying the region's
     * currency prefix or suffix and integer grouping.
     */
    fun entryFiatDisplay(raw: String, currencyCode: String): String {
        val number = partialNumber(raw)
        val format = currencyFormat(currencyCode.uppercase(Locale.US), bare = false, locale = locale)
            as? DecimalFormat ?: return number
        return format.positivePrefix + number + format.positiveSuffix
    }

    /** The live fiat entry hero, decomposed for typesetting. */
    fun entryFiatParts(raw: String, currencyCode: String): AmountParts = AmountParts(
        value = partialNumber(raw),
        affix = currencyAffix(currencyCode),
    )

    fun formatBitcoin(amountSats: Long, useBitcoinSymbol: Boolean): String {
        val btc = amountSats.toDouble() / 100_000_000.0
        val symbol = if (useBitcoinSymbol) "₿" else "BTC"
        return "%,.8f %s".format(locale, btc, symbol)
    }

    override fun formatFiat(amountSats: Long, btcPrice: Double?, currencyCode: String): String? {
        val price = btcPrice ?: return null
        val fiat = amountSats.toDouble() / 100_000_000.0 * price
        // Less than the currency's smallest step (a cent, a yen) is never
        // displayed: dust would render as a misleading "$0.00" or "¥0".
        // Mirrors iOS AmountFormatter.fiat(sats:btcPrice:).
        if (isFiatDust(fiat, currencyCode)) return null
        // The device's region decides separators and where the symbol goes:
        // "$60.00" in the US, "60,00 $" in Germany. Matches iOS.
        val format = currencyFormat(currencyCode.uppercase(Locale.US), bare = false, locale = locale)
        return format.format(fiat)
    }

    private fun isFiatDust(fiat: Double, currencyCode: String): Boolean =
        fiat < smallestFiatStep(currencyCode)

    /** The smallest amount a currency shows: 0.01 for dollars, 1 for yen. */
    private fun smallestFiatStep(currencyCode: String): Double {
        var step = 1.0
        repeat(FiatDecimals.of(currencyCode)) { step /= 10.0 }
        return step
    }

    /**
     * Stands in for a positive amount worth less than the currency's smallest
     * step: "<$0.01", "<¥1".
     */
    internal fun fiatThresholdParts(currencyCode: String): AmountParts {
        val step = currencyFormat(currencyCode.uppercase(Locale.US), bare = true, locale = locale)
            .format(smallestFiatStep(currencyCode))
        return when (val affix = currencyAffix(currencyCode)) {
            is AmountParts.Affix.Prefix -> AmountParts(step, AmountParts.Affix.Prefix("<${affix.symbol}"))
            else -> AmountParts("<$step", affix)
        }
    }

    /**
     * One amount in its mint unit, on one line: "1,234 sat", "$1.23",
     * "4,200 PTS". The one place that knows sats are written apart from the
     * units a mint defines itself.
     */
    fun mintUnitText(amount: Long, unit: String, useBitcoinSymbol: Boolean): String =
        if (CurrencyRegistry.isSatoshiUnit(unit)) {
            formatWalletSats(amount, useBitcoinSymbol)
        } else {
            CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(unit)).formatted(locale = locale)
        }

    fun compactSats(amount: Long): String = when {
        amount >= 1_000_000 -> "${amount / 1_000_000}M sat"
        amount >= 1_000 -> "${amount / 1_000}k sat"
        else -> formatSats(amount)
    }

    private sealed interface FormatCacheKey {
        data class Integer(val locale: Locale) : FormatCacheKey
        data class Currency(val locale: Locale, val currencyCode: String, val bare: Boolean) : FormatCacheKey
    }

    companion object {
        private const val MAX_THREAD_LOCAL_FORMATS = 64

        private val threadLocalFormats = ThreadLocal.withInitial {
            HashMap<FormatCacheKey, NumberFormat>()
        }

        private val currencyAffixCache = ConcurrentHashMap<String, AmountParts.Affix>()

        private fun getOrCreateFormat(
            key: FormatCacheKey,
            factory: () -> NumberFormat,
        ): NumberFormat {
            val cache = threadLocalFormats.get() ?: HashMap<FormatCacheKey, NumberFormat>().also {
                threadLocalFormats.set(it)
            }
            cache[key]?.let { return it }
            if (cache.size >= MAX_THREAD_LOCAL_FORMATS) {
                cache.clear()
            }
            return factory().also { cache[key] = it }
        }

        private fun integerFormat(locale: Locale): NumberFormat =
            getOrCreateFormat(FormatCacheKey.Integer(locale)) {
                NumberFormat.getIntegerInstance(locale)
            }

        private fun currencyFormat(currencyCode: String, bare: Boolean, locale: Locale): NumberFormat =
            getOrCreateFormat(FormatCacheKey.Currency(locale, currencyCode, bare)) {
                NumberFormat.getCurrencyInstance(locale).apply {
                    runCatching { currency = java.util.Currency.getInstance(currencyCode) }
                    // The currency sets the decimals (two for dollars, none
                    // for yen or won); the region only sets separators and
                    // where the symbol goes. Set after the currency, since
                    // the region's own currency set them when the format
                    // was made.
                    val decimals = FiatDecimals.of(currencyCode)
                    minimumFractionDigits = decimals
                    maximumFractionDigits = decimals
                    if (bare) {
                        (this as? DecimalFormat)?.apply {
                            positivePrefix = ""
                            positiveSuffix = ""
                        }
                    }
                }
            }
        /**
         * Private mode's stand-in for an amount's digits. Always four, so the
         * length never hints at how much is there.
         */
        const val HiddenDigits = "****"

        /** The received beat in private mode, mirroring "+2,500" with its digits masked. */
        const val HiddenDelta = "+$HiddenDigits"

        /**
         * The private-mode home hero on every page: the asterisks alone, with
         * no ₿, sat or currency symbol, and no secondary line. Its parts are
         * passed explicitly; [AmountParts.parse] has no digits to anchor on.
         */
        val HiddenBalance = AmountDisplayText(
            primary = HiddenDigits,
            secondary = null,
            effectivePrimary = AmountDisplayPrimary.Sats,
            primaryParts = AmountParts(HiddenDigits, AmountParts.Affix.None),
        )

        /** What TalkBack reads for a masked row amount. */
        const val HiddenAmountLabel = "Amount hidden"

        /**
         * The decimal separator to *show* for a locale. The keypad labels its
         * decimal key with this; raw entry strings stay canonical.
         */
        fun decimalSeparator(locale: Locale = Locale.getDefault()): String =
            DecimalFormatSymbols.getInstance(locale).decimalSeparator.toString()
    }
}

enum class AmountDisplayPrimary(val rawValue: String, val label: String) {
    Fiat("fiat", "Fiat"),
    Sats("sats", "Sats");

    companion object {
        fun fromRaw(value: String?): AmountDisplayPrimary {
            val normalized = value?.trim().orEmpty()
            return entries.firstOrNull { it.rawValue.equals(normalized, ignoreCase = true) } ?: Fiat
        }
    }
}

data class AmountDisplayText(
    val primary: String,
    val secondary: String?,
    val effectivePrimary: AmountDisplayPrimary,
    /**
     * [primary] decomposed, so a hero can subordinate the unit rather than
     * setting it at the same size, weight and ink as the digits.
     *
     * Defaults to parsing [primary] rather than to null: a hand-constructed
     * value would otherwise render its unit full-size while every amount built
     * through the formatter subordinated it, and that inconsistency would be
     * invisible until someone noticed one screen looked wrong. Producers that
     * know the unit should still pass it explicitly.
     */
    val primaryParts: AmountParts = AmountParts.parse(primary),
)

/**
 * A money value decomposed into its numerals and its unit.
 *
 * The unit is deliberately *not* joined into the numeral string, because a
 * joined string cannot be typeset: the unit ends up at the same size, weight
 * and ink as the digits, occupying roughly a third of the lockup while carrying
 * none of the information. `AmountHero` composes the two runs with the unit
 * subordinated; see DESIGN-ANDROID.md.
 *
 * [joined] reproduces exactly what the string API returns, which is what lets
 * the split be verified against the existing formatter tests rather than
 * trusted.
 */
data class AmountParts(val value: String, val affix: Affix) {

    /**
     * Where the unit sits, and — because the two coincide throughout this app —
     * what *kind* of unit it is. A prefix is always a symbol (`₿`, `$`) and a
     * suffix is always a word (`sat`, `USD`), and the two want opposite
     * typographic treatment: a symbol stays at full ink tucked tight to the
     * digits, a word steps down in size, weight and ink.
     */
    sealed interface Affix {
        data object None : Affix
        data class Prefix(val symbol: String) : Affix
        data class Suffix(val word: String) : Affix
    }

    val joined: String
        get() = when (affix) {
            is Affix.None -> value
            is Affix.Prefix -> affix.symbol + value
            is Affix.Suffix -> "$value ${affix.word}"
        }

    /**
     * TalkBack form. Never reads a bare `₿`, which announces as nothing useful;
     * the symbol is a visual shorthand for the word.
     */
    val spoken: String
        get() = when (affix) {
            is Affix.None -> value
            is Affix.Prefix -> if (affix.symbol == "₿") "$value sats" else "${affix.symbol}$value"
            is Affix.Suffix -> "$value ${affix.word}"
        }

    companion object {
        /**
         * Recovers the split from an already-joined string.
         *
         * A compatibility shim, not the preferred path — producers that know
         * the unit should say so structurally. It exists because
         * [AmountDisplayText] can be constructed by hand (mint-unit amounts,
         * previews, tests), and without it those values would silently render
         * with the unit at full size and ink while every other amount in the
         * app was subordinating it. A quiet inconsistency is worse than a
         * conservative parse.
         *
         * Deliberately conservative: a trailing space-delimited run with no
         * digits is a unit word, a leading run of non-digits that isn't just a
         * sign is a symbol, and anything else is left whole.
         */
        fun parse(joined: String): AmountParts {
            val space = joined.lastIndexOf(' ')
            if (space > 0 && space < joined.lastIndex) {
                val tail = joined.substring(space + 1)
                if (tail.none { it.isDigit() }) {
                    return AmountParts(joined.substring(0, space), Affix.Suffix(tail))
                }
            }
            val lead = joined.takeWhile { !it.isDigit() }
            if (lead.isNotEmpty() && lead.any { it != '-' && it != '+' && it != ' ' }) {
                return AmountParts(joined.removePrefix(lead), Affix.Prefix(lead))
            }
            return AmountParts(joined, Affix.None)
        }
    }
}

fun AmountFormatter.displayText(
    amountSats: Long,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
): AmountDisplayText {
    val price = btcPrice?.takeIf { it > 0 }
    val fiat = if (showFiat) fiatParts(amountSats, price, currencyCode) else null
    val fiatText = fiat?.joined
    val sats = satsParts(amountSats, useBitcoinSymbol = useBitcoinSymbol)
    val satsText = sats.joined
    val preferred = AmountDisplayPrimary.fromRaw(preferredPrimary)
    val effective = if (preferred == AmountDisplayPrimary.Fiat && fiatText == null) {
        AmountDisplayPrimary.Sats
    } else {
        preferred
    }
    return when (effective) {
        AmountDisplayPrimary.Fiat -> AmountDisplayText(
            primary = fiatText ?: satsText,
            secondary = satsText,
            effectivePrimary = effective,
            primaryParts = fiat ?: sats,
        )
        AmountDisplayPrimary.Sats -> AmountDisplayText(
            primary = satsText,
            secondary = fiatText,
            effectivePrimary = effective,
            primaryParts = sats,
        )
    }
}

/**
 * Format an amount in its native mint unit; BTC-price conversion only applies
 * to sats. Positive sub-cent Bitcoin amounts use a "less than one cent" label
 * so a fiat preference never silently flips an individual transaction to sats.
 */
fun AmountFormatter.displayMintUnitAmount(
    amount: Long,
    unit: String,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
): AmountDisplayText {
    if (CurrencyRegistry.isSatoshiUnit(unit)) {
        val display = displayText(
            amountSats = amount,
            preferredPrimary = preferredPrimary,
            showFiat = showFiat,
            btcPrice = btcPrice,
            currencyCode = currencyCode,
            useBitcoinSymbol = useBitcoinSymbol,
        )
        val price = btcPrice?.takeIf { it.isFinite() && it > 0 }
        val fiatValue = price?.let { amount.toDouble() / 100_000_000.0 * it }
        if (!showFiat || amount <= 0 || fiatValue == null || fiatValue >= 0.01) {
            return display
        }

        val oneCent = "0" + decimalSeparator + "01"
        val thresholdParts = when (val affix = currencyAffix(currencyCode)) {
            is AmountParts.Affix.Prefix -> AmountParts(
                value = oneCent,
                affix = AmountParts.Affix.Prefix("<${affix.symbol}"),
            )
            is AmountParts.Affix.Suffix -> AmountParts(
                value = "<$oneCent",
                affix = affix,
            )
            AmountParts.Affix.None -> AmountParts(
                value = "<$oneCent",
                affix = AmountParts.Affix.None,
            )
        }
        val satsParts = satsParts(amount, useBitcoinSymbol)
        return when (AmountDisplayPrimary.fromRaw(preferredPrimary)) {
            AmountDisplayPrimary.Fiat -> AmountDisplayText(
                primary = thresholdParts.joined,
                secondary = satsParts.joined,
                effectivePrimary = AmountDisplayPrimary.Fiat,
                primaryParts = thresholdParts,
            )
            AmountDisplayPrimary.Sats -> AmountDisplayText(
                primary = satsParts.joined,
                secondary = thresholdParts.joined,
                effectivePrimary = AmountDisplayPrimary.Sats,
                primaryParts = satsParts,
            )
        }
    }
    return AmountDisplayText(
        primary = CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(unit)).formatted(),
        secondary = null,
        effectivePrimary = AmountDisplayPrimary.Sats,
    )
}

/**
 * An amount with its conversion under it, in the order the user prefers. Only
 * sats have a price: an amount in a mint's own unit stands alone.
 */
fun AmountFormatter.displayText(
    amount: Long,
    display: AmountDisplayContext,
    unit: String = "sat",
): AmountDisplayText = displayAmount(amount, unit, display, belowOneStep = null)

/**
 * One payment's amount, as [displayText]. A positive one worth less than the
 * currency's smallest step uses a "less than" label so a fiat preference never
 * silently flips an individual transaction to sats.
 */
fun AmountFormatter.displayMintUnitAmount(
    amount: Long,
    unit: String,
    display: AmountDisplayContext,
): AmountDisplayText =
    displayAmount(amount, unit, display, belowOneStep = fiatThresholdParts(display.currencyCode).takeIf { amount > 0 })

private fun AmountFormatter.displayAmount(
    amount: Long,
    unit: String,
    display: AmountDisplayContext,
    belowOneStep: AmountParts?,
): AmountDisplayText {
    if (!CurrencyRegistry.isSatoshiUnit(unit)) {
        return AmountDisplayText(
            primary = mintUnitText(amount, unit, display.useBitcoinSymbol),
            secondary = null,
            effectivePrimary = AmountDisplayPrimary.Sats,
        )
    }
    val sats = satsParts(amount, display.useBitcoinSymbol)
    val fiat = display.btcPrice?.let { fiatParts(amount, it, display.currencyCode) ?: belowOneStep }
    return if (fiat != null && display.preferredPrimary == AmountDisplayPrimary.Fiat) {
        AmountDisplayText(
            primary = fiat.joined,
            secondary = sats.joined,
            effectivePrimary = AmountDisplayPrimary.Fiat,
            primaryParts = fiat,
        )
    } else {
        AmountDisplayText(
            primary = sats.joined,
            secondary = fiat?.joined,
            effectivePrimary = AmountDisplayPrimary.Sats,
            primaryParts = sats,
        )
    }
}

/**
 * What an amount is worth in the user's currency, for a line of its own. Null
 * with no price, for a mint's own unit, and for less than the currency shows.
 */
fun AmountFormatter.fiatText(amount: Long, unit: String, display: AmountDisplayContext): String? =
    if (CurrencyRegistry.isSatoshiUnit(unit)) formatFiat(amount, display.btcPrice, display.currencyCode) else null

/**
 * An amount being typed, with its conversion under it. The typed side reads as
 * typed; the other side is a settled amount, so it keeps its full fraction and
 * shows "$0.00" rather than going away while small values are typed.
 *
 * [amount] is the amount itself where the text can only come close to it (a
 * Max quoted in sats while fiat is typed).
 */
fun AmountFormatter.displayEntry(entry: AmountEntry, amount: Long = entry.baseUnits): AmountDisplayText {
    val typed = entryParts(entry)
    val display = entry.display
    val secondary = when {
        entry.isFiat -> formatWalletSats(amount, display.useBitcoinSymbol)
        entry.isSat && display.btcPrice != null ->
            formatFiat(amount, display.btcPrice, display.currencyCode) ?: fiatZero(display.currencyCode)
        else -> null
    }
    return AmountDisplayText(
        primary = if (entry.isFiat) entryFiatDisplay(entry.raw.ifEmpty { "0" }, display.currencyCode) else typed.joined,
        secondary = secondary,
        effectivePrimary = entry.primary,
        primaryParts = typed,
    )
}

/** Zero in the currency's own decimals: "$0.00", but "¥0". */
private fun AmountFormatter.fiatZero(currencyCode: String): String {
    val decimals = FiatDecimals.of(currencyCode)
    val raw = if (decimals > 0) "0" + UnitAmountEntry.SEPARATOR + "0".repeat(decimals) else "0"
    return entryFiatDisplay(raw, currencyCode)
}
