package com.cashu.me.ui.send

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.Core.AmountDisplayContext
import com.cashu.me.Core.AmountEntry
import com.cashu.me.Core.AmountlessMeltBlock
import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.CachedMaxMeltQuote
import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.CashuRequestAcquireResult
import com.cashu.me.Core.CashuRequestMintSettling
import com.cashu.me.Core.PendingSendRecovery
import com.cashu.me.Core.SendFlowWallet
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Core.Wallet.WalletMessageSeverity
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Core.WalletState
import com.cashu.me.Core.amountlessMeltBlock
import com.cashu.me.Core.compatibleMintsForCashuPaymentRequest
import com.cashu.me.Core.isAmountlessBolt11
import com.cashu.me.Core.largestPayableMeltAmount
import com.cashu.me.Core.meltPaymentMethod
import com.cashu.me.Core.meltUnavailableReason
import com.cashu.me.Core.normalizedMintUrlForSelection
import com.cashu.me.Core.routeForCashuPaymentRequest
import com.cashu.me.Core.selectMintForMeltPayment
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

private const val TYPE_DEBOUNCE_MS = 400L
private const val CASHU_FEE_DEBOUNCE_MS = 250L

/** Why a payment has no quote, or did not go through (iOS `SendFailure`). */
internal data class SendFailure(
    val message: WalletMessage,
    /** The mint fell short: another mint or amount fixes it, never asking again. */
    val showsMintAction: Boolean = false,
    /** The melt the mint has not confirmed yet, so its outcome can be followed. */
    val awaitedQuoteId: String? = null,
    /** Ecash that left the wallet earlier has to be settled first. */
    val recovery: PendingSendRecovery? = null,
) {
    /** The mint gave the funds back: the quote is spent and must never be paid again. */
    val needsFreshQuote: Boolean get() = message.retryNeedsFreshQuote
}

private fun Throwable.toSendFailure(awaitedQuoteId: String? = null) = SendFailure(
    message = walletMessage,
    showsMintAction = isInsufficientBalance,
    awaitedQuoteId = awaitedQuoteId,
    recovery = this as? PendingSendRecovery,
)

/** Nothing is lost: the top-up is paid and its mint is still issuing the ecash. */
private fun CashuRequestMintSettling.toSendFailure() =
    SendFailure(WalletMessage(text = message.orEmpty(), severity = WalletMessageSeverity.Caution))

/**
 * The invoice that funds a Cashu Request's mint from another wallet, and how
 * far it has come (iOS `TopUpContext` and `TopUpPhase`).
 */
internal data class SendTopUp(
    val encodedRequest: String,
    val requestedAmountSats: Long,
    val targetMintUrl: String,
    val quote: MintQuoteInfo,
    val details: SendPaymentDetails,
    val phase: Phase = Phase.AwaitingPayment,
) {
    sealed interface Phase {
        data object AwaitingPayment : Phase

        /** The invoice is paid and the request is being paid from it. */
        data object PayingRequest : Phase
        data class Failed(val failure: SendFailure) : Phase
        data object Done : Phase
    }
}

/**
 * A payment to someone, from the destination field to the receipt: the rail the
 * destination names, the amount, the melt quote or the Cashu Request's route
 * and fee, the payment, and the top-up a request can need first (iOS
 * `SendFlow`).
 *
 * Payments and the search for Max are started in [scope], which is the
 * screen's; the wallet finishes a payment that has begun. The suspending
 * functions belong to screen effects and stop when their key changes.
 */
@Stable
internal class SendFlow(
    private val wallet: SendFlowWallet,
    private val scope: CoroutineScope,
    private val walletState: () -> WalletState,
    display: AmountDisplayContext,
    private val unsupportedUnitMessage: String,
    private val openReceiveToken: (String) -> Unit,
) {
    sealed interface Step {
        data object Input : Step
        data object Amount : Step
        data object Confirm : Step

        /** A payment is running or over: the status screen covers the review. */
        sealed interface Status : Step {
            val details: SendPaymentDetails
        }
        data class Sending(override val details: SendPaymentDetails) : Status
        data class Sent(
            override val details: SendPaymentDetails,
            val result: MeltPaymentResult?,
            /** The melt quote paid, so a pending settlement can be followed to its end. */
            val meltQuoteId: String? = null,
        ) : Status
        data class Failed(override val details: SendPaymentDetails, val failure: SendFailure) : Status
    }

    /** The form on screen, or under the status screen: every payment starts from the review. */
    enum class Face { Input, Amount, Confirm }

    var step by mutableStateOf<Step>(Step.Input)
        private set

    val face: Face
        get() = when (step) {
            Step.Input -> Face.Input
            Step.Amount -> Face.Amount
            Step.Confirm, is Step.Status -> Face.Confirm
        }

    // MARK: - Destination

    var destination by mutableStateOf("")
        private set
    var inputHint by mutableStateOf<String?>(null)
        private set
    var locked by mutableStateOf<LockedRail?>(null)
        private set

    // A recipient the user backed out of: still valid, must not auto-advance.
    private var suppressedValue: String? = null

    /** The review was reached from the keypad, so the amount can still change. */
    var canChangeAmount by mutableStateOf(false)
        private set

    fun typeDestination(text: String) {
        destination = text
        inputHint = null
    }

    fun paste(text: String) {
        destination = text
        advance(text)
        suppressedValue = text
    }

    /** A destination scanned or opened from a link. */
    fun open(payload: String) {
        destination = payload
        advance(payload, fromScan = true)
        suppressedValue = payload.trim()
    }

    /**
     * Typing debounces; paste and scan advance at once. The pause waits on a
     * closing sheet, as Receive's does: a token routed then would hide the
     * keyboard and ask for a hand-off the closing sheet drops, leaving the
     * token unrouted if the sheet is caught and pulled back up. Restarted for
     * every keystroke.
     */
    suspend fun settleDestination(sheetClosing: Boolean) {
        if (step != Step.Input) return
        val trimmed = destination.trim()
        if (trimmed != suppressedValue) suppressedValue = null
        if (trimmed.isEmpty()) {
            inputHint = null
            return
        }
        if (sheetClosing) return
        delay(TYPE_DEBOUNCE_MS)
        // A paused keystroke is not a submit. Keep resolving valid destinations
        // automatically, but reserve the generic error for discrete complete
        // inputs such as paste and scan so the form never jumps while typing.
        advance(destination, showUnrecognizedHint = false)
    }

    /** Rail inference (iOS handleDestinationChange → advance). */
    private fun advance(
        raw: String,
        fromScan: Boolean = false,
        showUnrecognizedHint: Boolean = true,
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == suppressedValue) return
        inputHint = null
        when (val resolution = resolveSendDestination(trimmed, walletState().mints)) {
            is SendDestinationResolution.Melt -> lock(
                LockedRail.Melt(resolution.request, resolution.decoded, resolution.knownAmount),
                resolution.requiresAmountEntry,
            )
            is SendDestinationResolution.CashuRequest -> lock(
                LockedRail.Creq(resolution.request, resolution.decoded, resolution.knownAmount, fromScan = fromScan),
                resolution.requiresAmountEntry,
            )
            is SendDestinationResolution.EcashToken -> openReceiveToken(resolution.token)
            SendDestinationResolution.Unrecognized -> if (showUnrecognizedHint) {
                inputHint = "Unrecognized — try a Lightning address, invoice, Bitcoin address, or Cashu Request"
            }
        }
    }

    private fun lock(rail: LockedRail, requiresAmountEntry: Boolean) {
        locked = rail
        if (requiresAmountEntry) {
            step = Step.Amount
        } else {
            canChangeAmount = false
            step = Step.Confirm
        }
    }

    // MARK: - Mint and route

    var amount by mutableStateOf(AmountEntry(unit = "sat", display = display))
        private set
    private var selectedMintUrl by mutableStateOf<String?>(null)
    var selectedTargetMintUrl by mutableStateOf<String?>(null)
        private set

    private val melt: LockedRail.Melt? get() = locked as? LockedRail.Melt
    private val creq: LockedRail.Creq? get() = locked as? LockedRail.Creq
    private val meltMethod: PaymentMethodKind? get() = melt?.decoded?.let(::meltPaymentMethod)
    private val isAmountlessBolt11: Boolean get() = melt?.decoded?.isAmountlessBolt11 == true

    /**
     * A melt can only go to a mint that pays its rail — an amountless BOLT11
     * also needs NUT-05 `amountless` (iOS `activeMeltMint` parity). Cashu
     * Requests keep the chosen mint; their route picks the payer.
     */
    val activeMintUrl: String?
        get() {
            val method = meltMethod ?: return selectedMintUrl ?: walletState().activeMint?.url
            return selectMintForMeltPayment(
                mints = walletState().mints,
                selectedMintUrl = selectedMintUrl,
                activeMintUrl = walletState().activeMint?.url,
                paymentMethod = method,
                minimumAmount = amount.baseUnits.takeIf { it > 0L },
                amountless = isAmountlessBolt11,
            )?.url
        }

    /**
     * Nothing held can pay this amountless invoice: the amount step says why
     * instead of offering a keypad (iOS parity).
     */
    val amountlessBlock: AmountlessMeltBlock? get() = amountlessMeltBlock(melt?.decoded, walletState().mints)

    val confirmAmount: Long
        get() = when (val rail = locked) {
            is LockedRail.Melt -> rail.knownAmount ?: amount.baseUnits
            is LockedRail.Creq -> rail.knownAmount ?: amount.baseUnits
            null -> 0L
        }

    /** How the locked Cashu Request would be paid now. */
    val cashuRoute: CashuPaymentRequestRoute?
        get() = creq?.let { rail ->
            routeForCashuPaymentRequest(
                rawRequest = rail.raw,
                request = rail.decoded.summary,
                mints = walletState().mints,
                selectedMintUrl = selectedMintUrl,
                activeMintUrl = walletState().activeMint?.url,
                amountSats = confirmAmount,
                selectedTargetMintUrl = selectedTargetMintUrl,
            )
        }

    /**
     * A melt lists every held mint; the ones that can't pay it stay in the
     * picker, dimmed, saying why (iOS `MintSelectorSheet`).
     */
    val mintChoices: List<MintInfo>
        get() = creq?.let { compatibleMintsForCashuPaymentRequest(it.decoded.summary, walletState().mints) }
            ?: walletState().mints

    /** Why a mint in the picker can't pay this melt. */
    val mintUnavailableReason: ((MintInfo) -> String?)?
        get() {
            val method = meltMethod ?: return null
            val amountless = isAmountlessBolt11
            return { mint -> meltUnavailableReason(mint, method, amountless) }
        }

    /** The mint named on the keypad and the review. */
    val mint: MintInfo?
        get() {
            val state = walletState()
            val mintUrl = activeMintUrl
            return cashuRequestDisplayMint(
                route = cashuRoute,
                request = creq?.decoded?.summary,
                mints = state.mints,
                selectedMintUrl = selectedMintUrl,
                activeMintUrl = state.activeMint?.url,
                fallbackMint = state.mints.firstOrNull { it.url == mintUrl } ?: state.activeMint,
            )
        }

    fun selectMint(mintUrl: String?) {
        cancelMax()
        cachedMaxMeltQuote = null
        mintUrl?.let { selectedMintUrl = it }
    }

    // MARK: - Amount

    /** The display or the price changed: the amount being typed follows it. */
    fun displayChanged(display: AmountDisplayContext) {
        amount = amount.reexpressed("sat", display)
    }

    fun type(raw: String) {
        cancelMax()
        cachedMaxMeltQuote = null
        amount = amount.withRaw(raw)
    }

    // Fee-aware Max for melts quotes the mint before filling the keypad.
    private var maxJob: Job? = null

    // Identifies the latest Max request, so one that was cancelled or replaced
    // changes nothing when it returns.
    private var maxGeneration = 0
    var isFindingMax by mutableStateOf(false)
        private set
    /** Why Max found no amount, said under the amount. */
    var maxNotice by mutableStateOf<String?>(null)
        private set
    var maxFeedback by mutableStateOf<String?>(null)
        private set
    private var cachedMaxMeltQuote: CachedMaxMeltQuote? = null

    fun cancelMax() {
        maxGeneration += 1
        maxJob?.cancel()
        maxJob = null
        isFindingMax = false
        maxNotice = null
        maxFeedback = null
    }

    /**
     * Lightning and on-chain payments also spend the mint's fee reserve, so Max
     * asks the mint what fits instead of filling the gross balance the review
     * would then reject. Cashu Requests pay ecash: gross (iOS parity).
     */
    fun useMax() {
        val mint = mint?.takeIf { it.balance > 0 } ?: return
        cancelMax()
        cachedMaxMeltQuote = null
        val rail = melt
        if (rail == null) {
            amount = amount.filledMax(mint.balance)
            return
        }
        val generation = maxGeneration
        val entryBeforeMax = amount.raw
        val selectionBeforeMax = selectedMintUrl
        // Typing or switching mints meanwhile wins over a late result.
        fun isCurrent() = generation == maxGeneration && step == Step.Amount &&
            amount.raw == entryBeforeMax && selectedMintUrl == selectionBeforeMax
        isFindingMax = true
        maxJob = scope.launch {
            try {
                val payable = largestPayableMeltAmount(mint.balance) { candidate ->
                    wallet.createMeltQuote(
                        request = rail.raw,
                        amountSats = candidate,
                        preferredMintURL = mint.url,
                    )
                }
                if (!isCurrent()) return@launch
                if (payable != null) {
                    amount = amount.filledMax(payable.amount)
                    cachedMaxMeltQuote = CachedMaxMeltQuote(
                        request = rail.raw,
                        amount = payable.amount,
                        mintUrl = mint.url,
                        quote = payable.quote,
                    )
                    if (payable.amount < mint.balance) maxFeedback = "Amount adjusted for the network fee."
                } else {
                    maxNotice = "This mint's balance can't cover the network fee for this payment." +
                        if (mintChoices.size > 1) " Choose another mint." else ""
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                if (isCurrent()) maxNotice = failure.userFacingWalletMessage
            } finally {
                if (generation == maxGeneration) isFindingMax = false
            }
        }
    }

    /** The quote Max proved, while it still fits the melt on screen. */
    private fun reusableMaxQuote(): MeltQuoteInfo? {
        val rail = melt?.takeIf { it.knownAmount == null } ?: return null
        return cachedMaxMeltQuote?.takeIf {
            it.matches(request = rail.raw, amount = confirmAmount, mintUrl = activeMintUrl)
        }?.quote
    }

    fun continueToReview() {
        if (isFindingMax) return
        cancelMax()
        val reusableQuote = reusableMaxQuote()
        if (reusableQuote != null) {
            quoteFailure = null
        } else {
            cachedMaxMeltQuote = null
        }
        meltQuote = reusableQuote
        canChangeAmount = true
        step = Step.Confirm
    }

    // MARK: - Melt quote

    var meltQuote by mutableStateOf<MeltQuoteInfo?>(null)
        private set
    var quoteFailure by mutableStateOf<SendFailure?>(null)
        private set
    private var quoteAttempt by mutableIntStateOf(0)

    data class QuoteKey(
        val face: Face,
        val rail: LockedRail?,
        val amountSats: Long,
        val mintUrl: String?,
        val attempt: Int,
    )

    /** What the melt quote on the review depends on: a change asks for a new one. */
    val quoteKey: QuoteKey get() = QuoteKey(face, locked, confirmAmount, activeMintUrl, quoteAttempt)

    /** The review waits for its quote on the layout the payment itself uses. */
    val isQuotePending: Boolean
        get() = step == Step.Confirm && locked is LockedRail.Melt && meltQuote == null && quoteFailure == null

    /** Quotes the melt under review. Runs until [quoteKey] changes. */
    suspend fun loadQuote() {
        if (face != Face.Confirm) return
        val rail = melt ?: return
        val reusableQuote = reusableMaxQuote()
        if (reusableQuote != null) {
            meltQuote = reusableQuote
            quoteFailure = null
            return
        }
        cachedMaxMeltQuote = null
        meltQuote = null
        quoteFailure = null
        try {
            meltQuote = wallet.createMeltQuote(
                request = rail.raw,
                // Invoices/offers carry their own amount; address rails pass the entry.
                amountSats = if (rail.knownAmount != null) null else confirmAmount,
                preferredMintURL = activeMintUrl,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            quoteFailure = failure.toSendFailure()
        }
    }

    /**
     * Asks the mint for a new melt quote on the review. Retry Quote uses it,
     * and so does Try Again after a payment the mint refunded, whose quote is
     * spent and must never be submitted again. The quote is dropped at once,
     * not when the fetch starts, so Pay has nothing stale to send meanwhile.
     */
    fun retryQuote() {
        cachedMaxMeltQuote = null
        meltQuote = null
        quoteFailure = null
        quoteAttempt += 1
    }

    /** The header's Back and Change Amount. */
    fun back() {
        when (step) {
            Step.Amount, Step.Confirm -> if (step == Step.Confirm && canChangeAmount) {
                step = Step.Amount
                meltQuote = null
                quoteFailure = null
            } else {
                suppressedValue = destination.trim()
                reset()
            }
            Step.Input, is Step.Status -> Unit
        }
    }

    private fun reset() {
        cancelMax()
        cachedMaxMeltQuote = null
        locked = null
        amount = amount.withRaw("")
        meltQuote = null
        quoteFailure = null
        topUp = null
        isChoosingTargetMint = false
        targetMintPreviews = emptyList()
        selectedTargetMintUrl = null
        feeEstimate = CashuRequestFeeEstimate.Unrequested
        canChangeAmount = false
        step = Step.Input
    }

    // MARK: - Cashu Request fee

    private var feeEstimate by mutableStateOf<CashuRequestFeeEstimate>(CashuRequestFeeEstimate.Unrequested)

    val feeKey: CashuRequestFeeEstimateKey?
        get() {
            val rail = creq ?: return null
            val route = cashuRoute as? CashuPaymentRequestRoute.PayWithEcash ?: return null
            return CashuRequestFeeEstimateKey(
                request = rail.raw,
                amountSats = route.amountSats,
                mintUrl = route.mint.url,
            )
        }

    /**
     * Loading on the very first review frame and whenever the route changes;
     * [loadFee] then fills in the keypad's reserved Estimated fee line and the
     * review's Fee row, which closes for no fee.
     */
    val displayedFeeEstimate: CashuRequestFeeEstimate
        get() {
            val key = feeKey ?: return CashuRequestFeeEstimate.Unrequested
            return feeEstimate.takeIf { it.key == key } ?: CashuRequestFeeEstimate.Loading(key)
        }

    /**
     * Cashu Request payments use CDK's include-fee coin selection. Runs until
     * the face or [feeKey] changes, which covers every input that can change
     * that selection; a stale completion is rejected as a final backstop.
     */
    suspend fun loadFee() {
        val key = feeKey
        if (face == Face.Input || key == null) {
            feeEstimate = CashuRequestFeeEstimate.Unrequested
            return
        }

        // Preserve a completed amount-entry estimate when Continue opens the
        // review. Failed estimates intentionally retry there.
        val current = feeEstimate
        if (current.key == key &&
            (current is CashuRequestFeeEstimate.NoFee || current is CashuRequestFeeEstimate.Amount)
        ) {
            return
        }

        feeEstimate = CashuRequestFeeEstimate.Loading(key)
        // Match iOS: do not ask CDK to reselect proofs on every keypress.
        if (face == Face.Amount) delay(CASHU_FEE_DEBOUNCE_MS)
        val result = resolveCashuRequestFeeEstimate(key, wallet::estimateCashuPaymentRequestFee)
        feeEstimate = feeEstimate.acceptIfCurrent(result)
    }

    // MARK: - Cashu Request target mint

    /** The request names several mints and none is held: the user picks one to add. */
    var isChoosingTargetMint by mutableStateOf(false)
        private set
    var targetMintPreviews by mutableStateOf<List<MintInfo>>(emptyList())
        private set
    val requestedMintUrls: List<String>
        get() = (cashuRoute as? CashuPaymentRequestRoute.AcquireThenPay)?.mintUrls.orEmpty()

    fun closeTargetMints() {
        isChoosingTargetMint = false
    }

    /** Names the mints on offer. Runs while the picker is open. */
    suspend fun loadTargetMintPreviews() {
        if (!isChoosingTargetMint) return
        val requested = requestedMintUrls
        targetMintPreviews = requested.map { url -> MintInfo(url = url, name = cashuRequestMintDisplayName(url)) }
        requested.forEach { url ->
            val preview = try {
                wallet.fetchLiveMintInfo(url)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            } ?: return@forEach
            targetMintPreviews = targetMintPreviews.map { current ->
                if (normalizedMintUrlForSelection(current.url) == normalizedMintUrlForSelection(url)) preview else current
            }
        }
    }

    // MARK: - Payment

    /** Earlier ecash is being checked or reclaimed on the failure face. */
    private var recoveryIsWorking by mutableStateOf(false)

    /** Money is moving: the screen must stay. */
    val isPaying: Boolean get() = step is Step.Sending || recoveryIsWorking

    fun recoveryIsWorking(working: Boolean) {
        recoveryIsWorking = working
    }

    fun pay() = pay(cashuRoute)

    /** The chosen mint is added and funded, then pays the request. */
    fun payThrough(targetMintUrl: String) {
        val route = cashuRoute
        selectedTargetMintUrl = targetMintUrl
        pay(if (route is CashuPaymentRequestRoute.AcquireThenPay) route.copy(targetMintUrl = targetMintUrl) else route)
    }

    private fun pay(route: CashuPaymentRequestRoute?) {
        // The first press moved the sheet to the status screen; the review is
        // still fading out under it and must not start a second payment.
        if (step is Step.Status) return
        val rail = locked ?: return
        if (route is CashuPaymentRequestRoute.AcquireThenPay && route.targetMintUrl == null) {
            if (route.mintUrls.isNotEmpty()) isChoosingTargetMint = true
            return
        }
        val fee = displayedFeeEstimate
        val quote = meltQuote
        val amountSats = confirmAmount
        val mintUrl = activeMintUrl
        val payment = Payment(
            buildSendPaymentDetails(
                rail = rail,
                cashuRoute = route,
                amountSats = amountSats,
                mint = mint,
                meltQuote = quote,
                cashuInputFeeSats = when (fee) {
                    is CashuRequestFeeEstimate.NoFee -> 0L
                    is CashuRequestFeeEstimate.Amount -> fee.sats
                    else -> null
                },
                cashuInputFeePending = fee is CashuRequestFeeEstimate.Loading,
                heldMints = walletState().mints,
            ),
        )
        if (rail is LockedRail.Melt) cachedMaxMeltQuote = null
        step = Step.Sending(payment.details)
        scope.launch {
            // Paying through a mint the wallet adds on the way names it by the
            // name it was added under, not the host the review had to use.
            fun namingTargetMint(details: SendPaymentDetails): SendPaymentDetails {
                val target = (route as? CashuPaymentRequestRoute.AcquireThenPay)?.targetMintUrl ?: return details
                return details.withMintName(cashuRequestMintLabel(target, walletState().mints))
            }
            try {
                step = when (rail) {
                    is LockedRail.Melt -> payment.melt(quote ?: error("No quote."), mintUrl)
                    is LockedRail.Creq -> when (route) {
                        is CashuPaymentRequestRoute.PayWithEcash -> {
                            wallet.payCashuPaymentRequest(rail.raw, route.amountSats, route.mint.url)
                            Step.Sent(payment.details, null)
                        }
                        is CashuPaymentRequestRoute.PayBolt11Fallback -> payment.payFallback(route, mintUrl)
                        is CashuPaymentRequestRoute.AcquireThenPay -> when (
                            val result = wallet.acquireAndPayCashuPaymentRequest(
                                encoded = rail.raw,
                                amountSats = route.amountSats,
                                targetMintUrl = requireNotNull(route.targetMintUrl),
                            )
                        ) {
                            is CashuRequestAcquireResult.Paid -> Step.Sent(
                                namingTargetMint(
                                    result.fundingResult?.let(payment.details::withMeltResult)
                                        ?: payment.details.resolvingFailed(),
                                ),
                                null,
                            )
                            is CashuRequestAcquireResult.NeedsExternalTopUp -> {
                                topUp = SendTopUp(
                                    encodedRequest = rail.raw,
                                    requestedAmountSats = result.requestedAmountSats,
                                    targetMintUrl = result.targetMintUrl,
                                    quote = result.quote,
                                    details = payment.details.resolvingFailed(),
                                )
                                Step.Confirm
                            }
                        }
                        CashuPaymentRequestRoute.MissingAmount ->
                            error("Enter an amount before paying this Cashu Request.")
                        is CashuPaymentRequestRoute.UnsupportedUnit -> error(unsupportedUnitMessage)
                        null -> {
                            wallet.payCashuPaymentRequest(rail.raw, amountSats, mintUrl)
                            Step.Sent(payment.details, null)
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (settling: CashuRequestMintSettling) {
                val settled = settling.fundingResult?.let(payment.details::withMeltResult) ?: payment.details
                step = Step.Failed(
                    namingTargetMint(settled).resolvingFailed(),
                    settling.toSendFailure(),
                )
            } catch (failure: Throwable) {
                step = Step.Failed(
                    namingTargetMint(payment.details).resolvingFailed(),
                    failure.toSendFailure(
                        awaitedQuoteId = (failure as? MeltPaymentRecoveryException)
                            ?.takeIf { payment.tracksMeltSettlement && it.unresolved }?.quoteId,
                    ),
                )
            }
        }
    }

    /** One attempt: the facts its status screen shows, which grow more exact as it runs. */
    private inner class Payment(var details: SendPaymentDetails) {
        /**
         * Only a direct Lightning melt's settlement is the payment's; a melt
         * that funds a Cashu Request pays our target mint, not the recipient.
         */
        var tracksMeltSettlement = false
            private set

        suspend fun melt(quote: MeltQuoteInfo, mintUrl: String?): Step {
            tracksMeltSettlement = true
            val result = wallet.meltTokens(quote.id, mintUrl)
            details = details.withMeltResult(result)
            return Step.Sent(details, result, meltQuoteId = quote.id)
        }

        suspend fun payFallback(route: CashuPaymentRequestRoute.PayBolt11Fallback, mintUrl: String?): Step {
            tracksMeltSettlement = true
            val quote = wallet.createMeltQuote(
                request = route.lightningRequest,
                amountSats = null,
                preferredMintURL = mintUrl,
            )
            details = details.withNetworkFeeUpperBound(quote.feeReserve)
                .withMintName(
                    walletState().mints.firstOrNull {
                        normalizedMintUrlForSelection(it.url) == normalizedMintUrlForSelection(quote.mintUrl)
                    }?.name ?: quote.mintUrl,
                )
            step = Step.Sending(details)
            return melt(quote, mintUrl)
        }
    }

    // MARK: - After a payment

    /** Try Again: back to the review, on a fresh quote when the last one is spent. */
    fun retryPayment() {
        val failed = step as? Step.Failed ?: return
        step = Step.Confirm
        if (failed.failure.needsFreshQuote && locked is LockedRail.Melt) retryQuote()
    }

    /** Back to the review, after earlier ecash stopped the payment before it sent anything. */
    fun returnToReview() {
        if (step is Step.Failed) step = Step.Confirm
    }

    val awaitedQuoteId: String? get() = (step as? Step.Status)?.awaitedMeltQuoteId

    /**
     * A payment left on "Payment processing" or "Waiting for mint" moves to its
     * final face once the ledger records the outcome: the check when the mint
     * pays, the failure face when it gives the funds back. It stays on the
     * waiting face until then.
     */
    fun applyLedger() {
        (step as? Step.Status)?.resolvedBy(walletState().transactions)?.let { step = it }
    }

    /**
     * The pending-melt watcher and foreground polling refresh the ledger; this
     * asks too, in case neither is running, at the same pace as the foreground
     * poll. Runs until [awaitedQuoteId] changes.
     */
    suspend fun followSettlement() {
        if (awaitedQuoteId == null) return
        while (true) {
            delay(SEND_SETTLEMENT_RECHECK_MS)
            runCatching {
                wallet.syncPendingMeltQuotes()
                wallet.loadTransactions(includeRemoteObservations = false)
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    // MARK: - Top-up

    var topUp by mutableStateOf<SendTopUp?>(null)
        private set

    /** Counts Try Again, which follows the same invoice again. */
    var topUpAttempt by mutableIntStateOf(0)
        private set

    fun retryTopUp() {
        topUpAttempt += 1
    }

    /**
     * Waits for the top-up's invoice, then mints it and pays the request.
     * Returns whether the request was paid. Runs while the top-up is on screen.
     */
    suspend fun followTopUp(): Boolean {
        val followed = topUp ?: return false
        fun moveTo(phase: SendTopUp.Phase) {
            topUp = topUp?.copy(phase = phase)
        }
        moveTo(SendTopUp.Phase.AwaitingPayment)
        // The user's own money arriving at another mint, not a payment received.
        val paid = wallet.watchMintQuote(followed.quote.id, confirmationOwner = null).firstOrNull { it.isPaid }
        if (paid == null) {
            val message = WalletMessage("This top-up quote is no longer payable. Close it and try again.")
            moveTo(SendTopUp.Phase.Failed(SendFailure(message)))
            return false
        }

        moveTo(SendTopUp.Phase.PayingRequest)
        try {
            wallet.finishCashuRequestTopUpAndPay(
                encoded = followed.encodedRequest,
                amountSats = followed.requestedAmountSats,
                targetMintUrl = followed.targetMintUrl,
                quoteId = followed.quote.id,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (settling: CashuRequestMintSettling) {
            moveTo(SendTopUp.Phase.Failed(settling.toSendFailure()))
            return false
        } catch (failure: Throwable) {
            val message = failure.walletMessage.copy(severity = WalletMessageSeverity.Error)
            moveTo(SendTopUp.Phase.Failed(SendFailure(message)))
            return false
        }
        moveTo(SendTopUp.Phase.Done)
        // No beat on a greyed "Sent": the receipt goes up behind the sheet and
        // the sheet slides down onto it.
        showTopUpReceipt()
        return true
    }

    private fun showTopUpReceipt() {
        val paid = topUp ?: return
        if (step !is Step.Sent) step = Step.Sent(paid.details, null)
    }

    /**
     * The top-up sheet is gone. Once the request is paid this still leaves the
     * receipt in place, never the review (Send back on a live Pay).
     */
    fun closeTopUp() {
        if (topUp?.phase == SendTopUp.Phase.Done) showTopUpReceipt()
        topUp = null
    }
}
