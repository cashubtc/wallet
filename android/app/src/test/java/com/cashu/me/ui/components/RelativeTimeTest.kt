package com.cashu.me.ui.components

import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.IcuDatePatternsRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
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
        assertEquals("Dec 22 2025", at("2025-12-22T12:00:00Z"))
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
    fun relativeTimestampRespectsLocaleChangesAcrossCachedFormatters() {
        val sameYearDate = Instant.parse("2026-03-15T10:00:00Z").atZone(zone)
        val sameYearMillis = sameYearDate.toInstant().toEpochMilli()
        val olderYearDate = Instant.parse("2025-12-15T10:00:00Z").atZone(zone)
        val olderYearMillis = olderYearDate.toInstant().toEpochMilli()
        val us = DateDisplay(locale = Locale.US, zone = zone)
        val germany = DateDisplay(locale = Locale.GERMANY, zone = zone)

        val expectedUsSameYear = DateTimeFormatter.ofPattern("MMM d", Locale.US).format(sameYearDate)
        val expectedDeSameYear = DateTimeFormatter.ofPattern("MMM d", Locale.GERMANY).format(sameYearDate)
        val expectedUsOlder = DateTimeFormatter.ofPattern("MMM d yyyy", Locale.US).format(olderYearDate)
        val expectedDeOlder = DateTimeFormatter.ofPattern("MMM d yyyy", Locale.GERMANY).format(olderYearDate)

        assertNotEquals(expectedUsOlder, expectedDeOlder)

        assertEquals(expectedUsSameYear, formatRelativeTimestamp(sameYearMillis, nowMillis, us))
        assertEquals(expectedDeSameYear, formatRelativeTimestamp(sameYearMillis, nowMillis, germany))
        assertEquals(expectedUsOlder, formatRelativeTimestamp(olderYearMillis, nowMillis, us))
        assertEquals(expectedDeOlder, formatRelativeTimestamp(olderYearMillis, nowMillis, germany))
        // Re-verify Locale.US after Locale.GERMANY to ensure cached entries stay isolated.
        assertEquals(expectedUsOlder, formatRelativeTimestamp(olderYearMillis, nowMillis, us))
    }
}
