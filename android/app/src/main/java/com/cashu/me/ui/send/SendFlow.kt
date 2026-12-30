package com.cashu.me.ui.send

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.cdk.MeltPaymentRecoveryException
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountEntry
import com.cashu.me.mints.CashuPaymentRequestRoute
import com.cashu.me.mints.compatibleMintsForCashuPaymentRequest
import com.cashu.me.mints.meltPaymentMethod
import com.cashu.me.mints.normalizedMintUrlForSelection
import com.cashu.me.mints.routeForCashuPaymentRequest
import com.cashu.me.mints.selectMintForMeltPayment
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.quotes.AmountlessMeltBlock
import com.cashu.me.quotes.CachedMaxMeltQuote
import com.cashu.me.quotes.REVIEWED_MELT_MAX_ROUNDS
import com.cashu.me.quotes.amountlessMeltBlock
import com.cashu.me.quotes.largestPayableMeltAmount
import com.cashu.me.quotes.meltPreparationProbe
import com.cashu.me.quotes.meltUnavailableReason
import com.cashu.me.rails.PaymentDestination
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.PaymentRail
import com.cashu.me.rails.PaymentRailID
import com.cashu.me.rails.PaymentRouter
import com.cashu.me.rails.PendingKind
import com.cashu.me.rails.PrivacySwitchState
import com.cashu.me.rails.RailPaymentDetail
import com.cashu.me.rails.RailPaymentResult
import com.cashu.me.rails.RailQuoteOptions
import com.cashu.me.rails.RailQuoteRequest
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.RailSendResult
import com.cashu.me.rails.RailStatus
import com.cashu.me.rails.RoutePlan
import com.cashu.me.rails.cashu.CashuMeltPayment
import com.cashu.me.rails.cashu.CashuQuoteOptions
import com.cashu.me.rails.onchain.OnchainWalletException
import com.cashu.me.ui.rails.RouteSource
import com.cashu.me.ui.rails.mintUrl
import com.cashu.me.ui.rails.railPaymentDetails
import com.cashu.me.requests.isAmountlessBolt11
import com.cashu.me.wallet.CashuRequestAcquireResult
import com.cashu.me.wallet.CashuRequestMintSettling
import com.cashu.me.wallet.PendingSendRecovery
import com.cashu.me.wallet.SendFlowWallet
import com.cashu.me.wallet.WalletMessage
import com.cashu.me.wallet.WalletMessageSeverity
import com.cashu.me.wallet.WalletState
import com.cashu.me.wallet.isInsufficientBalance
import com.cashu.me.wallet.userFacingWalletMessage
import com.cashu.me.wallet.walletMessage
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
    /** The rail says the quote can't be paid again (it ran out, or its fee changed). */
    val requiresFreshQuote: Boolean = false,
) {
    /** The mint gave the funds back: the quote is spent and must never be paid again. */
    val needsFreshQuote: Boolean get() = requiresFreshQuote || message.retryNeedsFreshQuote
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
    /**
     * Routing (docs/product/onchain-wallet.md §7): the router quotes every
     * rail that can pay a melt destination, picks one, and runs it; the review
     * shows its plan and Pay pays the plan's selected quote. Null pays a melt
     * from the selected mint directly, as before rails.
     */
    private val router: PaymentRouter? = null,
    /** Each rail's balance and availability, for the amount step and the source list. */
    private val railStatuses: () -> Map<PaymentRailID, RailStatus> = { emptyMap() },
    /** Where a payment comes from until another source is picked: Send's remembered preference (§1). */
    private val sendPreferenceSetting: () -> PaymentPrivacy = { PaymentPrivacy.Private },
    /** Pay saves the source a payment ran with as Send's preference (§1). */
    private val saveSendPreference: (PaymentPrivacy) -> Unit = {},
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
            /** Set when the payment was broadcast from this wallet (Savings). */
            val onchain: RailSendResult? = null,
        ) : Status
        data class Failed(override val details: SendPaymentDetails, val failure: SendFailure) : Status

        /**
         * The rail couldn't tell whether the payment went out (an unclear
         * broadcast, [PendingKind.PossiblySent]). It may be on its way, so this
         * is never a failure with "Try again" (which would build a second
         * payment): the router rechecks it ([PaymentRouter.recheck]), which
         * resends the same transaction.
         */
        data class Unconfirmed(
            override val details: SendPaymentDetails,
            val pending: RailPaymentResult.Pending,
            val checking: Boolean,
        ) : Status {
            val explorerUrl: String? get() = pending.explorerUrl
        }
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
            is SendDestinationResolution.Melt -> {
                resolution.prefillAmountSats?.let(::prefill)
                lock(
                    LockedRail.Melt(resolution.request, resolution.decoded, resolution.knownAmount),
                    resolution.requiresAmountEntry,
                )
            }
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

    /**
     * A BIP21 amount fills the keypad; it stays editable. If fiat rounding
     * would alter or zero out the requested sats, the keypad takes sats for
     * this payment, so what is shown is what is paid.
     */
    private fun prefill(requested: Long) {
        val filled = amount.filled(requested)
        if (filled.isFiat && filled.baseUnits != requested) {
            forceSatEntry = true
            amount = AmountEntry(raw = requested.toString(), unit = "sat", display = amount.display.satsFirst())
        } else {
            forceSatEntry = false
            amount = filled
        }
    }

    private fun AmountDisplayContext.satsFirst() = copy(preferredPrimary = AmountDisplayPrimary.Sats)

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
        // On a Bitcoin address's review only the mint is priced again, its
        // rows pending in place (§8).
        if (mintUrl != null && isBitcoinDestination && step == Step.Confirm && plan != null) {
            requoteMint(mintUrl)
        }
    }

    // MARK: - Amount

    // A BIP21 amount fiat can't show exactly keeps the keypad in sats.
    private var forceSatEntry = false
    private var currentDisplay: AmountDisplayContext = display

    /** The display or the price changed: the amount being typed follows it. */
    fun displayChanged(display: AmountDisplayContext) {
        currentDisplay = display
        amount = amount.reexpressed("sat", if (forceSatEntry) display.satsFirst() else display)
    }

    fun type(raw: String) {
        cancelMax()
        cachedMaxMeltQuote = null
        sendMaxRail = null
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
        amountRailSource?.let { return useRailMax(it) }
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
                // An on-chain melt's review adds the input and swap fees of
                // the proofs it spends, so its Max is sized with them too.
                val reviewsPreparation = isBitcoinDestination
                val payable = largestPayableMeltAmount(
                    balance = mint.balance,
                    rounds = if (reviewsPreparation) REVIEWED_MELT_MAX_ROUNDS else 4,
                    review = if (reviewsPreparation) {
                        { quote -> meltPreparationProbe { wallet.reviewMeltPreparation(quote.id, quote.mintUrl) } }
                    } else {
                        null
                    },
                ) { candidate ->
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

    /**
     * Savings drains its balance: asks the rail what arrives after the fee at
     * the current speed, so the keypad shows the amount sent (iOS parity).
     */
    private fun useRailMax(rail: PaymentRail) {
        val destination = meltDestination ?: return
        val balance = railSourceBalance
        if (balance <= 0L) return
        cancelMax()
        cachedMaxMeltQuote = null
        sendMaxRail = null
        val generation = maxGeneration
        val entryBeforeMax = amount.raw
        fun isCurrent() = generation == maxGeneration && step == Step.Amount && amount.raw == entryBeforeMax
        isFindingMax = true
        maxJob = scope.launch {
            try {
                val result = rail.quote(
                    RailQuoteRequest(
                        destination = destination,
                        amountSat = balance,
                        sendMax = true,
                        options = railOptions[rail.id],
                    ),
                )
                if (!isCurrent()) return@launch
                when (result) {
                    is RailQuoteResult.Quoted -> {
                        amount = amount.filledMax(result.quote.amountSat)
                        sendMaxRail = rail.id
                        if (result.quote.amountSat < balance) maxFeedback = "Amount adjusted for the network fee."
                    }
                    is RailQuoteResult.Unaffordable -> maxNotice = OnchainWalletException.InsufficientFunds(
                        neededSat = balance,
                        availableSat = result.availableSat,
                    ).message
                    is RailQuoteResult.Failed -> maxNotice = result.message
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

    /**
     * What the melt quote on the review depends on: a change asks for a new one.
     * A Bitcoin address's review prices only the mint again when another mint
     * is chosen there (§8: rows pending in place), so its mint is no key.
     */
    val quoteKey: QuoteKey
        get() = QuoteKey(
            face,
            locked,
            confirmAmount,
            activeMintUrl.takeUnless { isRouted && isBitcoinDestination && face == Face.Confirm },
            quoteAttempt,
        )

    /** The review waits for its quote on the layout the payment itself uses. */
    val isQuotePending: Boolean
        get() = step == Step.Confirm && locked is LockedRail.Melt && if (isRouted) {
            // A Bitcoin address shows its review, rows pending, while the plan is priced.
            plan == null && !isBitcoinDestination
        } else {
            meltQuote == null && quoteFailure == null
        }

    /** Quotes the melt under review. Runs until [quoteKey] changes. */
    suspend fun loadQuote() {
        if (face != Face.Confirm) return
        val rail = melt ?: return
        if (router != null) return loadPlan(router, rail)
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
        cancelRequote()
        plan = null
        quoteAttempt += 1
    }

    // MARK: - Routing (docs/product/onchain-wallet.md §7)

    /** Melts go through the router; Cashu Requests keep their own flow. */
    val isRouted: Boolean get() = router != null && melt != null

    /** Lightning invoices, offers and addresses, and Bitcoin addresses, as routing sees them. */
    val meltDestination: PaymentDestination?
        get() = melt?.let { PaymentDestination.from(it.raw, it.decoded) }

    /** The rails that could pay it (§7 step 1). */
    val candidateRails: List<PaymentRail>
        get() {
            val destination = meltDestination ?: return emptyList()
            return router?.candidates(destination).orEmpty()
        }

    /** Where this payment comes from: starts at Send's preference; picking a source changes this payment only. */
    var sendPreference by mutableStateOf(sendPreferenceSetting())
        private set

    /** The rail the amount step shows: the first candidate of the preferred source. */
    val amountRail: PaymentRail?
        get() = PaymentRouter.amountStepRail(candidateRails, sendPreference)

    /** The amount step's source when it is not a mint: that rail's balance, whose Max drains it. */
    val amountRailSource: PaymentRail?
        get() = amountRail?.takeIf { it.id != PaymentRailID.Cashu }

    val railSourceBalance: Long
        get() = amountRailSource?.let { railStatuses()[it.id]?.spendableSat ?: it.balance.value.spendableSat } ?: 0L

    /** A Bitcoin address keeps one review anatomy for both sources (§8). */
    val isBitcoinDestination: Boolean get() = meltDestination is PaymentDestination.BitcoinAddress

    /** The route row (§1) shows only while Savings can pay this address. */
    val showsRouteRow: Boolean
        get() = isBitcoinDestination && candidateRails.any { it.privacy == PaymentPrivacy.Standard }

    /** Continue is blocked only when no candidate rail can afford the amount. */
    val anotherRailCanPay: Boolean
        get() = PaymentRouter.anyCandidateAffords(
            candidates = candidateRails.filter { it.id != amountRail?.id },
            amountSat = amount.baseUnits,
        ) { candidate ->
            if (candidate.id == PaymentRailID.Cashu) mint?.balance ?: 0L else railStatuses()[candidate.id]?.spendableSat ?: 0L
        }

    var plan by mutableStateOf<RoutePlan?>(null)
        private set
    /** A rail is priced again: fee and total wait for it, and Pay waits too. */
    var requoting by mutableStateOf(false)
        private set
    private var requoteJob: Job? = null
    private var requoteGeneration = 0
    // Review's choices per rail (the on-chain fee and coins, the mint's speed).
    private var railOptions by mutableStateOf<Map<PaymentRailID, RailQuoteOptions>>(emptyMap())
    // "Max" on a rail that drains its balance; typing clears it.
    private var sendMaxRail by mutableStateOf<PaymentRailID?>(null)

    private fun cancelRequote() {
        requoteGeneration += 1
        requoteJob?.cancel()
        requoteJob = null
        requoting = false
    }

    /** Plans the payment (§7): every rail that can pay it is quoted, and the review shows the selected quote. */
    private suspend fun loadPlan(router: PaymentRouter, rail: LockedRail.Melt) {
        val destination = meltDestination ?: return
        cancelRequote()
        plan = null
        val cashuOptions = CashuQuoteOptions(
            selectedMintUrl = selectedMintUrl,
            // A quote Max already fetched for this amount is reused as is.
            reusableQuote = cachedMaxMeltQuote.takeIf { rail.knownAmount == null },
            // Review's Speed for the mint carries over a retry.
            feeTier = (railOptions[PaymentRailID.Cashu] as? CashuQuoteOptions)?.feeTier,
        )
        plan = router.plan(
            destination = destination,
            // Invoices and offers carry their own amount; addresses pass the entry.
            amountSat = if (rail.knownAmount != null) null else confirmAmount,
            preference = sendPreference,
            options = railOptions + (PaymentRailID.Cashu to cashuOptions),
            sendMaxRail = sendMaxRail,
        )
    }

    /** The selected rail was only evaluated locally: fetch its real quote now. */
    private fun resolveSelected() {
        val router = router ?: return
        val base = plan ?: return
        cancelRequote()
        val generation = requoteGeneration
        requoting = true
        requoteJob = scope.launch {
            try {
                val resolved = router.resolve(base)
                if (generation == requoteGeneration) plan = router.replan(resolved, sendPreference)
            } finally {
                if (generation == requoteGeneration) requoting = false
            }
        }
    }

    /** A rail's Review choice changed (fee, coins): that rail is priced again. */
    fun requote(railId: PaymentRailID, options: RailQuoteOptions) {
        railOptions = railOptions + (railId to options)
        val router = router ?: return
        val base = plan ?: return
        cancelRequote()
        val generation = requoteGeneration
        requoting = true
        requoteJob = scope.launch {
            try {
                val updated = router.requote(base, railId, options)
                // Keep the pinned rail selected unless the user picked another
                // source while this requote was in flight.
                if (generation == requoteGeneration) {
                    val next = if (updated.preference == sendPreference) updated else router.replan(updated, sendPreference)
                    plan = next
                    if (next.needsQuote) resolveSelected()
                }
            } finally {
                if (generation == requoteGeneration) requoting = false
            }
        }
    }

    /** The selected rail's Review choice changed. */
    fun changeSelectedOptions(options: RailQuoteOptions) {
        plan?.selected?.railId?.let { requote(it, options) }
    }

    private fun requoteMint(mintUrl: String) {
        val previous = railOptions[PaymentRailID.Cashu] as? CashuQuoteOptions
        requote(PaymentRailID.Cashu, CashuQuoteOptions(selectedMintUrl = mintUrl, feeTier = previous?.feeTier))
    }

    /**
     * A source picked in the list (§1): this payment only, the same quotes
     * decided again. A Spending mint other than the priced one is asked for
     * its quote; a mint only evaluated locally is asked now (§7 step 2), its
     * rows pending in place.
     */
    fun pickSource(source: RouteSource) {
        val router = router ?: return
        val current = plan ?: return
        if (source.selected) return
        val key = source.key
        if (key.railId == PaymentRailID.Cashu) {
            sendPreference = PaymentPrivacy.Private
            plan = router.replan(current, sendPreference)
            val mintUrl = key.mintUrl
            val priced = current.candidates.firstOrNull { it.railId == PaymentRailID.Cashu }?.mintUrl
            if (mintUrl != null && mintUrl != priced) {
                selectedMintUrl = mintUrl
                requoteMint(mintUrl)
                return
            }
        } else {
            sendPreference = current.candidates.firstOrNull { it.railId == key.railId }?.privacy ?: PaymentPrivacy.Standard
            plan = router.replan(current, sendPreference)
        }
        if (plan?.needsQuote == true) resolveSelected()
    }

    /** The header's Back and Change Amount. */
    fun back() {
        when (step) {
            Step.Amount, Step.Confirm -> if (step == Step.Confirm && canChangeAmount) {
                step = Step.Amount
                meltQuote = null
                quoteFailure = null
                cancelRequote()
                plan = null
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
        if (forceSatEntry) {
            forceSatEntry = false
            amount = AmountEntry(unit = "sat", display = currentDisplay)
        }
        amount = amount.withRaw("")
        cancelRequote()
        plan = null
        railOptions = emptyMap()
        sendMaxRail = null
        sendPreference = sendPreferenceSetting()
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
        if (rail is LockedRail.Melt && router != null) return payPlan(router, rail)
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

    /**
     * Pays the plan's selected quote through the router (§7), and saves the
     * source it ran with as Send's preference (§1).
     */
    private fun payPlan(router: PaymentRouter, rail: LockedRail.Melt) {
        val current = plan ?: return
        val quote = current.selectedQuote ?: return
        // Never submit a stale quote while a requote or source switch is in flight.
        if (requoting) return
        cancelRequote()
        val details = railPaymentDetails(quote, confirmAmount, rail.decoded)
        cachedMaxMeltQuote = null
        if (current.privacySwitch != PrivacySwitchState.Hidden) saveSendPreference(current.preference)
        step = Step.Sending(details)
        scope.launch {
            step = when (val result = router.pay(quote)) {
                is RailPaymentResult.Settled -> sentStep(result.detail, details)
                is RailPaymentResult.Pending -> when (result.kind) {
                    // The mint accepted it and settles in the background.
                    PendingKind.Processing -> sentStep(result.detail, details)
                    PendingKind.PossiblySent -> {
                        checkPending(Step.Unconfirmed(details = details, pending = result, checking = true), immediately = false)
                        return@launch
                    }
                }
                is RailPaymentResult.Failed -> Step.Failed(
                    details.resolvingFailed(),
                    result.error.toSendFailure(
                        // A melt the mint hasn't confirmed is followed to its outcome.
                        awaitedQuoteId = (result.error as? MeltPaymentRecoveryException)?.takeIf { it.unresolved }?.quoteId,
                    ).copy(requiresFreshQuote = result.requiresFreshQuote),
                )
            }
        }
    }

    /** A plan's payment settled, or is settling in the background: the sent face. */
    private fun sentStep(detail: RailPaymentDetail?, details: SendPaymentDetails): Step.Sent = when (detail) {
        is CashuMeltPayment -> Step.Sent(details.withMeltResult(detail.result), detail.result, meltQuoteId = detail.quoteId)
        // What was actually broadcast, not the estimate.
        is RailSendResult -> Step.Sent(onchainSendPaymentDetails(detail, details), result = null, onchain = detail)
        else -> Step.Sent(details, null)
    }

    /**
     * Rechecks a payment the rail couldn't confirm, a few times; the rail
     * resends the same transaction when its server lacks it. Check Again
     * asks [immediately].
     */
    fun checkPending(pending: Step.Unconfirmed, immediately: Boolean = true) {
        val router = router ?: return
        step = pending.copy(checking = true)
        scope.launch {
            val waits = if (immediately) listOf(0L, 5_000L, 15_000L) else listOf(3_000L, 10_000L, 30_000L)
            for (wait in waits) {
                delay(wait)
                if ((step as? Step.Unconfirmed)?.pending != pending.pending) return@launch
                when (val result = router.recheck(pending.pending)) {
                    is RailPaymentResult.Settled -> {
                        step = sentStep(result.detail, pending.details)
                        return@launch
                    }
                    // Refused, and its coins are back: nothing was sent.
                    is RailPaymentResult.Failed -> {
                        step = Step.Failed(pending.details, SendFailure(result.error.walletMessage))
                        return@launch
                    }
                    // Still unclear: keep checking; a sync settles it too.
                    is RailPaymentResult.Pending -> Unit
                }
            }
            if ((step as? Step.Unconfirmed)?.pending == pending.pending) step = pending.copy(checking = false)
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
