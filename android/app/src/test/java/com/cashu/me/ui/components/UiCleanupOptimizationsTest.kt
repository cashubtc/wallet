package com.cashu.me.ui.components

import androidx.compose.ui.Modifier
import com.cashu.me.format.DateDisplay
import com.cashu.me.format.IcuDatePatternsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Verifies the caching, allocation, and formatting optimizations across
 * [DateDisplay], [formatRelativeTimestamp], and [withHostBreaks].
 */
class UiCleanupOptimizationsTest {
    @get:Rule
    val icu = IcuDatePatternsRule()

    private val zone = ZoneOffset.UTC
    private val nowMillis = Instant.parse("2026-08-02T15:30:00Z").toEpochMilli()

    @Test
    fun `dateLocale caches one Locale per region across languages`() {
        val fromGerman = DateDisplay.dateLocale(Locale.GERMANY)
        val fromEnglishGermany = DateDisplay.dateLocale(Locale.forLanguageTag("en-DE"))
        assertEquals(Locale.forLanguageTag("en-DE"), fromGerman)
        assertSame(fromGerman, fromEnglishGermany)

        val fromUs = DateDisplay.dateLocale(Locale.US)
        val fromSpanishUs = DateDisplay.dateLocale(Locale.forLanguageTag("es-US"))
        assertEquals(Locale.US, fromUs)
        assertSame(fromUs, fromSpanishUs)

        val noRegion = DateDisplay.dateLocale(Locale.FRENCH)
        assertEquals(Locale.ENGLISH, noRegion)
        assertSame(noRegion, DateDisplay.dateLocale(Locale.GERMAN))
    }

    @Test
    fun `dateDisplay and relative timestamps reuse zoned time accurately across clocks`() {
        val at = Instant.parse("2026-12-30T14:09:05Z").toEpochMilli()
        val us12 = DateDisplay(locale = Locale.US, uses24HourClock = false, zone = zone)
        val us24 = DateDisplay(locale = Locale.US, uses24HourClock = true, zone = zone)
        val ukNull = DateDisplay(locale = Locale.UK, uses24HourClock = null, zone = zone)

        assertEquals("Dec 30, 2026 at 2:09 PM", us12.dateAndTime(at))
        assertEquals("Dec 30, 2026 at 2:09:05 PM", us12.dateAndTimeWithSeconds(at))
        assertEquals("Dec 30, 2026 at 14:09", us24.dateAndTime(at))
        assertEquals("Dec 30, 2026 at 14:09:05", us24.dateAndTimeWithSeconds(at))
        assertEquals("30 Dec 2026 at 14:09", ukNull.dateAndTime(at))
        assertEquals("30 Dec 2026 at 14:09:05", ukNull.dateAndTimeWithSeconds(at))

        assertEquals("Now", formatRelativeTimestamp(nowMillis - TimeUnit.SECONDS.toMillis(30), nowMillis, us12))
        assertEquals("10 min ago", formatRelativeTimestamp(nowMillis - TimeUnit.MINUTES.toMillis(10), nowMillis, us12))
        assertEquals("9:30 AM", formatRelativeTimestamp(Instant.parse("2026-08-02T09:30:00Z").toEpochMilli(), nowMillis, us12))
        assertEquals("Yesterday 10:15 PM", formatRelativeTimestamp(Instant.parse("2026-08-01T22:15:00Z").toEpochMilli(), nowMillis, us12))
        assertEquals("May 22", formatRelativeTimestamp(Instant.parse("2026-05-22T12:00:00Z").toEpochMilli(), nowMillis, us12))
        assertEquals("Dec 22, 2025", formatRelativeTimestamp(Instant.parse("2025-12-22T12:00:00Z").toEpochMilli(), nowMillis, us12))
    }

    @Test
    fun `withHostBreaks returns original string reference when no break points exist`() {
        val sentence = "This token has not been claimed yet."
        val numbers = "Version 1.4.0, 2.5 sat."
        val nonLetterHyphens = "step-1 and -leading and trailing-"
        val plain = "Insufficient balance"

        assertSame(sentence, withHostBreaks(sentence))
        assertSame(numbers, withHostBreaks(numbers))
        assertSame(nonLetterHyphens, withHostBreaks(nonLetterHyphens))
        assertSame(plain, withHostBreaks(plain))
    }

    @Test
    fun `withHostBreaks still breaks hosts and plainTextSemantics skips unchanged strings`() {
        val z = '\u200B'
        val host = "mint.northwind-industries.example.com"
        val broken = withHostBreaks(host)
        assertEquals("mint$z.northwind-${z}industries$z.example$z.com", broken)
        assertNotSame(host, broken)

        val base = Modifier
        val plain = "This token has not been claimed yet."
        assertSame(base, base.plainTextSemantics(plain, withHostBreaks(plain)))
        assertNotSame(base, base.plainTextSemantics(host, broken))
    }
}
