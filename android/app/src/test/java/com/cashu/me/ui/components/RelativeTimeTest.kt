package com.cashu.me.ui.components

import com.cashu.me.format.DateDisplay
import com.cashu.me.format.IcuDatePatternsRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

class RelativeTimeTest {
    @get:Rule
    val icu = IcuDatePatternsRule()

    private val zone: ZoneId = ZoneId.of("UTC")
    private val now: ZonedDateTime = Instant.parse("2026-08-02T12:00:00Z").atZone(zone)
    private val nowMillis = now.toInstant().toEpochMilli()

    private fun recency(ageMillis: Long): String =
        formatRelativeRecency(nowMillis - ageMillis, nowMillis, zone)

    @Test
    fun zeroAgeReadsNow() {
        assertEquals("now", recency(0))
    }

    @Test
    fun futureTimestampClampsToNow() {
        assertEquals("now", recency(-TimeUnit.MINUTES.toMillis(5)))
    }

    @Test
    fun secondsAgo() {
        assertEquals("1 sec ago", recency(TimeUnit.SECONDS.toMillis(1)))
        assertEquals("45 sec ago", recency(TimeUnit.SECONDS.toMillis(45)))
    }

    @Test
    fun minutesAgo() {
        assertEquals("1 min ago", recency(TimeUnit.MINUTES.toMillis(1)))
        assertEquals("5 min ago", recency(TimeUnit.MINUTES.toMillis(5)))
        assertEquals("59 min ago", recency(TimeUnit.MINUTES.toMillis(59)))
    }

    @Test
    fun hoursAgo() {
        assertEquals("1 hr ago", recency(TimeUnit.MINUTES.toMillis(90)))
        assertEquals("2 hr ago", recency(TimeUnit.HOURS.toMillis(2)))
    }

    @Test
    fun daysAgo() {
        assertEquals("1 day ago", recency(TimeUnit.HOURS.toMillis(25)))
        assertEquals("6 days ago", recency(TimeUnit.DAYS.toMillis(6)))
    }

    @Test
    fun weeksAgo() {
        assertEquals("1 wk ago", recency(TimeUnit.DAYS.toMillis(13)))
        assertEquals("3 wk ago", recency(TimeUnit.DAYS.toMillis(27)))
    }

    @Test
    fun monthsAgo() {
        assertEquals("1 mo ago", recency(TimeUnit.DAYS.toMillis(40)))
        assertEquals("2 mo ago", recency(TimeUnit.DAYS.toMillis(75)))
    }

    @Test
    fun yearsAgo() {
        assertEquals("1 yr ago", recency(TimeUnit.DAYS.toMillis(400)))
    }

    @Test
    fun stalePriceTimestampStaysAccurate() {
        val stale = formatRelativeRecency(
            epochMillis = nowMillis - TimeUnit.HOURS.toMillis(2),
            nowMillis = nowMillis,
            zone = zone,
        )
        assertEquals("2 hr ago", stale)
    }

    @Test
    fun relativeTimestampFormatsAllRangesForUsLocale() {
        val us24 = DateDisplay(locale = Locale.US, uses24HourClock = true, zone = zone)
        fun at(iso: String) = formatRelativeTimestamp(Instant.parse(iso).toEpochMilli(), nowMillis, us24)
        assertEquals(
            "Now",
            formatRelativeTimestamp(nowMillis - TimeUnit.SECONDS.toMillis(30), nowMillis, us24),
        )
        assertEquals(
            "15 min ago",
            formatRelativeTimestamp(nowMillis - TimeUnit.MINUTES.toMillis(15), nowMillis, us24),
        )
        assertEquals("09:30", at("2026-08-02T09:30:00Z"))
        assertEquals("Yesterday 22:15", at("2026-08-01T22:15:00Z"))
        assertEquals("May 22", at("2026-05-22T12:00:00Z"))
        assertEquals("Dec 22, 2025", at("2025-12-22T12:00:00Z"))
    }

    @Test
    fun aTimeAheadOfTheClockReadsAsItsTimeOrDateNotNow() {
        // History used to read "Now" for anything ahead of the phone's clock.
        val us12 = DateDisplay(locale = Locale.US, uses24HourClock = false, zone = zone)
        fun ahead(millis: Long) = formatRelativeTimestamp(nowMillis + millis, nowMillis, us12)
        assertEquals("Now", ahead(TimeUnit.SECONDS.toMillis(30)))
        assertEquals("12:20 PM", ahead(TimeUnit.MINUTES.toMillis(20)))
        assertEquals("Aug 5", ahead(TimeUnit.DAYS.toMillis(3)))
    }

    @Test
    fun relativeTimesFollowThePhonesClock() {
        // History used to write every time on a 24-hour clock.
        val us12 = DateDisplay(locale = Locale.US, uses24HourClock = false, zone = zone)
        fun at(iso: String) = formatRelativeTimestamp(Instant.parse(iso).toEpochMilli(), nowMillis, us12)
        assertEquals("9:30 AM", at("2026-08-02T09:30:00Z"))
        assertEquals("Yesterday 10:15 PM", at("2026-08-01T22:15:00Z"))
    }

    @Test
    fun aGermanPhoneReadsHistoryInEnglishInItsRegionsOrder() {
        // History read "März 15" and "Dez. 15 2025": German words in English order.
        val germany = DateDisplay(DateDisplay.dateLocale(Locale.GERMANY), uses24HourClock = true, zone = zone)
        val uk = DateDisplay(DateDisplay.dateLocale(Locale.UK), uses24HourClock = false, zone = zone)
        val us = DateDisplay(DateDisplay.dateLocale(Locale.US), uses24HourClock = false, zone = zone)
        fun at(iso: String, dates: DateDisplay) =
            formatRelativeTimestamp(Instant.parse(iso).toEpochMilli(), nowMillis, dates)

        assertEquals("15. Mar", at("2026-03-15T10:00:00Z", germany))
        assertEquals("15. Dec 2025", at("2025-12-15T10:00:00Z", germany))
        assertEquals("Yesterday 22:15", at("2026-08-01T22:15:00Z", germany))
        assertEquals("15 Mar", at("2026-03-15T10:00:00Z", uk))
        assertEquals("15 Dec 2025", at("2025-12-15T10:00:00Z", uk))
        assertEquals("Yesterday 10:15 pm", at("2026-08-01T22:15:00Z", uk))
        // Back to American after the others, so cached formatters stay apart.
        assertEquals("Mar 15", at("2026-03-15T10:00:00Z", us))
        assertEquals("Dec 15, 2025", at("2025-12-15T10:00:00Z", us))
    }
}
