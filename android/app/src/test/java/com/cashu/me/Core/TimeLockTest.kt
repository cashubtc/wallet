package com.cashu.me.Core

import com.cashu.me.Models.PendingReceiveToken
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.cashudevkit.Conditions
import org.cashudevkit.SpendingConditions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Time-locked ecash ([TimeLock]): NUT-11 locktime with no refund key, kept
 * until it unlocks. iOS parity: `TimeLockTests` in TokenServiceTests.swift.
 */
class TimeLockTest {

    // MARK: - Reading a token's spending conditions

    @Test
    fun noneForPlainEcash() {
        // CDK leaves proofs without NUT-10 secrets out of spendingConditions().
        assertEquals(TimeLock.None, lock(emptyList()))
    }

    @Test
    fun noneForALockThatNeverRunsOut() {
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = null))))
        assertEquals(TimeLock.None, lock(listOf(SpendingConditions.P2pk(Nobody, null))))
    }

    @Test
    fun untilTheLocktimePlusTheMintsClockMargin() {
        val locktime = Now / 1_000 + 3 * 86_400
        assertEquals(
            TimeLock.Until(locktime * 1_000 + TimeLock.MintClockMarginMillis),
            lock(listOf(p2pk(locktime = locktime))),
        )
    }

    @Test
    fun waitsOutTheMintsClockMarginJustAfterTheLocktime() {
        val locktime = Now / 1_000 - 30
        assertEquals(
            TimeLock.Until(locktime * 1_000 + TimeLock.MintClockMarginMillis),
            lock(listOf(p2pk(locktime = locktime))),
        )
    }

    @Test
    fun openOnceTheLockAndTheMarginHaveRunOut() {
        assertEquals(TimeLock.Open, lock(listOf(p2pk(locktime = Now / 1_000 - 3_600))))
        // Exactly at locktime + margin the mint's clock is past the locktime too.
        val locktime = Now / 1_000 - TimeLock.MintClockMarginMillis / 1_000
        assertEquals(TimeLock.Open, lock(listOf(p2pk(locktime = locktime))))
    }

    @Test
    fun noneWithARefundKey() {
        // After the locktime only the refund key may spend it: not anyone's to keep.
        val locktime = Now / 1_000 + 86_400
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = locktime, refundKeys = listOf(OtherKey)))))
    }

    @Test
    fun noneWhenLockedToOurOwnKey() {
        // The usual P2PK path receives it now, with our signature.
        val locktime = Now / 1_000 + 86_400
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = locktime)), ownKey = Nobody))
        // Our key among the extra multisig keys counts too.
        assertEquals(
            TimeLock.None,
            lock(listOf(p2pk(locktime = locktime, pubkeys = listOf(OtherKey))), ownKey = OtherKey),
        )
    }

    @Test
    fun noneForAnHtlcEvenWithALocktime() {
        val htlc = SpendingConditions.Htlc(
            "a".repeat(64),
            conditions(locktime = Now / 1_000 + 86_400),
        )
        assertEquals(TimeLock.None, lock(listOf(htlc)))
    }

    @Test
    fun noneTooFarAhead() {
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = Now / 1_000 + 400 * 86_400))))
        // A locktime no clock will reach.
        assertEquals(
            TimeLock.None,
            lock(listOf(SpendingConditions.P2pk(Nobody, conditions(locktime = null, rawLocktime = ULong.MAX_VALUE)))),
        )
    }

    @Test
    fun keptUpToThirtyOneDaysAhead() {
        val lastKept = (Now + TimeLock.FurthestAheadMillis - TimeLock.MintClockMarginMillis) / 1_000
        assertEquals(
            TimeLock.Until(Now + TimeLock.FurthestAheadMillis),
            lock(listOf(p2pk(locktime = lastKept))),
        )
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = lastKept + 1))))
    }

    @Test
    fun mixedLocksArriveWithTheLatest() {
        val sooner = Now / 1_000 + 86_400
        val later = Now / 1_000 + 3 * 86_400
        assertEquals(
            TimeLock.Until(later * 1_000 + TimeLock.MintClockMarginMillis),
            lock(listOf(p2pk(locktime = sooner), p2pk(locktime = later))),
        )
        // One run out and one not: not yet.
        assertEquals(
            TimeLock.Until(later * 1_000 + TimeLock.MintClockMarginMillis),
            lock(listOf(p2pk(locktime = Now / 1_000 - 86_400), p2pk(locktime = later))),
        )
    }

    @Test
    fun mixedWithAnyOtherKindOfLockIsNotTimeLocked() {
        val locktime = Now / 1_000 + 86_400
        val htlc = SpendingConditions.Htlc("a".repeat(64), null)
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = locktime), p2pk(locktime = null))))
        assertEquals(TimeLock.None, lock(listOf(p2pk(locktime = locktime), htlc)))
        assertEquals(TimeLock.None, lock(listOf(htlc, p2pk(locktime = locktime))))
        assertEquals(
            TimeLock.None,
            lock(listOf(p2pk(locktime = locktime), p2pk(locktime = locktime, refundKeys = listOf(OtherKey)))),
        )
    }

    // MARK: - Arrival text

    @Test
    fun arrivalTextNamesTheTimeTodayAndTomorrow() {
        val now = at(2026, 12, 4, 10, 0)
        assertEquals("today at 14:05", arrival(at(2026, 12, 4, 14, 5), now))
        assertEquals("tomorrow at 09:00", arrival(at(2026, 12, 5, 9, 0), now))
    }

    @Test
    fun arrivalTextNamesTheDayFurtherAhead() {
        val now = at(2026, 12, 4, 10, 0)
        assertEquals("Tuesday 8 December", arrival(at(2026, 12, 8, 9, 0), now))
        // Two days ahead is past tomorrow, even a minute after midnight.
        assertEquals("Sunday 6 December", arrival(at(2026, 12, 6, 0, 1), at(2026, 12, 4, 23, 59)))
    }

    @Test
    fun arrivalTextFollowsTheLocaleAndTimeZone() {
        val now = at(2026, 12, 4, 10, 0)
        assertEquals(
            "Tuesday, December 8",
            TimeLock.arrivalText(
                at(2026, 12, 8, 9, 0),
                nowEpochMillis = now,
                zone = ZoneOffset.UTC,
                locale = Locale.US,
                weekdayDayMonthPattern = { "EEEE, MMMM d" },
            ),
        )
        // 23:30 UTC is half past midnight the next day in Stockholm.
        assertEquals(
            "tomorrow at 00:30",
            arrival(at(2026, 12, 4, 23, 30), now, zone = ZoneId.of("Europe/Stockholm")),
        )
    }

    @Test
    fun datesAreInEnglishLikeTheRestOfTheAppInThePhonesRegion() {
        // A German phone: English words, as every sentence around them is.
        assertEquals(Locale.forLanguageTag("en-DE"), TimeLock.dateLocale(Locale.GERMANY))
        assertEquals(Locale.US, TimeLock.dateLocale(Locale.US))
        assertEquals(Locale.forLanguageTag("en-SE"), TimeLock.dateLocale(Locale.forLanguageTag("sv-SE")))
        // No region set: plain English.
        assertEquals(Locale.ENGLISH, TimeLock.dateLocale(Locale.FRENCH))
    }

    @Test
    fun arrivalTextFollowsThePhonesClockRatherThanTheLocales() {
        val now = at(2026, 12, 4, 10, 0)
        val unlocks = at(2026, 12, 4, 14, 5)
        fun on(clock: String) = TimeLock.arrivalText(
            unlocks,
            nowEpochMillis = now,
            zone = ZoneOffset.UTC,
            locale = Locale.US,
            timePattern = { clock },
        )
        // An American phone switched to 24 hours, and a 12-hour one.
        assertEquals("today at 14:05", on("HH:mm"))
        assertEquals("today at 2:05 PM", on("h:mm a"))
    }

    @Test
    fun arrivalStandsAloneWithACapitalAsARowValue() {
        assertEquals("Today at 14:05", "today at 14:05".asArrivalValue())
        assertEquals("Tuesday 8 December", "Tuesday 8 December".asArrivalValue())
    }

    @Test
    fun refusalSaysWhenItCanBeReceived() {
        val error = TimeLockedEcashException(at(2026, 12, 8, 9, 0), arrivalText = "Tuesday 8 December")
        assertEquals(
            "This ecash is locked by the sender until Tuesday 8 December. It can be received from then.",
            error.message,
        )
    }

    // MARK: - Claiming kept ecash on the day

    @Test
    fun settledTokensAreTheKeptOnesWhoseLockHasRunOut() {
        val unlocked = pending("unlocked", unlocksAt = Now - 1)
        val locked = pending("locked", unlocksAt = Now + 60_000)
        val receiveLater = pending("receive-later", unlocksAt = null)

        assertEquals(
            listOf(unlocked),
            settledTimeLockedTokens(listOf(unlocked, locked, receiveLater), Now) { true },
        )
    }

    @Test
    fun aRequestPaymentFromAMintNotAddedStillWaitsForConsent() {
        val fromUnknownMint = pending("request", unlocksAt = Now - 1, processedId = "event", mintUrl = UnknownMint)
        val fromKnownMint = pending("request-known", unlocksAt = Now - 1, cashuRequestId = "request-1")
        // A token the user kept themselves was approved when they kept it.
        val keptFromUnknownMint = pending("kept", unlocksAt = Now - 1, mintUrl = UnknownMint)

        assertEquals(
            listOf(fromKnownMint, keptFromUnknownMint),
            settledTimeLockedTokens(listOf(fromUnknownMint, fromKnownMint, keptFromUnknownMint), Now) {
                it != UnknownMint
            },
        )
    }

    @Test
    fun theNextClaimIsTimedToTheSoonestUnlockStillAhead() {
        val tokens = listOf(
            pending("past", unlocksAt = Now - 1),
            pending("later", unlocksAt = Now + 3_600_000),
            pending("sooner", unlocksAt = Now + 60_000),
            pending("receive-later", unlocksAt = null),
        )
        assertEquals(Now + 60_000, nextTimeLockedUnlock(tokens, Now))
        assertNull(nextTimeLockedUnlock(tokens.take(1), Now))
    }

    // MARK: - Fixtures

    private fun lock(conditions: List<SpendingConditions>, ownKey: String? = null): TimeLock =
        TimeLock.of(conditions, nowEpochMillis = Now, isOwnKey = { it == ownKey })

    private fun p2pk(
        locktime: Long?,
        refundKeys: List<String> = emptyList(),
        pubkeys: List<String> = emptyList(),
    ): SpendingConditions = SpendingConditions.P2pk(
        Nobody,
        conditions(locktime = locktime, refundKeys = refundKeys, pubkeys = pubkeys),
    )

    private fun conditions(
        locktime: Long?,
        refundKeys: List<String> = emptyList(),
        pubkeys: List<String> = emptyList(),
        rawLocktime: ULong? = locktime?.toULong(),
    ) = Conditions(
        locktime = rawLocktime,
        pubkeys = pubkeys,
        refundKeys = refundKeys,
        numSigs = null,
        sigFlag = 0u,
        numSigsRefund = null,
    )

    private fun pending(
        id: String,
        unlocksAt: Long?,
        cashuRequestId: String? = null,
        processedId: String? = null,
        mintUrl: String = KnownMint,
    ) = PendingReceiveToken(
        tokenId = id,
        token = "cashuA$id",
        amount = 1_000,
        dateEpochMillis = Now - 86_400_000,
        mintUrl = mintUrl,
        unit = "eur",
        cashuRequestId = cashuRequestId,
        processedId = processedId,
        unlocksAtEpochMillis = unlocksAt,
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun arrival(unlocksAt: Long, now: Long, zone: ZoneId = ZoneOffset.UTC): String =
        TimeLock.arrivalText(
            unlocksAt,
            nowEpochMillis = now,
            zone = zone,
            locale = Locale.UK,
            weekdayDayMonthPattern = { "EEEE d MMMM" },
        )

    private companion object {
        /** hash_to_curve of a phrase: a point whose private key nobody knows (the key magical.cash locks to). */
        const val Nobody = "02f0f27f710c79ade73873120146fe0b4c9a32dd34895f6571905470d59246c730"

        /** secp256k1's generator: any other valid point, standing in for a key of our own or a refund key. */
        const val OtherKey = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"

        const val Now = 1_800_000_000_000L
        const val KnownMint = "https://mint.example.com"
        const val UnknownMint = "https://unknown.example.com"
    }
}
