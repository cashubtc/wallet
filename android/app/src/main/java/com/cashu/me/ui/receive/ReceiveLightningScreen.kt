package com.cashu.me.ui.receive

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountEntry
import com.cashu.me.model.MintUrlIdentity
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
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.RailReceiveRequest
import com.cashu.me.ui.bitcoin.BitcoinAddressReceiveFace
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.bitcoin.OnchainOwnAddressFace
import com.cashu.me.ui.bitcoin.collectOnchainRailState
import com.cashu.me.ui.rails.RouteDirection
import com.cashu.me.ui.rails.RouteRow
import com.cashu.me.ui.rails.RouteSource
import com.cashu.me.ui.rails.RouteSourceKey
import com.cashu.me.ui.rails.SourceListSheet
import com.cashu.me.ui.rails.receiveRouteSources
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.QrCode
import com.cashu.me.nostr.NPCService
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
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
import com.cashu.me.ui.components.rememberAmountEntry
import com.cashu.me.ui.theme.successGrowSpec
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.format.CurrencyRegistry
import com.cashu.me.quotes.OnchainExplorer
import com.cashu.me.format.PriceService
import com.cashu.me.settings.SettingsManager
import com.cashu.me.wallet.WalletManager
import com.cashu.me.quotes.mintQuoteDisplayExpiry
import com.cashu.me.quotes.quoteExpiryText
import com.cashu.me.model.MintInfo
import com.cashu.me.model.WalletTransaction
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.PaymentMethodKind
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
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.history.TransactionDisplay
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

private fun receiveRequestHeaderTitle(method: PaymentMethodKind): String = when (method) {
    PaymentMethodKind.Bolt11 -> "Lightning Invoice"
    PaymentMethodKind.Bolt12 -> "Reusable Invoice"
    PaymentMethodKind.Onchain -> "Bitcoin Address"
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

    var unitPickerOpen by remember { mutableStateOf(false) }
    var mintPickerOpen by remember { mutableStateOf(false) }
    var reusableAmountPickerOpen by remember { mutableStateOf(false) }
    var reusableDescriptionEditorOpen by remember { mutableStateOf(false) }
    // Saved, and its sheet is sliding away over the new offer being made.
    var reusableDescriptionSaved by remember { mutableStateOf(false) }

    val amountDisplay = AmountDisplayContext.of(settings, priceState)
    // Savings (docs/product/onchain-wallet.md §5): "On-chain address" is
    // offered whenever Savings is available, mint or not. The To route row
    // under the QR opens "Receive to": a mint's deposit address (Spending) or
    // the wallet's own (Savings).
    val rails = LocalPaymentRails.current
    val onchainRail = rails?.onchain
    val onchainState by collectOnchainRailState()
    val ownOnchainAvailable = onchainRail != null && onchainState?.isAvailable == true
    val flow = remember {
        ReceiveRequestFlow(
            wallet = walletManager,
            requestStore = cashuRequestStore,
            scope = scope,
            walletState = { walletState },
            display = amountDisplay,
            initialQuote = initialQuote,
            // Read through the state, so the flow follows Savings turning on or off.
            ownOnchainAvailable = { onchainRail != null && onchainState?.isAvailable == true },
            initialReceivePrivacy = settings.receivePrivacyPreference,
        )
    }
    val face = flow.face
    val creating = flow.isCreating
    val shownRequest = flow.shownRequest
    val displayedQuote = shownRequest?.quote

    var displayActionsOpen by remember { mutableStateOf(false) }
    // An on-chain deposit, once seen, takes the QR's place. The header reads
    // it for its title and menu; "Show QR Code" brings the address back.
    val onchainDepositSeen = shownRequest?.depositStatus?.isSeen == true
    var onchainShowsQr by remember(displayedQuote?.id) { mutableStateOf(false) }
    val onchainShowsPayment = onchainDepositSeen && !onchainShowsQr
    // When the shown deposit address was created: a ⋯ menu item on the
    // Bitcoin-address face (§8), which keeps its rows the same both ways.
    var onchainCreatedAt by remember(displayedQuote?.id) { mutableStateOf<Long?>(null) }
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

    val activeMint = flow.mint
    val supportedMethods = flow.methods
    val effectiveUnit = flow.unit
    LaunchedEffect(effectiveUnit, amountDisplay) { flow.entryContextChanged(amountDisplay) }
    LaunchedEffect(flow.offerDescriptionContext, cashuRequestState.requests, flow.supportsOfferDescription) {
        flow.restoreOfferDescription()
    }
    LaunchedEffect(activeMint, ownOnchainAvailable) { flow.mintChanged() }

    /**
     * The shown on-chain request was committed to (§1): copied, shared, or
     * paid. Its source becomes Receive's remembered preference, when there
     * was a choice to make.
     */
    fun commitReceivePrivacy() {
        if (flow.onchainPrivacyChoice.size > 1) settingsManager.setReceivePrivacyPreference(flow.onchainPrivacy)
    }

    // "Receive to" (§1): Spending's mints, then Savings while it is available.
    val onchainTargetMint = flow.onchainTargetMint
    val mintOnchainAvailable = PaymentPrivacy.Private in flow.onchainPrivacyChoice
    val onchainRouteKey = if (flow.onchainPrivacy == PaymentPrivacy.Standard && ownOnchainAvailable) {
        RouteSourceKey.Savings
    } else {
        onchainTargetMint?.let { RouteSourceKey.spending(it.url) }
    }
    val receiveRouteSources = receiveRouteSources(
        spendingMints = if (mintOnchainAvailable) flow.spendingMints else emptyList(),
        savingsAvailable = ownOnchainAvailable,
        selected = onchainRouteKey,
    )
    var receiveSourceListOpen by remember { mutableStateOf(false) }

    /** A source picked in "Receive to": swaps the mint's address and the wallet's own, in place. */
    fun pickReceiveSource(source: RouteSource) {
        if (source.selected) return
        val mintUrl = source.key.mintUrl
        if (mintUrl == null) flow.useOwnAddress() else flow.addressAt(mintUrl)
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

// Dismissal contract: system back = swipe = abandon to the wallet — the
    // sheet handles it at every face. Waiting for an invoice to be paid is a
    // freely-dismissible phase: the global pending-quote sweep and quote-keyed
    // monitors credit a later payment, surfaced via the home delta/History.
    // The header chevron owns the internal Display → Input step-back.
    // Failure terminal uses the header close affordance (and Try Again).

    // Keep watching outgoing addresses, including expired quotes whose deposits
    // may still be waiting for confirmations. The global pending-quote sweep
    // remains the fallback after dismissal.
    val receipt = (flow.step as? ReceiveRequestFlow.Step.Received)?.receipt
    if (receipt == null) {
        for (quoteId in flow.oldAddresses) key(quoteId) {
            LaunchedEffect(quoteId) { flow.followOldAddress(quoteId) }
        }
    }

    val compactRequest = flow.step is ReceiveRequestFlow.Step.Request || flow.step is ReceiveRequestFlow.Step.OwnAddress
    LaunchedEffect(compactRequest) { onCompactSheetChanged(compactRequest) }

    // The paid terminal replaces the sheet body while retaining the same header
    // and explicit Done action as iOS. Standard swap pair (not a bare
    // Crossfade, whose slower symmetric tween buried the terminal's staged
    // celebration): the waiting face exits fast, the terminal fades in and
    // its own entrance stages the check → title → rows.
    AnimatedContent(
        targetState = receipt,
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
                receipt = terminal,
                amountLabel = formatter.mintUnitText(terminal.amount, terminal.unit, settings.useBitcoinSymbol),
                onDone = {
                    if (terminal.method == PaymentMethodKind.Bolt12) flow.returnToRequest() else onClose()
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
            is ReceiveRequestFlow.Step.Request -> if (onchainDepositSeen) {
                // Not received until the ecash is in the wallet.
                "Receiving Bitcoin"
            } else {
                receiveRequestHeaderTitle(current.shown.quote.paymentMethod)
            }
            is ReceiveRequestFlow.Step.Failed -> receiveRequestHeaderTitle(current.failure.retry.method)
            ReceiveRequestFlow.Step.OwnAddress -> receiveRequestHeaderTitle(PaymentMethodKind.Onchain)
            else -> "Receive"
        }
        val headerActions: @Composable RowScope.() -> Unit = {
            if (displayedQuote != null) {
                val menuMethod = displayedQuote.paymentMethod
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
                                    displayedQuote.request,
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
                                if (isOnchainMenu) flow.newAddress() else flow.newReusableOffer()
                            },
                        )
                        // The deposit address's Created and Details live
                        // here, not as rows (§8).
                        if (isOnchainMenu && !onchainDepositSeen) {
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
                        if (isOnchainMenu && onchainDepositSeen) {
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
                            context.shareText(displayedQuote.request, subject = "Payment request")
                        },
                    ) {
                        ToolbarIcon(Icons.Outlined.IosShare, contentDescription = "Share")
                    }
                }
            } else if (face is ReceiveRequestFlow.Step.OwnAddress) {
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
            } else if (face is ReceiveRequestFlow.Step.Input) {
                // Method picker rides the header (iOS parity): an icon
                // opening a bottom sheet, shown only when >1 method exists.
                if (supportedMethods.size > 1) {
                    IconButton(onClick = { methodPickerOpen = true }) {
                        // Animated glyph replacement on method switch
                        // (iOS .contentTransition(.symbolEffect(.replace))).
                        IconSwap(
                            icon = flow.method.menuIcon,
                            contentDescription = "Receive method: ${flow.method.friendlyTitle}, ${flow.method.friendlyDescriptor}",
                            iconSize = CashuTheme.iconSizes.toolbar,
                        )
                    }
                }
                if (flow.canChooseUnit) {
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
            navigationIcon = Icons.Outlined.Close.takeUnless {
                face is ReceiveRequestFlow.Step.Request || face is ReceiveRequestFlow.Step.OwnAddress
            },
            navigationContentDescription = "Close",
            onNavigationClick = onClose,
            actions = headerActions,
        )
        TwoFaceScreen(
            targetState = face,
            modifier = Modifier
                .weight(1f, fill = !compactRequest || asPage)
                .fillMaxWidth(),
            // Display → Display (fresh on-chain address) also slides forward.
            forward = { _, target ->
                target !is ReceiveRequestFlow.Step.Input
            },
            label = "receive-lightning-face",
            // A Bitcoin address either way is one anatomy (§8): picking a source
            // cross-fades in place.
            crossFade = { initial, target -> initial.isBitcoinAddressFace && target.isBitcoinAddressFace },
        ) { current ->
            when (current) {
                is ReceiveRequestFlow.Step.Input -> {
                    // Amountless rails auto-create (BOLT12 reusable / on-chain).
                    // iOS shows a dedicated "Creating…" overlay instead of the
                    // keypad while that request is in flight.
                    if (creating && !flow.method.requiresMintAmount) {
                        CreatingOverlay(method = flow.method)
                    } else {
                        InputFace(
                            onShowLightningAddress = { lightningAddressOpen = true }.takeIf {
                                npcState.isEnabled && npcState.isInitialized && npcState.lightningAddress.isNotBlank()
                            },
                            amount = flow.amount,
                            onAmountChange = flow::type,
                            selectedMethod = flow.method,
                            creating = creating,
                            mint = activeMint,
                            mintBalanceText = activeMint?.let {
                                formatter.formatWalletSats(it.balance, settings.useBitcoinSymbol)
                            },
                            // One mint means nothing to choose between, so the
                            // row drops its chevron and stops opening a picker.
                            onPickMint = { mintPickerOpen = true }
                                .takeIf { walletState.mints.size > 1 },
                            onFlipEntryPrimary = { next ->
                                settingsManager.setAmountDisplayPrimary(next.rawValue)
                            },
                            errorText = flow.inputError,
                            onCreate = flow::createRequest,
                        )
                    }
                }

                is ReceiveRequestFlow.Step.Request -> {
                    // This showing's own state, so a request that slides away
                    // for a newer one does not turn into it on the way.
                    val shown = current.shown
                    val liveQuote = shown.watched.quote
                    LaunchedEffect(shown) { flow.present(shown) }
                    LaunchedEffect(shown) { flow.follow(shown) }
                    val amountLabel = liveQuote.amount?.let {
                        formatter.mintUnitText(it, liveQuote.unit, settings.useBitcoinSymbol)
                    }
                    // Green/received state is based on issued ecash, never on
                    // a Lightning payment that is still waiting to be minted.
                    val receivedAmountLabel = liveQuote.amountIssued
                        .takeIf { it > 0 }
                        ?.let { formatter.mintUnitText(it, liveQuote.unit, settings.useBitcoinSymbol) }

                    val isOnchain = liveQuote.paymentMethod == PaymentMethodKind.Onchain
                    val observation = shown.watched.deposit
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
                    val depositStatus = shown.depositStatus
                    LaunchedEffect(liveQuote.mintUrl, depositStatus?.isSeen) {
                        if (depositStatus?.isSeen == true) {
                            flow.depositSeen(shown)
                            // A payment to the mint's address arrived (§1).
                            if (isOnchain) commitReceivePrivacy()
                        }
                    }
                    // A reused address keeps the date it was made, the same
                    // date its History row shows (its ⋯ menu says it, §8).
                    val quoteCreatedAtMillis = remember(liveQuote.id) {
                        liveQuote.updatedAtEpochSeconds.takeIf { it > 0 }?.times(1000)
                            ?: System.currentTimeMillis()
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
                        routeRow = if (isOnchain && flow.onchainPrivacyChoice.size > 1 && !onchainShowsPayment) {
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
                        settlementState = shown.settlementState,
                        mintName = walletState.mints.firstOrNull { it.url == liveQuote.mintUrl }?.name
                            ?: liveQuote.mintUrl?.let { android.net.Uri.parse(it).host }
                            ?: activeMint?.name,
                        descriptionLabel = quoteIntent?.displayDescription
                            ?: liveQuote.description,
                        errorText = flow.inputError,
                        display = amountDisplay,
                        onFlipAmountPrimary = {
                            settingsManager.setAmountDisplayPrimary(it.rawValue)
                        },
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
                        onRetryPendingMint = { flow.retryIssuing(shown) },
                        onEditReusableAmount = if (
                            liveQuote.paymentMethod == PaymentMethodKind.Bolt12
                        ) {
                            { reusableAmountPickerOpen = true }
                        } else {
                            null
                        },
                        onEditReusableDescription = if (
                            liveQuote.paymentMethod == PaymentMethodKind.Bolt12 &&
                            flow.supportsOfferDescription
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

                ReceiveRequestFlow.Step.OwnAddress -> if (onchainRail != null) {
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

                is ReceiveRequestFlow.Step.Failed -> PaymentStatusScreen(
                    phase = PaymentStatusPhase.Failure,
                    title = current.failure.title,
                    detail = current.failure.message,
                    doneLabel = "Try Again",
                    onDone = flow::tryAgain,
                )

                // The terminal above, which covers this body.
                is ReceiveRequestFlow.Step.Received -> Unit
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
            onSelect = flow::selectMint,
            onDismiss = { mintPickerOpen = false },
        )
    }

    if (unitPickerOpen) {
        UnitPickerSheet(
            units = activeMint?.effectiveMintUnits ?: listOf("sat"),
            selectedUnit = effectiveUnit,
            onSelect = flow::selectUnit,
            onDismiss = { unitPickerOpen = false },
        )
    }

    if (methodPickerOpen) {
        ReceiveMethodPickerSheet(
            methods = supportedMethods,
            selectedMethod = flow.method,
            onSelect = { kind ->
                methodPickerOpen = false
                flow.selectMethod(kind)
            },
            onDismiss = { methodPickerOpen = false },
        )
    }

    if (reusableAmountPickerOpen && displayedQuote?.paymentMethod == PaymentMethodKind.Bolt12) {
        ReusableAmountEditSheet(
            initialAmount = displayedQuote.amount.takeUnless { displayedQuote.isAmountless },
            unit = displayedQuote.unit,
            display = amountDisplay,
            onFlipEntryPrimary = { next ->
                settingsManager.setAmountDisplayPrimary(next.rawValue)
            },
            onDone = { next ->
                reusableAmountPickerOpen = false
                flow.setOfferAmount(next)
            },
            onDismiss = { reusableAmountPickerOpen = false },
        )
    }

    val canEditDescription = displayedQuote?.paymentMethod == PaymentMethodKind.Bolt12 &&
        flow.supportsOfferDescription
    if (reusableDescriptionEditorOpen && (canEditDescription || reusableDescriptionSaved)) {
        ReusableDescriptionEditSheet(
            initialDescription = cashuRequestState.requests
                .firstOrNull { it.quoteId != null && it.quoteId == displayedQuote?.id }?.memo
                ?: displayedQuote?.description,
            onDone = { next ->
                reusableDescriptionSaved = true
                flow.setOfferDescription(next)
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
    amount: AmountEntry,
    onAmountChange: (String) -> Unit,
    selectedMethod: PaymentMethodKind,
    creating: Boolean,
    mint: MintInfo?,
    mintBalanceText: String?,
    onPickMint: (() -> Unit)?,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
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
        AmountEntryHero(
            entry = amount,
            onFlip = onFlipEntryPrimary,
            accessibilityPrefix = "Request amount",
        )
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
            amount = amount.raw,
            onAmountChange = onAmountChange,
            decimals = amount.decimals,
            buttonText = if (creating) "Creating…" else selectedMethod.createActionTitle,
            onButtonClick = onCreate,
            buttonEnabled = !creating && (!selectedMethod.requiresMintAmount || !amount.isZero),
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
    display: AmountDisplayContext,
    onFlipAmountPrimary: (AmountDisplayPrimary) -> Unit,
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
                        val spoken = onchainDepositSpoken(depositStatus, requiredConfirmations, display)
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
                                    depositAmountFormatter.satsParts(it, display.useBitcoinSymbol).joined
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
                    display = display,
                    onFlipPrimary = onFlipAmountPrimary,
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
                            display = display,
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
    display: AmountDisplayContext,
    onFlipPrimary: (AmountDisplayPrimary) -> Unit,
) {
    val supportsPreferredUnit = amount > 0L &&
        CurrencyRegistry.isSatoshiUnit(unit) &&
        (paymentMethod == PaymentMethodKind.Bolt11 || paymentMethod == PaymentMethodKind.Bolt12)
    if (supportsPreferredUnit) {
        AmountFlipDisplay(
            amount = amount,
            display = display,
            onFlip = onFlipPrimary,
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
    display: AmountDisplayContext,
    // Offered only once retries need attention: the row gains a trailing
    // retry glyph and becomes the button, like the Address row's copy glyph.
    onRetry: (() -> Unit)? = null,
) {
    val formatter = remember { AmountFormatter() }
    val value = status.sheetValue { formatter.satsParts(it, display.useBitcoinSymbol) }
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

/** The reusable invoice's Description row, while it can be changed and none is set. */
private const val AddDescriptionAction = "Add a description"

/** Amount-only edit sheet for a reusable BOLT12 offer (iOS
 *  `CashuRequestAmountPickerSheet` parity). Empty pad → "Any". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReusableAmountEditSheet(
    initialAmount: Long?,
    unit: String,
    display: AmountDisplayContext,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    onDone: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var amount by rememberAmountEntry(unit, display) {
        AmountEntry(unit = unit, display = display).filled(initialAmount ?: 0L)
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
            AmountEntryHero(
                entry = amount,
                onFlip = onFlipEntryPrimary,
                accessibilityPrefix = "Offer amount",
            )
            Spacer(Modifier.weight(1f))
            NumberPadFooter(
                amount = amount.raw,
                onAmountChange = { amount = amount.withRaw(it) },
                decimals = amount.decimals,
                buttonText = "Done",
                onButtonClick = {
                    onDone(amount.baseUnits.takeIf { it > 0L })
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

/** Full-screen shared success terminal for a paid receive (iOS
 *  `receiveSuccessView`). The mint still runs on the wallet's app-lifetime
 *  scope, while dismissal remains an explicit user action on both platforms. */
@Composable
private fun ReceiveSuccessTerminal(
    receipt: ReceiveReceipt,
    amountLabel: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PaymentStatusScreen(
        phase = PaymentStatusPhase.Success,
        title = "Payment received",
        onDone = onDone,
        modifier = modifier,
        successAmount = amountLabel,
        rows = {
            if (receipt.method != PaymentMethodKind.Bolt11 && receipt.mintName != null) {
                InspectorRow(
                    label = "Mint",
                    value = receipt.mintName,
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

private fun formatReusableCreatedAt(epochMillis: Long): String = com.cashu.me.format.DateDisplay().dateAndTime(epochMillis)

/** A Bitcoin-address face, either rail's: the same anatomy, swapped with a cross-fade (§8). */
private val ReceiveRequestFlow.Step.isBitcoinAddressFace: Boolean
    get() = this is ReceiveRequestFlow.Step.OwnAddress ||
        (this is ReceiveRequestFlow.Step.Request && shown.quote.paymentMethod == PaymentMethodKind.Onchain)
