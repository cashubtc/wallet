package com.cashu.me.quotes

import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteRetryStatus
import com.cashu.me.model.PaymentMethodKind
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** What the wallet knows about a watched quote. Facts only: the screen decides what to show for them. */
data class WatchedMintQuote(
    val quote: MintQuoteInfo,
    val retryStatus: MintQuoteRetryStatus = MintQuoteRetryStatus(),
    /** A payment has arrived and its ecash is being issued right now. */
    val isIssuing: Boolean = false,
    /** The latest block explorer sighting of an on-chain deposit. */
    val deposit: OnchainPaymentObservation? = null,
) {
    /** A payment has arrived. Its ecash may still have to be issued. */
    val isPaid: Boolean get() = quote.mintableAmount > 0 || quote.hasSettledPayment
}

/**
 * Follows the quotes that are on screen: has this one been paid, and has it
 * been minted? Every screen gets the same policy.
 *
 * A quote is checked at once, again whenever its mint reports a change, and on
 * a timer all the while, because a subscription can go quiet without failing.
 * Checking a quote, and issuing what has been paid, is the wallet's work: it
 * finishes even when the watch ends with its screen.
 */
internal class FocusedMintQuoteMonitor(
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
) {
    private class Focus {
        var sessions = 0
        val latest = MutableStateFlow<WatchedMintQuote?>(null)
    }

    private val focused = mutableMapOf<String, Focus>()

    val isActive: Boolean get() = synchronized(focused) { focused.isNotEmpty() }

    /** The quotes a sweep can leave alone, because their screen is checking them. */
    val watchedQuoteIds: Set<String> get() = synchronized(focused) { focused.keys.toSet() }

    /**
     * Every result of checking a quote comes through here in the order the
     * checks ran, whoever asked for one, so all watchers of the quote see it.
     */
    fun publish(quote: MintQuoteInfo, retryStatus: MintQuoteRetryStatus, isIssuing: Boolean) =
        update(quote.id) { WatchedMintQuote(quote, retryStatus, isIssuing, deposit = it?.deposit) }

    fun publishDeposit(quote: MintQuoteInfo, deposit: OnchainPaymentObservation) =
        update(quote.id) { (it ?: WatchedMintQuote(quote)).copy(deposit = deposit) }

    /**
     * [monitor] for as long as the flow is collected, emitting what is known
     * about the quote. Completes when nothing more can happen to it.
     */
    fun watch(
        quoteId: String,
        changes: List<Flow<Unit>>,
        refresh: suspend (String) -> MintQuoteInfo?,
        sleep: suspend (Long) -> Unit = { delay(it) },
    ): Flow<WatchedMintQuote> = channelFlow {
        focusing(quoteId) { focus ->
            val updates = launch { focus.latest.filterNotNull().collect { send(it) } }
            monitor(quoteId, refresh, sleep, changes)
            updates.cancelAndJoin()
            // The update that ended the watch may not have been passed on yet.
            focus.latest.value?.let { send(it) }
        }
    }.conflate().distinctUntilChanged()

    /**
     * Checks the quote until nothing more can happen to it. [refresh] issues
     * whatever has been paid and returns the quote as its mint just reported
     * it, or null when the mint gave no answer; it applies the persisted
     * failure backoff, so asking early costs nothing. The [changes] only say
     * that asking is worth it; any of them may fail, end or never emit.
     */
    suspend fun monitor(
        quoteId: String,
        refresh: suspend (String) -> MintQuoteInfo?,
        sleep: suspend (Long) -> Unit = { delay(it) },
        changes: List<Flow<Unit>> = emptyList(),
    ) = focusing(quoteId) { focus ->
        coroutineScope {
            val wakeUps = Channel<Unit>(Channel.CONFLATED)
            val signals = launch {
                changes.forEach { source ->
                    launch {
                        source.catch { AppLogger.wallet.error("Watching a mint quote goes on without its updates", it) }
                            .collect { wakeUps.trySend(Unit) }
                    }
                }
                // Another watcher or a sweep may be the one that finishes it.
                focus.latest.collect { if (it?.quote?.isSettled == true) wakeUps.trySend(Unit) }
            }
            var interval: Long? = null
            while (focus.latest.value?.quote?.isSettled != true) {
                val askedAt = nowEpochMillis()
                val checked = refresh(quoteId)
                if (checked != null && MintQuoteSchedulePolicy.isComplete(checked, askedAt)) break
                interval = pollInterval(focus.latest.value?.quote ?: checked, interval)
                sleepOrWake(interval, sleep, wakeUps)
            }
            signals.cancel()
        }
    }

    private suspend fun sleepOrWake(
        interval: Long,
        sleep: suspend (Long) -> Unit,
        wakeUps: ReceiveChannel<Unit>,
    ) = coroutineScope {
        val timer = async { sleep(interval) }
        select {
            wakeUps.onReceive {}
            timer.onAwait {}
        }
        timer.cancel()
    }

    private suspend fun focusing(quoteId: String, block: suspend (Focus) -> Unit) {
        val focus = synchronized(focused) { focused.getOrPut(quoteId, ::Focus).also { it.sessions += 1 } }
        try {
            block(focus)
        } finally {
            synchronized(focused) {
                focus.sessions -= 1
                if (focus.sessions == 0) focused -= quoteId
            }
        }
    }

    private fun update(quoteId: String, transform: (WatchedMintQuote?) -> WatchedMintQuote) {
        synchronized(focused) { focused[quoteId] }?.latest?.update(transform)
    }

    private val MintQuoteInfo.isSettled: Boolean get() = MintQuoteSchedulePolicy.isSettled(this)

    companion object {
        private const val FIRST_INTERVAL_MS = 5_000L
        private const val LONGEST_INTERVAL_MS = 15_000L
        private const val ONCHAIN_INTERVAL_MS = 30_000L

        /**
         * How long to wait for a signal before asking again. A Lightning
         * payment lands in seconds or not for a while, so the wait grows by a
         * second each time; a block takes minutes. While a payment waits to be
         * issued, the wait stays short enough to retry as soon as that is due.
         */
        fun pollInterval(quote: MintQuoteInfo?, previous: Long?): Long = when {
            quote != null && quote.mintableAmount > 0 -> FIRST_INTERVAL_MS
            quote?.paymentMethod == PaymentMethodKind.Onchain -> ONCHAIN_INTERVAL_MS
            previous == null -> FIRST_INTERVAL_MS
            else -> (previous + 1_000L).coerceAtMost(LONGEST_INTERVAL_MS)
        }
    }
}
