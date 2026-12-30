package com.cashu.me.format

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Dates and times as the app writes them on Android, the way iOS writes them by
 * itself: in English, as all of the app's text is, in the order the phone's
 * region writes dates ([dateLocale]), with times on the phone's own clock. Each
 * is ICU's pattern for what it shows (a skeleton, like the templates and styles
 * the iOS app asks for). On an American phone:
 *
 * - [time]: "2:09 PM", or "14:09" on a 24-hour clock (iOS `timeStyle = .short`)
 * - [monthDay]: "Dec 30" (iOS template "MMMd")
 * - [date]: "Dec 30, 2026" (iOS `date: .abbreviated`)
 * - [dateAndTime]: "Dec 30, 2026 at 2:09 PM" (iOS `date: .abbreviated, time: .shortened`)
 * - [dateAndTimeWithSeconds]: "Dec 30, 2026 at 2:09:05 PM" (iOS `time: .standard`)
 */
class DateDisplay(
    val locale: Locale = dateLocale(),
    /** The phone's clock, [systemUses24HourClock]. Null follows [locale]'s own. */
    val uses24HourClock: Boolean? = systemUses24HourClock,
    val zone: ZoneId = ZoneId.systemDefault(),
) {
    fun time(epochMillis: Long): String = format(epochMillis, clockSkeleton(withSeconds = false))

    fun timeWithSeconds(epochMillis: Long): String = format(epochMillis, clockSkeleton(withSeconds = true))

    fun monthDay(epochMillis: Long): String = format(epochMillis, "MMMd")

    fun date(epochMillis: Long): String = format(epochMillis, "yMMMd")

    fun dateAndTime(epochMillis: Long): String {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
        return "${date(zoned)} at ${time(zoned)}"
    }

    fun dateAndTimeWithSeconds(epochMillis: Long): String {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
        return "${date(zoned)} at ${timeWithSeconds(zoned)}"
    }

    internal fun time(zoned: ZonedDateTime): String = format(zoned, clockSkeleton(withSeconds = false))

    internal fun timeWithSeconds(zoned: ZonedDateTime): String = format(zoned, clockSkeleton(withSeconds = true))

    internal fun monthDay(zoned: ZonedDateTime): String = format(zoned, "MMMd")

    internal fun date(zoned: ZonedDateTime): String = format(zoned, "yMMMd")

    /** The hour on the phone's clock: H is 0 to 23, h is 1 to 12 with AM and PM, j the locale's. */
    private fun clockSkeleton(withSeconds: Boolean): String = when (uses24HourClock) {
        true -> if (withSeconds) "Hms" else "Hm"
        false -> if (withSeconds) "hms" else "hm"
        null -> if (withSeconds) "jms" else "jm"
    }

    private fun format(epochMillis: Long, skeleton: String): String =
        format(Instant.ofEpochMilli(epochMillis).atZone(zone), skeleton)

    private fun format(zoned: ZonedDateTime, skeleton: String): String {
        val pattern = bestPattern(locale, skeleton)
        val formatter = formatters.computeIfAbsent(pattern to locale) {
            DateTimeFormatter.ofPattern(pattern, locale)
        }
        return formatter.format(zoned)
    }

    companion object {
        /** Where [systemUses24HourClock] is kept. The app keeps it in Compose state. */
        @Volatile
        internal var phoneClock: PhoneClock = PlainPhoneClock()

        /**
         * Whether the phone is set to a 24-hour clock (Settings, Date and time),
         * read on launch and on every return to the foreground. A language's
         * default clock isn't the phone's: an English phone can be set to 24
         * hours. Null follows the locale, as in tests and previews. iOS's
         * formatters follow the setting by themselves. The app keeps it in Compose
         * state ([phoneClock]), so a screen that shows a time redraws when it
         * changes.
         */
        var systemUses24HourClock: Boolean?
            get() = phoneClock.uses24Hours
            set(value) {
                phoneClock.uses24Hours = value
            }

        /**
         * The locale dates are written in: English, as all of the app's text is,
         * in the order the phone's region writes them ("Dec 30" in the US, "30
         * Dec" in the UK and Germany). The phone's own language would put German
         * words in an English sentence ("Dez. 30"). iOS does this by itself: an
         * app that is only in English formats dates in English for the phone's
         * region. Once the app is translated, this is the language its text is in.
         */
        fun dateLocale(phone: Locale = Locale.getDefault()): Locale =
            dateLocales.computeIfAbsent(phone.country) { region ->
                runCatching { Locale.Builder().setLanguage("en").setRegion(region).build() }
                    .getOrDefault(Locale.ENGLISH)
            }

        /**
         * ICU's pattern for a skeleton in a locale, as Android's own date formats
         * use. JVM unit tests have no ICU and set their own.
         */
        @Volatile
        internal var bestPattern: (Locale, String) -> String = ::icuBestPattern

        private val dateLocales = ConcurrentHashMap<String, Locale>()
        private val icuPatterns = ConcurrentHashMap<Pair<Locale, String>, String>()
        private val formatters = ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()

        private fun icuBestPattern(locale: Locale, skeleton: String): String =
            icuPatterns.computeIfAbsent(locale to skeleton) {
                android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
            }
    }
}

/** Holds whether the phone is set to a 24-hour clock. Null follows the locale. */
internal interface PhoneClock {
    var uses24Hours: Boolean?
}

private class PlainPhoneClock : PhoneClock {
    @Volatile
    override var uses24Hours: Boolean? = null
}
