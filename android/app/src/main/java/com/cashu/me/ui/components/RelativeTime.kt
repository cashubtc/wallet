package com.cashu.me.ui.components

import com.cashu.me.Core.DateDisplay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private data class RelativeDateFormatters(
    val sameYearDate: DateTimeFormatter,
    val differentYearDate: DateTimeFormatter,
)

private val relativeDateFormattersCache = ConcurrentHashMap<Locale, RelativeDateFormatters>()

private fun relativeDateFormatters(locale: Locale): RelativeDateFormatters =
    relativeDateFormattersCache.computeIfAbsent(locale) { loc ->
        RelativeDateFormatters(
            sameYearDate = DateTimeFormatter.ofPattern("MMM d", loc),
            differentYearDate = DateTimeFormatter.ofPattern("MMM d yyyy", loc),
        )
    }

/**
 * Smart relative timestamp matching iOS HistoryView.formatRelativeDate:
 *   under a minute: "Now"
 *   same day, under an hour: "$N min ago"
 *   same day: the time on the phone's clock ("10:57 PM", or "22:57")
 *   yesterday: "Yesterday " and the time
 *   same year: "MMM d" ("May 22")
 *   older: "MMM d yyyy"
 */
fun formatRelativeTimestamp(
    epochMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    dates: DateDisplay = DateDisplay(),
): String {
    val deltaMs = (nowMillis - epochMillis).coerceAtLeast(0)
    if (TimeUnit.MILLISECONDS.toSeconds(deltaMs) < 60) return "Now"

    val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(dates.zone)
    val thenZoned = Instant.ofEpochMilli(epochMillis).atZone(dates.zone)
    val nowDate: LocalDate = nowZoned.toLocalDate()
    val thenDate: LocalDate = thenZoned.toLocalDate()

    if (thenDate == nowDate) {
        val minutes = TimeUnit.MILLISECONDS.toMinutes(deltaMs)
        if (minutes < 60) return "$minutes min ago"
        return dates.time(epochMillis)
    }

    val formatters = relativeDateFormatters(dates.locale)
    return when {
        thenDate == nowDate.minusDays(1) -> "Yesterday ${dates.time(epochMillis)}"
        thenDate.year == nowDate.year -> formatters.sameYearDate.format(thenZoned)
        else -> formatters.differentYearDate.format(thenZoned)
    }
}

/**
 * Abbreviated relative recency matching iOS RelativeDateTimeFormatter(.abbreviated),
 * used for "Updated X ago" beside the BTC price. Always relative (never clock or
 * calendar dates) so stale values stay accurate:
 *   0 s     → "now"
 *   < 1 min → "N sec ago"
 *   < 1 hr  → "N min ago"
 *   < 1 day → "N hr ago"
 *   < 1 wk  → "N day(s) ago"
 *   < 1 mo  → "N wk ago"
 *   < 1 yr  → "N mo ago"
 *   else    → "N yr ago"
 * Future timestamps (clock skew) clamp to "now".
 */
fun formatRelativeRecency(
    epochMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val then = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val now = Instant.ofEpochMilli(nowMillis.coerceAtLeast(epochMillis)).atZone(zone)

    var cursor = then
    val years = ChronoUnit.YEARS.between(cursor, now)
    cursor = cursor.plusYears(years)
    val months = ChronoUnit.MONTHS.between(cursor, now)
    cursor = cursor.plusMonths(months)
    val days = ChronoUnit.DAYS.between(cursor, now)
    cursor = cursor.plusDays(days)
    val hours = ChronoUnit.HOURS.between(cursor, now)
    cursor = cursor.plusHours(hours)
    val minutes = ChronoUnit.MINUTES.between(cursor, now)
    cursor = cursor.plusMinutes(minutes)
    val seconds = ChronoUnit.SECONDS.between(cursor, now)

    fun ago(value: Long, singular: String, plural: String = singular): String =
        "$value ${if (value == 1L) singular else plural} ago"

    return when {
        years > 0 -> ago(years, "yr")
        months > 0 -> ago(months, "mo")
        days >= 7 -> ago(days / 7, "wk")
        days > 0 -> ago(days, "day", "days")
        hours > 0 -> ago(hours, "hr")
        minutes > 0 -> ago(minutes, "min")
        seconds > 0 -> ago(seconds, "sec")
        else -> "now"
    }
}
