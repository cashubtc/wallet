package com.cashu.me.ui.components

import com.cashu.me.format.DateDisplay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Smart relative timestamp matching iOS HistoryView.formatRelativeDate, in
 * English in the phone region's order, with times on the phone's clock:
 *   under a minute: "Now"
 *   same day, under an hour: "$N min ago"
 *   same day: the time ("10:57 PM", or "22:57")
 *   yesterday: "Yesterday " and the time
 *   same year: "May 22" (US), "22 May" (UK)
 *   older: "Dec 22, 2025" (US), "22 Dec 2025" (UK)
 * A time ahead of the phone's clock (a payment made on a phone whose clock
 * was wrong) reads as the time or date it carries, never "Now" until it comes.
 */
fun formatRelativeTimestamp(
    epochMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    dates: DateDisplay = DateDisplay(),
): String {
    val deltaMs = nowMillis - epochMillis
    if (TimeUnit.MILLISECONDS.toSeconds(abs(deltaMs)) < 60) return "Now"

    val nowDate: LocalDate = Instant.ofEpochMilli(nowMillis).atZone(dates.zone).toLocalDate()
    val thenZoned = Instant.ofEpochMilli(epochMillis).atZone(dates.zone)
    val thenDate: LocalDate = thenZoned.toLocalDate()

    if (thenDate == nowDate) {
        val minutes = TimeUnit.MILLISECONDS.toMinutes(deltaMs)
        if (minutes in 0 until 60) return "$minutes min ago"
        return dates.time(thenZoned)
    }

    return when {
        thenDate == nowDate.minusDays(1) -> "Yesterday ${dates.time(thenZoned)}"
        thenDate.year == nowDate.year -> dates.monthDay(thenZoned)
        else -> dates.date(thenZoned)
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
