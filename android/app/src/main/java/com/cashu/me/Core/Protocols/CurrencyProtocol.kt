package com.cashu.me.Core.Protocols

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.pow

interface CurrencyDisplay {
    fun formatSats(amount: Long, includeUnit: Boolean = true): String
    fun formatFiat(amountSats: Long, btcPrice: Double?, currencyCode: String): String?
}

enum class CurrencySymbolPosition {
    Before,
    After,
}

data class WalletCurrency(
    val code: String,
    val symbol: String,
    val decimals: Int,
    val displayName: String,
    val symbolPosition: CurrencySymbolPosition,
)

object WalletCurrencies {
    val Satoshi = WalletCurrency(
        code = "SAT",
        symbol = "₿",
        decimals = 0,
        displayName = "Satoshis",
        symbolPosition = CurrencySymbolPosition.Before,
    )
    val Usd = WalletCurrency(
        code = "USD",
        symbol = "$",
        decimals = 2,
        displayName = "US Dollar",
        symbolPosition = CurrencySymbolPosition.Before,
    )
    val Eur = WalletCurrency(
        code = "EUR",
        symbol = "€",
        decimals = 2,
        displayName = "Euro",
        symbolPosition = CurrencySymbolPosition.Before,
    )
}

data class CurrencyAmount(
    val value: Long,
    val currency: WalletCurrency,
) {
    init {
        require(value >= 0) { "Currency amount must be non-negative." }
        require(currency.decimals >= 0) { "Currency decimals must be non-negative." }
    }

    val displayValue: Double
        get() = if (currency.decimals == 0) {
            value.toDouble()
        } else {
            value.toDouble() / 10.0.pow(currency.decimals.toDouble())
        }

    /**
     * Formatted the way the device's region writes numbers. A fiat unit (USD,
     * EUR) takes the region's whole currency format, symbol placement
     * included, matching converted fiat elsewhere in the app. Mirrors iOS.
     */
    fun formatted(showSymbol: Boolean = true, locale: Locale = Locale.getDefault()): String {
        val code = currency.code.uppercase(Locale.US)
        if (showSymbol && code in RegionFormattedCodes) {
            return currencyFormat(locale, code, currency.decimals).format(displayValue)
        }
        val formatter = numberFormat(locale, currency.decimals)
        val formattedValue = formatter.format(displayValue)
        if (!showSymbol) return formattedValue
        return when (currency.symbolPosition) {
            CurrencySymbolPosition.Before -> "${currency.symbol}$formattedValue"
            CurrencySymbolPosition.After -> "$formattedValue ${currency.code}"
        }
    }

    private data class FormatKey(val locale: Locale, val decimals: Int, val currencyCode: String? = null)

    companion object {
        private const val MAX_THREAD_LOCAL_FORMATS = 64

        private val threadLocalFormats = ThreadLocal.withInitial {
            HashMap<FormatKey, NumberFormat>()
        }

        private val RegionFormattedCodes = setOf("USD", "EUR")

        private fun currencyFormat(locale: Locale, code: String, decimals: Int): NumberFormat {
            val cache = threadLocalFormats.get() ?: HashMap<FormatKey, NumberFormat>().also {
                threadLocalFormats.set(it)
            }
            val key = FormatKey(locale, decimals, code)
            cache[key]?.let { return it }
            if (cache.size >= MAX_THREAD_LOCAL_FORMATS) {
                cache.clear()
            }
            return NumberFormat.getCurrencyInstance(locale).apply {
                currency = java.util.Currency.getInstance(code)
                minimumFractionDigits = decimals
                maximumFractionDigits = decimals
            }.also { cache[key] = it }
        }

        private fun numberFormat(locale: Locale, decimals: Int): NumberFormat {
            val cache = threadLocalFormats.get() ?: HashMap<FormatKey, NumberFormat>().also {
                threadLocalFormats.set(it)
            }
            val key = FormatKey(locale, decimals)
            cache[key]?.let { return it }
            if (cache.size >= MAX_THREAD_LOCAL_FORMATS) {
                cache.clear()
            }
            return NumberFormat.getNumberInstance(locale).apply {
                minimumFractionDigits = decimals
                maximumFractionDigits = decimals
                isGroupingUsed = true
            }.also { cache[key] = it }
        }

        fun sats(value: Long): CurrencyAmount = CurrencyAmount(value, WalletCurrencies.Satoshi)
        fun usdCents(cents: Long): CurrencyAmount = CurrencyAmount(cents, WalletCurrencies.Usd)
        fun eurCents(cents: Long): CurrencyAmount = CurrencyAmount(cents, WalletCurrencies.Eur)
    }
}

object CurrencyRegistry {
    private val satoshiUnitNames = setOf("sat", "sats", "satoshi", "satoshis")
    private val usdUnitNames = setOf("usd", "dollar", "dollars")
    private val eurUnitNames = setOf("eur", "euro", "euros")

    val supportedCurrencies: List<WalletCurrency> = listOf(
        WalletCurrencies.Satoshi,
        WalletCurrencies.Usd,
        WalletCurrencies.Eur,
    )

    fun currencyForCode(code: String): WalletCurrency? {
        val normalized = code.trim()
        return supportedCurrencies.firstOrNull { it.code.equals(normalized, ignoreCase = true) }
    }

    /**
     * Whether a mint unit represents Bitcoin's satoshi account. History can
     * receive legacy aliases from persisted requests and tokens, so display
     * conversion must use the same classification as the currency registry.
     */
    fun isSatoshiUnit(unit: String): Boolean = normalizedMintUnit(unit) in satoshiUnitNames

    /**
     * Never null: unknown mint units resolve to a generic code-after currency
     * (0 decimals, uppercase code as the unit label), mirroring iOS
     * GenericCurrency so custom-unit mints always format.
     */
    fun currencyForMintUnit(unit: String): WalletCurrency {
        val normalized = normalizedMintUnit(unit)
        return when {
            normalized in satoshiUnitNames -> WalletCurrencies.Satoshi
            normalized in usdUnitNames -> WalletCurrencies.Usd
            normalized in eurUnitNames -> WalletCurrencies.Eur
            else -> genericCurrency(unit)
        }
    }

    private fun normalizedMintUnit(unit: String): String = unit.trim().lowercase()

    private fun genericCurrency(unit: String): WalletCurrency {
        val code = unit.trim().uppercase().ifEmpty { "SAT" }
        return WalletCurrency(
            code = code,
            symbol = "",
            decimals = 0,
            displayName = code,
            symbolPosition = CurrencySymbolPosition.After,
        )
    }
}
