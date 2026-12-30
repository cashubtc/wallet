package com.cashu.me.ui.bitcoin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountEntry
import com.cashu.me.model.MintInfo
import com.cashu.me.model.SavingsMoveDirection
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.RailQuoteOptions
import com.cashu.me.rails.move.SavingsMoveFailure
import com.cashu.me.rails.move.SavingsMoveMax
import com.cashu.me.rails.move.SavingsMoveOutcome
import com.cashu.me.rails.move.SavingsMovePlan
import com.cashu.me.rails.move.SavingsMoveService
import com.cashu.me.ui.rails.railShortfallText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One move between Savings and Spending, from the first digit to the status
 * screen (onchain-wallet.md §10, iOS `SavingsMoveFlow`): the amount and Max,
 * the mint it goes through, the reviewed price, and the move itself. The
 * money is moved by [SavingsMoveService]; a move that has begun runs on when
 * the screen closes.
 */
internal class SavingsMoveFlow(
    val direction: SavingsMoveDirection,
    val service: SavingsMoveService,
    private val scope: CoroutineScope,
    display: AmountDisplayContext,
    /** "1,000 sat" in the wallet's own words. */
    private val formatSats: (Long) -> String,
) {
    enum class Step { Entry, Review, Status }

    var step by mutableStateOf(Step.Entry)
        private set

    /** The keypad's text; [amountSats] is the amount. */
    var amount by mutableStateOf(AmountEntry(unit = "sat", display = display))
        private set
    var mintUrl by mutableStateOf<String?>(null)
        private set
    var options by mutableStateOf<RailQuoteOptions?>(null)
        private set

    /** Max filled the amount: the review moves everything the source can. */
    var maxAmount by mutableStateOf<Long?>(null)
        private set
    var isFindingMax by mutableStateOf(false)
        private set
    var entryNotice by mutableStateOf<String?>(null)
        private set

    var plan by mutableStateOf<SavingsMovePlan?>(null)
        private set
    var isPlanning by mutableStateOf(false)
        private set
    var planFailure by mutableStateOf<SavingsMoveFailure?>(null)
        private set
    var isMoving by mutableStateOf(false)
        private set
    var outcome by mutableStateOf<SavingsMoveOutcome?>(null)
        private set

    private var maxJob: Job? = null
    private var planJob: Job? = null
    private var planRequest = 0

    // --- Mint ----------------------------------------------------------------

    /** Picks the mint the move starts with. */
    fun open() {
        if (mintUrl != null) return
        mintUrl = service.defaultMint(direction)?.url
    }

    val mint: MintInfo? get() = mintUrl?.let(service::mint)

    val eligibleMints: List<MintInfo> get() = service.mints(direction)

    val canChooseMint: Boolean get() = eligibleMints.size > 1

    /**
     * Another mint for this move. A Max is sized for one source, so a payout's
     * Max is dropped and the amount priced again.
     */
    fun chooseMint(url: String) {
        if (SavingsMoveService.sameMint(url, mintUrl.orEmpty())) return
        mintUrl = url
        if (maxAmount != null && direction == SavingsMoveDirection.ToSavings) maxAmount = null
        if (step == Step.Review) requestPlan()
    }

    // --- Amount --------------------------------------------------------------

    fun displayChanged(display: AmountDisplayContext) {
        amount = amount.reexpressed(display = display, amount = amountSats)
    }

    /** A Max amount is the source's, exactly; fiat entry is too coarse to carry it. */
    val amountSats: Long get() = maxAmount ?: amount.baseUnits

    /** What the source can spend: Savings, or the chosen mint's ecash. */
    val availableSat: Long get() = service.availableSat(direction, mintUrl)

    val exceedsAvailable: Boolean get() = amountSats > availableSat

    val canContinue: Boolean
        get() = amountSats > 0 && !exceedsAvailable && !isFindingMax && mintUrl != null

    /** "Not enough in Savings. N sat available", as Send says it (§5). */
    val shortfallNote: String
        get() = railShortfallText(
            if (direction == SavingsMoveDirection.ToSpending) PaymentPrivacy.Standard else PaymentPrivacy.Private,
            formatSats(availableSat),
        )

    fun type(raw: String) {
        cancelMax()
        amount = amount.withRaw(raw)
        maxAmount = null
        entryNotice = null
    }

    private fun cancelMax() {
        maxJob?.cancel()
        maxJob = null
        isFindingMax = false
    }

    fun useMax() {
        val url = mintUrl ?: return
        if (isFindingMax || availableSat <= 0) return
        entryNotice = null
        isFindingMax = true
        maxJob?.cancel()
        maxJob = scope.launch {
            try {
                val result = service.maxAmount(direction, url, options)
                if (mintUrl != url) return@launch
                when (result) {
                    is SavingsMoveMax.Amount -> {
                        maxAmount = result.amountSat
                        amount = amount.filledMax(result.amountSat)
                    }
                    is SavingsMoveMax.Failed -> entryNotice = result.message
                }
            } finally {
                isFindingMax = false
            }
        }
    }

    // --- Review --------------------------------------------------------------

    fun continueToReview() {
        if (!canContinue) return
        plan = null
        planFailure = null
        step = Step.Review
        requestPlan()
    }

    fun backToEntry() {
        planJob?.cancel()
        planRequest += 1
        isPlanning = false
        step = Step.Entry
        planFailure = null
    }

    /** A choice on the review (speed, a custom rate, coins, the mint's speed) prices the move again. */
    fun updateOptions(next: RailQuoteOptions) {
        if (next == options) return
        options = next
        if (step == Step.Review) requestPlan()
    }

    fun requestPlan() {
        val url = mintUrl ?: return
        planJob?.cancel()
        planRequest += 1
        val request = planRequest
        val amountSat = amountSats
        val sendMax = maxAmount != null
        val chosen = options
        isPlanning = true
        planFailure = null
        planJob = scope.launch {
            try {
                val next = service.plan(direction, amountSat, sendMax, url, chosen)
                if (request == planRequest) plan = next
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                if (request == planRequest) {
                    plan = null
                    planFailure = failure as? SavingsMoveFailure
                        ?: SavingsMoveFailure(SavingsMoveService.message(failure))
                }
            } finally {
                if (request == planRequest) isPlanning = false
            }
        }
    }

    /** The amount the review moves: the priced one, else the typed one. */
    val reviewAmount: Long get() = plan?.quote?.amountSat ?: amountSats

    /** The mint's limits, said on the review's note line. */
    val limitProblem: String?
        get() = service.limits(direction, mintUrl).problem(reviewAmount, formatSats)

    val canMove: Boolean
        get() = step == Step.Review && plan?.quote != null && !isPlanning && limitProblem == null && !isMoving

    // --- Move ----------------------------------------------------------------

    fun move() {
        if (!canMove) return
        val reviewed = plan ?: return
        isMoving = true
        outcome = null
        step = Step.Status
        // Not tied to the screen: a move that has begun runs to its end.
        val running = service.startMove(reviewed)
        scope.launch {
            val result = running.await()
            outcome = result
            isMoving = false
        }
    }

    /** Checks a Savings payment whose broadcast had no answer. */
    fun checkAgain() {
        val checking = outcome as? SavingsMoveOutcome.Checking ?: return
        if (isMoving) return
        isMoving = true
        val running = service.startCheckAgain(checking.recordId)
        scope.launch {
            val result = running.await()
            outcome = result
            isMoving = false
        }
    }

    /** Try Again after a move that sent nothing: back to the review, priced again. */
    fun retry() {
        outcome = null
        plan = null
        step = Step.Review
        requestPlan()
    }

    /** The move's record, once it has one. */
    val recordId: String?
        get() = when (val shown = outcome) {
            is SavingsMoveOutcome.Moving -> shown.recordId
            is SavingsMoveOutcome.Checking -> shown.recordId
            else -> null
        }

    fun abandon() {
        maxJob?.cancel()
        planJob?.cancel()
    }
}
