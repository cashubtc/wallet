package com.cashu.me.Core

import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.WalletTransaction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.cashudevkit.SpendingConditions

/**
 * Time-locked ecash: proofs locked (NUT-11) to a key nobody here holds, with a
 * locktime and no refund key. Until the locktime the mint lets no one spend
 * them; after it, anyone holding the token can, with no signature at all. A
 * sender can hand it over now and have it arrive on a day: magical.cash's Slot
 * Money pays its fiat wins this way, "settles in 3 to 5 business days".
 *
 * The wallet keeps such a token as pending ecash and claims it once the lock
 * has run out ([WalletManager.claimSettledTimeLockedTokens]), instead of
 * refusing it as locked to a stranger (iOS `TimeLock` parity).
 */
sealed interface TimeLock {
    /**
     * Not time-locked: the usual rules apply (unlocked, locked to our own key,
     * or locked to a stranger for good).
     */
    data object None : TimeLock

    /** Every lock on it has run out: anyone may spend it, no key needed. */
    data object Open : TimeLock

    /** Locked until this moment, then anyone holding it may spend it. */
    data class Until(val unlocksAtEpochMillis: Long) : TimeLock

    companion object {
        /**
         * The mint counts a lock as run out only once its own clock is past the
         * locktime, and that clock may lag the phone's. Claims wait this long
         * past the locktime.
         */
        const val MintClockMarginMillis: Long = 120_000L

        /**
         * Further ahead than this a timelock isn't kept as pending: ecash
         * "arriving" in years is more likely spam or a mistake than a payment,
         * and pending ecash shouldn't pile up.
         */
        const val FurthestAheadMillis: Long = 31L * 24 * 60 * 60 * 1_000

        /** Locktimes past the year 9999 are nonsense; they also keep the millisecond math in range. */
        private const val MaxLocktimeSeconds: Long = 253_402_300_799L

        /** Decodes [token] with CDK and reads its spending conditions. */
        fun of(
            token: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
            isOwnKey: (String) -> Boolean,
        ): TimeLock = of(TokenParser.spendingConditions(token), nowEpochMillis, isOwnKey)

        /**
         * [conditions] are the token's distinct NUT-10 spending conditions, as
         * CDK reports them (proofs without any are left out).
         */
        fun of(
            conditions: List<SpendingConditions>,
            nowEpochMillis: Long,
            isOwnKey: (String) -> Boolean,
        ): TimeLock {
            if (conditions.isEmpty()) return None
            var latestLocktimeSeconds = 0L
            for (condition in conditions) {
                // Only P2PK with a locktime; an HTLC or a lock that never runs
                // out is not time-locked.
                val p2pk = condition as? SpendingConditions.P2pk ?: return None
                val extra = p2pk.conditions ?: return None
                val locktime = extra.locktime ?: return None
                // A refund key means only that key may spend it once the lock
                // runs out.
                if (extra.refundKeys.isNotEmpty()) return None
                // Locked to one of our own keys: the usual P2PK path receives it now.
                if (isOwnKey(p2pk.pubkey) || extra.pubkeys.any(isOwnKey)) return None
                if (locktime > MaxLocktimeSeconds.toULong()) return None
                latestLocktimeSeconds = maxOf(latestLocktimeSeconds, locktime.toLong())
            }
            val unlocksAt = latestLocktimeSeconds * 1_000 + MintClockMarginMillis
            return when {
                unlocksAt <= nowEpochMillis -> Open
                unlocksAt - nowEpochMillis > FurthestAheadMillis -> None
                else -> Until(unlocksAt)
            }
        }

        /**
         * Whether the phone is set to a 24-hour clock (Settings, Date and time),
         * read on launch and on every return to the foreground. A locale's
         * default clock isn't the phone's: an English phone can be set to
         * 24 hours. Null follows the locale, as in tests and previews. iOS's
         * formatter follows the setting by itself.
         */
        @Volatile
        var systemUses24HourClock: Boolean? = null

        /**
         * The locale a date is written in: English, as all of the app's text
         * is, in the order the phone's region writes it ("Tuesday 8 December"
         * in Germany, "Tuesday, December 8" in the US). The phone's own
         * language would put German words in an English sentence. iOS does
         * this by itself: an app in English only formats dates in English for
         * the phone's region. Once the app is translated, this is the
         * language its text is in.
         */
        fun dateLocale(phone: Locale = Locale.getDefault()): Locale =
            runCatching { Locale.Builder().setLanguage("en").setRegion(phone.country).build() }
                .getOrDefault(Locale.ENGLISH)

        /**
         * "Tuesday 8 December", or with the time when it's today or tomorrow:
         * "today at 14:05", "tomorrow at 09:00". The weekday, day and month
         * follow [locale]'s order, the time the phone's clock.
         */
        fun arrivalText(
            unlocksAtEpochMillis: Long,
            nowEpochMillis: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault(),
            locale: Locale = dateLocale(),
            weekdayDayMonthPattern: (Locale) -> String = ::localWeekdayDayMonthPattern,
            timePattern: (Locale) -> String? = ::phoneClockTimePattern,
        ): String {
            val arrives = Instant.ofEpochMilli(unlocksAtEpochMillis).atZone(zone)
            val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zone).toLocalDate()
            val day = when (arrives.toLocalDate()) {
                today -> "today"
                today.plusDays(1) -> "tomorrow"
                else -> null
            }
            return if (day != null) {
                val time = timePattern(locale)?.let { DateTimeFormatter.ofPattern(it, locale) }
                    ?: DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
                "$day at ${time.format(arrives)}"
            } else {
                DateTimeFormatter.ofPattern(weekdayDayMonthPattern(locale), locale).format(arrives)
            }
        }

        private fun localWeekdayDayMonthPattern(locale: Locale): String =
            android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM")

        /** The locale's short time on the phone's clock; null to follow the locale. */
        private fun phoneClockTimePattern(locale: Locale): String? = systemUses24HourClock?.let { uses24Hours ->
            android.text.format.DateFormat.getBestDateTimePattern(locale, if (uses24Hours) "Hm" else "hm")
                ?.takeIf { it.isNotBlank() }
        }
    }
}

/**
 * [TimeLock.arrivalText] standing on its own as a row's value, where every
 * value starts with a capital: "Today at 14:05", "Tuesday 8 December". Inside a
 * sentence ("Available today at 14:05") it stays as it is.
 */
internal fun String.asArrivalValue(): String = replaceFirstChar { it.titlecase(Locale.getDefault()) }

/**
 * Kept time-locked ecash whose lock has run out, to claim now. A payment to a
 * Cashu Request from a mint the user hasn't added still needs their consent,
 * as any held payment does, so it stays in History as ecash to claim.
 */
internal fun settledTimeLockedTokens(
    tokens: List<PendingReceiveToken>,
    nowEpochMillis: Long,
    isMintKnown: (String) -> Boolean,
): List<PendingReceiveToken> = tokens.filter { pending ->
    pending.unlocksAtEpochMillis != null &&
        !pending.isLocked(nowEpochMillis) &&
        (!pending.isCashuRequestPayment || isMintKnown(pending.mintUrl))
}

/**
 * History rows built while their ecash was still locked whose lock has run out
 * since: they still show the hourglass and "Available …" until History is
 * rebuilt.
 */
internal fun hasRunOutLocks(
    transactions: List<WalletTransaction>,
    nowEpochMillis: Long,
): Boolean = transactions.any { tx -> tx.unlocksAtEpochMillis?.let { it <= nowEpochMillis } == true }

/** When the next kept time-locked ecash unlocks, if any is still locked. */
internal fun nextTimeLockedUnlock(
    tokens: List<PendingReceiveToken>,
    nowEpochMillis: Long,
): Long? = tokens.mapNotNull { it.unlocksAtEpochMillis }.filter { it > nowEpochMillis }.minOrNull()

/** Thrown when time-locked ecash is received before its lock runs out. */
class TimeLockedEcashException(
    val unlocksAtEpochMillis: Long,
    arrivalText: String = TimeLock.arrivalText(unlocksAtEpochMillis),
) : IllegalStateException(
    "This ecash is locked by the sender until $arrivalText. It can be received from then.",
)
