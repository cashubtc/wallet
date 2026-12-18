package com.cashu.me.ui.receive

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import com.cashu.me.ui.testing.UiTestTags
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.cashu.me.ui.theme.statusSwap
import java.net.URI
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.CashuRequestStore
import com.cashu.me.Core.CashuRequestNostrReadiness
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.NostrService
import com.cashu.me.Core.NfcReceive.NfcReceiveCoordinator
import com.cashu.me.Core.NfcReceive.NfcReceivePhase
import com.cashu.me.Core.NfcReceive.shouldOfferNfcReceive
import com.cashu.me.Core.PaymentRequestBuilder
import com.cashu.me.Core.ReceiveConfirmationOwner
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.UnitAmountEntry
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Models.CashuRequestPayment
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.components.ActivityDetailSheet
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.Core.AmountParts
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.components.KeepSheetUpWhileLocked
import com.cashu.me.ui.components.AmountEntryHero
import com.cashu.me.ui.components.DetailActionFooter
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.history.RequestTechnicalDetailsSheet
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.UnitPickerSheet
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.receive.nfc.NfcReceiveIndicator
import com.cashu.me.ui.receive.nfc.NfcReceiveLifecycle
import com.cashu.me.ui.receive.nfc.NfcReceiveOverlay
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.Core.Bitchat.shouldOfferBitchatReceive
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.ui.bitchat.BitchatReceiveIndicator
import com.cashu.me.ui.bitchat.BitchatReceiveLifecycle
import com.cashu.me.ui.bitchat.BitchatReceiveOverlay
import com.cashu.me.ui.bitchat.BitchatReceiveVerifyOverlay
import com.cashu.me.ui.bitchat.isBitchatTransferActive
import com.cashu.me.ui.bitchat.shouldKeepBitchatSessionMounted
import com.cashu.me.ui.components.rememberCopyAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CashuRequestDetailScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    nostrService: NostrService,
    cashuRequestStore: CashuRequestStore,
    nfcReceiveCoordinator: NfcReceiveCoordinator,
    bitchatPaymentCoordinator: BitchatPaymentCoordinator,
    requestId: String,
    onClose: () -> Unit,
    onNfcSuccessDone: () -> Unit,
    asActivitySheet: Boolean = false,
    onBackdropVisibilityChanged: (Boolean) -> Unit = {},
) {
    val storeState by cashuRequestStore.state.collectAsState()
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val nostrState by nostrService.state.collectAsState()
    val nfcState by nfcReceiveCoordinator.state.collectAsState()
    val bitchatState by bitchatPaymentCoordinator.receiveState.collectAsState()
    val formatter = remember { AmountFormatter() }
    val context = LocalContext.current
    val copyAction = rememberCopyAction()
    val lifecycleOwner = LocalLifecycleOwner.current

    var displayedRequestId by rememberSaveable(requestId) { mutableStateOf(requestId) }
    val request = storeState.requests.firstOrNull { it.id == displayedRequestId }
    // This screen confirms the request's payments, so home stays quiet.
    DisposableEffect(cashuRequestStore, displayedRequestId) {
        cashuRequestStore.beginWatching(displayedRequestId)
        onDispose { cashuRequestStore.endWatching(displayedRequestId) }
    }
    val requestReadiness = remember(settings, nostrState) {
        CashuRequestNostrReadiness.current(nostrService, settingsManager)
    }
    var technicalDetailsOpen by remember(displayedRequestId) { mutableStateOf(false) }
    if (technicalDetailsOpen && request != null) {
        RequestTechnicalDetailsSheet(request, walletManager, onDismissRequest = { technicalDetailsOpen = false })
    }
    var mintPickerOpen by remember { mutableStateOf(false) }
    var amountPickerOpen by remember { mutableStateOf(false) }
    var unitPickerOpen by remember { mutableStateOf(false) }
    var regenerateError by remember { mutableStateOf<String?>(null) }
    val offerNfcReceive = request?.shouldOfferNfcReceive() == true
    val keepNfcSessionMounted = shouldKeepNfcSessionMounted(offerNfcReceive, nfcState.phase)
    val nfcTransferActive = keepNfcSessionMounted && nfcState.phase.isNfcTransferActive()
    val offerBitchatReceive = request?.shouldOfferBitchatReceive() == true
    val keepBitchatSessionMounted = shouldKeepBitchatSessionMounted(offerBitchatReceive, bitchatState.phase)
    val bitchatTransferActive = keepBitchatSessionMounted && bitchatState.phase.isBitchatTransferActive()
    val transferActive = nfcTransferActive || bitchatTransferActive

    // Block back dismissal in the full-screen host while an NFC or Bitchat exchange is in flight.
    BackHandler(enabled = transferActive) {}

    // Edits share an identity within one currency. A unit change preserves the
    // old intent and displays the new one, including after a mint changes unit.
    fun regenerate(
        nextAmount: Long? = request?.amount,
        nextMints: List<String> = request?.mints.orEmpty(),
        nextUnit: String? = null,
    ) {
        if (nfcReceiveCoordinator.state.value.phase.isNfcTransferActive()) return
        if (bitchatPaymentCoordinator.receiveState.value.phase.isBitchatTransferActive()) return
        val req = request ?: return
        val readiness = CashuRequestNostrReadiness.current(nostrService, settingsManager)
        val configuration = readiness.requestConfigurationOrNull()
        if (configuration == null) {
            regenerateError = (readiness as? CashuRequestNostrReadiness.Blocked)?.recoveryMessage
            return
        }
        val resolvedUnit = walletState.mints.firstOrNull { it.url == nextMints.firstOrNull() }
            ?.resolvedMintUnit(nextUnit ?: req.unit) ?: (nextUnit ?: req.unit)
        // A stored integer means something different after a unit change; clear
        // it instead of silently turning (for example) 500 sat into 500 cents.
        val resolvedAmount = nextAmount.takeUnless { resolvedUnit != req.unit }
        runCatching {
            cashuRequestStore.update(
                id = req.id,
                amount = resolvedAmount,
                unit = resolvedUnit,
                mints = nextMints,
                memo = req.memo,
            ) { id ->
                PaymentRequestBuilder.build(
                    id = id,
                    amount = resolvedAmount,
                    unit = resolvedUnit,
                    mints = nextMints,
                    description = req.memo,
                    nostrPubkeyHex = configuration.publicKeyHex,
                    relays = configuration.relays,
                )
            }
        }.onSuccess { updated ->
            if (updated != null) displayedRequestId = updated.id
            regenerateError = null
        }.onFailure { regenerateError = it.userFacingWalletMessage }
    }

    // A tap may begin while an editor sheet is open. Once the peer connects,
    // settle the sheet away so the full-screen keep-together state is visible
    // and the signed request cannot change during the exchange.
    LaunchedEffect(transferActive) {
        if (transferActive) {
            mintPickerOpen = false
            amountPickerOpen = false
            unitPickerOpen = false
        }
    }

    var observedPaymentIds by rememberSaveable(displayedRequestId) {
        mutableStateOf(request?.receivedPayments?.map { it.transactionId })
    }
    var successPaymentId by rememberSaveable(displayedRequestId) { mutableStateOf<String?>(null) }
    LaunchedEffect(displayedRequestId, request?.receivedPayments, successPaymentId) {
        if (successPaymentId != null) return@LaunchedEffect
        val currentPayments = request?.receivedPayments ?: return@LaunchedEffect
        newestUnseenPayment(observedPaymentIds, currentPayments)?.let { payment ->
            successPaymentId = payment.transactionId
        }
        observedPaymentIds = currentPayments.map { it.transactionId }
    }

    // As a sheet, the buttons inside it close it on its way down, as every
    // other sheet's own buttons do: dropping it from composition took the
    // window away in one frame. As a page, the pop animates by itself.
    val detailSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val sheetDismiss = rememberSheetDismissAction(detailSheetState)
    val close: () -> Unit = if (asActivitySheet) ({ sheetDismiss(onClose) }) else onClose

    fun finishPayment() {
        if (request?.isReusable == true) {
            // A payment that landed while this receipt showed takes its place
            // straight away, arriving as the first one did, rather than after
            // the request face had begun to come back.
            val next = newestUnseenPayment(observedPaymentIds, request.receivedPayments)
            successPaymentId = next?.transactionId
            if (next != null) observedPaymentIds = request.receivedPayments.map { it.transactionId }
            nfcReceiveCoordinator.clearResult()
        } else {
            nfcReceiveCoordinator.deactivate()
            close()
        }
    }

    // A payment that lands while this request is open always gets the shared
    // full-screen receipt, regardless of whether it arrived via NFC or Nostr.
    // Existing payments form the baseline, so revisiting history stays inline.
    val successPayment = request?.receivedPayments
        ?.firstOrNull { it.transactionId == successPaymentId }
    val showSuccessTerminal = request != null && successPayment != null &&
        nfcState.phase != NfcReceivePhase.Success &&
        bitchatState.phase != BitchatReceivePhase.Success

    val monitoredQuoteId = request?.quoteId.takeUnless { successPayment != null }
    LaunchedEffect(monitoredQuoteId, lifecycleOwner, walletState.isRuntimeReady) {
        if (!walletState.isRuntimeReady) return@LaunchedEffect
        val quoteId = monitoredQuoteId ?: return@LaunchedEffect
        // STARTED keeps monitoring through a native sheet/dialog, while still
        // cancelling when the screen leaves composition or the app backgrounds.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            walletManager.monitorDisplayedMintQuote(
                quoteId, confirmationOwner = ReceiveConfirmationOwner.InFlow,
            )
        }
    }

    val dismissLocked = !showSuccessTerminal && transferActive
    // A payer's phone can connect while the sheet slides away; the close is
    // then refused at its end, which left the sheet hidden over History,
    // taking every tap. It comes back up to show the payment arriving instead.
    if (asActivitySheet) KeepSheetUpWhileLocked(detailSheetState, dismissLocked)

    // One sheet (or page) holds both faces, so a payment landing fades the
    // body inside it. Each face used to bring its own container: from History
    // that put a second sheet window up over the first, which then vanished
    // in one frame, and Done on a reusable request did the same in reverse.
    CashuRequestDetailContainer(
        title = request?.displayTitle ?: "Cashu Request",
        onClose = onClose,
        onShare = request?.let { current ->
            { context.shareText(current.encoded, subject = current.displayTitle) }
        },
        asActivitySheet = asActivitySheet,
        sheetState = detailSheetState,
        sheetDismissing = sheetDismiss.isDismissing,
        dismissLocked = dismissLocked,
        onBackdropVisibilityChanged = onBackdropVisibilityChanged,
    ) { padding ->
        // One gate keeps the detail and the receipt in the same composition so
        // the swap fades through instead of hard-cutting (iOS:
        // .animation(.smooth(duration: 0.3)) on the same beat).
        //
        // Each receipt is its own face, keyed by its payment: a second payment
        // on a reusable request arrives with its own check and haptic, and a
        // receipt on its way out keeps showing its own payment.
        AnimatedContent(
            targetState = successPayment?.transactionId?.takeIf { showSuccessTerminal },
            transitionSpec = { statusSwap() },
            label = "creq-detail-terminal",
        ) { shownPaymentId ->
            val shownPayment = shownPaymentId?.let { id ->
                request?.receivedPayments?.firstOrNull { it.transactionId == id }
            }
            // The face being left keeps no live controls while it fades.
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                if (request != null && shownPayment != null) {
                    val isSatRequest = request.unit.equals("sat", ignoreCase = true)
                    val requestCurrency = CurrencyRegistry.currencyForMintUnit(request.unit)
                    val amountLabel = shownPayment.amount.takeIf { it > 0L }?.let {
                        if (isSatRequest) formatter.formatWalletSats(it, settings.useBitcoinSymbol)
                        else CurrencyAmount(it, requestCurrency).formatted()
                    }
                    val mintName = receiptMintName(
                        payment = shownPayment,
                        transactions = walletState.transactions,
                        nfcSettlementMint = nfcState.settlementMint.takeIf { nfcState.phase == NfcReceivePhase.Success },
                        requestMints = request.mints,
                        mints = walletState.mints,
                    )
                    CashuRequestSuccessTerminal(
                        amountLabel = amountLabel,
                        mintName = mintName,
                        onDone = ::finishPayment,
                        modifier = Modifier.padding(padding),
                    )
                } else {
                    if (request == null) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "Request not found",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
                            GhostButton(context = TextButtonContext.Screen, text = "Back", onClick = close)
                        }
                    } else {
                        if (keepNfcSessionMounted) {
                            NfcReceiveLifecycle(
                                coordinator = nfcReceiveCoordinator,
                                request = request,
                                settlementMintUrl = walletState.activeMint?.url,
                            )
                        }
                        if (keepBitchatSessionMounted) {
                            BitchatReceiveLifecycle(
                                coordinator = bitchatPaymentCoordinator,
                                request = request,
                                settlementMintUrl = walletState.activeMint?.url,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding),
                        ) {
                            PaymentDetailContent(
                                modifier = Modifier.weight(1f),
                                hero = { qrSize ->
                                    QrCard(
                                        content = request.encoded,
                                        size = qrSize,
                                        shareSubject = request.displayTitle,
                                        staticOnly = true,
                                        confirmationMessage = "Copied Cashu request",
                                    )
                                },
                            ) {
                                // Request amounts render in the request's own unit.
                                val isSatRequest = request.unit.equals("sat", ignoreCase = true)
                                val requestCurrency = CurrencyRegistry.currencyForMintUnit(request.unit)
                                fun formatRequestAmount(amount: Long): String = if (isSatRequest) {
                                    formatter.formatWalletSats(amount, settings.useBitcoinSymbol)
                                } else {
                                    CurrencyAmount(amount, requestCurrency).formatted()
                                }

                                if (request.amount != null && request.amount > 0L) {
                                    // iOS sets the requested amount in the compact amount role,
                                    // its unit subordinated, like every other amount lockup.
                                    AmountHero(
                                        parts = AmountParts.parse(formatRequestAmount(request.amount)),
                                        scale = AmountScale.Compact,
                                        accessibilityPrefix = "Amount",
                                    )
                                }

                                if (offerNfcReceive) {
                                    NfcReceiveIndicator(coordinator = nfcReceiveCoordinator)
                                }
                                if (offerBitchatReceive) {
                                    BitchatReceiveIndicator(
                                        coordinator = bitchatPaymentCoordinator,
                                        onPermissionGranted = {
                                            bitchatPaymentCoordinator.activateReceive(request, walletState.activeMint?.url)
                                        },
                                    )
                                }

                                val deliveryNotice = requestReadiness.deliveryNoticeOrNull()
                                if (request.isEcashRequest && request.receivedPayments.isEmpty() && deliveryNotice != null) {
                                    InlineNotice(
                                        title = deliveryNotice.title,
                                        text = deliveryNotice.message,
                                        severity = NoticeSeverity.Caution,
                                    )
                                }

                                Column(modifier = Modifier.fillMaxWidth()) {
                                    val activeMintUrl = request.mints.firstOrNull()
                                    val requestMint = activeMintUrl?.let { url ->
                                        walletState.mints.firstOrNull { it.url == url }
                                    }
                                    val mintLabel = activeMintUrl?.let { url ->
                                        requestMint?.name ?: runCatching { URI(url).host }.getOrNull() ?: url
                                    } ?: "Any mint"
                                    val requestEditable = request.isEcashRequest && !transferActive
                                    InspectorRow(
                                        label = "Mint",
                                        value = mintLabel,
                                        editable = requestEditable,
                                        onClick = if (requestEditable) ({ mintPickerOpen = true }) else null,
                                    )
                                    request.displayDescription?.let { DescriptionDetailRow(it) }
                                    if (request.isEcashRequest || request.amount == null) {
                                        InspectorRow(
                                            label = "Amount",
                                            value = request.amount?.takeIf { it > 0L }?.let(::formatRequestAmount) ?: "Any",
                                            valueMonospaced = true,
                                            editable = requestEditable,
                                            onClick = if (requestEditable) ({ amountPickerOpen = true }) else null,
                                        )
                                    }
                                    if (request.isEcashRequest) {
                                        InspectorRow(
                                            label = "Unit",
                                            value = request.unit.uppercase(),
                                            editable = requestEditable && requestMint?.supportsMultipleMintUnits == true,
                                            onClick = if (requestEditable && requestMint?.supportsMultipleMintUnits == true) {
                                                { unitPickerOpen = true }
                                            } else null,
                                        )
                                    }
                                    InspectorRow(
                                        label = "Created",
                                        value = DateDisplay().date(request.createdAtEpochMillis),
                                    )
                                    if (request.totalReceived > 0L) {
                                        InspectorRow(
                                            label = "Total received",
                                            value = formatRequestAmount(request.totalReceived),
                                            valueMonospaced = true,
                                        )
                                    }

                                    InspectorRow(
                                        label = "Details", value = "",
                                        onClick = { technicalDetailsOpen = true },
                                        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                        modifier = Modifier.testTag(UiTestTags.HistoryTransactionDetails),
                                    )

                                    // New Request failed: after the rows, by the actions
                                    // (iOS places it the same).
                                    DetailNotes(
                                        notes = listOfNotNull(
                                            regenerateError?.let { DetailNote(text = it, severity = NoticeSeverity.Error) },
                                        ),
                                    )
                                }

                            }

                            DetailActionFooter {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                                    maxItemsInEachRow = if (LocalConfiguration.current.fontScale > 1.3f) 1 else 2,
                                ) {
                                    SecondaryButton(
                                        text = "Copy",
                                        onClick = {
                                            copyAction.copy(request.encoded, "Copied Cashu request", label = "Cashu request")
                                        },
                                        // Back where Done was tapped on a reusable
                                        // request's receipt, so it settles first.
                                        modifier = Modifier.weight(1f).settlesBeforePresses(),
                                        compact = true,
                                    )
                                    // Quote-backed invoices/addresses cannot be regenerated in
                                    // place; only a NUT-18 ecash request owns this action.
                                    if (request.isEcashRequest) {
                                        SecondaryButton(
                                            text = "New Request",
                                            onClick = { regenerate() },
                                            modifier = Modifier.weight(1f).settlesBeforePresses(),
                                            enabled = !transferActive,
                                            compact = true,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (mintPickerOpen && request?.isEcashRequest == true) {
                        val activeMintUrl = request.mints.firstOrNull()
                        MintPickerSheet(
                            mints = walletState.mints,
                            activeMintUrl = activeMintUrl,
                            title = "Mint",
                            allowAnyMint = true,
                            onSelect = { mint ->
                                regenerate(nextMints = listOfNotNull(mint?.url))
                            },
                            onDismiss = { mintPickerOpen = false },
                        )
                    }

                    if (amountPickerOpen && request?.isEcashRequest == true) {
                        val isSatRequest = request.unit.equals("sat", ignoreCase = true)
                        val requestCurrency = CurrencyRegistry.currencyForMintUnit(request.unit)
                        CashuRequestAmountEditSheet(
                            initialAmount = request.amount,
                            isSat = isSatRequest,
                            unit = request.unit,
                            decimals = requestCurrency.decimals,
                            useBitcoinSymbol = settings.useBitcoinSymbol,
                            formatter = formatter,
                            onDone = { value ->
                                regenerate(nextAmount = value)
                                amountPickerOpen = false
                            },
                            onDismiss = { amountPickerOpen = false },
                        )
                    }

                    if (unitPickerOpen && request?.isEcashRequest == true) {
                        val requestMint = request.mints.firstOrNull()?.let { url ->
                            walletState.mints.firstOrNull { it.url == url }
                        }
                        if (requestMint != null && requestMint.supportsMultipleMintUnits) {
                            UnitPickerSheet(
                                units = requestMint.effectiveMintUnits,
                                selectedUnit = request.unit,
                                title = "Unit",
                                onSelect = { unit ->
                                    regenerate(nextUnit = unit)
                                },
                                onDismiss = { unitPickerOpen = false },
                            )
                        } else {
                            LaunchedEffect(Unit) { unitPickerOpen = false }
                        }
                    }

                    if (keepNfcSessionMounted) {
                        val nfcSuccessAmountLabel = request?.let { currentRequest ->
                            nfcState.amount?.takeIf { it > 0L }?.let { amount ->
                                if (currentRequest.unit.equals("sat", ignoreCase = true)) {
                                    formatter.formatWalletSats(amount, settings.useBitcoinSymbol)
                                } else {
                                    CurrencyAmount(
                                        amount,
                                        CurrencyRegistry.currencyForMintUnit(currentRequest.unit),
                                    ).formatted()
                                }
                            }
                        }
                        val nfcSuccessMintName = nfcState.settlementMint?.let { url ->
                            mintDisplayName(url, walletState.mints)
                        }
                        NfcReceiveOverlay(
                            coordinator = nfcReceiveCoordinator,
                            successAmountLabel = nfcSuccessAmountLabel,
                            successMintName = nfcSuccessMintName,
                            // Leaving disposes the NFC lifecycle and clears its session.
                            // Preserve the receipt during dismissal instead of reopening
                            // the reusable request underneath the outgoing screen.
                            onSuccessDone = onNfcSuccessDone,
                        )
                    }

                    if (offerBitchatReceive) {
                        // The emoji check, while a payer that hasn't remembered this phone compares them.
                        BitchatReceiveVerifyOverlay(coordinator = bitchatPaymentCoordinator)
                    }
                    if (keepBitchatSessionMounted) {
                        val bitchatSuccessAmountLabel = request?.let { currentRequest ->
                            bitchatState.amountReceived?.takeIf { it > 0L }?.let { amount ->
                                if (currentRequest.unit.equals("sat", ignoreCase = true)) {
                                    formatter.formatWalletSats(amount, settings.useBitcoinSymbol)
                                } else {
                                    CurrencyAmount(
                                        amount,
                                        CurrencyRegistry.currencyForMintUnit(currentRequest.unit),
                                    ).formatted()
                                }
                            }
                        }
                        BitchatReceiveOverlay(
                            coordinator = bitchatPaymentCoordinator,
                            successAmountLabel = bitchatSuccessAmountLabel,
                            successMintName = bitchatState.settlementMint?.let { url ->
                                mintDisplayName(url, walletState.mints)
                            },
                            // Same exit as an NFC receipt: leaving disposes the session.
                            onSuccessDone = onNfcSuccessDone,
                        )
                    }
                }
            }
        }
    }
}

/** History uses the sheet header while creation flows retain their full-screen toolbar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CashuRequestDetailContainer(
    title: String,
    onClose: () -> Unit,
    onShare: (() -> Unit)?,
    asActivitySheet: Boolean,
    sheetState: SheetState,
    sheetDismissing: Boolean,
    dismissLocked: Boolean = false,
    onBackdropVisibilityChanged: (Boolean) -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    if (asActivitySheet) {
        ActivityDetailSheet(
            title = title,
            onDismissRequest = { if (!dismissLocked) onClose() },
            onShare = onShare,
            sheetState = sheetState,
            sheetGesturesEnabled = !dismissLocked && !sheetDismissing,
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = !dismissLocked,
                // A tap above the sheet would slide it away only to be refused.
                shouldDismissOnClickOutside = !dismissLocked,
            ),
            onBackdropVisibilityChanged = onBackdropVisibilityChanged,
        ) {
            content(PaddingValues())
        }
    } else {
        Scaffold(topBar = {
            CashuRequestDetailTopBar(
                title = title,
                onClose = { if (!dismissLocked) onClose() },
                closeEnabled = !dismissLocked,
                onShare = onShare,
            )
        }, content = content)
    }
}

internal fun shouldKeepNfcSessionMounted(
    offerNfcReceive: Boolean,
    phase: NfcReceivePhase,
): Boolean = offerNfcReceive || phase in setOf(
    NfcReceivePhase.Connected,
    NfcReceivePhase.Receiving,
    NfcReceivePhase.Validating,
    NfcReceivePhase.Redeeming,
    NfcReceivePhase.Converting,
    NfcReceivePhase.Success,
    NfcReceivePhase.Failure,
)

internal fun NfcReceivePhase.isNfcTransferActive(): Boolean = this in setOf(
    NfcReceivePhase.Connected,
    NfcReceivePhase.Receiving,
    NfcReceivePhase.Validating,
    NfcReceivePhase.Redeeming,
    NfcReceivePhase.Converting,
)

/** Amount-only edit sheet for an existing Cashu Request (iOS
 *  `CashuRequestAmountPickerSheet` parity). An empty pad on Done naturally
 *  produces null ("Any") — no separate clear action needed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CashuRequestAmountEditSheet(
    initialAmount: Long?,
    isSat: Boolean,
    unit: String,
    decimals: Int,
    useBitcoinSymbol: Boolean,
    formatter: AmountFormatter,
    onDone: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var amount by remember { mutableStateOf(UnitAmountEntry.entryString(initialAmount ?: 0, decimals)) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        scrimColor = CashuTheme.colors.sheetScrim,
        containerColor = MaterialTheme.colorScheme.background,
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
                entryRaw = amount,
                isSat = isSat,
                unit = unit,
                useBitcoinSymbol = useBitcoinSymbol,
                formatter = formatter,
            )
            Spacer(Modifier.weight(1f))
            NumberPadFooter(
                amount = amount,
                onAmountChange = { amount = it },
                decimals = decimals,
                buttonText = "Done",
                onButtonClick = { onDone(UnitAmountEntry.baseUnits(amount, decimals).takeIf { it > 0 }) },
            )
        }
    }
}

/** Full-screen shared receipt for a payment that lands while the request is open. */
@Composable
internal fun CashuRequestSuccessTerminal(
    amountLabel: String?,
    mintName: String?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PaymentStatusScreen(
        modifier = modifier,
        phase = PaymentStatusPhase.Success,
        title = "Payment Received!",
        successAmount = amountLabel,
        onDone = onDone,
        // Lands where the request's own buttons were, or the last receipt's
        // Done, so a tap meant for those settles first.
        doneModifier = Modifier.settlesBeforePresses(),
        rows = {
            CashuRequestReceiptRows(amountLabel = null, mintName = mintName)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CashuRequestDetailTopBar(
    title: String,
    onClose: () -> Unit,
    closeEnabled: Boolean = true,
    onShare: (() -> Unit)?,
) {
    CenterAlignedTopAppBar(
        title = {
            Text(
                title,
                style = CashuTheme.type.sheetTitle,
            )
        },
        navigationIcon = {
            IconButton(onClick = onClose, enabled = closeEnabled) {
                ToolbarIcon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close",
                )
            }
        },
        actions = {
            if (onShare != null) {
                IconButton(onClick = onShare) {
                    ToolbarIcon(Icons.Outlined.IosShare, contentDescription = "Share")
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
    )
}

@Composable
internal fun ColumnScope.CashuRequestReceiptRows(
    amountLabel: String?,
    mintName: String?,
) {
    if (amountLabel != null) {
        InspectorRow(
            label = "Amount",
            value = amountLabel,
            valueMonospaced = true,
        )
    }
    if (mintName != null) {
        InspectorRow(
            label = "Mint",
            value = mintName,
        )
    }
}

/**
 * Returns the newest payment that was not present in the last observed snapshot.
 * A null snapshot means the request has just opened, so its payments establish
 * the baseline and must not replay an old success terminal.
 */
internal fun newestUnseenPayment(
    observedPaymentIds: Collection<String>?,
    currentPayments: List<CashuRequestPayment>,
): CashuRequestPayment? = observedPaymentIds?.let { observed ->
    currentPayments.lastOrNull { it.transactionId !in observed }
}

/**
 * Names the mint a request payment was credited to, for its receipt: the mint
 * recorded on the payment, else its transaction's mint, else the NFC
 * settlement mint, else the request's only mint. Null when none says, so the
 * receipt leaves the row out rather than guessing. A blank URL counts as unknown.
 */
internal fun receiptMintName(
    payment: CashuRequestPayment,
    transactions: List<WalletTransaction>,
    nfcSettlementMint: String?,
    requestMints: List<String>,
    mints: List<MintInfo>,
): String? {
    fun known(url: String?) = url?.takeIf { it.isNotBlank() }
    val creditedMintUrl = known(payment.mintUrl)
        ?: known(transactions.firstOrNull { it.id == payment.transactionId }?.mintUrl)
        ?: known(nfcSettlementMint)
        ?: known(requestMints.singleOrNull())
        ?: return null
    return mintDisplayName(creditedMintUrl, mints)
}
