package com.cashu.me.ui.receive

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountEntry
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteRetryState
import com.cashu.me.model.MintQuoteRetryStatus
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.TransactionKind
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.quotes.WatchedMintQuote
import com.cashu.me.quotes.normalizedOfferDescription
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.PaymentRouter
import com.cashu.me.ui.rails.spendingMintsForReceive
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.wallet.ReceiveConfirmationOwner
import com.cashu.me.wallet.ReceiveRequestFlowWallet
import com.cashu.me.wallet.WalletState
import com.cashu.me.wallet.userFacingWalletMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/** Why there is no request to show, and what Try Again asks for (iOS `ReceiveRequestFailure`). */
internal data class ReceiveRequestFailure(val message: String, val retry: Retry) {
    data class Retry(
        val method: PaymentMethodKind,
        val amountless: Boolean,
        val forceNew: Boolean,
        /** An amount given apart from the keypad. Without one, the typed amount is read again. */
        val amount: Long?,
    )

    val title: String
        get() = when (retry.method) {
            PaymentMethodKind.Bolt11,
            PaymentMethodKind.Bolt12 -> "Couldn't Create Invoice"
            PaymentMethodKind.Onchain -> "Couldn't Create Address"
        }
}

/** What one payment brought in, as it was when its ecash was issued (iOS `ReceiveReceipt`). */
internal data class ReceiveReceipt(
    val amount: Long,
    val unit: String,
    val mintName: String?,
    val method: PaymentMethodKind,
)

internal enum class MintQuoteSettlementState {
    Waiting,
    PaymentDetected,
    Issuing,
    RetryScheduled,
    NeedsAttention,
    Ready,
}

/**
 * A request on screen and what the wallet has said about it since. Each
 * showing has its own, so a request that is sliding away keeps what it showed.
 */
@Stable
internal class ShownReceiveRequest(
    /** The quote as it was when the request came up. */
    val quote: MintQuoteInfo,
    retryStatus: MintQuoteRetryStatus,
    deposit: OnchainPaymentObservation?,
) {
    var watched by mutableStateOf(WatchedMintQuote(quote, retryStatus, deposit = deposit))
        private set

    /** A retry the user asked for shows at once, before the mint has answered the check that comes first. */
    var isRetrying by mutableStateOf(false)
        private set

    private val isIssuing: Boolean get() = watched.isIssuing || isRetrying

    // Issuance clears its own signs a frame before the receipt takes over, and
    // that frame used to fall back to the expiry countdown. A one-shot invoice
    // that has started adding its payment keeps saying so.
    private var hasStartedAdding by mutableStateOf(false)

    init {
        noteAdding()
    }

    fun update(update: WatchedMintQuote) {
        watched = update.copy(deposit = update.deposit ?: watched.deposit)
        noteAdding()
    }

    fun retrying(running: Boolean) {
        isRetrying = running
        noteAdding()
    }

    private fun noteAdding() {
        val state = liveSettlementState
        if (state == MintQuoteSettlementState.Issuing || state == MintQuoteSettlementState.PaymentDetected) {
            hasStartedAdding = true
        }
    }

    private val liveSettlementState: MintQuoteSettlementState?
        get() {
            val quote = watched.quote
            val retry = watched.retryStatus.state
            return when {
                quote.paymentMethod == PaymentMethodKind.Onchain -> null
                isIssuing -> MintQuoteSettlementState.Issuing
                quote.mintableAmount > 0 -> when (retry) {
                    MintQuoteRetryState.NeedsAttention -> MintQuoteSettlementState.NeedsAttention
                    MintQuoteRetryState.RetryScheduled -> MintQuoteSettlementState.RetryScheduled
                    MintQuoteRetryState.None -> MintQuoteSettlementState.PaymentDetected
                }
                quote.paymentMethod != PaymentMethodKind.Bolt12 -> null
                quote.amountIssued > 0 -> MintQuoteSettlementState.Ready
                else -> MintQuoteSettlementState.Waiting
            }
        }

    /** Where a Lightning payment to this request stands; null while there is nothing to say about one. */
    val settlementState: MintQuoteSettlementState?
        get() = liveSettlementState ?: MintQuoteSettlementState.Issuing.takeIf {
            hasStartedAdding && watched.quote.paymentMethod == PaymentMethodKind.Bolt11
        }

    /** Where an on-chain deposit to this address stands; null for the other rails. */
    val depositStatus: OnchainDepositStatus?
        get() {
            val quote = watched.quote
            if (quote.paymentMethod != PaymentMethodKind.Onchain) return null
            return OnchainDepositStatus.resolve(
                amountPaid = quote.amountPaid,
                amountIssued = quote.amountIssued,
                observation = watched.deposit,
                retryState = if (isIssuing) MintQuoteRetryState.None else watched.retryStatus.state,
                isPastExpiry = quote.isExpired,
            )
        }
}

/**
 * Asking for a payment, from the first digit until its ecash is in the wallet:
 * the mint, unit, method and amount, the invoice, offer or address made for
 * them, and watching it be paid (iOS `ReceiveRequestFlow`).
 *
 * Everything runs in [scope] or in the screen's effects, so closing the screen
 * only stops the waiting. Making a request and issuing what was paid are the
 * wallet's work and finish without it.
 */
@Stable
internal class ReceiveRequestFlow(
    private val wallet: ReceiveRequestFlowWallet,
    private val requestStore: CashuRequestStore,
    private val scope: CoroutineScope,
    private val walletState: () -> WalletState,
    display: AmountDisplayContext,
    initialQuote: MintQuoteInfo?,
    /** Whether Savings, the wallet's own on-chain address, can receive (docs/product/onchain-wallet.md §5). */
    private val ownOnchainAvailable: () -> Boolean = { false },
    /** Where an on-chain request goes until another source is picked: Receive's remembered preference (§1). */
    initialReceivePrivacy: PaymentPrivacy = PaymentPrivacy.Private,
) {
    sealed interface Step {
        /** The keypad, or the wait for a request that needs no amount. */
        data object Input : Step
        data class Request(val shown: ShownReceiveRequest) : Step

        /** Savings: this wallet's own on-chain address, no mint involved. */
        data object OwnAddress : Step
        data class Failed(val failure: ReceiveRequestFailure) : Step

        /** Paid. [behind] is the step the receipt covers; a reusable offer goes back to it. */
        data class Received(val receipt: ReceiveReceipt, val behind: Step) : Step
    }

    var step by mutableStateOf<Step>(initialQuote?.let { Step.Request(shown(it)) } ?: Step.Input)
        private set

    /** The step without its receipt, which is what fades out from under one. */
    var face: Step
        get() = step.let { (it as? Step.Received)?.behind ?: it }
        // A request that is made while a receipt is up waits behind it.
        private set(value) {
            step = (step as? Step.Received)?.copy(behind = value) ?: value
        }

    val shownRequest: ShownReceiveRequest? get() = (face as? Step.Request)?.shown
    private val shownQuote: MintQuoteInfo? get() = shownRequest?.quote

    var method by mutableStateOf(initialQuote?.paymentMethod ?: PaymentMethodKind.Bolt11)
        private set

    /** A request is being made. One already on screen stays up until it lands. */
    var isCreating by mutableStateOf(false)
        private set

    // A new request replaces the one still being made, so the slowest answer
    // cannot take the place of the latest.
    private val creation = LatestRequestRunner(scope) { isCreating = it }

    /** Why the entered request cannot be made. */
    var inputError by mutableStateOf<String?>(null)
        private set

    // MARK: - Mint, unit and method

    // The mint picked here is for this receive only; the wallet's default mint
    // is left alone.
    private var pickedMintUrl by mutableStateOf<String?>(null)
    private var pickedUnit by mutableStateOf<String?>(null)

    /** The mint this receive uses. A request on screen speaks for its own. */
    val mint: MintInfo?
        get() = walletState().run {
            val quote = shownQuote
            if (quote != null) {
                mints.firstOrNull { it.url == quote.mintUrl }
            } else {
                receiveMintSelection(mints, pickedMintUrl, activeMint)
            }
        }

    /**
     * The mint's methods. "On-chain address" is offered whenever Savings is
     * available, mint or not (§5); without a mint it is the one way in.
     */
    val methods: List<PaymentMethodKind>
        get() {
            val mintMethods = mint?.supportedMintMethods?.ifEmpty { null } ?: listOf(PaymentMethodKind.Bolt11)
            val own = ownOnchainAvailable()
            return when {
                own && mint == null -> listOf(PaymentMethodKind.Onchain)
                own && PaymentMethodKind.Onchain !in mintMethods ->
                    (mintMethods + PaymentMethodKind.Onchain).sortedBy { it.sortOrder }
                else -> mintMethods
            }
        }

    // MARK: - Where an on-chain payment goes (§1 "Receive to")

    /** The mints that can hand out an on-chain deposit address: Spending's rows. */
    val spendingMints: List<MintInfo> get() = spendingMintsForReceive(walletState().mints)

    // The mint picked in "Receive to", for this receive only.
    private var receiveMintOverride by mutableStateOf<String?>(null)

    /**
     * The mint a Spending address comes from: the shown quote's, the one
     * picked in the list, this receive's mint, else the first that can.
     */
    val onchainTargetMint: MintInfo?
        get() {
            val mints = spendingMints
            fun find(url: String?) = url?.let { wanted ->
                mints.firstOrNull { MintUrlIdentity.normalized(it.url) == MintUrlIdentity.normalized(wanted) }
            }
            return find(shownQuote?.takeIf { it.paymentMethod == PaymentMethodKind.Onchain }?.mintUrl)
                ?: find(receiveMintOverride)
                ?: find(mint?.url)
                ?: mints.firstOrNull()
        }

    val canReceiveOwnOnchain: Boolean get() = ownOnchainAvailable()

    /** Which sources can take an on-chain payment now. */
    val onchainPrivacyChoice: Set<PaymentPrivacy>
        get() = buildSet {
            if (mint != null && onchainTargetMint != null) add(PaymentPrivacy.Private)
            if (ownOnchainAvailable()) add(PaymentPrivacy.Standard)
        }

    /** Starts at Receive's preference; picking a source changes only the request on screen until it is used (§1). */
    var receivePrivacy by mutableStateOf(initialReceivePrivacy)
        private set

    val onchainPrivacy: PaymentPrivacy
        get() = PaymentRouter.effectivePrivacy(onchainPrivacyChoice, receivePrivacy) ?: PaymentPrivacy.Private

    /** Savings picked in "Receive to": the wallet's own address, in place. */
    fun useOwnAddress() {
        receivePrivacy = PaymentPrivacy.Standard
        inputError = null
        keepWatchingShownAddress()
        face = Step.OwnAddress
    }

    /** A Spending mint picked in "Receive to": its deposit address, in place. */
    fun addressAt(mintUrl: String) {
        receivePrivacy = PaymentPrivacy.Private
        inputError = null
        receiveMintOverride = mintUrl
        keepWatchingShownAddress()
        create(PaymentMethodKind.Onchain, amountless = true, targetMintUrl = mintUrl)
    }

    /** A payment may already be on its way to the address being replaced, so it is still watched. */
    private fun keepWatchingShownAddress() {
        val quote = shownQuote
        if (quote?.paymentMethod == PaymentMethodKind.Onchain && quote.state != MintQuoteState.Issued) {
            oldAddresses = oldAddresses + quote.id
        }
    }

    /**
     * Fail closed: only mints that advertised NUT-04 bolt12 description=true
     * get a Description row / description minting.
     */
    val supportsOfferDescription: Boolean get() = mint?.supportsBolt12MintDescription == true

    /** NUT-04 mintable units only; on-chain always mints sat. */
    val unit: String
        get() = shownQuote?.unit
            ?: if (method == PaymentMethodKind.Onchain) "sat" else mint?.resolvedMintUnit(pickedUnit) ?: "sat"

    val canChooseUnit: Boolean
        get() = mint?.supportsMultipleMintUnits == true && method != PaymentMethodKind.Onchain

    var amount by mutableStateOf(AmountEntry(unit = unit, display = display))
        private set

    /** The unit, the display or the price changed: the amount being typed follows it. */
    fun entryContextChanged(display: AmountDisplayContext) {
        amount = amount.reexpressed(unit, display)
    }

    /** Another mint, or news about this one: its unit is the default again, and its methods may differ. */
    fun mintChanged() {
        if (shownQuote != null) return
        pickedUnit = null
        // A mint without the keypad's method lands on a request that needs no
        // amount, not on a keypad that can't create one.
        if (method !in methods) selectMethod(methods.first())
    }

    fun type(raw: String) {
        amount = amount.withRaw(raw)
        inputError = null
    }

    fun selectMint(mint: MintInfo?) {
        mint?.let { pickedMintUrl = it.url }
        type("")
    }

    fun selectUnit(unit: String) {
        pickedUnit = unit
        type("")
    }

    /**
     * Rails that need no amount skip the keypad and create their request at
     * once. An on-chain address goes to Savings when that is where Receive
     * starts (§1).
     */
    fun selectMethod(method: PaymentMethodKind) {
        this.method = method
        type("")
        if (method == PaymentMethodKind.Onchain && onchainPrivacy == PaymentPrivacy.Standard) {
            face = Step.OwnAddress
            return
        }
        if (!method.requiresMintAmount) create(method, amountless = true)
    }

    // MARK: - The reusable offer's description

    /**
     * What the next reusable offer says to its payer. It is read once per mint
     * and unit from the last offer shown there, so opening this again reloads
     * that offer instead of minting a duplicate: CDK never returns an offer's
     * description, and the stored memo is the only record of it.
     */
    private var offerDescription: String? = null
    private var offerDescriptionReadFor: String? = null

    /** The mint and unit an offer description belongs to. */
    val offerDescriptionContext: String? get() = mint?.url?.let { "$it|$unit" }

    /** The context, the stored requests, or the mint's support changed. */
    fun restoreOfferDescription() {
        val context = offerDescriptionContext
        if (offerDescriptionReadFor != context || !supportsOfferDescription) {
            offerDescription = null
            offerDescriptionReadFor = null
        }
        val mint = mint ?: return
        if (!supportsOfferDescription || offerDescriptionReadFor != null) return
        val quote = shownQuote
        offerDescription = if (quote != null) {
            requestStore.state.value.requests.firstOrNull { it.quoteId == quote.id }?.memo ?: quote.description
        } else {
            requestStore.lastPresentedAmountlessOffer(mint.url, unit)?.memo
        }
        offerDescriptionReadFor = context
    }

    // MARK: - Making a request

    fun createRequest() = create(method, amountless = !method.requiresMintAmount && amount.isZero)

    fun tryAgain() {
        val retry = (face as? Step.Failed)?.failure?.retry ?: return
        face = Step.Input
        create(retry.method, retry.amountless, retry.forceNew, retry.amount)
    }

    fun newReusableOffer() {
        method = PaymentMethodKind.Bolt12
        type("")
        create(PaymentMethodKind.Bolt12, amountless = true, forceNew = true)
    }

    /** A payment may already be on its way to the old address, so it is still watched ([followOldAddress]). */
    fun newAddress() {
        val quote = shownQuote
        if (quote?.paymentMethod == PaymentMethodKind.Onchain && quote.state != MintQuoteState.Issued) {
            oldAddresses = oldAddresses + quote.id
        }
        create(PaymentMethodKind.Onchain, amountless = true, forceNew = true)
    }

    /** Offers are immutable: an amount mints a new one, and none goes back to the offer for any amount. */
    fun setOfferAmount(next: Long?) {
        method = PaymentMethodKind.Bolt12
        inputError = null
        if (next == null || next <= 0L) {
            amount = amount.withRaw("")
            create(PaymentMethodKind.Bolt12, amountless = true)
        } else {
            amount = AmountEntry(unit = unit, display = amount.display).filled(next)
            create(PaymentMethodKind.Bolt12, amountless = false, amount = next)
        }
    }

    /** A description mints a new offer, and none goes back to the plain one. A fixed amount stays. */
    fun setOfferDescription(next: String?) {
        offerDescription = normalizedOfferDescription(next)
        offerDescriptionReadFor = offerDescriptionContext
        val quote = shownQuote
        val keepsAmount = quote?.paymentMethod == PaymentMethodKind.Bolt12 && !quote.isAmountless
        setOfferAmount(quote?.amount.takeIf { keepsAmount })
    }

    private fun create(
        method: PaymentMethodKind,
        amountless: Boolean,
        forceNew: Boolean = false,
        amount: Long? = null,
        /** The mint to ask; an on-chain address defaults to Spending's mint. */
        targetMintUrl: String? = null,
    ) {
        // One read of the entry, so the amount and its unit always match.
        val typed = this.amount
        val given = amount?.takeIf { it > 0L }
        val explicit = given ?: typed.baseUnits.takeIf { it > 0L }
        if (!amountless && method.requiresMintAmount && explicit == null) {
            inputError = "Enter an amount."
            return
        }
        val mintUrl = targetMintUrl
            ?: onchainTargetMint?.url?.takeIf { method == PaymentMethodKind.Onchain && mint != null }
            ?: mint?.url
        if (mintUrl == null) {
            inputError = "Add a mint first."
            return
        }
        inputError = null
        // Whoever pays an address decides how much, whatever the keypad says.
        val requested = if (amountless || method == PaymentMethodKind.Onchain) null else explicit
        val requestUnit = when {
            method == PaymentMethodKind.Onchain -> "sat"
            requested == null || given != null -> unit
            else -> typed.unit
        }
        // Reuse only matches an offer carrying this exact description, so a
        // changed one mints fresh.
        val description = offerDescription.takeIf { method == PaymentMethodKind.Bolt12 && supportsOfferDescription }
        creation.launch(
            block = {
                val existing = when {
                    forceNew -> null
                    // The same address is handed out until the mint credits it.
                    method == PaymentMethodKind.Onchain -> wallet.existingOnchainMintQuote(targetMintUrl = mintUrl)
                    method == PaymentMethodKind.Bolt12 && amountless -> wallet.existingAmountlessBolt12Offer(
                        unit = requestUnit,
                        description = description,
                        targetMintUrl = mintUrl,
                    )
                    else -> null
                }
                existing ?: wallet.createMintQuote(
                    amount = requested,
                    method = method,
                    unit = requestUnit,
                    description = description,
                    targetMintUrl = mintUrl,
                )
            },
            onSuccess = ::show,
            onFailure = { error ->
                val retry = ReceiveRequestFailure.Retry(method, amountless, forceNew, amount)
                face = Step.Failed(ReceiveRequestFailure(error.userFacingWalletMessage, retry))
            },
        )
    }

    private fun show(quote: MintQuoteInfo) {
        // The reused offer may be the one on screen, which then stays as it is.
        if (quote == shownQuote) return
        if (quote.id != shownQuote?.id) offerIssuance = ReusableMintPaymentObservation(quote.amountIssued)
        face = Step.Request(shown(quote))
    }

    /**
     * Starts from the last sighting History holds (its note keeps the
     * confirmation count), so a reopened address is current before the first
     * explorer answer.
     */
    private fun shown(quote: MintQuoteInfo) = ShownReceiveRequest(
        quote = quote,
        retryStatus = wallet.mintQuoteRetryStatus(quote.id),
        deposit = walletState().transactions.firstOrNull {
            it.quoteId == quote.id && it.kind == TransactionKind.Onchain &&
                !it.preimage.isNullOrEmpty() && !it.isUnfundedAddress
        }?.let {
            val confirmations = (it.onchainDeposit as? OnchainDepositStatus.Confirming)?.confirmations
            OnchainPaymentObservation(
                txid = it.preimage.orEmpty(),
                amount = it.amount,
                confirmed = confirmations != null,
                confirmations = confirmations,
            )
        },
    )

    // MARK: - The request on screen

    // What the offer on screen had issued at its last receipt. It outlives the
    // receipt, so the payment that one was for cannot bring up another.
    private var offerIssuance = ReusableMintPaymentObservation(initialQuote?.amountIssued ?: 0)

    /** The request came up: a reusable offer joins History, which is then read again. */
    suspend fun present(request: ShownReceiveRequest) {
        val quote = request.quote
        if (quote.paymentMethod == PaymentMethodKind.Bolt12) {
            requestStore.upsertQuoteIntent(
                quoteId = quote.id,
                quoteKind = "bolt12",
                // CDK reports the latest payment as the quote amount after it has
                // been paid. Keep the intent amountless so History continues to
                // represent this as an "Any" reusable invoice.
                amount = quote.amount.takeUnless { quote.isAmountless },
                unit = quote.unit,
                mints = listOfNotNull(quote.mintUrl ?: mint?.url),
                // An offer's description is immutable like the offer itself, so a
                // null here means "unknown" and must not wipe the stored memo.
                memo = quote.description,
                encoded = quote.request,
            )
            requestStore.markQuotePresented(quote.id)
        }
        wallet.loadTransactions(includeRemoteObservations = false)
    }

    /** Watches [request] for as long as it is composed, and brings up the receipt of what it is paid. */
    suspend fun follow(request: ShownReceiveRequest) {
        wallet.watchMintQuote(request.quote.id, ReceiveConfirmationOwner.InFlow).collect { update ->
            request.update(update)
            if (!update.isIssuing) received(update.quote)
        }
    }

    /**
     * Success is issued ecash. A paid invoice is not yet a successful ecash
     * receive, so the request stays up.
     */
    private fun received(quote: MintQuoteInfo) {
        // A request keeps its watch while it slides away. Only the one on
        // screen has a receipt, and one receipt at a time.
        if (step is Step.Received || shownQuote?.id != quote.id) return
        val amount = if (quote.paymentMethod == PaymentMethodKind.Bolt12) {
            offerIssuance.newlyIssuedAmount(quote.amountIssued) ?: return
        } else {
            if (!quote.hasSettledPayment) return
            quote.amountIssued
        }
        val mintName = walletState().mints.firstOrNull { it.url == quote.mintUrl }?.name ?: quote.mintUrl
        step = Step.Received(
            receipt = ReceiveReceipt(amount, quote.unit, mintName, quote.paymentMethod),
            behind = Step.Request(shown(quote)),
        )
    }

    /** Done on the receipt of a reusable offer: the same offer, ready for its next payment. */
    fun returnToRequest() {
        val behind = (step as? Step.Received)?.behind ?: return
        step = if (behind is Step.Request) Step.Request(shown(behind.shown.quote)) else behind
    }

    /** Asks the mint again for ecash that was paid for and not issued. [follow] shows what comes of it. */
    fun retryIssuing(request: ShownReceiveRequest) {
        if (request.isRetrying) return
        request.retrying(true)
        scope.launch {
            try {
                wallet.refreshPendingMintQuote(
                    request.quote.id,
                    confirmationOwner = ReceiveConfirmationOwner.InFlow,
                    force = true,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // The wallet schedules the next try and reports it to [follow].
            } finally {
                request.retrying(false)
            }
        }
    }

    /** Once there is a deposit to measure, asks the mint how many confirmations it waits for. */
    fun depositSeen(request: ShownReceiveRequest) {
        request.watched.quote.mintUrl?.let(wallet::refreshOnchainConfirmations)
    }

    // MARK: - Addresses replaced by a new one

    /** Quotes of the addresses this screen has replaced. */
    var oldAddresses by mutableStateOf(emptySet<String>())
        private set

    /**
     * Brings up the receipt of a payment to an address that was replaced while
     * it was under way. Runs for as long as no receipt is up; the wallet's own
     * sweep goes on after the screen has closed.
     */
    suspend fun followOldAddress(quoteId: String) {
        val quote = wallet.watchMintQuote(quoteId, ReceiveConfirmationOwner.InFlow)
            .firstOrNull { it.quote.hasSettledPayment }?.quote ?: return
        oldAddresses = oldAddresses - quoteId
        step = Step.Received(
            receipt = ReceiveReceipt(
                amount = quote.amountIssued,
                // On-chain always mints sat.
                unit = "sat",
                mintName = walletState().mints.firstOrNull { it.url == quote.mintUrl }?.name ?: mint?.name,
                method = quote.paymentMethod,
            ),
            behind = face,
        )
    }
}
