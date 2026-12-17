package com.cashu.me.Core.Rails

import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLDecoder

/** BIP21 `bitcoin:` URIs: the amount part the rails need, built and read. */
object Bip21 {
    private const val SatsPerBitcoin = 100_000_000L

    data class Parsed(val address: String, val amountSat: Long?)

    /**
     * `bitcoin:<address>?amount=<btc>` when [amountSat] is positive, the bare
     * address otherwise. The amount is BTC with no trailing zeros and no
     * exponent, as BIP21 requires.
     */
    fun build(address: String, amountSat: Long?): String {
        val amount = amountSat?.takeIf { it > 0 } ?: return address
        return "bitcoin:$address?amount=${btcString(amount)}"
    }

    fun btcString(amountSat: Long): String =
        BigDecimal.valueOf(amountSat)
            .divide(BigDecimal.valueOf(SatsPerBitcoin), 8, RoundingMode.UNNECESSARY)
            .stripTrailingZeros()
            .toPlainString()

    /** Reads a `bitcoin:` URI; a bare string is not a URI and returns null. */
    fun parse(raw: String): Parsed? {
        val trimmed = raw.trim()
        val body = when {
            trimmed.startsWith("bitcoin://", ignoreCase = true) -> trimmed.drop("bitcoin://".length)
            trimmed.startsWith("bitcoin:", ignoreCase = true) -> trimmed.drop("bitcoin:".length)
            else -> return null
        }
        val address = body.substringBefore("?").trim()
        if (address.isEmpty()) return null
        val query = body.substringAfter("?", missingDelimiterValue = "")
        val amount = query.split("&")
            .map { it.substringBefore("=").lowercase() to it.substringAfter("=", "") }
            .firstOrNull { (key, _) -> key == "amount" }
            ?.second
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?.let(::satsFromBtc)
        return Parsed(address = address, amountSat = amount)
    }

    /** "0.001" → 100000; null for anything that is not a positive whole number of sat. */
    fun satsFromBtc(btc: String): Long? = runCatching {
        val value = BigDecimal(btc.trim())
        if (value.signum() <= 0 || value.scale() > 8) return null
        value.multiply(BigDecimal.valueOf(SatsPerBitcoin)).longValueExact()
    }.getOrNull()
}
