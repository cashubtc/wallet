package com.cashu.me.format

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class DateDisplayTest {
    @get:Rule
    val icu = IcuDatePatternsRule()

    private val at = Instant.parse("2026-12-30T14:09:05Z").toEpochMilli()

    private fun dates(locale: Locale, uses24HourClock: Boolean?) =
        DateDisplay(locale = locale, uses24HourClock = uses24HourClock, zone = ZoneOffset.UTC)

    @Test
    fun timesFollowThePhonesClockRatherThanTheLanguages() {
        // An American phone switched to 24 hours, and a 12-hour one.
        assertEquals("14:09", dates(Locale.US, uses24HourClock = true).time(at))
        assertEquals("2:09 PM", dates(Locale.US, uses24HourClock = false).time(at))
        // A British phone switched to 12 hours, and a 24-hour one.
        assertEquals("2:09 pm", dates(Locale.UK, uses24HourClock = false).time(at))
        assertEquals("14:09", dates(Locale.UK, uses24HourClock = true).time(at))
        // Seconds too.
        assertEquals("14:09:05", dates(Locale.US, uses24HourClock = true).timeWithSeconds(at))
        assertEquals("2:09:05 PM", dates(Locale.US, uses24HourClock = false).timeWithSeconds(at))
    }

    @Test
    fun withTheClockUnreadTimesFollowTheLanguage() {
        // Tests and previews, before the app has read the phone's setting.
        assertEquals("2:09 PM", dates(Locale.US, uses24HourClock = null).time(at))
        assertEquals("14:09", dates(Locale.UK, uses24HourClock = null).time(at))
    }

    @Test
    fun theClockIsReadFromThePhonesSettingByDefault() {
        DateDisplay.systemUses24HourClock = true
        assertEquals("14:09", DateDisplay(locale = Locale.US, zone = ZoneOffset.UTC).time(at))
        DateDisplay.systemUses24HourClock = false
        assertEquals("2:09 PM", DateDisplay(locale = Locale.US, zone = ZoneOffset.UTC).time(at))
    }

    @Test
    fun datesAreInEnglishLikeTheRestOfTheAppInThePhonesRegion() {
        // A German phone: English words, as every sentence around them is.
        assertEquals(Locale.forLanguageTag("en-DE"), DateDisplay.dateLocale(Locale.GERMANY))
        assertEquals(Locale.US, DateDisplay.dateLocale(Locale.US))
        assertEquals(Locale.UK, DateDisplay.dateLocale(Locale.forLanguageTag("cy-GB")))
        assertEquals(Locale.forLanguageTag("en-SE"), DateDisplay.dateLocale(Locale.forLanguageTag("sv-SE")))
        // No region set: plain English.
        assertEquals(Locale.ENGLISH, DateDisplay.dateLocale(Locale.FRENCH))
    }

    @Test
    fun aDateReadsInTheOrderOfThePhonesRegionAsOnIos() {
        // iOS on a German phone: "30. Dec 2026 at 14:09". It read "Dez. 30" in History.
        val germany = dates(DateDisplay.dateLocale(Locale.GERMANY), uses24HourClock = true)
        assertEquals("30. Dec", germany.monthDay(at))
        assertEquals("30. Dec 2026", germany.date(at))
        assertEquals("30. Dec 2026 at 14:09", germany.dateAndTime(at))
        // iOS on a British phone set to 12 hours: "30 Dec 2026 at 2:09 pm".
        val uk = dates(DateDisplay.dateLocale(Locale.UK), uses24HourClock = false)
        assertEquals("30 Dec 2026 at 2:09 pm", uk.dateAndTime(at))
    }

    @Test
    fun theLocaleIsEnglishForThePhonesRegionByDefault() {
        val phone = Locale.getDefault()
        assertEquals(DateDisplay.dateLocale(phone), DateDisplay().locale)
        assertEquals("en", DateDisplay().locale.language)
    }

    @Test
    fun aDateAndTimeReadsAsOnIos() {
        // iOS: date.formatted(date: .abbreviated, time: .shortened), and time: .standard.
        val us12 = dates(Locale.US, uses24HourClock = false)
        assertEquals("Dec 30, 2026 at 2:09 PM", us12.dateAndTime(at))
        assertEquals("Dec 30, 2026 at 2:09:05 PM", us12.dateAndTimeWithSeconds(at))
        val us24 = dates(Locale.US, uses24HourClock = true)
        assertEquals("Dec 30, 2026 at 14:09", us24.dateAndTime(at))
        assertEquals("Dec 30, 2026", us24.date(at))
        assertEquals("Dec 30", us24.monthDay(at))
    }
}
