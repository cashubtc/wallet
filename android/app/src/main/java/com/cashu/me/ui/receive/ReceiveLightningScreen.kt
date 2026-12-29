package com.cashu.me.ui.receive

import com.cashu.me.Models.MintUrlIdentity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.QrCode
import com.cashu.me.Core.NPCService
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.successGrowSpec
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.cashu.me.Core.normalizedOfferDescription
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.CashuRequestStore
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.OnchainExplorer
import com.cashu.me.Core.OnchainPaymentObservation
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.ReceiveConfirmationOwner
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintQuoteDisplayExpiry
import com.cashu.me.Core.quoteExpiryText
import com.cashu.me.Core.shouldPollMintQuote
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteRetryState
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.AmountEntryHero
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.ExplorerLinkRow
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.IconSwap
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.ActivityDetailTopBar
import com.cashu.me.ui.components.LocalActivityDetailPage
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.UnitPickerSheet
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CapsuleShape
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits
import com.cashu.me.ui.testing.UiTestTags
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.SideEffect
import com.cashu.me.ui.components.OnchainDepositProgress
import com.cashu.me.ui.components.onchainDepositSpoken
import com.cashu.me.ui.theme.rememberReducedMotion
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRouter
import com.cashu.me.Core.Rails.RailReceiveRequest
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.bitcoin.BitcoinAddressReceiveFace
import com.cashu.me.ui.bitcoin.OnchainOwnAddressFace
import androidx.compose.material.icons.outlined.Info
import com.cashu.me.ui.rails.RouteDirection
import com.cashu.me.ui.rails.RouteRow
import com.cashu.me.ui.rails.RouteSource
import com.cashu.me.ui.rails.RouteSourceKey
import com.cashu.me.ui.rails.SourceListSheet
import com.cashu.me.ui.rails.receiveRouteSources
import com.cashu.me.ui.rails.spendingMintsForReceive
import com.cashu.me.ui.bitcoin.collectOnchainRailState
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Models.TransactionKind
import com.cashu.me.ui.components.paymentDetailWidth
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.LocalInDetailRowGroup
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.KeyboardBottomSheet
import com.cashu.me.ui.components.TextButtonContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Serializes superseding async request creations (e.g. editing a BOLT12
 * amount/description or requesting a new on-chain address) so cancellation is
 * always rethrown and a superseded job never overwrites or clears loading
 * state for a newer request.
 */
internal class LatestRequestRunner(
    private val scope: CoroutineScope,
    private val onLoadingChanged: (Boolean) -> Unit,
) {
    private var activeJob: Job? = null
    private var generation: Long = 0L

    fun <T> launch(
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Throwable) -> Unit,
    ): Job {
        val myGeneration = ++generation
        onLoadingChanged(true)
        activeJob?.cancel()
        val job = scope.launch {
            try {
                val value = block()
                if (generation == myGeneration) {
                    onSuccess(value)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (generation == myGeneration) {
                    onFailure(t)
                }
            } finally {
                if (generation == myGeneration) {
                    onLoadingChanged(false)
                }
            }
        }
        activeJob = job
        return job
    }
}

private sealed interface ReceiveLnFace {
    data object Input : ReceiveLnFace
    data class Display(val quote: MintQuoteInfo) : ReceiveLnFace

    /** Savings: this wallet's own on-chain address, no mint involved. */
    data object OwnAddress : ReceiveLnFace
    data class Failure(
        val title: String,
        val detail: String,
        val retry: Retry,
    ) : ReceiveLnFace

    data class Retry(
        val method: PaymentMethodKind,
        val amountless: Boolean,
        val forceNew: Boolean,
        val amountOverride: Long?,
    )
}

internal enum class MintQuoteSettlementState {
    Waiting,
    PaymentDetected,
    Issuing,
    RetryScheduled,
    NeedsAttention,
    Ready,
}

private fun receiveRequestHeaderTitle(method: PaymentMethodKind): String = when (method) {
    PaymentMethodKind.Bolt11 -> "Lightning Invoice"
    PaymentMethodKind.Bolt12 -> "Reusable Invoice"
    PaymentMethodKind.Onchain -> "Bitcoin Address"
}

private fun receiveRequestFailureTitle(method: PaymentMethodKind): String = when (method) {
    PaymentMethodKind.Bolt11,
    PaymentMethodKind.Bolt12 -> "Couldn't Create Invoice"
    PaymentMethodKind.Onchain -> "Couldn't Create Address"
}

/** Defensive cap for the payer-facing BOLT12 offer description. */
private const val MAX_OFFER_DESCRIPTION_LENGTH = 640

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiveLightningScreen(
    walletManager: WalletManager,
    npcService: NPCService,
    cashuRequestStore: CashuRequestStore,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onClose: () -> Unit,
    initialQuote: MintQuoteInfo? = null,
    onCompactSheetChanged: (Boolean) -> Unit = {},
    // Reopened from Home or History, a live request is a page: Back in its
    // top bar, its buttons pinned to the bottom, and Details pushed as a page
    // through these two. From Receive it stays the sheet.
    asPage: Boolean = LocalActivityDetailPage.current,
    onOpenRequestDetails: ((CashuRequest) -> Unit)? = null,
    onOpenTransactionDetails: ((WalletTransaction) -> Unit)? = null,
) {
    val walletState by walletManager.state.collectAsState()
    val npcState by npcService.state.collectAsState()
    var lightningAddressOpen by remember { mutableStateOf(false) }
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val cashuRequestState by cashuRequestStore.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val copyAction = rememberCopyAction()

    var face: ReceiveLnFace by remember { mutableStateOf(initialQuote?.let { ReceiveLnFace.Display(it) } ?: ReceiveLnFace.Input) }
    var amount by remember { mutableStateOf("") }
    var method by remember { mutableStateOf(initialQuote?.paymentMethod ?: PaymentMethodKind.Bolt11) }
    var creating by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    // When a payment lands the body crossfades to the shared receipt while the
    // sheet header stays mounted, matching iOS ReceiveLightningView.
    var successInfo by remember { mutableStateOf<ReceiveSuccessInfo?>(null) }
    val displayedQuote = (face as? ReceiveLnFace.Display)?.quote
    // Owned outside the animated body: returning from success must retain the
    // cumulative issuance baseline for this exact offer.
    val reusablePaymentObservation = remember(displayedQuote?.id) {
        ReusableMintPaymentObservation(displayedQuote?.amountIssued ?: 0)
    }
    // On-chain quotes abandoned via "Use new address": a payment may already be
    // racing toward the old address, so keep checking them for the life of the
    // sheet (mint-status checks only — no extra explorer polling). Set
    // semantics dedupe repeated presses.
    var abandonedOnchainQuoteIds by remember { mutableStateOf(setOf<String>()) }
    var selectedReceiveUnit by remember { mutableStateOf<String?>(null) }
    var unitPickerOpen by remember { mutableStateOf(false) }
    var mintPickerOpen by remember { mutableStateOf(false) }
    var reusableAmountPickerOpen by remember { mutableStateOf(false) }
    var reusableDescriptionEditorOpen by remember { mutableStateOf(false) }
    // Saved, and its sheet is sliding away over the new offer being made.
    var reusableDescriptionSaved by remember { mutableStateOf(false) }
    // Description the next reusable BOLT12 offer is minted with. Initialized
    // once per mint/unit from the last presented amountless offer intent so
    // re-opening the screen reloads the described offer instead of minting a
    // duplicate (CDK never returns offer descriptions — local memo is the
    // only record). A mint or unit switch resets and re-restores.
    var reusableOfferDescription by remember { mutableStateOf<String?>(null) }
    var reusableOfferDescriptionLoadedFor by remember { mutableStateOf<String?>(null) }
    // Quote creation is serialized through this runner — a new create cancels
    // the in-flight one so the slowest job can't clobber the freshest offer
    // or clear loading state for its successor.
    val createRunner = remember(scope) { LatestRequestRunner(scope) { creating = it } }
    var displayActionsOpen by remember { mutableStateOf(false) }
    // An on-chain deposit, once seen, takes the QR's place. The header reads
    // it for its title and menu; "Show QR Code" brings the address back.
    val displayedQuoteId = (face as? ReceiveLnFace.Display)?.quote?.id
    var onchainDeposit by remember(displayedQuoteId) { mutableStateOf<OnchainDepositStatus?>(null) }
    // When the shown deposit address was created: a ⋯ menu item on the
    // Bitcoin-address face (§8), which keeps its rows the same both ways.
    var onchainCreatedAt by remember(displayedQuoteId) { mutableStateOf<Long?>(null) }
    var onchainShowsQr by remember(displayedQuoteId) { mutableStateOf(false) }
    val onchainShowsPayment = onchainDeposit?.isSeen == true && !onchainShowsQr
    var methodPickerOpen by remember { mutableStateOf(false) }
    // What the own-address face shows, for the header's Share and deposit-seen toggle.
    var ownAddressRequest by remember { mutableStateOf<RailReceiveRequest?>(null) }
    var ownAddressDepositSeen by remember(ownAddressRequest?.address) { mutableStateOf(false) }
    var ownAddressShowsQr by remember(ownAddressRequest?.address) { mutableStateOf(false) }
    val ownAddressShowsPayment = ownAddressDepositSeen && !ownAddressShowsQr

    var technicalDetailsOpen by remember(displayedQuote?.id) { mutableStateOf(false) }
    val detailRequest = cashuRequestState.requests.firstOrNull { it.quoteId == displayedQuote?.id }
    val detailTransaction = displayedQuote?.let { quote ->
        walletState.transactions.firstOrNull { it.quoteId == quote.id || it.id == quote.id }
    }
    if (technicalDetailsOpen) {
        if (detailRequest != null) {
            com.cashu.me.ui.history.RequestTechnicalDetailsSheet(detailRequest, walletManager, settings.useBitcoinSymbol) {
                technicalDetailsOpen = false
            }
        } else if (detailTransaction != null) {
            com.cashu.me.ui.history.TransactionTechnicalDetailsSheet(detailTransaction, walletManager, settings.useBitcoinSymbol) {
                technicalDetailsOpen = false
            }
        }
    }

    // The mint this receive uses. The picker below sets it for this screen
    // only; the wallet's default mint is left alone.
    var pickedMintUrl by remember { mutableStateOf<String?>(null) }
    val activeMint = if (displayedQuote != null) {
        walletState.mints.firstOrNull { it.url == displayedQuote.mintUrl }
    } else receiveMintSelection(walletState.mints, pickedMintUrl, walletState.activeMint)
    val mintMethods = activeMint?.supportedMintMethods?.ifEmpty { listOf(PaymentMethodKind.Bolt11) }
        ?: listOf(PaymentMethodKind.Bolt11)
    // Savings (docs/product/onchain-wallet.md §5): "On-chain address" is
    // offered whenever Savings is available, mint or not. The To route row
    // under the QR opens "Receive to": a mint's deposit address (Spending) or
    // the wallet's own (Savings).
    val rails = LocalPaymentRails.current
    val onchainRail = rails?.onchain
    val onchainState by collectOnchainRailState()
    val ownOnchainAvailable = onchainRail != null && onchainState?.isAvailable == true
    // The mints that can hand out an on-chain deposit address: Spending's rows.
    val receiveSpendingMints = spendingMintsForReceive(walletState.mints)
    // The mint a Spending address comes from: the shown quote's, the one
    // picked in the list, the active one, else the first that can.
    var receiveMintOverride by remember { mutableStateOf<String?>(null) }
    val onchainTargetMint = run {
        fun find(url: String?) = url?.let { wanted ->
            receiveSpendingMints.firstOrNull { MintUrlIdentity.normalized(it.url) == MintUrlIdentity.normalized(wanted) }
        }
        find(displayedQuote?.mintUrl?.takeIf { displayedQuote.paymentMethod == PaymentMethodKind.Onchain })
            ?: find(receiveMintOverride)
            ?: find(activeMint?.url)
            ?: receiveSpendingMints.firstOrNull()
    }
    val mintOnchainAvailable = activeMint != null && onchainTargetMint != null
    val supportedMethods = when {
        // No mint: the wallet's own address is the one way in.
        ownOnchainAvailable && activeMint == null -> listOf(PaymentMethodKind.Onchain)
        ownOnchainAvailable && PaymentMethodKind.Onchain !in mintMethods ->
            (mintMethods + PaymentMethodKind.Onchain).sortedBy { it.sortOrder }
        else -> mintMethods
    }
    // Starts at the remembered Receive preference; picking a source changes only the
    // request on screen until it is used (§1).
    var receivePrivacy by remember { mutableStateOf(settings.receivePrivacyPreference) }
    val onchainPrivacyChoice = buildSet {
        if (mintOnchainAvailable) add(PaymentPrivacy.Private)
        if (ownOnchainAvailable) add(PaymentPrivacy.Standard)
    }
    val onchainPrivacy = PaymentRouter.effectivePrivacy(onchainPrivacyChoice, receivePrivacy) ?: PaymentPrivacy.Private
    // Fail closed: only mints that advertised NUT-04 bolt12 description=true
    // get a Description row / description minting.
    val mintSupportsBolt12Description = activeMint?.supportsBolt12MintDescription == true

    // Mint unit: NUT-04 mintable units only; on-chain always mints sat.
    val effectiveUnit = displayedQuote?.unit ?: if (method == PaymentMethodKind.Onchain) {
        "sat"
    } else {
        activeMint?.resolvedMintUnit(selectedReceiveUnit) ?: "sat"
    }
    val currency = CurrencyRegistry.currencyForMintUnit(effectiveUnit)
    val isSatUnit = effectiveUnit.equals("sat", ignoreCase = true)
    // Fiat only while the Currency setting is on, like Send: with it off the
    // keypad stays in sats and no fiat line shows, whatever price is cached.
    val entryFiatPrice = priceState.btcPrice.takeIf { settings.showFiatBalance && it > 0 }
    val amountEntryContext = ReceiveAmountEntry.context(
        quoteUnit = effectiveUnit,
        mintUnitDecimals = currency.decimals,
        preferredPrimary = settings.amountDisplayPrimary,
        btcPrice = entryFiatPrice ?: 0.0,
        fiatCurrencyCode = priceState.currencyCode,
    )
    var previousAmountEntryContext by remember { mutableStateOf(amountEntryContext) }
    val amountValidation = ReceiveAmountEntry.validation(amount, amountEntryContext)
    val showsUnitSelector = activeMint?.supportsMultipleMintUnits == true &&
        method != PaymentMethodKind.Onchain

    val descriptionContext = activeMint?.url?.let { "$it|$effectiveUnit" }
    LaunchedEffect(descriptionContext, cashuRequestState.requests, mintSupportsBolt12Description) {
        if (reusableOfferDescriptionLoadedFor != descriptionContext) {
            reusableOfferDescription = null
            reusableOfferDescriptionLoadedFor = null
        }
        if (!mintSupportsBolt12Description) {
            reusableOfferDescription = null
            reusableOfferDescriptionLoadedFor = null
            return@LaunchedEffect
        }
        if (reusableOfferDescriptionLoadedFor == null && activeMint != null) {
            reusableOfferDescription = if (displayedQuote != null) {
                cashuRequestState.requests.firstOrNull { it.quoteId == displayedQuote.id }?.memo
                    ?: displayedQuote.description
            } else cashuRequestStore.lastPresentedAmountlessOffer(activeMint.url, effectiveUnit)?.memo
            reusableOfferDescriptionLoadedFor = descriptionContext
        }
    }

    fun persistReusableOffer(quote: MintQuoteInfo) {
        if (quote.paymentMethod != PaymentMethodKind.Bolt12) return
        cashuRequestStore.upsertQuoteIntent(
            quoteId = quote.id,
            quoteKind = "bolt12",
            // CDK reports the latest payment as the quote amount after it has
            // been paid. Keep the intent amountless so History continues to
            // represent this as an "Any" reusable invoice.
            amount = quote.amount.takeUnless { quote.isAmountless },
            unit = quote.unit,
            mints = listOfNotNull(quote.mintUrl ?: activeMint?.url),
            // An offer's description is immutable like the offer itself, so a
            // null here means "unknown" and must not wipe the stored memo.
            memo = quote.description,
            encoded = quote.request,
        )
        cashuRequestStore.markQuotePresented(quote.id)
    }

    fun createMintRequest(
        requestMethod: PaymentMethodKind,
        amountless: Boolean,
        forceNew: Boolean = false,
        amountOverride: Long? = null,
        /** The mint to ask; an on-chain address defaults to Spending's mint. */
        targetMint: MintInfo? = null,
    ) {
        val explicit = amountOverride?.takeIf { it > 0L }
            ?: ReceiveAmountEntry.quoteAmount(
                raw = amount,
                context = amountEntryContext,
                amountless = false,
            )
        if (!amountless && requestMethod.requiresMintAmount && explicit == null) {
            errorText = "Enter an amount."
            return
        }
        if (activeMint == null) {
            errorText = "Add a mint first."
            return
        }
        // After validation, amountless rails mint with a null amount; everything
        // else uses the typed base units.
        val requestAmount = if (amountless) null else explicit
        errorText = null
        val requestUnit = if (requestMethod == PaymentMethodKind.Onchain) {
            "sat"
        } else {
            amountEntryContext.quoteUnit
        }
        // Offers are immutable: reuse only matches an offer carrying
        // this exact description, so a changed description mints fresh.
        val offerDescription = reusableOfferDescription
            .takeIf {
                requestMethod == PaymentMethodKind.Bolt12 &&
                    mintSupportsBolt12Description
            }
        val targetMintUrl = (
            targetMint
                ?: onchainTargetMint.takeIf { requestMethod == PaymentMethodKind.Onchain }
                ?: activeMint
            ).url
        createRunner.launch(
            block = {
                if (requestMethod == PaymentMethodKind.Onchain && !forceNew) {
                    // Hand the same address out until the mint credits it
                    // (iOS `existingOnchainMintQuote` parity).
                    walletManager.existingOnchainMintQuote(targetMintUrl = targetMintUrl) ?: walletManager.createMintQuote(
                        amount = null,
                        method = requestMethod,
                        unit = requestUnit,
                        description = null,
                        targetMintUrl = targetMintUrl,
                    )
                } else if (
                    requestMethod == PaymentMethodKind.Bolt12 &&
                    amountless &&
                    !forceNew
                ) {
                    walletManager.existingAmountlessBolt12Offer(
                        unit = requestUnit,
                        description = offerDescription,
                        targetMintUrl = targetMintUrl,
                    ) ?: walletManager.createMintQuote(
                        amount = null,
                        method = requestMethod,
                        unit = requestUnit,
                        description = offerDescription,
                        targetMintUrl = targetMintUrl,
                    )
                } else {
                    walletManager.createMintQuote(
                        amount = requestAmount,
                        method = requestMethod,
                        unit = requestUnit,
                        description = offerDescription,
                        targetMintUrl = targetMintUrl,
                    )
                }
            },
            onSuccess = { quote ->
                // createMintQuote (and the reuse path) already carry the
                // description on the returned quote; no face-level copy.
                face = ReceiveLnFace.Display(quote)
            },
            onFailure = { t ->
                face = ReceiveLnFace.Failure(
                    title = receiveRequestFailureTitle(requestMethod),
                    detail = t.userFacingWalletMessage,
                    retry = ReceiveLnFace.Retry(
                        method = requestMethod,
                        amountless = amountless,
                        forceNew = forceNew,
                        amountOverride = amountOverride,
                    ),
                )
            },
        )
    }

    fun createNewReusableInvoice() {
        method = PaymentMethodKind.Bolt12
        amount = ""
        errorText = null
        createMintRequest(
            requestMethod = PaymentMethodKind.Bolt12,
            amountless = true,
            forceNew = true,
        )
    }

    /**
     * Fresh deposit address from the overflow menu (BOLT12 "new invoice"
     * parity). Remembers the outgoing quote first — a payment may already be
     * racing toward it (screen-scoped watcher keeps checking it). The header
     * can't see the Display block's live quote; the face quote is safe here
     * because an Issued quote can't still be on screen (the success terminal
     * takes over).
     */
    fun createNewOnchainAddress() {
        val quote = (face as? ReceiveLnFace.Display)?.quote
        if (quote != null && quote.paymentMethod == PaymentMethodKind.Onchain &&
            quote.state != MintQuoteState.Issued
        ) {
            abandonedOnchainQuoteIds = abandonedOnchainQuoteIds + quote.id
        }
        createMintRequest(PaymentMethodKind.Onchain, amountless = true, forceNew = true)
    }

    /**
     * Re-mints the reusable BOLT12 offer at a new amount (iOS
     * `setReusableOfferAmount`). null / 0 → amountless (reuse existing offer);
     * positive → a fresh fixed-amount offer.
     */
    fun setReusableOfferAmount(nextAmount: Long?) {
        method = PaymentMethodKind.Bolt12
        errorText = null
        if (nextAmount == null || nextAmount <= 0L) {
            amount = ""
            createMintRequest(
                requestMethod = PaymentMethodKind.Bolt12,
                amountless = true,
                forceNew = false,
            )
        } else {
            val quoteUnit = (face as? ReceiveLnFace.Display)?.quote?.unit ?: effectiveUnit
            val decimals = CurrencyRegistry.currencyForMintUnit(quoteUnit).decimals
            val nextContext = ReceiveAmountEntry.context(
                quoteUnit = quoteUnit,
                mintUnitDecimals = decimals,
                preferredPrimary = settings.amountDisplayPrimary,
                btcPrice = entryFiatPrice ?: 0.0,
                fiatCurrencyCode = priceState.currencyCode,
            )
            amount = ReceiveAmountEntry.rawForBaseUnits(nextAmount, nextContext)
            createMintRequest(
                requestMethod = PaymentMethodKind.Bolt12,
                amountless = false,
                amountOverride = nextAmount,
            )
        }
    }

    /**
     * Re-mints the reusable BOLT12 offer with a new payer-facing description
     * (iOS `setReusableOfferDescription` parity). Blank → null (plain offer,
     * reuse allowed); non-blank → a fresh offer, since offers are immutable.
     * The current fixed amount, if any, is preserved.
     */
    fun setReusableOfferDescription(next: String?) {
        method = PaymentMethodKind.Bolt12
        errorText = null
        reusableOfferDescription = normalizedOfferDescription(next)
        reusableOfferDescriptionLoadedFor = descriptionContext
        val currentQuote = (face as? ReceiveLnFace.Display)?.quote
        if (currentQuote != null &&
            currentQuote.paymentMethod == PaymentMethodKind.Bolt12 &&
            !currentQuote.isAmountless
        ) {
            // Preserve the displayed fixed amount via the same keypad/quote
            // conversion as the Amount pencil. `UnitAmountEntry.entryString`
            // would rebuild a mint-unit string and, on a sat quote with fiat
            // primary, parse it as fiat — reminting the wrong amount.
            setReusableOfferAmount(currentQuote.amount)
        } else {
            amount = ""
            createMintRequest(
                requestMethod = PaymentMethodKind.Bolt12,
                amountless = true,
            )
        }
    }

    /**
     * The shown on-chain request was committed to (§1): copied, shared, or
     * paid. Its privacy becomes Receive's remembered preference, when there
     * was a choice to make.
     */
    fun commitReceivePrivacy() {
        if (onchainPrivacyChoice.size > 1) settingsManager.setReceivePrivacyPreference(onchainPrivacy)
    }

    // "Receive to" (§1): Spending's mints, then Savings while it is available.
    val onchainRouteKey = if (onchainPrivacy == PaymentPrivacy.Standard && ownOnchainAvailable) {
        RouteSourceKey.Savings
    } else {
        onchainTargetMint?.let { RouteSourceKey.spending(it.url) }
    }
    val receiveRouteSources = receiveRouteSources(
        spendingMints = if (mintOnchainAvailable) receiveSpendingMints else emptyList(),
        savingsAvailable = ownOnchainAvailable,
        selected = onchainRouteKey,
    )
    var receiveSourceListOpen by remember { mutableStateOf(false) }

    /** A source picked in "Receive to": swaps the mint's address and the wallet's own, in place. */
    fun pickReceiveSource(source: RouteSource) {
        if (source.selected) return
        errorText = null
        val mintUrl = source.key.mintUrl
        if (mintUrl == null) {
            receivePrivacy = PaymentPrivacy.Standard
            face = ReceiveLnFace.OwnAddress
        } else {
            receivePrivacy = PaymentPrivacy.Private
            receiveMintOverride = mintUrl
            createMintRequest(
                PaymentMethodKind.Onchain,
                amountless = true,
                targetMint = receiveSpendingMints.firstOrNull { it.url == mintUrl },
            )
        }
    }

    /**
     * The To route row under a Bitcoin address's QR (§1). Without Savings
     * there is nothing to choose: the row only names the mint.
     */
    @Composable
    fun ReceiveRouteRow(enabled: Boolean) {
        if (!ownOnchainAvailable) {
            // Without Savings there is no source to pick: name the mint the
            // address comes from, as before (iOS parity).
            InspectorRow(label = "Mint", value = onchainTargetMint?.name ?: "—")
            return
        }
        val selected = receiveRouteSources.firstOrNull { it.selected }
        RouteRow(
            direction = RouteDirection.Receive,
            value = selected?.title,
            onClick = { receiveSourceListOpen = true }
                .takeIf { receiveRouteSources.size > 1 && enabled },
        )
    }

    /**
     * Translate a picked method into state + side effects. Amountless rails
     * (reusable BOLT12, on-chain) skip the keypad and create immediately —
     * iOS applyMethodOption / loadOrCreateAmountlessOffer parity.
     */
    fun applyMethodOption(kind: PaymentMethodKind) {
        method = kind
        amount = ""
        errorText = null
        if (kind == PaymentMethodKind.Onchain && onchainPrivacy == PaymentPrivacy.Standard) {
            face = ReceiveLnFace.OwnAddress
            return
        }
        if (!kind.requiresMintAmount) {
            createMintRequest(requestMethod = kind, amountless = true)
        }
    }

    LaunchedEffect(activeMint) {
        if (displayedQuote != null) return@LaunchedEffect
        selectedReceiveUnit = null
        if (method !in supportedMethods) {
            val fallback = supportedMethods.first()
            // BOLT12-only (or on-chain-only) mints must land on the amountless
            // path, not a keypad that can't create without an amount.
            applyMethodOption(fallback)
        }
    }

    // Preserve the represented sat amount if a cached price becomes available
    // or the persisted primary setting changes while this screen is open.
    LaunchedEffect(amountEntryContext) {
        amount = ReceiveAmountEntry.convert(
            raw = amount,
            from = previousAmountEntryContext,
            to = amountEntryContext,
        )
        previousAmountEntryContext = amountEntryContext
    }

// Dismissal contract: system back = swipe = abandon to the wallet — the
    // sheet handles it at every face. Waiting for an invoice to be paid is a
    // freely-dismissible phase: the global pending-quote sweep and quote-keyed
    // monitors credit a later payment, surfaced via the home delta/History.
    // The header chevron owns the internal Display → Input step-back.
    // Failure terminal uses the header close affordance (and Try Again).

    // Keep outgoing addresses in the shared reconciliation lane, including
    // expired quotes whose deposits may still be waiting for confirmations.
    // The global pending-quote sweep remains the fallback after dismissal.
    LaunchedEffect(abandonedOnchainQuoteIds.isNotEmpty()) {
        while (abandonedOnchainQuoteIds.isNotEmpty() && successInfo == null) {
            for (quoteId in abandonedOnchainQuoteIds) {
                val reconciliation = try {
                    walletManager.refreshPendingMintQuote(
                        quoteId,
                        confirmationOwner = ReceiveConfirmationOwner.InFlow,
                    )
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    null
                }
                if (reconciliation?.hasSettledPayment != true) continue
                abandonedOnchainQuoteIds = abandonedOnchainQuoteIds - quoteId
                // Refetch for the credited amount (on-chain always mints sat).
                val refreshed = reconciliation.quote
                val paidAmount = reconciliation.newlyIssued.takeIf { it > 0 }
                    ?: refreshed?.amount
                    ?: refreshed?.amountIssued?.takeIf { it > 0 }
                successInfo = ReceiveSuccessInfo(
                    amountLabel = paidAmount?.let {
                        formatter.formatWalletSats(it, settings.useBitcoinSymbol)
                    },
                    mintName = walletState.mints.firstOrNull { it.url == refreshed?.mintUrl }?.name
                        ?: activeMint?.name,
                    method = refreshed?.paymentMethod ?: PaymentMethodKind.Onchain,
                )
                return@LaunchedEffect // terminal owns the sheet now
            }
            delay(30_000)
        }
    }

    val compactRequest = (face is ReceiveLnFace.Display || face is ReceiveLnFace.OwnAddress) && successInfo == null
    LaunchedEffect(compactRequest) { onCompactSheetChanged(compactRequest) }

    // The paid terminal replaces the sheet body while retaining the same header
    // and explicit Done action as iOS. Standard swap pair (not a bare
    // Crossfade, whose slower symmetric tween buried the terminal's staged
    // celebration): the waiting face exits fast, the terminal fades in and
    // its own entrance stages the check → title → rows.
    AnimatedContent(
        targetState = successInfo,
        transitionSpec = { statusSwap() },
        contentKey = { it != null },
        label = "receive-ln-terminal",
    ) { terminal ->
      // Whichever side is leaving keeps no live controls while it fades.
      if (terminal != null) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .testTag(UiTestTags.ReceiveLightningScreen)
                .then(inertWhileLeaving()),
        ) {
            if (asPage) {
                ActivityDetailTopBar(title = receiveRequestHeaderTitle(terminal.method), onBack = onClose)
            } else SheetHeader(
                title = receiveRequestHeaderTitle(terminal.method),
                navigationIcon = Icons.Outlined.Close,
                navigationContentDescription = "Close",
                onNavigationClick = onClose,
            )
            ReceiveSuccessTerminal(
                info = terminal,
                onDone = {
                    if (terminal.method == PaymentMethodKind.Bolt12) {
                        successInfo = null
                    } else {
                        onClose()
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
      } else {
        Column(
            modifier = Modifier
                .then(if (compactRequest && !asPage) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
                .testTag(UiTestTags.ReceiveLightningScreen)
                .then(inertWhileLeaving()),
        ) {
        val headerTitle = when (val current = face) {
            ReceiveLnFace.Input -> "Receive"
            // Not received until the ecash is in the wallet.
            is ReceiveLnFace.Display -> if (onchainDeposit?.isSeen == true) {
                "Receiving Bitcoin"
            } else {
                receiveRequestHeaderTitle(current.quote.paymentMethod)
            }
            is ReceiveLnFace.Failure -> receiveRequestHeaderTitle(current.retry.method)
            ReceiveLnFace.OwnAddress -> receiveRequestHeaderTitle(PaymentMethodKind.Onchain)
        }
        val headerActions: @Composable RowScope.() -> Unit = {
            val current = face
            if (current is ReceiveLnFace.Display) {
                val menuMethod = current.quote.paymentMethod
                if (menuMethod == PaymentMethodKind.Bolt12 ||
                    menuMethod == PaymentMethodKind.Onchain
                ) {
                    // Overflow menu keeps share + new-artifact secondary —
                    // quieter than a prominent Share / New pair (iOS still
                    // uses ShareLink; Android folds both into ⋮). On-chain
                    // mirrors BOLT12 with a fresh deposit address.
                    val isOnchainMenu = menuMethod == PaymentMethodKind.Onchain
                    IconButton(onClick = { displayActionsOpen = true }) {
                        ToolbarIcon(Icons.Filled.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = displayActionsOpen,
                        onDismissRequest = { displayActionsOpen = false },
                        shape = MaterialTheme.shapes.large,
                    ) {
                        DropdownMenuItem(
                            text = { Text("Share") },
                            leadingIcon = {
                                Icon(Icons.Outlined.IosShare, contentDescription = null)
                            },
                            enabled = !creating,
                            onClick = {
                                displayActionsOpen = false
                                context.shareText(
                                    current.quote.request,
                                    subject = if (isOnchainMenu) "Bitcoin Address" else "Reusable Invoice",
                                )
                                if (isOnchainMenu) commitReceivePrivacy()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when {
                                        creating -> "Creating…"
                                        isOnchainMenu -> "New address"
                                        else -> "New reusable invoice"
                                    },
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    if (isOnchainMenu) Icons.Outlined.Refresh else Icons.Outlined.Repeat,
                                    contentDescription = null,
                                )
                            },
                            enabled = !creating,
                            onClick = {
                                displayActionsOpen = false
                                if (isOnchainMenu) {
                                    createNewOnchainAddress()
                                } else {
                                    createNewReusableInvoice()
                                }
                            },
                        )
                        // The deposit address's Created and Details live
                        // here, not as rows (§8).
                        if (isOnchainMenu && onchainDeposit?.isSeen != true) {
                            if (detailRequest != null || detailTransaction != null) {
                                DropdownMenuItem(
                                    text = { Text("Details") },
                                    leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                                    onClick = {
                                        displayActionsOpen = false
                                        // On a page, Details pushes a page of its
                                        // own, as the Details row does (#548).
                                        when {
                                            asPage && detailRequest != null && onOpenRequestDetails != null ->
                                                onOpenRequestDetails(detailRequest)
                                            asPage && detailTransaction != null && onOpenTransactionDetails != null ->
                                                onOpenTransactionDetails(detailTransaction)
                                            else -> technicalDetailsOpen = true
                                        }
                                    },
                                )
                            }
                            onchainCreatedAt?.let { created ->
                                DropdownMenuItem(
                                    text = { Text("Created ${formatReusableCreatedAt(created)}") },
                                    leadingIcon = { Icon(Icons.Outlined.Schedule, contentDescription = null) },
                                    enabled = false,
                                    onClick = {},
                                )
                            }
                        }
                        if (isOnchainMenu && onchainDeposit?.isSeen == true) {
                            DropdownMenuItem(
                                text = { Text(if (onchainShowsPayment) "Show QR Code" else "Show Payment") },
                                leadingIcon = {
                                    Icon(
                                        if (onchainShowsPayment) Icons.Outlined.QrCode else Icons.Outlined.CurrencyBitcoin,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    displayActionsOpen = false
                                    onchainShowsQr = onchainShowsPayment
                                },
                            )
                        }
                    }
                } else {
                    IconButton(
                        enabled = !creating,
                        onClick = {
                            context.shareText(current.quote.request, subject = "Payment request")
                        },
                    ) {
                        ToolbarIcon(Icons.Outlined.IosShare, contentDescription = "Share")
                    }
                }
            } else if (current is ReceiveLnFace.OwnAddress) {
                // The same ⋯ as the mint's deposit address (§8).
                val shared = ownAddressRequest
                IconButton(onClick = { displayActionsOpen = true }) {
                    ToolbarIcon(Icons.Filled.MoreVert, contentDescription = "More options")
                }
                DropdownMenu(
                    expanded = displayActionsOpen,
                    onDismissRequest = { displayActionsOpen = false },
                    shape = MaterialTheme.shapes.large,
                ) {
                    DropdownMenuItem(
                        text = { Text("Share") },
                        leadingIcon = { Icon(Icons.Outlined.IosShare, contentDescription = null) },
                        enabled = shared != null,
                        onClick = {
                            displayActionsOpen = false
                            shared?.let {
                                context.shareText(it.uri, subject = "Bitcoin Address")
                                commitReceivePrivacy()
                            }
                        },
                    )
                    if (ownAddressDepositSeen) {
                        DropdownMenuItem(
                            text = { Text(if (ownAddressShowsPayment) "Show QR Code" else "Show Payment") },
                            leadingIcon = {
                                Icon(
                                    if (ownAddressShowsPayment) Icons.Outlined.QrCode else Icons.Outlined.CurrencyBitcoin,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                displayActionsOpen = false
                                ownAddressShowsQr = ownAddressShowsPayment
                            },
                        )
                    }
                }
            } else if (current is ReceiveLnFace.Input) {
                // Method picker rides the header (iOS parity): an icon
                // opening a bottom sheet, shown only when >1 method exists.
                if (supportedMethods.size > 1) {
                    IconButton(onClick = { methodPickerOpen = true }) {
                        // Animated glyph replacement on method switch
                        // (iOS .contentTransition(.symbolEffect(.replace))).
                        IconSwap(
                            icon = method.menuIcon,
                            contentDescription = "Receive method: ${method.friendlyTitle}, ${method.friendlyDescriptor}",
                            iconSize = CashuTheme.iconSizes.toolbar,
                        )
                    }
                }
                if (showsUnitSelector) {
                    // A toolbar action: the shared compact text action.
                    GhostButton(
                        text = effectiveUnit.uppercase(),
                        onClick = { unitPickerOpen = true },
                        context = TextButtonContext.Compact,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        if (asPage) {
            // Back, not Close: the page sits on the back stack over the list.
            ActivityDetailTopBar(title = headerTitle, onBack = onClose, actions = headerActions)
        } else SheetHeader(
            title = headerTitle,
            // Existing requests use the same dismissible sheet from Receive and History.
            // A back-to-input control would expose a different flow from History.
            navigationIcon = when (face) {
                ReceiveLnFace.Input -> Icons.Outlined.Close
                is ReceiveLnFace.Display -> null
                ReceiveLnFace.OwnAddress -> null
                is ReceiveLnFace.Failure -> Icons.Outlined.Close
            },
            navigationContentDescription = when (face) {
                ReceiveLnFace.Input -> "Close"
                is ReceiveLnFace.Display -> "Close"
                ReceiveLnFace.OwnAddress -> "Close"
                is ReceiveLnFace.Failure -> "Close"
            },
            onNavigationClick = when (face) {
                ReceiveLnFace.Input -> onClose
                is ReceiveLnFace.Display -> onClose
                ReceiveLnFace.OwnAddress -> onClose
                is ReceiveLnFace.Failure -> onClose
            },
            actions = headerActions,
        )
        TwoFaceScreen(
            targetState = face,
            modifier = Modifier
                .weight(1f, fill = !compactRequest || asPage)
                .fillMaxWidth(),
            // Display → Display (fresh on-chain address) also slides forward.
            forward = { _, target ->
                target is ReceiveLnFace.Display || target is ReceiveLnFace.Failure ||
                    target is ReceiveLnFace.OwnAddress
            },
            label = "receive-lightning-face",
            // A Bitcoin address either way is one anatomy (§8): picking a source
            // cross-fades in place.
            crossFade = { initial, target -> initial.isBitcoinAddressFace && target.isBitcoinAddressFace },
        ) { current ->
            when (current) {
                ReceiveLnFace.Input -> {
                    // Amountless rails auto-create (BOLT12 reusable / on-chain).
                    // iOS shows a dedicated "Creating…" overlay instead of the
                    // keypad while that request is in flight.
                    if (creating && !method.requiresMintAmount) {
                        CreatingOverlay(method = method)
                    } else {
                        InputFace(
                            onShowLightningAddress = { lightningAddressOpen = true }.takeIf {
                                npcState.isEnabled && npcState.isInitialized && npcState.lightningAddress.isNotBlank()
                            },
                            amount = amount,
                            onAmountChange = { amount = it; errorText = null },
                            selectedMethod = method,
                            creating = creating,
                            mint = activeMint,
                            mintBalanceText = activeMint?.let {
                                formatter.formatWalletSats(it.balance, settings.useBitcoinSymbol)
                            },
                            // One mint means nothing to choose between, so the
                            // row drops its chevron and stops opening a picker.
                            onPickMint = { mintPickerOpen = true }
                                .takeIf { walletState.mints.size > 1 },
                            isSatUnit = isSatUnit,
                            unit = effectiveUnit,
                            amountSats = ReceiveAmountEntry.amountBaseUnits(amount, amountEntryContext),
                            entryPrimary = amountEntryContext.bitcoin.primary,
                            onFlipEntryPrimary = { next ->
                                settingsManager.setAmountDisplayPrimary(next.rawValue)
                            },
                            btcPrice = entryFiatPrice,
                            fiatCurrencyCode = priceState.currencyCode,
                            useBitcoinSymbol = settings.useBitcoinSymbol,
                            formatter = formatter,
                            decimals = amountEntryContext.entryDecimals,
                            amountValid = amountValidation == ReceiveAmountValidation.Valid,
                            errorText = errorText,
                            onCreate = {
                                createMintRequest(
                                    requestMethod = method,
                                    amountless = !method.requiresMintAmount &&
                                        amountValidation == ReceiveAmountValidation.Empty,
                                )
                            },
                        )
                    }
                }

                is ReceiveLnFace.Display -> {
                    var liveQuote by remember(current.quote.id) { mutableStateOf(current.quote) }
                    var mintRetryStatus by remember(current.quote.id) {
                        mutableStateOf(walletManager.mintQuoteRetryStatus(current.quote.id))
                    }
                    var isReconcilingQuote by remember(current.quote.id) { mutableStateOf(false) }
                    var isIssuingEcash by remember(current.quote.id) { mutableStateOf(false) }
                    LaunchedEffect(current.quote.id) {
                        persistReusableOffer(current.quote)
                        walletManager.loadTransactions(includeRemoteObservations = false)
                    }
                    // Websocket push is a preference-gated accelerator; the
                    // polling loop below is the always-on fallback that also
                    // covers a dead subscription (iOS ReceiveLightningView
                    // parity).
                    LaunchedEffect(current.quote.id, settings.useWebsockets) {
                        if (!settings.useWebsockets) return@LaunchedEffect
                        walletManager.subscribeToMintQuote(current.quote.id)
                            .catch { /* swallow; polling below is the fallback */ }
                            .collectLatest { liveQuote = it }
                    }
                    LaunchedEffect(current.quote.id) {
                        // iOS pollMintQuote parity: linear backoff (+1s per
                        // iteration up to the max), terminal-state/expiry aware
                        // via shouldPollMintQuote. Per-rail intervals:
                        // BOLT11/BOLT12 5s→15s, on-chain flat 30s.
                        val (initialMs, maxMs) = when (current.quote.paymentMethod) {
                            PaymentMethodKind.Bolt11 -> 5_000L to 15_000L
                            PaymentMethodKind.Bolt12 -> 5_000L to 15_000L
                            PaymentMethodKind.Onchain -> 30_000L to 30_000L
                        }
                        var intervalMs = initialMs
                        while (true) {
                            delay(intervalMs)
                            if (!walletManager.shouldAttemptMintQuote(current.quote.id)) continue
                            val refreshed = try {
                                walletManager.pollMintQuote(current.quote.id)
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                null
                            }
                                ?: continue // transient failure — keep monitoring
                            liveQuote = refreshed
                            mintRetryStatus = walletManager.mintQuoteRetryStatus(refreshed.id)
                            // Reusable BOLT12 offers stay open after each
                            // payment (the mint never marks them terminally
                            // paid), so keep polling for the next one.
                            val keepPolling = refreshed.paymentMethod == PaymentMethodKind.Bolt12 ||
                                (refreshed.paymentMethod == PaymentMethodKind.Onchain && !refreshed.hasSettledPayment) ||
                                shouldPollMintQuote(
                                    state = refreshed.state,
                                    expiryEpochSeconds = refreshed.expiryEpochSeconds,
                                    nowEpochSeconds = System.currentTimeMillis() / 1000,
                                )
                            if (!keepPolling) break
                            if (intervalMs < maxMs) intervalMs = minOf(intervalMs + 1_000, maxMs)
                        }
                    }
                    // On-chain: watch the address on the block explorer so the
                    // status line can report mempool/confirmation progress before
                    // the mint credits the deposit, and nudge a mint attempt while
                    // the quote is still un-issued (iOS refreshOnchainObservation
                    // + mintQuoteIfReady parity). 30s cadence matches iOS and is
                    // polite to the third-party explorer API.
                    // Starts from the last sighting History holds (its note keeps
                    // the confirmation count), so a reopened address is current
                    // before the first explorer answer — iOS restores the stored
                    // observation the same way.
                    var onchainObservation by remember(current.quote.id) {
                        mutableStateOf(
                            walletState.transactions.firstOrNull {
                                it.quoteId == current.quote.id && it.kind == TransactionKind.Onchain &&
                                    !it.preimage.isNullOrEmpty() && !it.isUnfundedAddress
                            }?.let {
                                val confirmations = (it.onchainDeposit as? OnchainDepositStatus.Confirming)
                                    ?.confirmations
                                OnchainPaymentObservation(
                                    txid = it.preimage.orEmpty(),
                                    amount = it.amount,
                                    confirmed = confirmations != null,
                                    confirmations = confirmations,
                                )
                            },
                        )
                    }
                    // A reused address keeps the date it was made, the same
                    // date its History row shows (its ⋯ menu says it, §8).
                    val quoteCreatedAtMillis = remember(current.quote.id) {
                        current.quote.updatedAtEpochSeconds.takeIf { it > 0 }?.times(1000)
                            ?: System.currentTimeMillis()
                    }
                    // On-chain: the block explorer is the only source of "in
                    // mempool" and confirmations before the mint credits the
                    // deposit (DESIGN.md → On-chain receive status). A new
                    // sighting asks the mint straight away, since the mint
                    // credits on its own confirmation threshold. 30s cadence
                    // matches iOS and is polite to the explorer API.
                    LaunchedEffect(current.quote.id) {
                        if (current.quote.paymentMethod != PaymentMethodKind.Onchain) return@LaunchedEffect
                        while (liveQuote.amountPaid == 0L) {
                            val observed = try {
                                walletManager.observeOnchainDeposit(liveQuote)
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                                null
                            }
                            if (observed != null && observed != onchainObservation) {
                                onchainObservation = observed
                                // Mint on the wallet's app-lifetime scope so a
                                // dismissal never cancels a mint mid-flight.
                                walletManager.launch {
                                    try {
                                        walletManager.refreshPendingMintQuote(
                                            current.quote.id,
                                            confirmationOwner = ReceiveConfirmationOwner.InFlow,
                                            observingQuoteId = current.quote.id,
                                        ).quote?.let { liveQuote = it }
                                    } catch (t: Throwable) {
                                        if (t is CancellationException) throw t
                                    }
                                }
                            }
                            delay(30_000)
                        }
                    }
                    val amountLabel = liveQuote.amount?.let {
                        if (liveQuote.unit.equals("sat", ignoreCase = true)) {
                            formatter.formatWalletSats(it, settings.useBitcoinSymbol)
                        } else {
                            CurrencyAmount(
                                it,
                                CurrencyRegistry.currencyForMintUnit(liveQuote.unit),
                            ).formatted()
                        }
                    }
                    // Green/received state is based on issued ecash, never on
                    // a Lightning payment that is still waiting to be minted.
                    val receivedAmountLabel = liveQuote.amountIssued
                        .takeIf { it > 0 }
                        ?.let { issued ->
                            if (liveQuote.unit.equals("sat", ignoreCase = true)) {
                                formatter.formatWalletSats(issued, settings.useBitcoinSymbol)
                            } else {
                                CurrencyAmount(
                                    issued,
                                    CurrencyRegistry.currencyForMintUnit(liveQuote.unit),
                                ).formatted()
                            }
                        }

                    // Runs on WalletManager's app-lifetime scope so dismissing
                    // the sheet cannot cancel a paid quote midway through
                    // issuance. The local flag describes only a real
                    // check/issue operation; durable retry truth comes from the
                    // scheduler record returned with the result.
                    fun reconcileDisplayedQuote(force: Boolean = false) {
                        if (isReconcilingQuote || successInfo != null) return
                        val quoteId = liveQuote.id
                        val paymentMethod = liveQuote.paymentMethod
                        isReconcilingQuote = true
                        // A caught-up reusable quote is merely being checked;
                        // don't claim ecash issuance until its counters already
                        // prove that a paid delta exists.
                        isIssuingEcash = (force || walletManager.shouldAttemptMintQuote(quoteId)) &&
                            (liveQuote.mintableAmount > 0 || liveQuote.state == MintQuoteState.Paid)
                        walletManager.launch {
                            try {
                                // Scoped to this quote: the History reload must
                                // not walk the explorer for every other address.
                                val result = walletManager.refreshPendingMintQuote(
                                    quoteId,
                                    confirmationOwner = ReceiveConfirmationOwner.InFlow,
                                    force = force,
                                    observingQuoteId = quoteId,
                                )
                                result.quote?.let { liveQuote = it }
                                mintRetryStatus = result.retryStatus
                                if (successInfo != null ||
                                    (face as? ReceiveLnFace.Display)?.quote?.id != quoteId
                                ) return@launch
                                val settledQuote = result.quote
                                val receivedAmount = settledQuote?.let {
                                    if (paymentMethod == PaymentMethodKind.Bolt12) {
                                        reusablePaymentObservation.newlyIssuedAmount(it.amountIssued)
                                    } else if (result.hasSettledPayment) {
                                        it.amountIssued.takeIf { issued -> issued > 0 } ?: it.amount
                                    } else null
                                }
                                if (settledQuote != null &&
                                    (receivedAmount != null ||
                                        (paymentMethod != PaymentMethodKind.Bolt12 && result.hasSettledPayment))
                                ) {
                                    face = ReceiveLnFace.Display(settledQuote)
                                    successInfo = ReceiveSuccessInfo(
                                        amountLabel = receivedAmount?.let {
                                            if (settledQuote.unit.equals("sat", ignoreCase = true)) {
                                                formatter.formatWalletSats(it, settings.useBitcoinSymbol)
                                            } else {
                                                CurrencyAmount(
                                                    it, CurrencyRegistry.currencyForMintUnit(settledQuote.unit),
                                                ).formatted()
                                            }
                                        },
                                        mintName = walletState.mints.firstOrNull {
                                            it.url == settledQuote.mintUrl
                                        }?.name ?: settledQuote.mintUrl,
                                        method = paymentMethod,
                                    )
                                }
                            } finally {
                                isIssuingEcash = false
                                isReconcilingQuote = false
                            }
                        }
                    }

                    LaunchedEffect(
                        liveQuote.id,
                        liveQuote.state,
                        liveQuote.amountPaid,
                        liveQuote.amountIssued,
                    ) {
                        if (liveQuote.paymentMethod == PaymentMethodKind.Bolt12) {
                            // Reconcile before showing success. The receipt uses
                            // the issuance delta and Done restores this same QR.
                            if (liveQuote.amountPaid > 0 ||
                                liveQuote.state == MintQuoteState.Paid ||
                                liveQuote.state == MintQuoteState.Issued
                            ) {
                                reconcileDisplayedQuote()
                            }
                            return@LaunchedEffect
                        }
                        if (liveQuote.state == MintQuoteState.Paid ||
                            liveQuote.state == MintQuoteState.Issued
                        ) {
                            // Keep the request visible until reconciliation
                            // verifies amount_issued. A paid invoice is not yet
                            // a successful ecash receive.
                            reconcileDisplayedQuote()
                        }
                    }
                    val isOnchain = liveQuote.paymentMethod == PaymentMethodKind.Onchain
                    val observation = onchainObservation
                    val explorerUrl = if (isOnchain) {
                        val explorerMintUrl = liveQuote.mintUrl ?: activeMint?.url
                        observation?.txid?.let {
                            OnchainExplorer.transactionWebUrl(
                                txid = it,
                                address = liveQuote.request,
                                mintUrl = explorerMintUrl,
                            )
                        } ?: OnchainExplorer.addressWebUrl(
                            address = liveQuote.request,
                            mintUrl = explorerMintUrl,
                        )
                    } else {
                        null
                    }
                    val quoteIntent = cashuRequestState.requests
                        .firstOrNull { it.quoteId == liveQuote.id }
                    val liveSettlementState = when {
                        isOnchain -> null
                        isIssuingEcash -> MintQuoteSettlementState.Issuing
                        liveQuote.mintableAmount > 0 &&
                            mintRetryStatus.state == MintQuoteRetryState.NeedsAttention ->
                            MintQuoteSettlementState.NeedsAttention
                        liveQuote.mintableAmount > 0 &&
                            mintRetryStatus.state == MintQuoteRetryState.RetryScheduled ->
                            MintQuoteSettlementState.RetryScheduled
                        liveQuote.mintableAmount > 0 -> MintQuoteSettlementState.PaymentDetected
                        liveQuote.paymentMethod == PaymentMethodKind.Bolt12 &&
                            liveQuote.amountIssued > 0 -> MintQuoteSettlementState.Ready
                        liveQuote.paymentMethod == PaymentMethodKind.Bolt12 ->
                            MintQuoteSettlementState.Waiting
                        else -> null
                    }
                    // Once a one-shot invoice has shown "Adding to wallet…", keep
                    // showing it until the success face takes over. Issuance
                    // clears `isIssuingEcash` and `mintableAmount` a frame before
                    // the paid swap lands, and that frame used to fall back to
                    // the expiry countdown — a one-frame flicker of "Expires in".
                    var settlementLatched by remember(liveQuote.id) { mutableStateOf(false) }
                    LaunchedEffect(liveSettlementState) {
                        if (liveSettlementState == MintQuoteSettlementState.Issuing ||
                            liveSettlementState == MintQuoteSettlementState.PaymentDetected
                        ) {
                            settlementLatched = true
                        }
                    }
                    val settlementState = if (
                        liveSettlementState == null && settlementLatched &&
                        liveQuote.paymentMethod == PaymentMethodKind.Bolt11
                    ) {
                        MintQuoteSettlementState.Issuing
                    } else {
                        liveSettlementState
                    }
                    val depositStatus = if (isOnchain) {
                        OnchainDepositStatus.resolve(
                            amountPaid = liveQuote.amountPaid,
                            amountIssued = liveQuote.amountIssued,
                            observation = observation,
                            retryState = if (isIssuingEcash) MintQuoteRetryState.None else mintRetryStatus.state,
                            isPastExpiry = liveQuote.isExpired,
                        )
                    } else {
                        null
                    }
                    SideEffect { onchainDeposit = depositStatus }
                    LaunchedEffect(liveQuote.mintUrl, depositStatus?.isSeen) {
                        if (depositStatus?.isSeen == true) {
                            liveQuote.mintUrl?.let(walletManager::refreshOnchainConfirmations)
                            // A payment to the mint's address arrived (§1).
                            commitReceivePrivacy()
                        }
                    }
                    val createdAt = quoteIntent?.createdAtEpochMillis ?: quoteCreatedAtMillis
                    SideEffect { onchainCreatedAt = createdAt.takeIf { isOnchain } }
                    if (isOnchain && depositStatus?.isSeen != true) {
                        // The mint's deposit address in the same face as the
                        // wallet's own (§8): picking a source only changes values.
                        BitcoinAddressReceiveFace(
                            qrContent = liveQuote.request.takeUnless { creating },
                            address = liveQuote.request,
                            routeRow = { ReceiveRouteRow(enabled = !creating) },
                            amountValue = liveQuote.amount?.takeIf { it > 0 }
                                ?.let { formatter.formatWalletSats(it, settings.useBitcoinSymbol) }
                                ?: "Any amount",
                            explorerUrl = OnchainExplorer.addressWebUrl(
                                address = liveQuote.request,
                                mintUrl = liveQuote.mintUrl ?: activeMint?.url,
                            ),
                            onOpenExplorer = { url -> context.openInBrowser(url) },
                            onCopyAddress = {
                                copyAction.copy(liveQuote.request, "Copied Bitcoin address", label = "Bitcoin address")
                                commitReceivePrivacy()
                            },
                            onCopy = {
                                copyAction.copy(liveQuote.request, "Copied Bitcoin address", label = "Bitcoin address")
                                commitReceivePrivacy()
                            },
                            onQrUsed = ::commitReceivePrivacy,
                            enabled = !creating,
                        )
                    } else DisplayFace(
                        routeRow = if (isOnchain && onchainPrivacyChoice.size > 1 && !onchainShowsPayment) {
                            { ReceiveRouteRow(enabled = !creating) }
                        } else {
                            null
                        },
                        quote = liveQuote,
                        creating = creating,
                        // On-chain carries its amount inside the Status row.
                        amountLabel = amountLabel.takeUnless {
                            (liveQuote.paymentMethod == PaymentMethodKind.Bolt12 && liveQuote.isAmountless) ||
                                isOnchain
                        },
                        receivedAmountLabel = receivedAmountLabel,
                        settlementState = settlementState,
                        mintName = walletState.mints.firstOrNull { it.url == liveQuote.mintUrl }?.name
                            ?: liveQuote.mintUrl?.let { android.net.Uri.parse(it).host }
                            ?: activeMint?.name,
                        descriptionLabel = quoteIntent?.displayDescription
                            ?: liveQuote.description,
                        errorText = errorText,
                        amountPrimary = AmountDisplayPrimary.fromRaw(settings.amountDisplayPrimary),
                        onFlipAmountPrimary = {
                            settingsManager.setAmountDisplayPrimary(it.rawValue)
                        },
                        fiatPrice = if (settings.showFiatBalance) {
                            priceState.btcPrice.takeIf { it > 0 }
                        } else {
                            null
                        },
                        fiatCurrencyCode = settings.bitcoinPriceCurrency,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        depositStatus = depositStatus,
                        requiredConfirmations = walletState.mints
                            .firstOrNull { m -> liveQuote.mintUrl?.let { MintUrlIdentity.normalized(it) } == MintUrlIdentity.normalized(m.url) }
                            ?.onchainMintConfirmations,
                        showsPayment = onchainShowsPayment,
                        onDone = onClose,
                        explorerLabel = if (observation == null) {
                            "View address in block explorer"
                        } else {
                            "View transaction in block explorer"
                        },
                        onCopy = {
                            copyAction.copy(liveQuote.request, toastMessage = null, label = "Payment request")
                            if (isOnchain) commitReceivePrivacy()
                        },
                        onQrUsed = { if (isOnchain) commitReceivePrivacy() },
                        onRetryPendingMint = { reconcileDisplayedQuote(force = true) },
                        onEditReusableAmount = if (
                            liveQuote.paymentMethod == PaymentMethodKind.Bolt12
                        ) {
                            { reusableAmountPickerOpen = true }
                        } else {
                            null
                        },
                        onEditReusableDescription = if (
                            liveQuote.paymentMethod == PaymentMethodKind.Bolt12 &&
                            mintSupportsBolt12Description
                        ) {
                            { reusableDescriptionEditorOpen = true }
                        } else {
                            null
                        },
                        onOpenExplorer = explorerUrl?.let { url -> { context.openInBrowser(url) } },
                        onDetails = when {
                            asPage && detailRequest != null && onOpenRequestDetails != null ->
                                { -> onOpenRequestDetails(detailRequest) }
                            asPage && detailTransaction != null && onOpenTransactionDetails != null ->
                                { -> onOpenTransactionDetails(detailTransaction) }
                            detailRequest != null || detailTransaction != null -> { -> technicalDetailsOpen = true }
                            else -> null
                        },
                    )
                }

                ReceiveLnFace.OwnAddress -> if (onchainRail != null) {
                    OnchainOwnAddressFace(
                        rail = onchainRail,
                        amountSat = null,
                        routeRow = { ReceiveRouteRow(enabled = !creating) },
                        onRequestChanged = { ownAddressRequest = it },
                        formatSats = { formatter.formatWalletSats(it, settings.useBitcoinSymbol) },
                        // Copied, shared, or paid: the own address was committed to (§1).
                        onRequestUsed = ::commitReceivePrivacy,
                        showsQr = ownAddressShowsQr,
                        onDepositSeenChanged = { ownAddressDepositSeen = it },
                        onDone = onClose,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                    )
                }

                is ReceiveLnFace.Failure -> PaymentStatusScreen(
                    phase = PaymentStatusPhase.Failure,
                    title = current.title,
                    detail = current.detail,
                    doneLabel = "Try Again",
                    onDone = {
                        val retry = current.retry
                        face = ReceiveLnFace.Input
                        createMintRequest(
                            requestMethod = retry.method,
                            amountless = retry.amountless,
                            forceNew = retry.forceNew,
                            amountOverride = retry.amountOverride,
                        )
                    },
                )
            }
        }
      }
    }
    }

    if (lightningAddressOpen) {
        LightningAddressReceiveModal(npcService, settingsManager, onDismiss = { lightningAddressOpen = false })
    }
    if (receiveSourceListOpen) {
        SourceListSheet(
            direction = RouteDirection.Receive,
            sources = receiveRouteSources,
            onSelect = { source ->
                receiveSourceListOpen = false
                pickReceiveSource(source)
            },
            onDismiss = { receiveSourceListOpen = false },
        )
    }

    if (mintPickerOpen) {
        MintPickerSheet(
            mints = walletState.mints,
            activeMintUrl = activeMint?.url,
            // Applied on the tap, to this receive only; the sheet closes
            // itself through onDismiss.
            onSelect = { mint ->
                mint?.let { pickedMintUrl = it.url }
                amount = ""
                errorText = null
            },
            onDismiss = { mintPickerOpen = false },
        )
    }

    if (unitPickerOpen) {
        UnitPickerSheet(
            units = activeMint?.effectiveMintUnits ?: listOf("sat"),
            selectedUnit = effectiveUnit,
            onSelect = {
                selectedReceiveUnit = it
                amount = ""
                errorText = null
            },
            onDismiss = { unitPickerOpen = false },
        )
    }

    if (methodPickerOpen) {
        ReceiveMethodPickerSheet(
            methods = supportedMethods,
            selectedMethod = method,
            onSelect = { kind ->
                methodPickerOpen = false
                applyMethodOption(kind)
            },
            onDismiss = { methodPickerOpen = false },
        )
    }

    val displayQuote = (face as? ReceiveLnFace.Display)?.quote
    if (reusableAmountPickerOpen && displayQuote?.paymentMethod == PaymentMethodKind.Bolt12) {
        val quoteUnit = displayQuote.unit
        val isSat = quoteUnit.equals("sat", ignoreCase = true)
        val quoteCurrency = CurrencyRegistry.currencyForMintUnit(quoteUnit)
        val editEntryContext = ReceiveAmountEntry.context(
            quoteUnit = quoteUnit,
            mintUnitDecimals = quoteCurrency.decimals,
            preferredPrimary = settings.amountDisplayPrimary,
            btcPrice = entryFiatPrice ?: 0.0,
            fiatCurrencyCode = priceState.currencyCode,
        )
        ReusableAmountEditSheet(
            initialAmount = displayQuote.amount.takeUnless { displayQuote.isAmountless },
            isSat = isSat,
            unit = quoteUnit,
            entryContext = editEntryContext,
            fiatCurrencyCode = priceState.currencyCode,
            btcPrice = entryFiatPrice,
            useBitcoinSymbol = settings.useBitcoinSymbol,
            formatter = formatter,
            onFlipEntryPrimary = { next ->
                settingsManager.setAmountDisplayPrimary(next.rawValue)
            },
            onDone = { next ->
                reusableAmountPickerOpen = false
                setReusableOfferAmount(next)
            },
            onDismiss = { reusableAmountPickerOpen = false },
        )
    }

    val canEditDescription = displayQuote?.paymentMethod == PaymentMethodKind.Bolt12 &&
        mintSupportsBolt12Description
    if (reusableDescriptionEditorOpen && (canEditDescription || reusableDescriptionSaved)) {
        ReusableDescriptionEditSheet(
            initialDescription = cashuRequestState.requests
                .firstOrNull { it.quoteId != null && it.quoteId == displayQuote?.id }?.memo
                ?: displayQuote?.description,
            onDone = { next ->
                reusableDescriptionSaved = true
                setReusableOfferDescription(next)
            },
            onDismiss = {
                reusableDescriptionEditorOpen = false
                reusableDescriptionSaved = false
            },
        )
    }
}

/** iOS creatingOverlay parity for amountless BOLT12 / on-chain auto-create. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CreatingOverlay(method: PaymentMethodKind) {
    val label = if (method == PaymentMethodKind.Onchain) {
        "Generating address"
    } else {
        "Creating reusable invoice"
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        LoadingIndicator(modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(CashuTheme.spacing.comfortable))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * First face, in the iOS element order: mint selector row (top) → amount hero
 * (with an ON-CHAIN badge for on-chain) → error → number pad → create CTA. The
 * method picker lives in the top bar, not on the canvas.
 */
@Composable
internal fun InputFace(
    amount: String,
    onAmountChange: (String) -> Unit,
    selectedMethod: PaymentMethodKind,
    creating: Boolean,
    mint: MintInfo?,
    mintBalanceText: String?,
    onPickMint: (() -> Unit)?,
    isSatUnit: Boolean,
    unit: String,
    amountSats: Long,
    entryPrimary: AmountDisplayPrimary,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    btcPrice: Double?,
    fiatCurrencyCode: String,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter,
    decimals: Int,
    amountValid: Boolean,
    errorText: String?,
    onCreate: () -> Unit,
    onShowLightningAddress: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(CashuTheme.spacing.default))
        if (onShowLightningAddress != null) {
            // The app's standard text action, not a hand-styled one (iOS
            // uses its standard text link here too).
            GhostButton(
                context = TextButtonContext.Screen,
                text = "Lightning Address",
                onClick = onShowLightningAddress,
                leadingIcon = Icons.Outlined.QrCode,
                modifier = Modifier.testTag("receive-lightning-address"),
            )
        }
        Spacer(Modifier.weight(1f))
        if (selectedMethod == PaymentMethodKind.Onchain) {
            Text(
                text = "ON-CHAIN",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .background(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = CapsuleShape,
                    )
                    .padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.micro,
                    ),
            )
            Spacer(Modifier.height(CashuTheme.spacing.snug))
        }
        // Sat mint unit: iOS CurrencyAmountDisplay entry mode — preferred unit
        // leads, mint-unit (sats) stays visible/flipable. Non-sat mint units
        // stay native with no BTC-price conversion.
        if (isSatUnit) {
            AmountFlipDisplay(
                amountSats = amountSats,
                primary = entryPrimary,
                onFlip = onFlipEntryPrimary,
                btcPrice = btcPrice,
                currencyCode = fiatCurrencyCode,
                useBitcoinSymbol = useBitcoinSymbol,
                entryRaw = amount,
                primaryAccessibilityPrefix = "Request amount",
            )
        } else {
            AmountEntryHero(
                entryRaw = amount,
                isSat = false,
                unit = unit,
                useBitcoinSymbol = useBitcoinSymbol,
                formatter = formatter,
            )
        }
        if (errorText != null) {
            Spacer(Modifier.height(CashuTheme.spacing.default))
            InlineNotice(text = errorText, severity = NoticeSeverity.Error)
        }
        Spacer(Modifier.weight(1f))
        // Under the amount, over the keypad — the same slot the send flows use.
        // Stays mounted while the request is being created: removing it here
        // re-balances the two weighted spacers and drops the hero amount by
        // the row's height in a single frame, then pops it back when the face
        // exits. It goes inert while a request is in flight rather than losing
        // its chevron, which re-centred the mint's name.
        if (mint != null) {
            AmountEntryMintSelector(
                direction = MintSelectorDirection.Destination,
                mint = mint,
                onPickMint = onPickMint,
                enabled = !creating,
            )
            Spacer(Modifier.height(CashuTheme.spacing.snug))
        }
        NumberPadFooter(
            amount = amount,
            onAmountChange = onAmountChange,
            decimals = decimals,
            buttonText = if (creating) "Creating…" else selectedMethod.createActionTitle,
            onButtonClick = onCreate,
            buttonEnabled = !creating && (!selectedMethod.requiresMintAmount || amountValid),
            buttonLoading = creating,
        )
    }
}

private val PaymentMethodKind.menuIcon
    get() = when (this) {
        PaymentMethodKind.Bolt11 -> Icons.Outlined.Bolt
        PaymentMethodKind.Bolt12 -> Icons.Outlined.Repeat
        PaymentMethodKind.Onchain -> Icons.Outlined.CurrencyBitcoin
    }

private val PaymentMethodKind.copyActionTitle: String
    get() = when (this) {
        PaymentMethodKind.Bolt11 -> "Copy invoice"
        PaymentMethodKind.Bolt12 -> "Copy invoice"
        PaymentMethodKind.Onchain -> "Copy address"
    }

@Composable
private fun DisplayFace(
    // Under the QR of an on-chain address, when both sources can receive.
    routeRow: (@Composable () -> Unit)?,
    quote: MintQuoteInfo,
    creating: Boolean,
    amountLabel: String?,
    receivedAmountLabel: String?,
    settlementState: MintQuoteSettlementState?,
    mintName: String?,
    descriptionLabel: String?,
    errorText: String?,
    amountPrimary: AmountDisplayPrimary,
    onFlipAmountPrimary: (AmountDisplayPrimary) -> Unit,
    fiatPrice: Double?,
    fiatCurrencyCode: String,
    useBitcoinSymbol: Boolean,
    depositStatus: OnchainDepositStatus?,
    requiredConfirmations: Int?,
    showsPayment: Boolean,
    onDone: () -> Unit,
    explorerLabel: String,
    onCopy: () -> Unit,
    onQrUsed: () -> Unit = {},
    onRetryPendingMint: () -> Unit,
    onEditReusableAmount: (() -> Unit)?,
    onEditReusableDescription: (() -> Unit)?,
    onOpenExplorer: (() -> Unit)?,
    onDetails: (() -> Unit)?,
) {
    val confirmationToastController = LocalConfirmationToastController.current
    val isReusable = quote.paymentMethod == PaymentMethodKind.Bolt12
    val displayExpiry = mintQuoteDisplayExpiry(quote.expiryEpochSeconds)
    var nowSeconds by remember(quote.id, displayExpiry) {
        mutableStateOf(System.currentTimeMillis() / 1000)
    }
    LaunchedEffect(quote.id, displayExpiry, isReusable) {
        if (isReusable || displayExpiry == null) return@LaunchedEffect
        while (nowSeconds < displayExpiry) {
            delay(1000)
            nowSeconds = System.currentTimeMillis() / 1000
        }
    }
    val isExpired = receiveInvoiceIsExpired(
        quote.paymentMethod, quote.expiryEpochSeconds, nowSeconds, settlementState,
    )
    val reduceMotion = rememberReducedMotion()
    val depositAmountFormatter = remember { AmountFormatter() }
    // As a page the content takes the room above the buttons, so Copy sits at
    // the bottom of the screen rather than under the last row.
    val asPage = LocalActivityDetailPage.current
    Column(modifier = Modifier.fillMaxWidth()) {
        PaymentDetailContent(
            modifier = Modifier.weight(1f, fill = asPage),
            fitsContent = true,
            endsAboveButtons = asPage,
            hero = { qrSize ->
                // Once a deposit is seen its amount stands in the QR's square,
                // so the sheet keeps its height (see On-chain receive status in DESIGN.md).
                Crossfade(
                    targetState = showsPayment && depositStatus != null,
                    animationSpec = if (reduceMotion) snap() else tween(200),
                    label = "onchain-hero",
                ) { payment ->
                    if (payment && depositStatus != null) {
                        val spoken = onchainDepositSpoken(depositStatus, requiredConfirmations, useBitcoinSymbol)
                        Box(
                            modifier = Modifier
                                .size(qrSize + CashuTheme.spacing.comfortable * 2)
                                .testTag(UiTestTags.ReceiveOnchainStatus)
                                .clearAndSetSemantics {
                                    contentDescription = spoken
                                    liveRegion = LiveRegionMode.Polite
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            OnchainDepositProgress(
                                status = depositStatus,
                                requiredConfirmations = requiredConfirmations,
                                amountLabel = depositStatus.seenAmount?.let {
                                    depositAmountFormatter.satsParts(it, useBitcoinSymbol).joined
                                },
                            )
                        }
                    } else {
                        QrCard(
                            content = quote.request,
                            size = qrSize,
                            shareSubject = "Payment request",
                            staticOnly = true,
                            loading = creating,
                            confirmationMessage = if (quote.paymentMethod == PaymentMethodKind.Onchain) {
                                "Copied Bitcoin address"
                            } else {
                                "Copied payment request"
                            },
                            onContentUsed = onQrUsed,
                        )
                    }
                }
            },
        ) {
            routeRow?.invoke()
            if (amountLabel != null) {
                GeneratedInvoiceAmount(
                    amount = quote.amount ?: 0L,
                    amountLabel = amountLabel,
                    unit = quote.unit,
                    paymentMethod = quote.paymentMethod,
                    primary = amountPrimary,
                    onFlipPrimary = onFlipAmountPrimary,
                    btcPrice = fiatPrice,
                    currencyCode = fiatCurrencyCode,
                    useBitcoinSymbol = useBitcoinSymbol,
                )
            }
            // On-chain keeps nothing above its rows: progress lives with the
            // amount in the QR's place, so no line appears or disappears here.
            if (depositStatus == null) {
                if (settlementState != null && settlementState != MintQuoteSettlementState.Waiting) {
                    MintQuoteSettlementStatus(
                        state = settlementState,
                        onRetry = onRetryPendingMint,
                    )
                } else if (isExpired) {
                    // iOS: a red cross and red words, the same clock's two states.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Cancel,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(CashuTheme.spacing.comfortable),
                        )
                        Text(
                            text = "Expired",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            errorText?.let { InlineNotice(text = it, severity = NoticeSeverity.Error) }
            if (quote.paymentMethod == PaymentMethodKind.Bolt11 && settlementState == null && !isExpired) {
                ExpiryCaption(expirySeconds = quote.expiryEpochSeconds, nowSeconds = nowSeconds)
            }
            DetailRowGroup {
                if (depositStatus != null) {
                    // An address that expired with nothing sent has no amount to
                    // show, so it keeps a Status row to say so.
                    if (depositStatus == OnchainDepositStatus.Expired) {
                        OnchainDepositStatusRow(
                            status = depositStatus,
                            useBitcoinSymbol = useBitcoinSymbol,
                            onRetry = onRetryPendingMint,
                        )
                    }
                    // The address as text, in the standard 8…6 cut, so it can be
                    // checked against the sender's screen; tapping copies it.
                    InspectorRow(
                        label = "Address",
                        value = TransactionDisplay.middleTruncated(quote.request),
                        valueMonospaced = true,
                        enabled = !creating,
                        onClick = {
                            onCopy()
                            confirmationToastController?.show("Copied Bitcoin address")
                        },
                        trailingIcon = Icons.Outlined.ContentCopy,
                    )
                }
                if (mintName != null) {
                    InspectorRow(label = "Mint", value = mintName)
                }
                // With nothing set, an editable Description or Amount is the
                // action that sets it, as on the Cashu Request page.
                if (isReusable && onEditReusableDescription != null) {
                    InspectorRow(
                        label = "Description",
                        value = descriptionLabel ?: "None",
                        editable = true,
                        enabled = !creating,
                        onClick = onEditReusableDescription,
                        unsetAction = AddDescriptionAction.takeIf { descriptionLabel.isNullOrBlank() },
                    )
                } else if (!descriptionLabel.isNullOrBlank()) {
                    DescriptionDetailRow(descriptionLabel)
                }
                if (isReusable) {
                    InspectorRow(
                        label = "Amount",
                        value = amountLabel ?: "Any",
                        valueMonospaced = amountLabel != null,
                        editable = onEditReusableAmount != null,
                        enabled = !creating,
                        onClick = onEditReusableAmount,
                        unsetAction = SetAmountAction.takeIf { amountLabel == null },
                    )
                    if (receivedAmountLabel != null) {
                        InspectorRow(label = "Total received", value = receivedAmountLabel,
                            valueMonospaced = true)
                    }
                }
                if (onOpenExplorer != null) {
                    ExplorerLinkRow(label = explorerLabel, onClick = onOpenExplorer)
                }
                if (onDetails != null) {
                    com.cashu.me.ui.components.DisclosureRow(
                        label = "Details",
                        onClick = onDetails,
                        modifier = Modifier.testTag(UiTestTags.HistoryTransactionDetails),
                    )
                }
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            // Copy is a secondary convenience, not a primary action — quiet
            // neutral tonal fill (iOS gray .glassButton() parity on every rail).
            if (showsPayment && depositStatus != null) {
                // Nothing to copy once the money is on its way.
                PrimaryButton(
                    text = if (depositStatus.needsAttention) "Retry Now" else "Done",
                    onClick = if (depositStatus.needsAttention) onRetryPendingMint else onDone,
                    colors = neutralActionButtonColors(),
                )
            } else {
                PrimaryButton(
                    text = quote.paymentMethod.copyActionTitle,
                    enabled = !creating,
                    onClick = {
                        onCopy()
                        confirmationToastController?.show(
                            if (quote.paymentMethod == PaymentMethodKind.Onchain) {
                                "Copied Bitcoin address"
                            } else {
                                "Copied payment request"
                            },
                        )
                    },
                    colors = neutralActionButtonColors(),
                )
            }
        }
        if (asPage) Spacer(Modifier.height(CashuTheme.spacing.comfortable))
        Spacer(Modifier.navigationBarsPadding())
    }
}

/**
 * Preferred-unit presentation for fixed Lightning requests. Amountless offers,
 * on-chain deposits, and non-sat mint units retain their rail-native display.
 */
@Composable
internal fun GeneratedInvoiceAmount(
    amount: Long,
    amountLabel: String,
    unit: String,
    paymentMethod: PaymentMethodKind,
    primary: AmountDisplayPrimary,
    onFlipPrimary: (AmountDisplayPrimary) -> Unit,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
) {
    val supportsPreferredUnit = amount > 0L &&
        unit.equals("sat", ignoreCase = true) &&
        (paymentMethod == PaymentMethodKind.Bolt11 || paymentMethod == PaymentMethodKind.Bolt12)
    if (supportsPreferredUnit) {
        AmountFlipDisplay(
            amountSats = amount,
            primary = primary,
            onFlip = onFlipPrimary,
            btcPrice = btcPrice,
            currencyCode = currencyCode,
            useBitcoinSymbol = useBitcoinSymbol,
            primaryTextStyle = CashuTheme.type.amountCompact,
            primaryAccessibilityPrefix = when (paymentMethod) {
                PaymentMethodKind.Bolt11 -> "Invoice amount"
                PaymentMethodKind.Bolt12 -> "Offer amount"
                PaymentMethodKind.Onchain -> "Amount"
            },
        )
    } else {
        AmountText(
            text = amountLabel,
            style = CashuTheme.type.amountCompact,
            rollDigits = true,
        )
    }
}

/**
 * Honest mint settlement status shared by one-shot and reusable receives.
 * A spinner means an operation is active, while scheduled/attention states
 * come from durable retry metadata and always retain an explicit manual retry.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MintQuoteSettlementStatus(
    state: MintQuoteSettlementState,
    onRetry: () -> Unit,
) {
    AnimatedContent(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        targetState = state,
        transitionSpec = {
            // Only "Ready for another payment" scales in: it is the one line
            // that says the money is in. "Adding to wallet…" is work still
            // under way, so it fades in plainly, as the retry and failure
            // lines do (iOS "Payment detected" is quiet the same way).
            val arrives = targetState == MintQuoteSettlementState.Ready
            if (arrives) {
                (
                    fadeIn(tween(CashuMotion.StatusFadeInMs)) + scaleIn(
                        animationSpec = successGrowSpec(),
                        initialScale = 0.9f,
                    )
                    ) togetherWith fadeOut(tween(CashuMotion.StatusFadeOutMs))
            } else {
                statusSwap()
            }
        },
        label = "mint-quote-settlement-status",
    ) { current ->
        when (current) {
            MintQuoteSettlementState.Waiting -> Unit
            MintQuoteSettlementState.PaymentDetected -> Text(
                text = "Adding to wallet…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MintQuoteSettlementState.Issuing -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                LoadingIndicator(modifier = Modifier.size(CashuTheme.spacing.loose))
                Text(
                    text = "Adding to wallet…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MintQuoteSettlementState.RetryScheduled -> Text(
                text = "Payment received, retrying",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Repeated failures: the status line itself retries, with the same
            // trailing glyph the on-chain Status row uses (iOS parity). The tap
            // area is a full 48dp tall, not just the line of text.
            // Leaving under "Adding to wallet…", it takes no second tap: the
            // retry it would start again is the one already running.
            MintQuoteSettlementState.NeedsAttention -> Box(
                modifier = inertWhileLeaving()
                    .heightIn(min = 48.dp)
                    .clearAndSetSemantics {
                        contentDescription =
                            "Payment received, not added to your wallet yet. It's safe and we'll keep trying."
                        role = Role.Button
                        onClick(label = "Retry now") { onRetry(); true }
                    }
                    .clickable(onClick = onRetry),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = withRetryGlyph("Payment received, not added yet", retry = true),
                    inlineContent = retryGlyphInline(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            MintQuoteSettlementState.Ready -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                // iOS: a filled seal and the words in secondary ink, not green;
                // green is kept for the Payment Received celebration.
                Icon(
                    imageVector = Icons.Filled.Verified,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(CashuTheme.spacing.loose),
                )
                Text(
                    text = "Ready for another payment",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * The on-chain sheet's Status row: always mounted, one line, and only its
 * value changes — so a deposit's progress never moves the rows below it or
 * resizes the QR. Each change is announced once (iOS `OnchainDepositStatusRow`
 * parity; DESIGN.md → On-chain receive status).
 */
@Composable
internal fun OnchainDepositStatusRow(
    status: OnchainDepositStatus,
    useBitcoinSymbol: Boolean,
    // Offered only once retries need attention: the row gains a trailing
    // retry glyph and becomes the button, like the Address row's copy glyph.
    onRetry: (() -> Unit)? = null,
) {
    val formatter = remember { AmountFormatter() }
    val value = status.sheetValue { formatter.satsParts(it, useBitcoinSymbol) }
    val retry = onRetry.takeIf { status.needsAttention }
    val stacked = LocalDensity.current.fontScale > 1.3f
    val rowStyle = MaterialTheme.typography.bodyMedium
    // In a DetailRowGroup it takes the group's measures, as the shared rows do.
    val grouped = LocalInDetailRowGroup.current
    Column(
        modifier = Modifier
            .then(if (grouped) Modifier.fillMaxWidth() else Modifier.paymentDetailWidth())
            .testTag(UiTestTags.ReceiveOnchainStatus)
            // Always the interactive height, so becoming a button never moves a row.
            .heightIn(min = 48.dp)
            .clearAndSetSemantics {
                contentDescription = "Status, ${value.spoken}"
                liveRegion = LiveRegionMode.Polite
                if (retry != null) {
                    role = Role.Button
                    onClick(label = "Retry now") { retry(); true }
                }
            }
            .then(if (retry != null) Modifier.clickable(onClick = retry) else Modifier)
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = if (grouped) CashuTheme.spacing.default else CashuTheme.spacing.snug,
            ),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterVertically),
    ) {
        val label: @Composable () -> Unit = {
            Text("Status", style = rowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val statusValue: @Composable (Modifier) -> Unit = { modifier ->
            Crossfade(
                targetState = withRetryGlyph(value.text, retry = retry != null),
                animationSpec = tween(200),
                label = "onchain-status",
                modifier = modifier,
            ) {
                Text(
                    text = it,
                    inlineContent = retryGlyphInline(),
                    style = rowStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (stacked) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                )
            }
        }
        if (stacked) {
            label()
            statusValue(Modifier.fillMaxWidth())
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                label()
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    statusValue(Modifier)
                }
            }
        }
    }
}

private const val RetryGlyphId = "retry"

/**
 * The retry glyph rides inline at the end of the text, so when a value wraps
 * at large font scales it still ends the sentence (iOS inline `Text(Image)`).
 */
private fun withRetryGlyph(text: String, retry: Boolean): AnnotatedString = buildAnnotatedString {
    append(text)
    if (retry) {
        append(" ")
        appendInlineContent(RetryGlyphId, "↻")
    }
}

@Composable
private fun retryGlyphInline(): Map<String, InlineTextContent> {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    return mapOf(
        RetryGlyphId to InlineTextContent(
            Placeholder(width = 14.sp, height = 14.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter),
        ) {
            Icon(imageVector = Icons.Outlined.Refresh, contentDescription = null, tint = tint, modifier = Modifier.fillMaxSize())
        },
    )
}

private fun formatReusableCreatedAt(epochMillis: Long): String = com.cashu.me.Core.DateDisplay().dateAndTime(epochMillis)

/** The reusable invoice's Description row, while it can be changed and none is set. */
private const val AddDescriptionAction = "Add a description"

/** Amount-only edit sheet for a reusable BOLT12 offer (iOS
 *  `CashuRequestAmountPickerSheet` parity). Empty pad → "Any". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReusableAmountEditSheet(
    initialAmount: Long?,
    isSat: Boolean,
    unit: String,
    entryContext: ReceiveAmountEntryContext,
    fiatCurrencyCode: String,
    btcPrice: Double?,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    onDone: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var amount by remember {
        mutableStateOf(ReceiveAmountEntry.rawForBaseUnits(initialAmount ?: 0, entryContext))
    }
    var previousEntryContext by remember { mutableStateOf(entryContext) }
    LaunchedEffect(entryContext) {
        amount = ReceiveAmountEntry.convert(amount, previousEntryContext, entryContext)
        previousEntryContext = entryContext
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        scrimColor = CashuTheme.colors.sheetScrim,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SheetHeader(
                title = "Amount",
                navigationIcon = Icons.Outlined.Close,
                navigationContentDescription = "Close",
                onNavigationClick = onDismiss,
            )
            Spacer(Modifier.weight(1f))
            if (isSat) {
                AmountFlipDisplay(
                    amountSats = ReceiveAmountEntry.amountBaseUnits(amount, entryContext),
                    primary = entryContext.bitcoin.primary,
                    onFlip = onFlipEntryPrimary,
                    btcPrice = btcPrice,
                    currencyCode = fiatCurrencyCode,
                    useBitcoinSymbol = useBitcoinSymbol,
                    entryRaw = amount,
                    primaryAccessibilityPrefix = "Offer amount",
                )
            } else {
                AmountEntryHero(
                    entryRaw = amount,
                    isSat = false,
                    unit = unit,
                    useBitcoinSymbol = useBitcoinSymbol,
                    formatter = formatter,
                )
            }
            Spacer(Modifier.weight(1f))
            NumberPadFooter(
                amount = amount,
                onAmountChange = { amount = it },
                decimals = entryContext.entryDecimals,
                buttonText = "Done",
                onButtonClick = {
                    onDone(
                        ReceiveAmountEntry.amountBaseUnits(amount, entryContext)
                            .takeIf { it > 0L },
                    )
                },
            )
        }
    }
}

/**
 * Description edit sheet for a reusable BOLT12 offer (iOS
 * `ReusableOfferDescriptionSheet` parity). The text is embedded in the offer
 * payers receive. Seeded verbatim from the current offer's stored memo;
 * never from profile or mint metadata. Empty →
 * removes the description (plain offer).
 */
@Composable
internal fun ReusableDescriptionEditSheet(
    initialDescription: String?,
    onDone: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var description by rememberSaveable { mutableStateOf(initialDescription.orEmpty()) }
    val focusRequester = remember { FocusRequester() }
    KeyboardBottomSheet(onDismissRequest = onDismiss) { dismiss ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.loose)
                .padding(bottom = CashuTheme.spacing.comfortable),
        ) {
            SheetHeader(
                title = "Description",
                navigationIcon = Icons.Outlined.Close,
                navigationContentDescription = "Close",
                onNavigationClick = { dismiss(onDismiss) },
            )
            Text(
                text = "Add a note for anyone paying this invoice.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = CashuTheme.spacing.comfortable),
            )
            CashuTextField(
                value = description,
                onValueChange = { description = it.take(MAX_OFFER_DESCRIPTION_LENGTH) },
                label = "Description",
                placeholder = "e.g. Coffee tips",
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .testTag("reusable-description-field"),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = 3,
                maxLines = 5,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.section),
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                Text(
                    text = "Leave blank to remove.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${description.length} / $MAX_OFFER_DESCRIPTION_LENGTH",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            PrimaryButton(
                text = "Save",
                onClick = { dismiss.choose({ onDone(description.trim().ifEmpty { null }) }, onDismiss) },
                modifier = Modifier.fillMaxWidth().testTag("reusable-description-save"),
            )
        }
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
    }
}

/** Receive-method chooser bottom sheet (iOS `MethodPickerSheet` / "Receive
 *  with" parity) — replaces the old toolbar dropdown for mints that support
 *  more than one receive rail. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReceiveMethodPickerSheet(
    methods: List<PaymentMethodKind>,
    selectedMethod: PaymentMethodKind,
    onSelect: (PaymentMethodKind) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        scrimColor = CashuTheme.colors.sheetScrim,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .navigationBarsPadding(),
        ) {
            FlowSheetTitle(title = "Receive with")
            methods.forEach { kind ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(kind) }
                        .padding(
                            horizontal = CashuTheme.spacing.snug,
                            vertical = CashuTheme.spacing.default,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                ) {
                    // iOS: a 24pt glyph over a subheadline descriptor.
                    Icon(
                        imageVector = kind.menuIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(CashuTheme.spacing.section),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = kind.friendlyTitle,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = kind.friendlyDescriptor,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (kind == selectedMethod) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Selected",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(CashuTheme.spacing.loose),
                        )
                    }
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.snug))
        }
    }
}

/** Plain "Expires in 12m 30s" caption, ticking every second and turning red
 *  under a minute. Reuses the shared [quoteExpiryText] formatter; hidden for
 *  never-expiring reusable offers (BOLT12 amountless). */
@Composable
private fun ExpiryCaption(expirySeconds: Long?, nowSeconds: Long) {
    val displayExpiry = mintQuoteDisplayExpiry(expirySeconds) ?: return
    val text = quoteExpiryText(expirySeconds, nowSeconds) ?: return
    val remaining = displayExpiry - nowSeconds
    val urgent = remaining < 60
    val color = if (urgent) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.micro),
    ) {
        Icon(
            imageVector = Icons.Outlined.Timer,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = if (remaining <= 0) "Expired" else "Expires in $text",
            style = MaterialTheme.typography.labelMedium.withMonoDigits(),
            color = color,
        )
    }
}

/** Success-row data lifted out of the paid quote so the terminal renders even
 *  after the sheet body crossfades away. */
private data class ReceiveSuccessInfo(
    val amountLabel: String?,
    val mintName: String?,
    val method: PaymentMethodKind,
)

/** Full-screen shared success terminal for a paid receive (iOS
 *  `receiveSuccessView`). The mint still runs on the wallet's app-lifetime
 *  scope, while dismissal remains an explicit user action on both platforms. */
@Composable
private fun ReceiveSuccessTerminal(
    info: ReceiveSuccessInfo,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PaymentStatusScreen(
        phase = PaymentStatusPhase.Success,
        title = "Payment received",
        onDone = onDone,
        modifier = modifier,
        successAmount = info.amountLabel,
        rows = {
            if (info.method != PaymentMethodKind.Bolt11 && info.mintName != null) {
                InspectorRow(
                    label = "Mint",
                    value = info.mintName,
                )
            }
        },
    )
}

/** Payment detection/issuance always takes precedence over request expiry. */
internal fun receiveInvoiceIsExpired(
    method: PaymentMethodKind,
    expirySeconds: Long?,
    nowSeconds: Long,
    settlementState: MintQuoteSettlementState?,
): Boolean = method != PaymentMethodKind.Bolt12 && settlementState == null &&
    mintQuoteDisplayExpiry(expirySeconds)?.let { nowSeconds >= it } == true

/** A Bitcoin-address face, either rail's: the same anatomy, swapped with a cross-fade (§8). */
private val ReceiveLnFace.isBitcoinAddressFace: Boolean
    get() = this is ReceiveLnFace.OwnAddress ||
        (this is ReceiveLnFace.Display && quote.paymentMethod == PaymentMethodKind.Onchain)
