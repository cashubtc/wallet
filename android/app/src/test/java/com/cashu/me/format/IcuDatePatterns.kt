package com.cashu.me.format

import org.junit.rules.ExternalResource
import java.util.Locale

/**
 * ICU's patterns for the skeletons the app asks for: JVM unit tests have no
 * ICU. Taken from a recent ICU (the one in current iOS), where English in
 * Germany writes "30. Dec"; older ICUs write "30 Dec". Other locales get the US
 * patterns.
 */
internal object IcuDatePatterns {
    private val us = mapOf(
        "jm" to "h:mm a", "hm" to "h:mm a", "Hm" to "HH:mm",
        "jms" to "h:mm:ss a", "hms" to "h:mm:ss a", "Hms" to "HH:mm:ss",
        "MMMd" to "MMM d", "yMMMd" to "MMM d, y",
    )
    private val uk = mapOf(
        "jm" to "HH:mm", "hm" to "h:mm a", "Hm" to "HH:mm",
        "jms" to "HH:mm:ss", "hms" to "h:mm:ss a", "Hms" to "HH:mm:ss",
        "MMMd" to "d MMM", "yMMMd" to "d MMM y",
    )
    private val germany = uk + mapOf("MMMd" to "d. MMM", "yMMMd" to "d. MMM y")

    private val byLocale = mapOf(
        "en-US" to us,
        "en-GB" to uk,
        "en-DE" to germany,
        "de-DE" to germany,
    )

    fun pattern(locale: Locale, skeleton: String): String =
        (byLocale[locale.toLanguageTag()] ?: us).getValue(skeleton)
}

/**
 * Puts [IcuDatePatterns] in ICU's place for a test class, and leaves the
 * phone's clock unset (following the locale) afterwards.
 */
class IcuDatePatternsRule : ExternalResource() {
    private lateinit var previous: (Locale, String) -> String

    override fun before() {
        previous = DateDisplay.bestPattern
        DateDisplay.bestPattern = IcuDatePatterns::pattern
    }

    override fun after() {
        DateDisplay.bestPattern = previous
        DateDisplay.systemUses24HourClock = null
    }
}
