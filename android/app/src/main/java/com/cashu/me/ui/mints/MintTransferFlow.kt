package com.cashu.me.ui.mints

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.cashu.me.Core.AmountDisplayContext
import com.cashu.me.Core.AmountEntry
import com.cashu.me.Core.CDK.mintRemovalUrlsMatch
import com.cashu.me.Core.MintTransferEligibility
import com.cashu.me.Core.MintTransferEntry
import com.cashu.me.Core.MintTransferFlowWallet
import com.cashu.me.Core.MintTransferRoute
import com.cashu.me.Core.Wallet.WalletMessageSeverity
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintTransferException
import com.cashu.me.Models.MintTransferOutcome
import com.cashu.me.Models.MintTransferPlan
import com.cashu.me.Models.MintTransferStage
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.WalletHaptic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Why a transfer has no quote, or did not go through (iOS `MintTransferFailure`). */
internal data class MintTransferFailure(
    val message: String,
    val detail: String? = null,
    /** Fixed by a smaller amount, never by asking again. */
    val isShortfall: Boolean = false,
    /** Trying again cannot change it. */
    val isTerminal: Boolean = false,
    /** Nothing was spent and the user only needs to look again. */
    val isCaution: Boolean = false,
)

/**
 * A transfer between two held mints, from the first digit to the receipt: the
 * route, the amount, the quotes and the payment (iOS `MintTransferFlow`).
 *
 * Quoting and paying are started in [scope], which is the screen's. Closing
 * the screen therefore stops the waiting; the wallet itself forgets a quote
 * nobody waits for and finishes a transfer that has begun.
 */
@Stable
internal class MintTransferFlow(
    private val wallet: MintTransferFlowWallet,
    private val scope: CoroutineScope,
    private val mints: () -> List<MintInfo>,
    display: AmountDisplayContext,
    private val formatSats: (Long) -> String,
    private val tapHaptics: HapticFeedback,
    private val haptics: (WalletHaptic) -> Unit,
) {
    sealed interface Step {
        data object Entry : Step
        data object Review : Step

        /** The transfer is running or over: the status screen covers the faces. */
        sealed interface Status : Step
        data object Transferring : Status
        data class Done(val outcome: MintTransferOutcome) : Status
        data class Failed(val failure: MintTransferFailure) : Status
    }

    var step by mutableStateOf<Step>(Step.Entry)
        private set
    var route by mutableStateOf<MintTransferRoute?>(null)
        private set
    var amount by mutableStateOf(AmountEntry(unit = "sat", display = display))
        private set

    /**
     * The quote pair a Max tap produced. While it is held the amount field
     * shows its amount, and review reuses it rather than quoting again.
     */
    var maxPlan by mutableStateOf<MintTransferPlan?>(null)
        private set
    var isFindingMax by mutableStateOf(false)
        private set
    private var maxJob: Job? = null

    // Identifies the latest Max request, so a superseded one that returns late
    // cannot clear the spinner of the one that replaced it.
    private var maxRequest = 0
    var entryNotice by mutableStateOf<AmountNote?>(null)
        private set

    // A source Max found too small to pay any fee, at the balance it held
    // then. It stays said on that mint's line until its balance changes.
    private var feeShortfall by mutableStateOf<FeeShortfall?>(null)

    var plan by mutableStateOf<MintTransferPlan?>(null)
        private set

    /**
     * A plan whose quotes lapsed on the review, held on screen while its
     * replacement is quoted: the amount and mints stay put and only the fee
     * and total wait. Its quotes are already discarded; it is never sent.
     */
    var lapsedPlan by mutableStateOf<MintTransferPlan?>(null)
        private set
    var reviewFailure by mutableStateOf<MintTransferFailure?>(null)
        private set
    private var quoteJob: Job? = null

    /**
     * A commit found its quotes lapsed and asked again. The review then says
     * the fee changed, so the button did not seem simply to do nothing.
     */
    var requoted by mutableStateOf(false)
        private set

    /** The leg the running transfer has reached; null until the wallet reports one. */
    var stage by mutableStateOf<MintTransferStage?>(null)
        private set

    private data class FeeShortfall(val mintUrl: String, val balance: Long)

    // MARK: - Mints and amount

    val sourceMint: MintInfo? get() = route?.let { mint(it.sourceMintUrl) }
    val destinationMint: MintInfo? get() = route?.let { mint(it.destinationMintUrl) }

    // Read live so balances follow the wallet while the sheet is up.
    private fun mint(url: String): MintInfo? = mints().firstOrNull { mintRemovalUrlsMatch(it.url, url) }

    /** With only two mints there is nothing to pick: the arrow is the control. */
    val canChooseMint: Boolean get() = mints().size > 2

    val canSwap: Boolean
        get() {
            val source = sourceMint ?: return false
            val destination = destinationMint ?: return false
            return MintTransferEligibility.eligible(source = destination, destination = source)
        }

    /**
     * A Max amount is the quote's, exactly. Fiat entry is too coarse to carry
     * it through the keypad string.
     */
    val amountSats: Long get() = maxPlan?.amount ?: amount.baseUnits

    val entryState: MintTransferEntry
        get() {
            val source = sourceMint ?: return MintTransferEntry.Empty
            val destination = destinationMint ?: return MintTransferEntry.Empty
            return MintTransferEntry.validation(amountSats, source, destination)
        }

    // A problem with a mint is said on that mint's line in the route; the
    // notice under the amount is kept for the amount.
    val sourceProblem: String?
        get() {
            if (entryState == MintTransferEntry.Blocked(MintTransferEligibility.Blocker.SourceCannotSend)) {
                return "can't send over Lightning"
            }
            val source = sourceMint ?: return null
            val shortfall = feeShortfall ?: return null
            return FeeShortfallText.takeIf {
                mintRemovalUrlsMatch(shortfall.mintUrl, source.url) && shortfall.balance == source.balance
            }
        }

    val destinationProblem: String?
        get() = "can't receive over Lightning".takeIf {
            entryState == MintTransferEntry.Blocked(MintTransferEligibility.Blocker.DestinationCannotReceive)
        }

    /** "Use Max" would be wrong advice for a mint with no maximum to offer. */
    val isWholeBalance: Boolean
        get() {
            val source = sourceMint ?: return false
            return sourceProblem == null && MintTransferEntry.isWholeBalance(
                entry = entryState,
                amount = amountSats,
                source = source,
                holdsMaxQuote = maxPlan != null,
            )
        }

    /** The route the screen opens on, once the wallet holds two mints. */
    fun openRoute(activeMintUrl: String?, openedFromMintUrl: String?) {
        if (route != null) return
        route = MintTransferRoute.initial(
            mints = mints(),
            activeMintUrl = activeMintUrl,
            openedFromMintUrl = openedFromMintUrl,
        )
    }

    /** The wallet's unit or price changed: the amount being typed follows it. */
    fun displayChanged(display: AmountDisplayContext) {
        amount = amount.reexpressed("sat", display, amount = amountSats)
    }

    // MARK: - Entry actions

    /** A keystroke. After Max it means the amount is no longer the quoted maximum. */
    fun type(raw: String) {
        amount = amount.withRaw(raw)
        dropMaxPlan()
        entryNotice = null
    }

    fun swap() {
        val current = route ?: return
        tapHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        changeRoute(current.swapped)
    }

    fun choose(mintUrl: String, slot: MintTransferRoute.Slot) {
        val current = route ?: return
        changeRoute(current.choosing(mintUrl, slot))
    }

    /**
     * Moving either end invalidates a Max quote, which was sized for the old
     * pair. A typed amount means the same thing on any pair and is kept.
     */
    private fun changeRoute(newRoute: MintTransferRoute) {
        if (newRoute == route) return
        maxJob?.cancel()
        maxRequest += 1
        isFindingMax = false
        if (maxPlan != null) {
            dropMaxPlan()
            amount = amount.withRaw("")
        }
        entryNotice = null
        route = newRoute
    }

    // Quotes that were never executed exist at both mints; the wallet is told
    // to forget them. A discard does not touch a committed plan.
    private fun dropMaxPlan() {
        val abandoned = maxPlan ?: return
        maxPlan = null
        wallet.discardMintTransferPlan(abandoned)
    }

    fun useMax() {
        val current = route ?: return
        if (isFindingMax) return
        tapHaptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        dropMaxPlan()
        entryNotice = null
        isFindingMax = true
        maxRequest += 1
        val request = maxRequest
        val source = mint(current.sourceMintUrl)
        maxJob = scope.launch {
            try {
                val quoted = wallet.prepareMaxMintTransfer(current.sourceMintUrl, current.destinationMintUrl)
                // The native quote cannot be cancelled. If the mints changed or
                // the sheet closed while it ran, the result is not wanted.
                if (route != current) {
                    wallet.discardMintTransferPlan(quoted)
                    return@launch
                }
                // Max then reads "Using Max" until the amount changes, which
                // says why it came out under the balance.
                maxPlan = quoted
                amount = amount.filled(quoted.amount)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (shortfall: MintTransferException.NothingToTransfer) {
                // The fee alone outweighs this mint's balance: a fact about the
                // mint, said on its line, where the balance stops offering a
                // maximum.
                source?.let { feeShortfall = FeeShortfall(it.url, it.balance) }
                // A warning, as on iOS: Reject is kept for payment outcomes.
                haptics(WalletHaptic.Warning)
            } catch (error: Throwable) {
                val message = error.walletMessage
                // The note under the amount holds one line: what broke. Tapping
                // Max again is the retry, so the advice goes unsaid (TalkBack
                // still hears it).
                entryNotice = AmountNote(message.headline, message.severity.toNoticeSeverity(), spoken = message.text)
            } finally {
                if (maxRequest == request) isFindingMax = false
            }
        }
    }

    // MARK: - Review

    /** Continue. Returns whether the review opened. */
    fun review(): Boolean {
        val current = route ?: return false
        if (entryState != MintTransferEntry.Ready) return false
        tapHaptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        reviewFailure = null
        val held = maxPlan
        if (held != null && !held.isExpired()) {
            // Already quoted: nothing to wait for.
            plan = held
            step = Step.Review
            return true
        }
        // Read before the Max quote is dropped: the amount is its amount.
        val quoteAmount = amountSats
        dropMaxPlan()
        plan = null
        step = Step.Review
        requestQuote(current, quoteAmount)
        return true
    }

    /**
     * Quotes [quoteAmount] on [current]. [replacing] is a lapsed plan to keep
     * on screen, fee pending, while its replacement is quoted; without one the
     * review waits on the spinner.
     */
    private fun requestQuote(current: MintTransferRoute, quoteAmount: Long, replacing: MintTransferPlan? = null) {
        quoteJob?.cancel()
        plan = null
        lapsedPlan = replacing
        reviewFailure = null
        quoteJob = scope.launch {
            try {
                val quoted = wallet.prepareMintTransfer(
                    current.sourceMintUrl,
                    current.destinationMintUrl,
                    quoteAmount,
                )
                if (step != Step.Review) {
                    wallet.discardMintTransferPlan(quoted)
                    return@launch
                }
                plan = quoted
                lapsedPlan = null
                // The fee the commit was turned back for has just changed
                // (iOS `.warning`).
                if (requoted) haptics(WalletHaptic.Warning)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                requoted = false
                lapsedPlan = null
                reviewFailure = quoteFailure(error)
            }
        }
    }

    private fun quoteFailure(error: Throwable): MintTransferFailure {
        if (error is MintTransferException.InsufficientBalance) {
            return MintTransferFailure(
                message = "Not enough balance.",
                detail = "This mint holds ${formatSats(error.available)}; " +
                    "the transfer reserves up to ${formatSats(error.required)}.",
                isShortfall = true,
            )
        }
        return MintTransferFailure(
            message = error.userFacingWalletMessage,
            isShortfall = error.isInsufficientBalance,
        )
    }

    fun backToEntry() {
        tapHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        quoteJob?.cancel()
        // A Max quote stays held so Continue is instant again; a typed one is
        // specific to this visit.
        plan?.takeIf { it.id != maxPlan?.id }?.let(wallet::discardMintTransferPlan)
        plan = null
        lapsedPlan = null
        reviewFailure = null
        requoted = false
        step = Step.Entry
    }

    fun retryQuote() {
        val current = route ?: return
        tapHaptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        requestQuote(current, amountSats)
    }

    // MARK: - Transfer

    fun transfer() {
        // The first press moved the sheet to the status screen; the review is
        // still fading out under it and must not start a second transfer.
        if (step != Step.Review) return
        val current = plan ?: return
        val currentRoute = route ?: return
        if (current.isExpired()) {
            // The quotes lapsed while the review was open. Quote again and show
            // the fee that now applies instead of failing the commit, and say
            // so: the button did not simply fail to respond. The amount and
            // mints hold still meanwhile; only the fee and total wait.
            if (maxPlan?.id == current.id) maxPlan = null
            wallet.discardMintTransferPlan(current)
            requoted = true
            requestQuote(currentRoute, current.amount, replacing = current)
            return
        }
        tapHaptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        // The plan is spent whatever happens next.
        if (maxPlan?.id == current.id) maxPlan = null
        requoted = false
        stage = null
        step = Step.Transferring
        scope.launch {
            step = try {
                Step.Done(
                    wallet.executeMintTransfer(current) { reached ->
                        // Reported from the wallet's own scope; state is written here.
                        scope.launch { stage = reached }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val message = error.walletMessage
                Step.Failed(
                    MintTransferFailure(
                        message = message.text,
                        isTerminal = message.isTerminal,
                        isCaution = message.severity == WalletMessageSeverity.Caution,
                    ),
                )
            }
        }
    }

    /**
     * The failed plan's quotes are gone or spoken for, so trying again means
     * quoting again. A typed amount can be re-quoted as it stands; a maximum
     * has to be found afresh.
     */
    fun retryTransfer() {
        val failed = plan ?: return
        val currentRoute = route ?: return
        plan = null
        requoted = false
        if (failed.mode == MintTransferPlan.Mode.Max) {
            amount = amount.withRaw("")
            step = Step.Entry
        } else {
            step = Step.Review
            requestQuote(currentRoute, failed.amount)
        }
    }

    // MARK: - Leaving

    /** The screen closed: the wallet forgets every quote that was not executed. */
    fun abandonQuotes() {
        listOfNotNull(plan, maxPlan).distinctBy { it.id }.forEach(wallet::discardMintTransferPlan)
    }
}

// Said on the source's line when Max finds its whole balance would not pay the fee.
private const val FeeShortfallText = "too little to cover the fee"

private fun WalletMessageSeverity.toNoticeSeverity(): NoticeSeverity = when (this) {
    WalletMessageSeverity.Error -> NoticeSeverity.Error
    WalletMessageSeverity.Caution -> NoticeSeverity.Caution
    WalletMessageSeverity.Info -> NoticeSeverity.Info
}
