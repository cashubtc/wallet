package com.cashu.me.rails.move

import com.cashu.me.format.CurrencyRegistry
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.SavingsMoveDirection
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.model.upserting
import com.cashu.me.rails.FeeTier
import com.cashu.me.rails.PaymentDestination
import com.cashu.me.rails.PaymentRailID
import com.cashu.me.rails.RailPaymentResult
import com.cashu.me.rails.RailQuote
import com.cashu.me.rails.RailQuoteOptions
import com.cashu.me.rails.RailQuoteRequest
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.cashu.CashuMeltDetail
import com.cashu.me.rails.cashu.CashuMeltPayment
import com.cashu.me.rails.cashu.CashuQuoteOptions
import com.cashu.me.rails.onchain.OnchainDirection
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.onchain.OnchainQuoteDetail
import com.cashu.me.rails.onchain.OnchainQuoteOptions
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.rails.onchain.OnchainWalletException
import com.cashu.me.wallet.WalletMessageSeverity
import com.cashu.me.wallet.walletMessage
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What a move needs from the mints: their list, a deposit quote, and the
 * ecash rail's melt (quote, Max, pay) with its hardening unchanged.
 * [WalletSavingsMoveMints] in the app, a fake in tests (iOS `SavingsMoveMints`).
 */
interface SavingsMoveMints {
    val mints: List<MintInfo>
    val activeMintUrl: String?

    /** The network read from the mint's deposit address, when known. */
    fun network(mintUrl: String): OnchainNetwork?

    /**
     * A new on-chain mint quote at [mintUrl]: its id and deposit address.
     * [onCreated] runs before History reloads, so the quote can be claimed by
     * a move before it could list as an address.
     */
    suspend fun createDepositQuote(mintUrl: String, onCreated: (quoteId: String, address: String) -> Unit): DepositQuote

    suspend fun quoteMelt(request: RailQuoteRequest): RailQuoteResult

    /**
     * The largest amount [mintUrl] can pay out to [address] from [balance] at
     * the speed of [feeTier] (null: the mint's first), with the fee reserve
     * and the input and swap fees the review adds; null when none.
     */
    suspend fun maxMelt(address: String, mintUrl: String, balance: Long, feeTier: FeeTier?): Long?

    suspend fun payMelt(quote: RailQuote): RailPaymentResult
}

/** A mint's on-chain deposit quote. */
data class DepositQuote(val quoteId: String, val address: String)

/** Where the records live: the wallet's store in the app, memory in tests. */
interface SavingsMoveStore {
    fun load(): List<SavingsMoveRecord>
    fun save(records: List<SavingsMoveRecord>)
}

/** A priced move, as the review shows it. */
data class SavingsMovePlan(
    val direction: SavingsMoveDirection,
    val mintUrl: String,
    /**
     * Where the money goes: the mint's deposit address (to Spending) or
     * Savings' own address (to Savings).
     */
    val address: String,
    /**
     * The paying rail's own quote: the on-chain wallet's transaction (to
     * Spending), the mint's melt (to Savings).
     */
    val result: RailQuoteResult,
    /** To Spending: the draft record holding the deposit quote. */
    val recordId: String?,
) {
    val quote: RailQuote? get() = (result as? RailQuoteResult.Quoted)?.quote

    /** The rail whose rows the review wears. */
    val railId: PaymentRailID
        get() = if (direction == SavingsMoveDirection.ToSpending) PaymentRailID.Onchain else PaymentRailID.Cashu
}

/** How a move went. */
sealed interface SavingsMoveOutcome {
    /** The money is on its way; the record is committed. */
    data class Moving(val recordId: String) : SavingsMoveOutcome

    /**
     * The Savings broadcast had no definite answer: it may be out. The same
     * signed transaction is checked again, never a new one.
     */
    data class Checking(val recordId: String, val txid: String) : SavingsMoveOutcome

    data class Failed(val failure: SavingsMoveFailure) : SavingsMoveOutcome
}

/** Why a move or its price failed, in words the screen shows as they are. */
class SavingsMoveFailure(
    message: String,
    val severity: WalletMessageSeverity = WalletMessageSeverity.Error,
    /** The money may have left: the mint hasn't confirmed either way. */
    val awaitsConfirmation: Boolean = false,
    /** Moving again needs a new quote. */
    val requiresFreshQuote: Boolean = false,
) : Exception(message) {
    override val message: String get() = super.message.orEmpty()
}

/** What Max found: the amount, or why there is none. */
sealed interface SavingsMoveMax {
    data class Amount(val amountSat: Long) : SavingsMoveMax
    data class Failed(val message: String) : SavingsMoveMax
}

/**
 * Moves money between Savings and Spending (onchain-wallet.md §10, iOS
 * `SavingsMoveService`): picks the mints that can take part, prices a move,
 * runs it exactly once, and keeps the record that ties its two legs together
 * for History and for a relaunch.
 */
class SavingsMoveService(
    private val store: SavingsMoveStore,
    private val onchain: OnchainPaymentRail,
    private val mintSource: SavingsMoveMints,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val mutableRecords = MutableStateFlow(store.load())
    val records: StateFlow<List<SavingsMoveRecord>> = mutableRecords.asStateFlow()

    /** Moves running in this process: never started twice. */
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lock = Any()

    init {
        // A move's payout is the user's own money arriving: no arrival plays.
        onchain.isOwnMoneyArrival = { transaction ->
            transaction.direction == OnchainDirection.Incoming &&
                records.value.isPayout(transaction.txid, transaction.counterpartyAddress, transaction.amountSat)
        }
        // A Savings transaction seen for a move whose id wasn't saved yet (cut
        // off right after signing, or a payout arriving) is linked here.
        scope.launch {
            onchain.state.map { it.transactions }.distinctUntilChanged().collect { reconcile() }
        }
    }

    /** Reads the records again (a wallet was reset or replaced). */
    fun reload() {
        synchronized(lock) {
            mutableRecords.value = store.load()
            inFlight.clear()
        }
    }

    // --- Who can take part -------------------------------------------------------

    /**
     * The mints a move can use: on-chain minting (to Spending) or melting (to
     * Savings), on Savings' network when the mint's is known.
     */
    fun mints(direction: SavingsMoveDirection): List<MintInfo> {
        val state = onchain.state.value
        val network = state.network
        if (!state.isAvailable || network == null) return emptyList()
        return mintSource.mints.filter { mint ->
            val supports = when (direction) {
                SavingsMoveDirection.ToSpending -> mint.supportedMintMethods.orEmpty().contains(PaymentMethodKind.Onchain)
                SavingsMoveDirection.ToSavings -> mint.supportedMeltMethods.orEmpty().contains(PaymentMethodKind.Onchain)
            }
            if (!supports || mint.units.none(CurrencyRegistry::isSatoshiUnit)) return@filter false
            val detected = mintSource.network(mint.url)
            detected == null || detected == network
        }
    }

    /** The directions Settings → Savings offers: those with a mint. */
    fun offeredDirections(): List<SavingsMoveDirection> =
        SavingsMoveDirection.entries.filter { mints(it).isNotEmpty() }

    /**
     * Whether the source holds anything to move: Savings' spendable balance,
     * or ecash at any mint that can pay out on-chain.
     */
    fun hasSourceFunds(direction: SavingsMoveDirection): Boolean = when (direction) {
        SavingsMoveDirection.ToSpending -> onchain.balance.value.spendableSat > 0
        SavingsMoveDirection.ToSavings -> mints(SavingsMoveDirection.ToSavings).any { it.balance > 0 }
    }

    /**
     * The mint a move starts with: the active mint when it can take part
     * (and, paying out, holds something), else the one holding the most.
     */
    fun defaultMint(direction: SavingsMoveDirection): MintInfo? {
        val eligible = mints(direction)
        val active = mintSource.activeMintUrl?.let { url -> eligible.firstOrNull { sameMint(it.url, url) } }
        if (active != null && (direction == SavingsMoveDirection.ToSpending || active.balance > 0)) return active
        return when (direction) {
            SavingsMoveDirection.ToSpending -> eligible.firstOrNull()
            SavingsMoveDirection.ToSavings -> eligible.maxByOrNull { it.balance } ?: eligible.firstOrNull()
        }
    }

    fun mint(url: String): MintInfo? = mintSource.mints.firstOrNull { sameMint(it.url, url) }

    /** What the source can spend: Savings, or the mint's ecash. */
    fun availableSat(direction: SavingsMoveDirection, mintUrl: String?): Long = when (direction) {
        SavingsMoveDirection.ToSpending -> onchain.balance.value.spendableSat
        SavingsMoveDirection.ToSavings -> mintUrl?.let(::mint)?.balance ?: 0L
    }

    fun limits(direction: SavingsMoveDirection, mintUrl: String?): SavingsMoveLimits =
        mintUrl?.let(::mint)?.let { SavingsMoveLimits.of(it, direction) } ?: SavingsMoveLimits()

    // --- Pricing -------------------------------------------------------------------

    /**
     * Prices a move of [amountSat] (or everything, with [sendMax]) through
     * [mintUrl]. To Spending creates (or reuses) the mint's deposit quote and
     * prices the Savings transaction to it; to Savings asks the mint to pay
     * Savings' next unused address. Throws [SavingsMoveFailure].
     */
    suspend fun plan(
        direction: SavingsMoveDirection,
        amountSat: Long,
        sendMax: Boolean,
        mintUrl: String,
        options: RailQuoteOptions?,
    ): SavingsMovePlan = try {
        when (direction) {
            SavingsMoveDirection.ToSpending -> {
                val draft = depositDraft(mintUrl)
                val result = onchain.quote(
                    RailQuoteRequest(
                        destination = PaymentDestination.BitcoinAddress(draft.address),
                        amountSat = if (sendMax) availableSat(direction, mintUrl) else amountSat,
                        sendMax = sendMax,
                        options = options as? OnchainQuoteOptions,
                    ),
                )
                SavingsMovePlan(direction, mintUrl, draft.address, result, draft.id)
            }
            SavingsMoveDirection.ToSavings -> {
                val address = savingsAddress()
                val cashuOptions = (options as? CashuQuoteOptions ?: CashuQuoteOptions()).copy(selectedMintUrl = mintUrl)
                val result = mintSource.quoteMelt(
                    RailQuoteRequest(
                        destination = PaymentDestination.BitcoinAddress(address),
                        amountSat = amountSat,
                        options = cashuOptions,
                    ),
                )
                val quotedMint = (result.detail as? CashuMeltDetail)?.let { it.meltQuote?.mintUrl ?: it.mintUrl }
                    ?.takeIf { it.isNotBlank() }
                if (quotedMint != null && !sameMint(quotedMint, mintUrl)) {
                    // Never paid from a mint the review didn't name.
                    throw SavingsMoveFailure("This mint can't pay out to Savings right now.", requiresFreshQuote = true)
                }
                SavingsMovePlan(direction, mintUrl, address, result, recordId = null)
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: SavingsMoveFailure) {
        throw failure
    } catch (error: Throwable) {
        throw SavingsMoveFailure(message(error))
    }

    /** The most a move can carry, fee included. */
    suspend fun maxAmount(
        direction: SavingsMoveDirection,
        mintUrl: String,
        options: RailQuoteOptions?,
    ): SavingsMoveMax = try {
        when (direction) {
            SavingsMoveDirection.ToSpending -> {
                // The mint's own address when a review already asked for it;
                // else Savings' own address stands in (same kind of output).
                // The review prices Max again to the mint.
                val address = draftAddress(mintUrl) ?: savingsAddress()
                val balance = availableSat(direction, mintUrl)
                when (
                    val result = onchain.quote(
                        RailQuoteRequest(
                            destination = PaymentDestination.BitcoinAddress(address),
                            amountSat = balance,
                            sendMax = true,
                            options = options as? OnchainQuoteOptions,
                        ),
                    )
                ) {
                    is RailQuoteResult.Quoted -> SavingsMoveMax.Amount(result.quote.amountSat)
                    is RailQuoteResult.Unaffordable -> SavingsMoveMax.Failed(
                        OnchainWalletException.InsufficientFunds(neededSat = balance, availableSat = result.availableSat).message.orEmpty(),
                    )
                    is RailQuoteResult.Failed -> SavingsMoveMax.Failed(result.message)
                }
            }
            SavingsMoveDirection.ToSavings -> {
                val address = savingsAddress()
                val balance = availableSat(direction, mintUrl)
                val feeTier = (options as? CashuQuoteOptions)?.feeTier
                mintSource.maxMelt(address, mintUrl, balance, feeTier)?.let { SavingsMoveMax.Amount(it) }
                    ?: SavingsMoveMax.Failed("This mint's balance can't cover the network fee for this payment.")
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        SavingsMoveMax.Failed(message(error))
    }

    // --- Moving --------------------------------------------------------------------

    /**
     * [move] on the service's own scope: a move that has begun runs to its end
     * even when the screen that started it closes.
     */
    fun startMove(plan: SavingsMovePlan): Deferred<SavingsMoveOutcome> = scope.async { move(plan) }

    /** [checkAgain] on the service's own scope, like [startMove]. */
    fun startCheckAgain(recordId: String): Deferred<SavingsMoveOutcome> = scope.async { checkAgain(recordId) }

    /**
     * Runs the reviewed move once. The record is committed before any money
     * leaves; a second call for the same move only reports where it is.
     */
    suspend fun move(plan: SavingsMovePlan): SavingsMoveOutcome {
        val quote = plan.quote ?: return checkAndTryAgain()
        return when (plan.direction) {
            SavingsMoveDirection.ToSpending -> moveToSpending(plan, quote)
            SavingsMoveDirection.ToSavings -> moveToSavings(plan, quote)
        }
    }

    private suspend fun moveToSpending(plan: SavingsMovePlan, quote: RailQuote): SavingsMoveOutcome {
        val sendQuote = (quote.detail as? OnchainQuoteDetail)?.sendQuote ?: return checkAndTryAgain()
        val recordId = plan.recordId ?: return checkAndTryAgain()
        var record = record(recordId) ?: return checkAndTryAgain()
        // Already sent (a second tap, a retry after a relaunch): report it.
        if (record.state == SavingsMoveRecord.State.Committed) {
            val txid = record.txid
            if (txid != null && txid in onchain.pendingBroadcastTxids) return SavingsMoveOutcome.Checking(recordId, txid)
            return SavingsMoveOutcome.Moving(recordId)
        }
        if (!inFlight.add(recordId)) return SavingsMoveOutcome.Moving(recordId)
        try {
            record = record.copy(
                state = SavingsMoveRecord.State.Committed,
                amount = sendQuote.amountSat,
                createdAtEpochMillis = now(),
            )
            save(record)
            return try {
                val sent = onchain.send(sendQuote)
                save(record.copy(txid = sent.txid, amount = sent.amountSat))
                SavingsMoveOutcome.Moving(recordId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (possiblySent: OnchainWalletException.PossiblySent) {
                save(record.copy(txid = possiblySent.txid))
                SavingsMoveOutcome.Checking(recordId, possiblySent.txid)
            } catch (error: Throwable) {
                // Nothing was sent: the signed transaction is kept by the
                // wallet before it is broadcast, and this one never got there.
                save(record.copy(state = SavingsMoveRecord.State.Draft, amount = 0))
                SavingsMoveOutcome.Failed(
                    SavingsMoveFailure(onchainMessage(error), WalletMessageSeverity.Caution, requiresFreshQuote = true),
                )
            }
        } finally {
            inFlight.remove(recordId)
        }
    }

    private suspend fun moveToSavings(plan: SavingsMovePlan, quote: RailQuote): SavingsMoveOutcome {
        val melt = (quote.detail as? CashuMeltDetail)?.meltQuote ?: return checkAndTryAgain()
        records.value.firstOrNull { it.direction == SavingsMoveDirection.ToSavings && it.quoteId == melt.id }
            ?.takeIf { it.state == SavingsMoveRecord.State.Committed }
            ?.let { return SavingsMoveOutcome.Moving(it.id) }
        var record = SavingsMoveRecord(
            id = newId(),
            direction = SavingsMoveDirection.ToSavings,
            mintUrl = melt.mintUrl.ifBlank { plan.mintUrl },
            quoteId = melt.id,
            address = plan.address,
            amount = melt.amount,
            createdAtEpochMillis = now(),
            state = SavingsMoveRecord.State.Committed,
        )
        if (!inFlight.add(record.id)) return SavingsMoveOutcome.Moving(record.id)
        try {
            save(record)
            return when (val result = mintSource.payMelt(quote)) {
                is RailPaymentResult.Settled -> {
                    adoptMeltQuote((result.detail as? CashuMeltPayment)?.quoteId, record)
                    SavingsMoveOutcome.Moving(record.id)
                }
                is RailPaymentResult.Pending -> {
                    adoptMeltQuote((result.detail as? CashuMeltPayment)?.quoteId, record)
                    SavingsMoveOutcome.Moving(record.id)
                }
                is RailPaymentResult.Failed -> {
                    val message = result.error.walletMessage
                    if (message.awaitsMintConfirmation) {
                        // The melt's outcome isn't known: the record stays,
                        // and History shows the move once either leg appears.
                        SavingsMoveOutcome.Failed(
                            SavingsMoveFailure(message.text, message.severity, awaitsConfirmation = true),
                        )
                    } else {
                        // Nothing left the mint: no move to remember.
                        remove(record.id)
                        SavingsMoveOutcome.Failed(
                            SavingsMoveFailure(
                                message.text,
                                message.severity,
                                requiresFreshQuote = result.requiresFreshQuote || message.retryNeedsFreshQuote,
                            ),
                        )
                    }
                }
            }
        } finally {
            inFlight.remove(record.id)
        }
    }

    /**
     * An expired melt quote is priced again when paid; the move follows the
     * one actually paid.
     */
    private fun adoptMeltQuote(quoteId: String?, record: SavingsMoveRecord) {
        if (quoteId == null || quoteId == record.quoteId) return
        save(record.copy(quoteId = quoteId))
    }

    /** Checks a Savings payment whose broadcast had no definite answer. */
    suspend fun checkAgain(recordId: String): SavingsMoveOutcome {
        val record = record(recordId)
        val txid = record?.txid ?: return SavingsMoveOutcome.Moving(recordId)
        return try {
            onchain.confirmBroadcast(txid)
            SavingsMoveOutcome.Moving(recordId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (refused: OnchainWalletException.BroadcastRejected) {
            // The network refused it: nothing was sent, the coins are free.
            save(record.copy(state = SavingsMoveRecord.State.Draft, amount = 0, txid = null))
            SavingsMoveOutcome.Failed(
                SavingsMoveFailure(onchainMessage(refused), WalletMessageSeverity.Caution, requiresFreshQuote = true),
            )
        } catch (stillUnclear: Throwable) {
            SavingsMoveOutcome.Checking(recordId, txid)
        }
    }

    // --- Records -------------------------------------------------------------------

    fun record(id: String): SavingsMoveRecord? = records.value.firstOrNull { it.id == id }

    private fun save(record: SavingsMoveRecord) {
        synchronized(lock) {
            val updated = mutableRecords.value.upserting(record)
            mutableRecords.value = updated
            store.save(updated)
        }
    }

    private fun remove(id: String) {
        synchronized(lock) {
            val updated = mutableRecords.value.filterNot { it.id == id }
            mutableRecords.value = updated
            store.save(updated)
        }
    }

    /**
     * Links a committed move to its Savings transaction once the wallet has
     * it: the payment a move signed but whose id wasn't saved, or the payout
     * arriving at Savings' address. Never reverts or resends anything.
     */
    fun reconcile() {
        val state = onchain.state.value
        if (!state.isAvailable) return
        val transactions = state.transactions
        if (transactions.isEmpty()) return
        synchronized(lock) {
            var changed = false
            val updated = mutableRecords.value.map { record ->
                if (record.state != SavingsMoveRecord.State.Committed || record.txid != null || record.id in inFlight) {
                    return@map record
                }
                val match = when (record.direction) {
                    SavingsMoveDirection.ToSpending -> transactions.firstOrNull {
                        it.direction == OnchainDirection.Outgoing &&
                            SavingsMoveProjection.sameAddress(it.counterpartyAddress, record.address)
                    }
                    SavingsMoveDirection.ToSavings -> transactions.firstOrNull {
                        it.direction == OnchainDirection.Incoming &&
                            SavingsMoveProjection.sameAddress(it.counterpartyAddress, record.address) &&
                            (record.amount == 0L || it.amountSat == record.amount)
                    }
                } ?: return@map record
                changed = true
                record.copy(txid = match.txid)
            }
            if (!changed) return
            mutableRecords.value = updated
            store.save(updated)
        }
    }

    // --- Addresses -----------------------------------------------------------------

    /**
     * The deposit quote a move to Spending pays: a draft one at this mint a
     * review left behind, else a new one, claimed before it can list.
     */
    private suspend fun depositDraft(mintUrl: String): SavingsMoveRecord {
        records.value.firstOrNull {
            it.direction == SavingsMoveDirection.ToSpending &&
                it.state == SavingsMoveRecord.State.Draft &&
                sameMint(it.mintUrl, mintUrl) &&
                it.id !in inFlight
        }?.let { return it }
        val id = newId()
        val created = now()
        fun draft(quoteId: String, address: String) = SavingsMoveRecord(
            id = id,
            direction = SavingsMoveDirection.ToSpending,
            mintUrl = mintUrl,
            quoteId = quoteId,
            address = address,
            createdAtEpochMillis = created,
        )
        val quote = mintSource.createDepositQuote(mintUrl) { quoteId, address -> save(draft(quoteId, address)) }
        val record = record(id) ?: draft(quote.quoteId, quote.address).also(::save)
        val network = onchain.state.value.network
        if (network == null || !network.accepts(record.address)) {
            throw SavingsMoveFailure(OnchainWalletException.InvalidAddress().message.orEmpty(), requiresFreshQuote = true)
        }
        return record
    }

    private fun draftAddress(mintUrl: String): String? = records.value.firstOrNull {
        it.direction == SavingsMoveDirection.ToSpending &&
            it.state == SavingsMoveRecord.State.Draft &&
            sameMint(it.mintUrl, mintUrl)
    }?.address

    /**
     * Savings' lowest unused receive address, revealed and kept by the
     * wallet. The same address Receive would show until money reaches it;
     * History tells a move's payout apart by its melt and amount.
     */
    private suspend fun savingsAddress(): String = onchain.receiveRequest(amountSat = null).address

    private fun checkAndTryAgain() = SavingsMoveOutcome.Failed(
        SavingsMoveFailure("Check the amount and try again.", requiresFreshQuote = true),
    )

    companion object {
        fun message(error: Throwable): String = when (error) {
            is SavingsMoveFailure -> error.message
            is OnchainWalletException -> onchainMessage(error)
            else -> error.walletMessage.text
        }

        private fun onchainMessage(error: Throwable): String =
            (error as? OnchainWalletException)?.message ?: OnchainWalletException.Failed().message.orEmpty()

        fun sameMint(lhs: String, rhs: String): Boolean =
            MintUrlIdentity.normalized(lhs) == MintUrlIdentity.normalized(rhs)
    }
}
