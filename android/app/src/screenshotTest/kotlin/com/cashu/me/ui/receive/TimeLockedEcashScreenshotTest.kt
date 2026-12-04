package com.cashu.me.ui.receive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.TimeLock
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.pendingReceiveTokenTransactions
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.InspectorRowStyle
import com.cashu.me.ui.components.TransactionRow
import com.cashu.me.ui.components.TransactionRowModel
import com.cashu.me.ui.components.formatRelativeTimestamp
import com.cashu.me.ui.theme.CashuTheme
import java.time.ZoneOffset
import java.util.Locale

// Time-locked ecash, demo data beside the worst realistic case (the iOS debug
// catalog's `time-locked-*` pages). Every value enters where the app's does:
// the decoded token, the fee preview, and the kept tokens History is built
// from, at a fixed "now" so the dates hold still. Distinct viewport sizes keep
// Layoutlib from reusing a cached layer across previews.

/** Friday 4 December 2026, 10:00 UTC. */
private const val NOW = 1_796_378_400_000L
private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR
private const val KNOWN_MINT = "https://testnut.cashu.space"
private const val UNKNOWN_MINT = "https://mint.northwind-industries-holdings.example.com/Bitcoin"
/** A key nobody holds, as a time-locking sender uses. */
private const val NOBODY = "02f0f27f710c79ade73873120146fe0b4c9a32dd34895f6571905470d59246c730"
private const val LONG_MEMO =
    "Slot Money payout for Aleksandra Wiśniewska-Kowalczyk: your fiat win settles in 3 to 5 " +
        "business days. Thanks for playing at magical.cash!"

/** The date as a phone set to [phone] shows it: English words in that region's order. */
private fun arrival(phone: Locale): (Long) -> String = {
    TimeLock.arrivalText(it, nowEpochMillis = NOW, zone = ZoneOffset.UTC, locale = TimeLock.dateLocale(phone))
}

/** Tuesday 8 December, 14:09. */
private const val DEMO_UNLOCK = NOW + 4 * DAY + 4 * HOUR + 9 * 60_000L
/** Wednesday 30 December: the longest weekday and month a lock can run to from here. */
private const val LONGEST_UNLOCK = NOW + 26 * DAY + 4 * HOUR + 9 * 60_000L

@PreviewTest
@Preview(name = "time-locked-receive-demo", widthDp = 390, heightDp = 844)
@Composable
fun timeLockedReceiveDemoScreenshot() {
    TimeLockedReceive(Receive.Demo)
}

// A lock of a few hours: the Available row names the time.
@PreviewTest
@Preview(name = "time-locked-receive-today", widthDp = 390, heightDp = 850)
@Composable
fun timeLockedReceiveTodayScreenshot() {
    TimeLockedReceive(Receive.Today)
}

@PreviewTest
@Preview(name = "time-locked-receive-kept", widthDp = 390, heightDp = 845)
@Composable
fun timeLockedReceiveKeptScreenshot() {
    TimeLockedReceive(Receive.Demo, alreadyKept = true)
}

// At 320 dp or the largest font the page outgrows the screen; the fix for
// that (the middle scrolls, Receive stays pinned) is in its own change, for
// every token, and these sizes come back with it.
@PreviewTest
@Preview(name = "time-locked-receive-worst", widthDp = 390, heightDp = 846)
@Composable
fun timeLockedReceiveWorstScreenshot() {
    TimeLockedReceive(Receive.Worst)
}

// The first frame, while the mint's fee preview is on its way.
@PreviewTest
@Preview(name = "time-locked-receive-worst-loading", widthDp = 390, heightDp = 846)
@Composable
fun timeLockedReceiveWorstLoadingScreenshot() {
    TimeLockedReceive(Receive.Worst, loading = true)
}

@PreviewTest
@Preview(name = "time-locked-receive-rtl", widthDp = 390, heightDp = 848)
@Composable
fun timeLockedReceiveRtlScreenshot() {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        TimeLockedReceive(Receive.Demo)
    }
}

@PreviewTest
@Preview(name = "time-locked-history-demo", widthDp = 390, heightDp = 400)
@Composable
fun timeLockedHistoryDemoScreenshot() {
    TimeLockedHistory(worst = false, locale = Locale.US)
}

@PreviewTest
@Preview(name = "time-locked-history-worst", widthDp = 390, heightDp = 1100)
@Preview(name = "time-locked-history-worst-compact-large-text", widthDp = 320, heightDp = 2000, fontScale = 2f)
@Composable
fun timeLockedHistoryWorstScreenshot() {
    TimeLockedHistory(worst = true, locale = Locale.GERMANY)
}

@PreviewTest
@Preview(name = "time-locked-history-status", widthDp = 320, heightDp = 420, fontScale = 2f)
@Composable
fun timeLockedHistoryStatusScreenshot() {
    // The receipt's Status row as TransactionReceiptSheet swaps it in while locked.
    Frame {
        Column(Modifier.padding(CashuTheme.spacing.comfortable)) {
            InspectorRow(
                label = "Status",
                value = "Locked until ${arrival(Locale.FRANCE)(LONGEST_UNLOCK)}",
                style = InspectorRowStyle.History,
            )
            HorizontalDivider()
            InspectorRow(label = "Mint", value = "mint.northwind-industries-holdings.example.com", style = InspectorRowStyle.History)
        }
    }
}

private enum class Receive { Demo, Worst, Today }

@Composable
private fun TimeLockedReceive(data: Receive, alreadyKept: Boolean = false, loading: Boolean = false) {
    val worst = data == Receive.Worst
    val info = TokenInfo(
        amount = if (worst) 123_456_789L else 2_100L,
        mint = if (worst) UNKNOWN_MINT else KNOWN_MINT,
        unit = "sat",
        memo = if (worst) LONG_MEMO else "Slot Money win",
        proofCount = 1,
    )
    val timeLock = TimeLock.Until(
        when (data) {
            Receive.Demo -> DEMO_UNLOCK
            Receive.Worst -> LONGEST_UNLOCK
            Receive.Today -> NOW + 4 * HOUR + 9 * 60_000L
        },
    )
    val parsed = TokenParseOutcome.Ok(token = "cashuAfixture", info = info)
    Frame {
        ConfirmContent(
            parsed = parsed,
            review = TokenReview(
                token = parsed.token,
                info = info,
                fee = if (worst) 3L else 0L,
                p2pkLock = P2PKLockState.Locked(listOf(NOBODY), claimable = false),
                timeLock = timeLock,
            ).takeUnless { loading },
            isLoadingFee = loading,
            formatter = AmountFormatter(Locale.US),
            fiatPrice = 68_859.23,
            currencyCode = "USD",
            useBitcoinSymbol = true,
            amountPrimary = AmountDisplayPrimary.Sats,
            onFlipPrimary = {},
            mintTrust = ReceiveMintTrust(
                host = if (worst) "mint.northwind-industries-holdings.example.com" else "testnut.cashu.space",
                mintKnown = !worst,
            ),
            mintName = if (worst) "mint.northwind-industries-holdings.example.com" else "Testnut",
            timeLock = timeLock,
            alreadyKept = alreadyKept,
            onClose = {},
            onReceive = {},
            onRetryFee = {},
            onKeepUntilUnlocked = {},
            secondaryActionText = "Receive later",
            onSecondaryAction = {},
            arrivalText = arrival(if (worst) Locale.GERMANY else Locale.US),
        )
    }
}

@Composable
private fun TimeLockedHistory(worst: Boolean, locale: Locale) {
    val kept = if (worst) {
        listOf(
            keep(0, 123_456_789L, LONGEST_UNLOCK, UNKNOWN_MINT, memo = LONG_MEMO),
            // Just past midnight, and just before it.
            keep(1, 2_100L, NOW + 14 * HOUR + 5 * 60_000L),
            keep(2, 21L, NOW + 13 * HOUR + 58 * 60_000L),
            keep(3, 123_456L, NOW + 9 * DAY, UNKNOWN_MINT, unit = "eur"),
        ) + (2..9).map { keep(3 + it, 1_000L * it, NOW + it * DAY + 8 * HOUR + 45 * 60_000L) }
    } else {
        listOf(keep(0, 2_100L, DEMO_UNLOCK, memo = "Slot Money win"))
    }
    val formatter = AmountFormatter(locale)
    val rows = pendingReceiveTokenTransactions(kept, nowEpochMillis = NOW, arrivalText = arrival(locale))
    Frame {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            rows.forEach { tx ->
                TransactionRow(
                    model = TransactionRowModel(
                        transaction = tx,
                        title = TransactionDisplay.title(tx),
                        timestamp = formatRelativeTimestamp(tx.dateEpochMillis, NOW, ZoneOffset.UTC, locale),
                        primaryAmount = if (tx.unit == "sat") {
                            formatter.formatWalletSats(tx.amount, useBitcoinSymbol = true)
                        } else {
                            CurrencyAmount(tx.amount, CurrencyRegistry.currencyForMintUnit(tx.unit)).formatted()
                        },
                        secondaryAmount = null,
                    ),
                    onClick = {},
                )
                HorizontalDivider()
            }
        }
    }
}

private fun keep(
    index: Int,
    amount: Long,
    unlocksAt: Long,
    mint: String = KNOWN_MINT,
    unit: String = "sat",
    memo: String? = null,
) = PendingReceiveToken(
    tokenId = "time-locked-$index",
    token = "cashuAfixture$index",
    amount = amount,
    dateEpochMillis = NOW - (index + 1) * 90_000L,
    mintUrl = mint,
    unit = unit,
    memo = memo,
    unlocksAtEpochMillis = unlocksAt,
)

@Composable
private fun Frame(content: @Composable () -> Unit) {
    CashuTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            content()
        }
    }
}
