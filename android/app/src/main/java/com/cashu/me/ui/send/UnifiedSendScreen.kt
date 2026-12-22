package com.cashu.me.ui.send

import com.cashu.me.ui.bitchat.BitchatCopy
import com.cashu.me.ui.bitchat.NearbyIcon
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.Core.PendingSendRecovery
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Contactless
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountlessMeltBlock
import com.cashu.me.Core.AmountlessMeltBlockPresentation
import com.cashu.me.Core.CashuRequestAcquireResult
import com.cashu.me.Core.CashuRequestMintSettling
import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.MintDiscoveryManager
import com.cashu.me.Core.PaymentRequestDecoder
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Core.Wallet.WalletMessageSeverity
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.Bitchat.BitchatPermissions
import com.cashu.me.Core.amountlessMeltBlock
import com.cashu.me.Core.compatibleMintsForCashuPaymentRequest
import com.cashu.me.Core.isAmountlessBolt11
import com.cashu.me.Core.meltPaymentMethod
import com.cashu.me.Core.meltUnavailableReason
import com.cashu.me.Core.CachedMaxMeltQuote
import com.cashu.me.Core.largestPayableMeltAmount
import com.cashu.me.Core.normalizedMintUrlForSelection
import com.cashu.me.Core.presentation
import com.cashu.me.Core.routeForCashuPaymentRequest
import com.cashu.me.Core.selectMintForMeltPayment
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.UnitAmountEntry
import com.cashu.me.Models.AdvertisedPaymentMethod
import com.cashu.me.Models.MeltPaymentSummary
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.R
import com.cashu.me.ui.components.AmountEntryHero
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InlineNoticeHost
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.MethodActionRow
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.EmptyStateSize
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.components.QuoteReferenceDetails
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.SpinnerRing
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.components.amountHeroHeight
import com.cashu.me.ui.components.entryNoteRoom
import com.cashu.me.ui.components.fittingEntryScale
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.KeepSheetUpWhileLocked
import androidx.compose.material3.SheetValue
import com.cashu.me.ui.components.leavingRoomAbove
import com.cashu.me.ui.mints.ConnectMintContext
import com.cashu.me.ui.mints.ConnectMintSheetContent
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.statusSwap
import com.cashu.me.ui.theme.withMonoDigits
import com.cashu.me.ui.theme.AmountScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import com.cashu.me.Core.FiatDecimals
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private const val TYPE_DEBOUNCE_MS = 400L
private const val CASHU_FEE_DEBOUNCE_MS = 250L

private enum class SendStep { Input, Amount, Confirm }

internal sealed interface SendStatus {
    val details: SendPaymentDetails

    data class Sending(override val details: SendPaymentDetails) : SendStatus
    data class Sent(
        override val details: SendPaymentDetails,
        val result: MeltPaymentResult?,
        /** The melt quote paid, so a pending settlement can be followed to its end. */
        val meltQuoteId: String? = null,
    ) : SendStatus
    data class Failed(
        override val details: SendPaymentDetails,
        val message: WalletMessage,
        val recovery: PendingSendRecovery? = null,
        /** Set while the mint hasn't confirmed this melt, so its outcome can be followed. */
        val meltQuoteId: String? = null,
    ) : SendStatus
}

private data class CashuRequestTopUpContext(
    val encodedRequest: String,
    val requestedAmountSats: Long,
    val targetMintUrl: String,
    val quote: MintQuoteInfo,
    val details: SendPaymentDetails,
)

private enum class CashuRequestTopUpPhase { AwaitingPayment, PayingRequest, Failed, Done }

/**
 * The Send surface (iOS UnifiedSendView): one destination field that infers the
 * rail, a Scan · Ecash · Tap ways-to-send row, then amount → confirm → status.
 * Home's Send button lands here directly — there is no send chooser.
 *
 * Input (and empty states) wrap content so the sheet hugs the field + method
 * buttons — thumb-reachable, matching iOS's content-fit detent. Amount /
 * confirm / status expand to fill the sheet (iOS `.large`).
 */
@Composable
fun UnifiedSendScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    mintDiscoveryManager: MintDiscoveryManager,
    onClose: () -> Unit,
    onScan: () -> Unit,
    onContactless: () -> Unit,
    onSendEcash: () -> Unit,
    onOpenReceiveToken: (String) -> Unit,
    // Pay a nearby Cashu Request over Bitchat BLE.
    onBitchat: () -> Unit = {},
    onReceive: () -> Unit,
    allowCleartextLocalTestMints: Boolean = false,
    prefilledPayload: String? = null,
    onPrefilledConsumed: () -> Unit = {},
    onDismissLockChanged: (Boolean) -> Unit = {},
    onCompactSheetChanged: (Boolean) -> Unit = {},
    // Closes the flow on the History tab, where an unconfirmed payment resolves.
    onViewHistory: (() -> Unit)? = null,
    // Opens Transfer toward the empty mint that can pay this amountless
    // invoice, carrying the invoice so Transfer can hand it back to pay.
    onTransferToMint: ((mintUrl: String, invoice: String) -> Unit)? = null,
    // The sheet is on its way down. Typed input does not route meanwhile.
    sheetClosing: Boolean = false,
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val unsupportedCashuRequestUnit =
        stringResource(R.string.send_cashu_request_unsupported_unit)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasNfc = remember(context) {
        context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_NFC) &&
            android.nfc.NfcAdapter.getDefaultAdapter(context) != null
    }
    val hasBle = remember(context) { BitchatPermissions.hasBleHardware(context) }

    var customDestination by remember { mutableStateOf<Pair<MintInfo, AdvertisedPaymentMethod>?>(null) }
    customDestination?.let { (mint, method) ->
        CustomMeltSheet(walletManager, mint, method, onClose = { customDestination = null })
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var step by remember { mutableStateOf(SendStep.Input) }
    var status by remember { mutableStateOf<SendStatus?>(null) }
    var recoveringSend by remember { mutableStateOf(false) }
    var destination by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf<LockedRail?>(null) }
    var inputHint by remember { mutableStateOf<String?>(null) }
    // A recipient the user backed out of: still valid, must not auto-advance.
    var suppressedValue by remember { mutableStateOf<String?>(null) }
    var amount by remember { mutableStateOf("") }
    var cameFromAmount by remember { mutableStateOf(false) }
    // Fee-aware Max for melts quotes the mint before filling the keypad.
    var maxJob by remember { mutableStateOf<Job?>(null) }
    var findingMax by remember { mutableStateOf(false) }
    var maxNotice by remember { mutableStateOf<String?>(null) }
    var maxFeedback by remember { mutableStateOf<String?>(null) }
    var maxGeneration by remember { mutableStateOf(0) }
    var selectedMintUrl by remember { mutableStateOf<String?>(null) }
    var mintPickerOpen by remember { mutableStateOf(false) }
    var cashuTargetPickerOpen by remember { mutableStateOf(false) }
    var cashuTargetMintPreviews by remember { mutableStateOf<List<MintInfo>>(emptyList()) }
    var selectedCashuTargetMintUrl by remember { mutableStateOf<String?>(null) }
    var meltQuote by remember { mutableStateOf<MeltQuoteInfo?>(null) }
    var quoteRetryGeneration by remember { mutableIntStateOf(0) }
    var cachedMaxMeltQuote by remember { mutableStateOf<CachedMaxMeltQuote?>(null) }
    var topUpContext by remember { mutableStateOf<CashuRequestTopUpContext?>(null) }
    var quoteError by remember { mutableStateOf<String?>(null) }
    // Structured companion to quoteError: whether the failure was the mint
    // refusing for balance — that state gets a real recovery CTA, never a
    // futile Retry Quote (iOS errorShowsMintAction parity).
    var quoteErrorInsufficient by remember { mutableStateOf(false) }
    var confirmError by remember { mutableStateOf<String?>(null) }
    var cashuRequestFeeEstimate by remember {
        mutableStateOf<CashuRequestFeeEstimate>(CashuRequestFeeEstimate.Unrequested)
    }

    val entryFiatPrice = priceState.btcPrice.takeIf {
        settings.showFiatBalance && it > 0
    }
    val entryContext = UnifiedSendAmountEntry.context(
        preferredPrimary = settings.amountDisplayPrimary,
        btcPrice = entryFiatPrice ?: 0.0,
        fiatCurrencyCode = priceState.currencyCode,
    )
    var previousEntryContext by remember { mutableStateOf(entryContext) }
    val enteredAmount = UnifiedSendAmountEntry.amountSats(amount, entryContext)
    // A melt can only go to a mint that pays its rail — an amountless BOLT11
    // also needs NUT-05 `amountless` (iOS activeMeltMint parity). Cashu
    // Requests keep the chosen mint; their route picks the payer.
    val meltRail = locked as? LockedRail.Melt
    val meltMethod = meltRail?.decoded?.let(::meltPaymentMethod)
    val amountlessBolt11 = meltRail?.decoded?.isAmountlessBolt11 == true
    val activeMintUrl = if (meltMethod != null) {
        selectMintForMeltPayment(
            mints = walletState.mints,
            selectedMintUrl = selectedMintUrl,
            activeMintUrl = walletState.activeMint?.url,
            paymentMethod = meltMethod,
            minimumAmount = enteredAmount.takeIf { it > 0L },
            amountless = amountlessBolt11,
        )?.url
    } else {
        selectedMintUrl ?: walletState.activeMint?.url
    }
    // Nothing held can pay this amountless invoice: the amount step says why
    // instead of offering a keypad (iOS parity).
    val amountlessBlock = amountlessMeltBlock(meltRail?.decoded, walletState.mints)
    val amountlessTransfer: (() -> Unit)? = run {
        val destination = (amountlessBlock as? AmountlessMeltBlock.CapableMintsEmpty)
            ?.transferDestinationUrl ?: return@run null
        val invoice = meltRail?.raw ?: return@run null
        val transfer = onTransferToMint ?: return@run null
        { transfer(destination, invoice) }
    }
    val confirmAmount = locked?.let { rail ->
        when (rail) {
            is LockedRail.Melt -> rail.knownAmount ?: enteredAmount
            is LockedRail.Creq -> rail.knownAmount ?: enteredAmount
        }
    } ?: 0L
    val cashuRoute = (locked as? LockedRail.Creq)?.let { rail ->
        routeForCashuPaymentRequest(
            rawRequest = rail.raw,
            request = rail.decoded.summary,
            mints = walletState.mints,
            selectedMintUrl = selectedMintUrl,
            activeMintUrl = walletState.activeMint?.url,
            amountSats = confirmAmount,
            selectedTargetMintUrl = selectedCashuTargetMintUrl,
        )
    }
    // A melt lists every held mint; the ones that can't pay it stay in the
    // picker, dimmed, saying why (iOS `MintSelectorSheet`).
    val paymentMintChoices = (locked as? LockedRail.Creq)?.let { rail ->
        compatibleMintsForCashuPaymentRequest(rail.decoded.summary, walletState.mints)
    } ?: walletState.mints
    val meltUnavailableReasonFor: ((MintInfo) -> String?)? = meltMethod?.let { method ->
        { mint -> meltUnavailableReason(mint, method, amountlessBolt11) }
    }
    val activeMint = cashuRequestDisplayMint(
        route = cashuRoute,
        request = (locked as? LockedRail.Creq)?.decoded?.summary,
        mints = walletState.mints,
        selectedMintUrl = selectedMintUrl,
        activeMintUrl = walletState.activeMint?.url,
        fallbackMint = walletState.mints.firstOrNull { it.url == activeMintUrl } ?: walletState.activeMint,
    )
    val cashuRequestFeeKey = (locked as? LockedRail.Creq)?.let { rail ->
        (cashuRoute as? CashuPaymentRequestRoute.PayWithEcash)?.let { route ->
            CashuRequestFeeEstimateKey(
                request = rail.raw,
                amountSats = route.amountSats,
                mintUrl = route.mint.url,
            )
        }
    }
    // Render loading on the very first confirmation frame and whenever the
    // route changes; the effect below then fills in the keypad's reserved
    // Estimated fee line and the review's Fee row, which closes for no fee.
    val displayedCashuRequestFeeEstimate = cashuRequestFeeKey?.let { key ->
        cashuRequestFeeEstimate.takeIf { it.key == key }
            ?: CashuRequestFeeEstimate.Loading(key)
    } ?: CashuRequestFeeEstimate.Unrequested
    // Only a scanned/deep-linked Cashu Request hides the raw string and swaps
    // the header (iOS CashuPaymentRequestPayView); typed/pasted ones keep the
    // "To" pill like iOS's UnifiedSendView.
    val creqFromScan = (locked as? LockedRail.Creq)?.fromScan == true

    fun cancelMax() {
        maxGeneration += 1
        maxJob?.cancel()
        maxJob = null
        findingMax = false
        maxNotice = null
        maxFeedback = null
    }

    fun reset(toInput: Boolean = true) {
        cancelMax()
        cachedMaxMeltQuote = null
        locked = null
        amount = ""
        meltQuote = null
        topUpContext = null
        cashuTargetPickerOpen = false
        cashuTargetMintPreviews = emptyList()
        selectedCashuTargetMintUrl = null
        quoteError = null
        confirmError = null
        cashuRequestFeeEstimate = CashuRequestFeeEstimate.Unrequested
        cameFromAmount = false
        if (toInput) step = SendStep.Input
    }

    /** Rail inference (iOS handleDestinationChange → advance). */
    fun advance(
        raw: String,
        fromScan: Boolean = false,
        showUnrecognizedHint: Boolean = true,
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == suppressedValue) return
        inputHint = null
        when (val resolution = resolveSendDestination(trimmed, walletState.mints)) {
            is SendDestinationResolution.Melt -> {
                locked = LockedRail.Melt(resolution.request, resolution.decoded, resolution.knownAmount)
                if (resolution.requiresAmountEntry) {
                    step = SendStep.Amount
                } else {
                    cameFromAmount = false
                    step = SendStep.Confirm
                }
            }
            is SendDestinationResolution.CashuRequest -> {
                locked = LockedRail.Creq(
                    resolution.request,
                    resolution.decoded,
                    resolution.knownAmount,
                    fromScan = fromScan,
                )
                if (resolution.requiresAmountEntry) {
                    step = SendStep.Amount
                } else {
                    cameFromAmount = false
                    step = SendStep.Confirm
                }
            }
            is SendDestinationResolution.EcashToken -> {
                // The claim page replaces this sheet; take the keyboard along
                // so it does not hang over the home screen until the sheet's
                // window is torn down (see ReceiveEcashScreen.routeInput).
                focusManager.clearFocus()
                keyboardController?.hide()
                onOpenReceiveToken(resolution.token)
            }
            SendDestinationResolution.Unrecognized -> {
                if (showUnrecognizedHint) {
                    inputHint =
                        "Unrecognized — try a Lightning address, invoice, Bitcoin address, or Cashu Request"
                }
            }
        }
    }

    fun pay(acquireTargetOverride: String? = null) {
        // The first press moved the sheet to the status screen; the confirm
        // face is still fading out under it and must not start a second payment.
        if (status != null) return
        val rail = locked ?: return
        val route = when (val current = cashuRoute) {
            is CashuPaymentRequestRoute.AcquireThenPay -> current.copy(
                targetMintUrl = acquireTargetOverride ?: current.targetMintUrl,
            )
            else -> current
        }
        if (rail is LockedRail.Creq &&
            route is CashuPaymentRequestRoute.AcquireThenPay &&
            route.targetMintUrl == null
        ) {
            if (route.mintUrls.isNotEmpty()) cashuTargetPickerOpen = true
            return
        }
        val cashuFeeSats = when (val fee = displayedCashuRequestFeeEstimate) {
            is CashuRequestFeeEstimate.NoFee -> 0L
            is CashuRequestFeeEstimate.Amount -> fee.sats
            else -> null
        }
        val cashuFeePending = displayedCashuRequestFeeEstimate is CashuRequestFeeEstimate.Loading
        var paymentDetails = buildSendPaymentDetails(
            rail = rail,
            cashuRoute = route,
            amountSats = confirmAmount,
            mint = activeMint,
            meltQuote = meltQuote,
            cashuInputFeeSats = cashuFeeSats,
            cashuInputFeePending = cashuFeePending,
            heldMints = walletState.mints,
        )
        // Paying through a mint the wallet adds on the way names it by the
        // name it was added under, not the host the review had to use.
        fun namingTargetMint(details: SendPaymentDetails): SendPaymentDetails {
            val target = (route as? CashuPaymentRequestRoute.AcquireThenPay)?.targetMintUrl
                ?: return details
            return details.withMintName(cashuRequestMintLabel(target, walletState.mints))
        }
        confirmError = null
        if (rail is LockedRail.Melt) cachedMaxMeltQuote = null
        status = SendStatus.Sending(paymentDetails)
        scope.launch {
            var tracksMeltSettlement = false
            try {
                when (rail) {
                    is LockedRail.Melt -> {
                        tracksMeltSettlement = true
                        val quote = meltQuote ?: error("No quote.")
                        val result = walletManager.meltTokens(quote.id, activeMintUrl)
                        paymentDetails = paymentDetails.withMeltResult(result)
                        status = SendStatus.Sent(paymentDetails, result, meltQuoteId = quote.id)
                    }
                    is LockedRail.Creq -> {
                        when (route) {
                            is CashuPaymentRequestRoute.PayWithEcash -> {
                                walletManager.payCashuPaymentRequest(rail.raw, route.amountSats, route.mint.url)
                            }
                            is CashuPaymentRequestRoute.PayBolt11Fallback -> {
                                tracksMeltSettlement = true
                                val quote = walletManager.createMeltQuote(
                                    request = route.lightningRequest,
                                    amountSats = null,
                                    preferredMintURL = activeMintUrl,
                                )
                                paymentDetails = paymentDetails.withNetworkFeeUpperBound(quote.feeReserve)
                                    .withMintName(
                                        walletState.mints.firstOrNull {
                                            normalizedMintUrlForSelection(it.url) ==
                                                normalizedMintUrlForSelection(quote.mintUrl)
                                        }?.name ?: quote.mintUrl,
                                    )
                                status = SendStatus.Sending(paymentDetails)
                                val result = walletManager.meltTokens(quote.id, activeMintUrl)
                                paymentDetails = paymentDetails.withMeltResult(result)
                                status = SendStatus.Sent(paymentDetails, result, meltQuoteId = quote.id)
                                return@launch
                            }
                            is CashuPaymentRequestRoute.AcquireThenPay -> {
                                val targetMintUrl = requireNotNull(route.targetMintUrl)
                                when (
                                    val result = walletManager.acquireAndPayCashuPaymentRequest(
                                        encoded = rail.raw,
                                        amountSats = route.amountSats,
                                        targetMintUrl = targetMintUrl,
                                    )
                                ) {
                                    is CashuRequestAcquireResult.Paid -> {
                                        paymentDetails = namingTargetMint(
                                            result.fundingResult
                                                ?.let(paymentDetails::withMeltResult)
                                                ?: paymentDetails.resolvingFailed(),
                                        )
                                    }
                                    is CashuRequestAcquireResult.NeedsExternalTopUp -> {
                                        topUpContext = CashuRequestTopUpContext(
                                            encodedRequest = rail.raw,
                                            requestedAmountSats = result.requestedAmountSats,
                                            targetMintUrl = result.targetMintUrl,
                                            quote = result.quote,
                                            details = paymentDetails.resolvingFailed(),
                                        )
                                        status = null
                                        return@launch
                                    }
                                }
                            }
                            CashuPaymentRequestRoute.MissingAmount -> {
                                error("Enter an amount before paying this Cashu Request.")
                            }
                            is CashuPaymentRequestRoute.UnsupportedUnit -> {
                                error(unsupportedCashuRequestUnit)
                            }
                            null -> {
                                walletManager.payCashuPaymentRequest(rail.raw, confirmAmount, activeMintUrl)
                            }
                        }
                        status = SendStatus.Sent(paymentDetails, null)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (settling: CashuRequestMintSettling) {
                val settled = settling.fundingResult?.let(paymentDetails::withMeltResult) ?: paymentDetails
                status = SendStatus.Failed(
                    namingTargetMint(settled).resolvingFailed(),
                    WalletMessage(
                        text = settling.message.orEmpty(),
                        severity = WalletMessageSeverity.Caution,
                    ),
                )
            } catch (t: Throwable) {
                // Only follow melt settlement for direct Lightning melts; a
                // Cashu Request funding melt settling pays our target mint,
                // not the request recipient.
                status = SendStatus.Failed(
                    namingTargetMint(paymentDetails).resolvingFailed(),
                    t.walletMessage,
                    t as? PendingSendRecovery,
                    meltQuoteId = if (tracksMeltSettlement) {
                        (t as? MeltPaymentRecoveryException)?.takeIf { it.unresolved }?.quoteId
                    } else {
                        null
                    },
                )
            }
        }
    }

    /**
     * Asks the mint for a new melt quote on the review. Retry Quote uses it,
     * and so does Try Again after a payment the mint refunded, whose quote is
     * spent and must never be submitted again. The quote is dropped at once,
     * not when the fetch starts, so Pay has nothing stale to send meanwhile.
     */
    fun requoteMelt() {
        cachedMaxMeltQuote = null
        meltQuote = null
        quoteError = null
        quoteErrorInsufficient = false
        quoteRetryGeneration += 1
    }

    fun goBack() {
        when {
            status != null -> Unit
            step == SendStep.Confirm && cameFromAmount -> {
                step = SendStep.Amount
                meltQuote = null
                quoteError = null
                quoteErrorInsufficient = false
                confirmError = null
            }
            step != SendStep.Input -> {
                suppressedValue = destination.trim()
                reset()
            }
            else -> onClose()
        }
    }

    // Typing debounces; paste/scan advance immediately. The pause waits on a
    // closing sheet, as Receive's does: a token routed then would hide the
    // keyboard and ask for a hand-off the closing sheet drops, leaving the
    // token unrouted if the sheet is caught and pulled back up.
    LaunchedEffect(destination, sheetClosing) {
        if (step != SendStep.Input || status != null) return@LaunchedEffect
        val trimmed = destination.trim()
        if (trimmed != suppressedValue) suppressedValue = null
        if (trimmed.isEmpty()) {
            inputHint = null
            return@LaunchedEffect
        }
        if (sheetClosing) return@LaunchedEffect
        delay(TYPE_DEBOUNCE_MS)
        // A paused keystroke is not a submit. Keep resolving valid destinations
        // automatically, but reserve the generic error for discrete complete
        // inputs such as paste and scan so the form never jumps while typing.
        advance(destination, showUnrecognizedHint = false)
    }

    LaunchedEffect(prefilledPayload) {
        val pre = prefilledPayload?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        destination = pre
        advance(pre, fromScan = true)
        suppressedValue = pre.trim()
        onPrefilledConsumed()
    }

    // Re-express an in-progress amount when fiat entry becomes available (or
    // the saved primary changes), preserving the economic amount through sats.
    LaunchedEffect(entryContext.primary, entryContext.btcPrice) {
        if (previousEntryContext.primary != entryContext.primary) {
            amount = UnifiedSendAmountEntry.convert(
                raw = amount,
                from = previousEntryContext,
                to = entryContext,
            )
        }
        previousEntryContext = entryContext
    }

    // Confirm entry prefetches the melt quote (iOS shows fee/total skeleton).
    LaunchedEffect(step, activeMintUrl, amountlessBlock) {
        cancelMax()
    }

    LaunchedEffect(step, locked, confirmAmount, activeMintUrl, quoteRetryGeneration) {
        if (step != SendStep.Confirm) return@LaunchedEffect
        val rail = locked as? LockedRail.Melt ?: return@LaunchedEffect
        val reusableQuote = cachedMaxMeltQuote?.takeIf {
            rail.knownAmount == null &&
                it.matches(
                    request = rail.raw,
                    amount = confirmAmount,
                    mintUrl = activeMintUrl,
                )
        }?.quote
        if (reusableQuote != null) {
            meltQuote = reusableQuote
            quoteError = null
            quoteErrorInsufficient = false
            return@LaunchedEffect
        }
        cachedMaxMeltQuote = null
        meltQuote = null
        quoteError = null
        quoteErrorInsufficient = false
        try {
            meltQuote = walletManager.createMeltQuote(
                request = rail.raw,
                // Invoices/offers carry their own amount; address rails pass the entry.
                amountSats = if (rail.knownAmount != null) null else confirmAmount,
                preferredMintURL = activeMintUrl,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            quoteError = failure.userFacingWalletMessage
            quoteErrorInsufficient = failure.isInsufficientBalance
        }
    }

    // Cashu Request payments use CDK's include-fee coin selection. Key the
    // preview to every input that can change that selection, cancel obsolete
    // work automatically, and reject a stale completion as a final backstop.
    LaunchedEffect(step, cashuRequestFeeKey) {
        val key = cashuRequestFeeKey
        val showsFeePreview = step == SendStep.Amount || step == SendStep.Confirm
        if (!showsFeePreview || key == null) {
            cashuRequestFeeEstimate = CashuRequestFeeEstimate.Unrequested
            return@LaunchedEffect
        }

        // Preserve a completed amount-entry estimate when Continue opens the
        // confirmation face. Failed estimates intentionally retry there.
        val current = cashuRequestFeeEstimate
        if (current.key == key &&
            (current is CashuRequestFeeEstimate.NoFee || current is CashuRequestFeeEstimate.Amount)
        ) {
            return@LaunchedEffect
        }

        cashuRequestFeeEstimate = CashuRequestFeeEstimate.Loading(key)
        if (step == SendStep.Amount) {
            // Match iOS: do not ask CDK to reselect proofs on every keypress.
            delay(CASHU_FEE_DEBOUNCE_MS)
        }
        val result = resolveCashuRequestFeeEstimate(key) { amountSats, mintUrl ->
            walletManager.estimateCashuPaymentRequestFee(amountSats, mintUrl)
        }
        cashuRequestFeeEstimate = cashuRequestFeeEstimate.acceptIfCurrent(result)
    }

    val requestedTargetMintUrls =
        (cashuRoute as? CashuPaymentRequestRoute.AcquireThenPay)?.mintUrls.orEmpty()
    LaunchedEffect(cashuTargetPickerOpen, requestedTargetMintUrls) {
        if (!cashuTargetPickerOpen) return@LaunchedEffect
        cashuTargetMintPreviews = requestedTargetMintUrls.map { url ->
            MintInfo(url = url, name = cashuRequestMintDisplayName(url))
        }
        requestedTargetMintUrls.forEach { url ->
            val preview = try {
                walletManager.fetchLiveMintInfo(url)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            } ?: return@forEach
            cashuTargetMintPreviews = cashuTargetMintPreviews.map { current ->
                if (normalizedMintUrlForSelection(current.url) == normalizedMintUrlForSelection(url)) {
                    preview
                } else {
                    current
                }
            }
        }
    }

    // Block sheet dismissal while the melt is in flight — a stray swipe must
    // not tear down the coroutine mid-payment.
    LaunchedEffect(status, recoveringSend) { onDismissLockChanged(status is SendStatus.Sending || recoveringSend) }

    // Dismissal contract: system back = swipe = abandon to the wallet, so the
    // sheet handles it. The header chevron owns internal step-back (Confirm →
    // Amount → Input). Swallow back only while the melt is in flight.
    BackHandler(enabled = status is SendStatus.Sending || recoveringSend) {}

    // A payment left on "Payment processing" or "Waiting for mint" moves to
    // its final face once the ledger records the outcome: the check when the
    // mint pays, the failure face when it gives the funds back. It stays on
    // the waiting face until then. The pending-melt watcher and foreground
    // polling refresh the ledger; this loop asks too, in case neither is
    // running, at the same pace as the foreground poll.
    val awaitedMeltQuoteId = status?.awaitedMeltQuoteId
    val ledgerOutcome = remember(status, walletState.transactions) {
        status?.resolvedBy(walletState.transactions)
    }
    LaunchedEffect(ledgerOutcome) {
        if (ledgerOutcome != null) status = ledgerOutcome
    }
    LaunchedEffect(awaitedMeltQuoteId) {
        if (awaitedMeltQuoteId == null) return@LaunchedEffect
        while (true) {
            delay(SEND_SETTLEMENT_RECHECK_MS)
            runCatching {
                walletManager.syncPendingMeltQuotes()
                walletManager.loadTransactions(includeRemoteObservations = false)
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    // Quote preparation uses the same full-screen status layout as submission.
    // Keep operation state separate so cancelling a quote remains safe.
    val quotePending = step == SendStep.Confirm && locked is LockedRail.Melt &&
        meltQuote == null && quoteError == null
    val visibleStatus = status ?: if (quotePending) SendStatus.Sending(SendPaymentDetails(emptyList())) else null

    // Compact while the input face is up so Scan/Ecash/Tap sit near the thumb;
    // amount/confirm/status need the full sheet for the keypad and pay scaffold.
    val prefersCompactSheet = status == null && step == SendStep.Input
    LaunchedEffect(prefersCompactSheet) { onCompactSheetChanged(prefersCompactSheet) }
    // The keyboard leaves the moment the input face does, so its exit runs
    // alongside the sheet's growth instead of after it. The outgoing field
    // would otherwise keep focus until its face is disposed, and the keyboard
    // would only start down once the sheet had already settled.
    LaunchedEffect(prefersCompactSheet) {
        if (!prefersCompactSheet) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    Column(
        modifier = Modifier
            // The compact input sheet grows into the full-height payment sheet
            // when a destination resolves (and by a line when a long payload
            // wraps). The Material sheet re-anchors to a new content height
            // with a snap, so the height change is animated here and the sheet
            // follows it frame by frame instead of jumping. Outermost on
            // purpose: placed inside `fillMaxHeight` it would only animate the
            // content while the sheet still saw the full height at once. The
            // sheet host keeps this flow's insets keyboard-blind, so the only
            // IME-driven size here is the input face's own padding. Timed to
            // the shared-axis face swap it accompanies, so the sheet and the
            // faces settle together: a spring's long tail kept the sheet
            // sinking for ~200 ms after the input face had already landed.
            .animateContentSize(
                animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
            )
            .then(
                if (prefersCompactSheet) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.fillMaxHeight()
                },
            )
            .testTag(UiTestTags.SendSheet),
    ) {
        // The sheet chrome lives above the body swap so it never fades out
        // with a face or with the status terminal: the title stays put, the
        // back chevron fades in on the later steps and out while money moves,
        // and the pinned "To" row expands in once a destination is locked and
        // stays through the quote wait and the payment itself.
        val showsConnectMint = status == null && step == SendStep.Input && walletState.mints.isEmpty()
        if (!showsConnectMint) {
            SheetHeader(
                title = if (creqFromScan) "Pay Cashu Request" else "Send",
                navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack
                    .takeIf { status == null && step != SendStep.Input },
                navigationContentDescription = "Back",
                onNavigationClick = ::goBack,
            )
            val recipient = if (step != SendStep.Input && !creqFromScan) {
                when (val rail = locked) {
                    is LockedRail.Melt -> PaymentRequestDecoder.displayRequest(rail.raw, rail.decoded)
                    is LockedRail.Creq -> PaymentRequestDecoder.displayRequest(rail.raw, rail.decoded)
                    null -> PaymentRequestDecoder.middleTruncated(destination)
                }
            } else {
                ""
            }
            // The row takes its space in the same frame the step changes and
            // only fades its ink: the sheet column animates its height as one
            // motion, and a row that animated its own height alongside kept
            // retargeting that animation, which read as a 150ms hesitation
            // before the sheet got going on the way back.
            val toRowVisible = recipient.isNotBlank() &&
                status !is SendStatus.Sent && status !is SendStatus.Failed
            val toRowAlpha by animateFloatAsState(
                targetValue = if (toRowVisible) 1f else 0f,
                animationSpec = tween(200),
                label = "unified-send-to-row",
            )
            if (toRowVisible) {
                ToRow(
                    destination = recipient,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.comfortable)
                        .graphicsLayer { alpha = toRowAlpha },
                )
            }
        }
        // Status terminal replaces the form body under the chrome above,
        // matching the toolbar-owned iOS PaymentStatusView slot.
        // One content key for every status value keeps a single
        // PaymentStatusScreen mounted across Sending → Sent/Failed, so the
        // spinner morphs into the check/X in place; the form ↔ terminal swap
        // itself fades through instead of hard-cutting.
        AnimatedContent(
            targetState = visibleStatus,
            modifier = if (status == null && step == SendStep.Input) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
            },
            transitionSpec = { fadeThrough() },
            label = "unified-send-terminal",
            contentKey = { it != null },
        ) { current ->
            // Whichever side is leaving keeps no live controls while it fades
            // (the confirm face's mint row and amount, under the status screen).
            if (current != null) {
                Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
                    if (current is SendStatus.Failed && current.recovery != null) {
                        PendingSendRecoveryContent(
                            current.recovery, walletManager, settingsManager, priceService,
                            // Stopped before sending: back to the entered payment.
                            // After a real attempt, closing keeps it from being paid twice.
                            onDone = { if (current.recovery.preventedNewSend) status = null else onClose() },
                            modifier = Modifier.weight(1f), onWorkingChanged = { recoveringSend = it },
                        )
                    } else SendStatusTerminal(
                        status = current,
                        formatter = formatter,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        onClose = onClose,
                        onRetry = {
                            val needsFreshQuote = (status as? SendStatus.Failed)
                                ?.message?.retryNeedsFreshQuote == true
                            status = null
                            if (needsFreshQuote && locked is LockedRail.Melt) requoteMelt()
                        },
                        onViewHistory = onViewHistory,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else if (step == SendStep.Input && walletState.mints.isEmpty()) {
                // Same surface the wallet-home "Add mint" CTA opens. It draws its
                // own header so it can swap the title and reveal a back chevron
                // when its URL / discovery steps are pushed — don't add one here.
                // Adding a mint drops this face and the Send input takes over, so
                // there is nothing to do on success.
                ConnectMintSheetContent(
                    walletManager = walletManager,
                    settingsManager = settingsManager,
                    mintDiscoveryManager = mintDiscoveryManager,
                    context = ConnectMintContext.Send,
                    allowCleartextLocalTestMints = allowCleartextLocalTestMints,
                    onMintAdded = {},
                )
            } else {
                Column(
                    modifier = if (step == SendStep.Input) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier.fillMaxSize()
                    }.then(inertWhileLeaving()),
                ) {
                    // The header and the pinned "To" row sit above this swap
                    // (see the chrome at the top of the sheet), so the
                    // recipient is the step swap's fixed anchor — it never
                    // slides with the faces (iOS parity).
                    TwoFaceScreen(
                        targetState = step,
                        modifier = if (step == SendStep.Input) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier.weight(1f).fillMaxWidth()
                        },
                        forward = { initial, target -> target.ordinal >= initial.ordinal },
                        label = "unified-send-step",
                    ) { current ->
                        when (current) {
                            SendStep.Input -> InputFace(
                                hasBalance = walletState.hasAnyBalance,
                                destination = destination,
                                onDestinationChange = {
                                    destination = it
                                    inputHint = null
                                },
                                onPaste = {
                                    val clip = clipboard.getText()?.text?.trim().orEmpty()
                                    if (clip.isNotEmpty()) {
                                        destination = clip
                                        advance(clip)
                                        suppressedValue = clip
                                    }
                                },
                                onClear = {
                                    destination = ""
                                    inputHint = null
                                },
                                clipboardHasText = clipboard.hasText(),
                                inputHint = inputHint,
                                hasNfc = hasNfc,
                                hasBle = hasBle,
                                onScan = onScan,
                                onSendEcash = onSendEcash,
                                onContactless = onContactless,
                                onBitchat = onBitchat,
                                onReceive = onReceive,
                                customMethods = {
                                    walletState.mints.forEach { mint ->
                                        mint.meltMethodSettings.orEmpty().filter { it.method.isCustom }.forEach { method ->
                                            MethodActionRow(icon = Icons.Outlined.Payments, title = method.displayName,
                                                subtitle = "${mint.name} · ${method.unit.uppercase()}",
                                                accessibilityLabel = "${method.displayName}. ${mint.name}. ${method.unit}",
                                                onClick = { customDestination = mint to method })
                                        }
                                    }
                                },
                            )

                            SendStep.Amount -> AnimatedContent(
                                targetState = amountlessBlock,
                                transitionSpec = { statusSwap() },
                                label = "unified-send-amountless-block",
                                // Only blocked ↔ keypad swaps; the block's own
                                // details update in place.
                                contentKey = { it != null },
                            ) { block ->
                                // Whichever side is leaving keeps no live controls while
                                // it fades: the keypad under the block, or the block's
                                // Transfer under the keypad.
                                Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                                    if (block != null) {
                                        AmountlessBlockedFace(
                                            presentation = block.presentation(
                                                zero = formatter.formatWalletSats(0L, settings.useBitcoinSymbol),
                                            ),
                                            onTransfer = amountlessTransfer,
                                        )
                                    } else {
                                        AmountFace(
                                            amount = amount,
                                            onAmountChange = {
                                                cancelMax()
                                                cachedMaxMeltQuote = null
                                                amount = it
                                            },
                                            mint = activeMint,
                                            balanceText = activeMint?.let {
                                                formatter.formatWalletSats(it.balance, settings.useBitcoinSymbol)
                                            },
                                            // One mint means nothing to choose between, so the row
                                            // drops its chevron and stops opening a picker.
                                            onPickMint = { mintPickerOpen = true }
                                                .takeIf { paymentMintChoices.size > 1 },
                                            // Lightning and on-chain payments also spend the mint's
                                            // fee reserve, so Max asks the mint what fits instead of
                                            // filling the gross balance the confirm step would then
                                            // reject. Cashu requests pay ecash: gross (iOS parity).
                                            onUseMax = onUseMax@{
                                                val mint = activeMint?.takeIf { it.balance > 0 } ?: return@onUseMax
                                                cancelMax()
                                                cachedMaxMeltQuote = null
                                                val generation = maxGeneration
                                                val rail = locked as? LockedRail.Melt
                                                if (rail == null) {
                                                    amount = UnifiedSendAmountEntry.maxRawForBalance(mint.balance, entryContext)
                                                    return@onUseMax
                                                }
                                                val entryBeforeMax = amount
                                                // State reads, not the composition's captured values:
                                                // the coroutine must see a later edit or mint switch.
                                                val selectionBeforeMax = selectedMintUrl
                                                findingMax = true
                                                maxJob = scope.launch {
                                                    try {
                                                        val payable = largestPayableMeltAmount(mint.balance) { candidate ->
                                                            walletManager.createMeltQuote(
                                                                request = rail.raw,
                                                                amountSats = candidate,
                                                                preferredMintURL = mint.url,
                                                            )
                                                        }
                                                        // Typing or switching mints meanwhile wins over a late result.
                                                        if (generation == maxGeneration && step == SendStep.Amount && amount == entryBeforeMax &&
                                                            selectedMintUrl == selectionBeforeMax
                                                        ) {
                                                            if (payable != null) {
                                                                amount = UnifiedSendAmountEntry.maxRawForBalance(payable.amount, entryContext)
                                                                cachedMaxMeltQuote = CachedMaxMeltQuote(
                                                                    request = rail.raw,
                                                                    amount = payable.amount,
                                                                    mintUrl = mint.url,
                                                                    quote = payable.quote,
                                                                )
                                                                if (payable.amount < mint.balance) {
                                                                    maxFeedback = "Amount adjusted for the network fee."
                                                                }
                                                            } else {
                                                                maxNotice = "This mint's balance can't cover the network fee for this payment." +
                                                                    if (paymentMintChoices.size > 1) " Choose another mint." else ""
                                                            }
                                                        }
                                                    } catch (cancellation: CancellationException) {
                                                        throw cancellation
                                                    } catch (failure: Throwable) {
                                                        if (generation == maxGeneration && step == SendStep.Amount &&
                                                            amount == entryBeforeMax && selectedMintUrl == selectionBeforeMax
                                                        ) maxNotice = failure.userFacingWalletMessage
                                                    } finally {
                                                        if (generation == maxGeneration) findingMax = false
                                                    }
                                                }
                                            },
                                            isFindingMax = findingMax,
                                            notice = maxNotice,
                                            maxFeedback = maxFeedback,
                                            amountSats = enteredAmount,
                                            entryPrimary = entryContext.primary,
                                            onFlipEntryPrimary = {
                                                cancelMax()
                                                settingsManager.setAmountDisplayPrimary(it.rawValue)
                                            },
                                            btcPrice = entryFiatPrice,
                                            fiatCurrencyCode = priceState.currencyCode,
                                            useBitcoinSymbol = settings.useBitcoinSymbol,
                                            formatter = formatter,
                                            cashuRequestFeePresentation = (locked as? LockedRail.Creq)?.let {
                                                displayedCashuRequestFeeEstimate.amountEntryPresentation(
                                                    usesNetworkRoute = cashuRoute is CashuPaymentRequestRoute.AcquireThenPay ||
                                                        cashuRoute is CashuPaymentRequestRoute.PayBolt11Fallback,
                                                ) { fee ->
                                                    formatter.formatWalletSats(fee, settings.useBitcoinSymbol)
                                                }
                                            },
                                            onContinue = onContinue@{
                                                if (findingMax) return@onContinue
                                                cancelMax()
                                                val rail = locked as? LockedRail.Melt
                                                val reusableQuote = rail?.takeIf { it.knownAmount == null }?.let {
                                                    cachedMaxMeltQuote?.takeIf { cached ->
                                                        cached.matches(
                                                            request = rail.raw,
                                                            amount = enteredAmount,
                                                            mintUrl = activeMintUrl,
                                                        )
                                                    }?.quote
                                                }
                                                if (reusableQuote != null) {
                                                    meltQuote = reusableQuote
                                                    quoteError = null
                                                    quoteErrorInsufficient = false
                                                } else {
                                                    cachedMaxMeltQuote = null
                                                    meltQuote = null
                                                }
                                                cameFromAmount = true
                                                step = SendStep.Confirm
                                            },
                                        )
                                    }
                                }
                            }

                            SendStep.Confirm -> ConfirmFace(
                                rail = locked,
                                cashuRoute = cashuRoute,
                                amountSats = confirmAmount,
                                mint = activeMint,
                                onPickMint = { mintPickerOpen = true },
                                // One mint means nothing to choose between, so the row
                                // drops its chevron and stops opening a picker.
                                canPickMint = paymentMintChoices.size > 1 &&
                                    (cashuRoute as? CashuPaymentRequestRoute.AcquireThenPay)
                                        ?.addsNewMint != true,
                                quote = meltQuote,
                                cashuRequestFeeEstimate = displayedCashuRequestFeeEstimate,
                                quoteError = quoteError,
                                quoteErrorInsufficient = quoteErrorInsufficient,
                                onRetryQuote = ::requoteMelt,
                                // goBack's Confirm→Amount branch is exactly the
                                // "change amount" reset; fixed-amount rails
                                // have no amount step to return to.
                                onChangeAmount = { goBack() }.takeIf { cameFromAmount },
                                confirmError = confirmError,
                                mintBalance = activeMint?.balance ?: 0L,
                                formatter = formatter,
                                useBitcoinSymbol = settings.useBitcoinSymbol,
                                preferredPrimary = settings.amountDisplayPrimary,
                                showFiat = settings.showFiatBalance,
                                btcPrice = priceState.btcPrice,
                                currencyCode = priceState.currencyCode,
                                onPay = { pay() },
                                heldMints = walletState.mints,
                            )
                        }
                    }
                }
            }
        }
    }

    if (mintPickerOpen) {
        MintPickerSheet(
            mints = paymentMintChoices,
            activeMintUrl = activeMintUrl,
            unavailableReason = meltUnavailableReasonFor,
            onSelect = { mint ->
                cancelMax()
                cachedMaxMeltQuote = null
                mint?.let { selectedMintUrl = it.url }
            },
            onDismiss = { mintPickerOpen = false },
        )
    }

    if (cashuTargetPickerOpen) {
        MintPickerSheet(
            mints = cashuTargetMintPreviews,
            activeMintUrl = selectedCashuTargetMintUrl,
            title = "Add a mint to pay",
            mintSubtitle = { "Not in your wallet yet" },
            // Choosing here pays, so it waits for the sheet to go.
            actsAfterClose = true,
            onSelect = { mint ->
                if (mint != null) {
                    selectedCashuTargetMintUrl = mint.url
                    pay(mint.url)
                }
            },
            onDismiss = { cashuTargetPickerOpen = false },
        )
    }

    topUpContext?.let { context ->
        TopUpQuoteSheet(
            context = context,
            walletManager = walletManager,
            formatter = formatter,
            useBitcoinSymbol = settings.useBitcoinSymbol,
            // The receipt takes the Send body as soon as the request is paid,
            // so the top-up sheet slides down onto it.
            onComplete = {
                if (status !is SendStatus.Sent) status = SendStatus.Sent(context.details, null)
            },
            onDismiss = { topUpContext = null },
        )
    }
}

/**
 * One [PaymentStatusScreen] for every send status: staying mounted across
 * Sending → Sent/Failed lets the spinner morph into the check/X in place and
 * the title crossfade (iOS PaymentStatusView), instead of remounting a fresh
 * terminal per outcome.
 */
@Composable
private fun SendStatusTerminal(
    status: SendStatus,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onViewHistory: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // An async-accepted (NUT-05) melt — typical for on-chain — isn't settled
    // yet: the mint took the payment and pays out in the background, so say
    // "processing", not "sent" (iOS parity).
    val settlementPending = (status as? SendStatus.Sent)
        ?.result?.settlement == MeltSettlement.Pending
    // A terminal outcome (already paid) can't be retried — offer Done;
    // anything else returns to the confirm step.
    val failure = (status as? SendStatus.Failed)?.message
    // The mint hasn't confirmed the payment: nothing to retry, and History is
    // where it resolves.
    val awaitingMint = failure?.awaitsMintConfirmation == true
    val viewHistory = onViewHistory?.takeIf { awaitingMint }
    val successAmount = if (status is SendStatus.Sent && !settlementPending) {
        status.details.rows.firstOrNull { it.key == SendPaymentDetailKey.Amount }
            ?.takeIf { it.value is SendPaymentDetailValue.Sats || it.value is SendPaymentDetailValue.Text }
            ?.let { formatPaymentDetail(it, formatter, useBitcoinSymbol) }
    } else null
    PaymentStatusScreen(
        modifier = modifier,
        successAmount = successAmount,
        phase = when (status) {
            is SendStatus.Sending -> PaymentStatusPhase.Processing
            is SendStatus.Sent -> PaymentStatusPhase.Success
            is SendStatus.Failed -> PaymentStatusPhase.Failure
        },
        title = when (status) {
            is SendStatus.Sending -> "Processing…"
            is SendStatus.Sent -> if (settlementPending) "Payment processing" else "Payment sent"
            is SendStatus.Failed -> status.message.title ?: "Payment failed"
        },
        detail = when {
            failure != null -> failure.text
            settlementPending ->
                "This payment isn't settled yet. The wallet keeps checking " +
                    "with the mint, and your balance will update automatically."
            else -> null
        },
        settlementPending = settlementPending,
        awaitingMint = awaitingMint,
        doneLabel = when {
            viewHistory != null -> "View in history"
            failure != null && !failure.isTerminal -> "Try Again"
            else -> "Done"
        },
        onDone = when (status) {
            is SendStatus.Sending -> null
            is SendStatus.Sent -> onClose
            is SendStatus.Failed -> viewHistory ?: {
                if (status.message.isTerminal) onClose() else onRetry()
            }
        },
        rows = { SendPaymentDetailRows(status.details, formatter, useBitcoinSymbol, showAmount = successAmount == null) },
        // A payment the mint refunded can be tried again on a fresh quote or
        // left alone, so it offers both: Try Again above, Done under it.
        failureAlternativeLabel = "Done",
        onFailureAlternative = onClose.takeIf { failure?.retryNeedsFreshQuote == true },
    )
}

@Composable
internal fun SendPaymentDetailRows(
    details: SendPaymentDetails,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    showAmount: Boolean = true,
) {
    details.rows.filter { showAmount || it.key != SendPaymentDetailKey.Amount }.forEach { row ->
        key(row.key) {
            if (row.key in SendPaymentFeeKeys) {
                // A fee of zero has no row. A reserve that settles at zero
                // closes its row, keeping the last fee it showed meanwhile.
                val charged = !row.isZeroFee
                val shown = rememberLastNonNull(row.takeIf { charged })
                QuietReveal(visible = charged) {
                    shown?.let { SendPaymentDetailInspectorRow(it, formatter, useBitcoinSymbol) }
                }
            } else {
                SendPaymentDetailInspectorRow(row, formatter, useBitcoinSymbol)
            }
        }
    }
}

@Composable
private fun SendPaymentDetailInspectorRow(
    row: SendPaymentDetailRow,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
) {
    val loading = row.value == SendPaymentDetailValue.Pending
    InspectorRow(
        label = row.label,
        value = formatPaymentDetail(row, formatter, useBitcoinSymbol),
        modifier = if (loading) {
            Modifier.semantics { stateDescription = "Loading" }
        } else {
            Modifier
        },
        valueMonospaced = row.valueMonospaced,
        loading = loading,
    )
}

private fun formatPaymentDetail(
    row: SendPaymentDetailRow,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
): String = when (val detailValue = row.value) {
    SendPaymentDetailValue.Pending -> ""
    SendPaymentDetailValue.Unavailable -> "Unavailable"
    is SendPaymentDetailValue.Text -> detailValue.text
    is SendPaymentDetailValue.Sats -> {
        val formatted = formatter.formatWalletSats(detailValue.amount, useBitcoinSymbol)
        when {
            detailValue.excludesMintFees -> "$formatted + mint fees"
            detailValue.isUpperBound -> "Up to $formatted"
            else -> formatted
        }
    }
}

/** The room between the empty wallet's line and its Receive button, as on iOS. */
private val EmptyReceiveGap = 32.dp

@Composable
private fun InputFace(
    hasBalance: Boolean,
    destination: String,
    onDestinationChange: (String) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    clipboardHasText: Boolean,
    inputHint: String?,
    hasNfc: Boolean,
    hasBle: Boolean,
    onScan: () -> Unit,
    onSendEcash: () -> Unit,
    onContactless: () -> Unit,
    onBitchat: () -> Unit,
    onReceive: () -> Unit,
    customMethods: @Composable () -> Unit,
) {
    // The no-mints case never reaches here — UnifiedSendScreen swaps the whole
    // body (header included) for the connect-a-mint surface.
    when {
        !hasBalance -> {
            // An empty wallet, in the shape of Home's "No Activity Yet", as iOS
            // draws it: the ecash note from the Ecash rows (what is missing), a
            // title and one line, then Receive. Receive only moves to another
            // sheet, so it is the quiet filled button, never the solid main
            // one. Compact (no fillMaxHeight) so the sheet hugs it.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = CashuTheme.spacing.section)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EmptyState(
                    icon = Icons.Outlined.Payments,
                    title = "Nothing to Send Yet",
                    supporting = "Receive some ecash before you can send.",
                    fillHeight = false,
                    size = EmptyStateSize.Section,
                    modifier = Modifier.padding(top = CashuTheme.spacing.section),
                )
                SecondaryButton(
                    text = "Receive",
                    onClick = onReceive,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.loose)
                        .padding(top = EmptyReceiveGap),
                )
            }
            return
        }
    }
    // Wrap-content — no fillMaxSize / weight spacer — so the sheet settles just
    // below Scan · Ecash · Tap instead of stretching full-screen.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(bottom = 52.dp)
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CashuTextField(
            value = destination,
            onValueChange = onDestinationChange,
            // Outermost size animation on the field itself: the method rows
            // below slide as a long destination wraps instead of hopping a
            // line while only the sheet's edge eases (see ReceiveEcashScreen).
            modifier = Modifier
                .animateContentSize(
                    animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
                )
                // No padding of its own, as on Receive: iOS leaves 12pt under the
                // title and 24pt to the rows.
                .fillMaxWidth()
                .testTag(UiTestTags.SendDestination),
            placeholder = "Address, invoice, or Cashu Request",
            singleLine = false,
            maxLines = 4,
            // Everything this field takes is plain ASCII on one logical line:
            // the keyboard opens on Latin letters and corrects nothing, and its
            // enter key closes it instead of adding a stray line break.
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            // Deliberate divergence from the iOS ClipboardPaymentChip: Android
            // surfaces paste as an M3 trailing affordance. The Paste ↔ Clear
            // swap cross-fades (no hard cut) as input state changes.
            trailingIcon = if (destination.isNotBlank() || clipboardHasText) {
                {
                    AnimatedContent(
                        targetState = destination.isNotBlank(),
                        transitionSpec = {
                            quietFade()
                        },
                        label = "input-trailing",
                    ) { hasInput ->
                        // Paste and Clear take each other's spot, so each one
                        // settles first: a double tap on Paste must not clear.
                        if (hasInput) {
                            IconButton(onClick = onClear, modifier = Modifier.settlesBeforePresses()) {
                                Icon(Icons.Outlined.Cancel, contentDescription = "Clear")
                            }
                        } else {
                            GhostButton(
                                context = TextButtonContext.Compact,
                                text = "Paste",
                                onClick = onPaste,
                                modifier = Modifier.settlesBeforePresses(),
                            )
                        }
                    }
                }
            } else null,
        )
        InlineNoticeHost(
            text = inputHint,
            severity = NoticeSeverity.Caution,
            contentModifier = Modifier.padding(top = CashuTheme.spacing.default),
        )
        Spacer(Modifier.height(CashuTheme.spacing.section))
        Column(verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default)) {
            customMethods()
            MethodActionRow(
                icon = Icons.Outlined.QrCodeScanner,
                title = "Scan",
                subtitle = "Scan an invoice, address, or request",
                accessibilityLabel = "Scan. Scan QR code",
                onClick = onScan,
            )
            MethodActionRow(
                icon = Icons.Outlined.Payments,
                title = "Ecash",
                subtitle = "Create ecash to share",
                accessibilityLabel = "Ecash. Create ecash",
                onClick = onSendEcash,
            )
            MethodActionRow(
                icon = NearbyIcon,
                title = BitchatCopy.MethodTitle,
                subtitle = BitchatCopy.MethodSubtitle,
                accessibilityLabel = BitchatCopy.MethodAccessibility,
                onClick = onBitchat,
                enabled = hasBle,
                status = if (hasBle) null else BitchatCopy.MethodUnavailable,
                modifier = Modifier.testTag("sendMethodBitchat"),
            )
            MethodActionRow(
                icon = Icons.Outlined.Contactless,
                title = "Tap",
                subtitle = "Pay contactlessly with NFC",
                accessibilityLabel = "Tap. Contactless, tap to pay nearby",
                onClick = onContactless,
                enabled = hasNfc,
                status = if (hasNfc) null else "Unavailable",
            )
        }
    }
}

@Composable
private fun ConfirmFace(
    rail: LockedRail?,
    cashuRoute: CashuPaymentRequestRoute?,
    amountSats: Long,
    mint: MintInfo?,
    onPickMint: () -> Unit,
    canPickMint: Boolean,
    quote: MeltQuoteInfo?,
    cashuRequestFeeEstimate: CashuRequestFeeEstimate,
    quoteError: String?,
    // The quote failure was the mint refusing for balance — gets a real
    // recovery CTA, never a futile Retry Quote.
    quoteErrorInsufficient: Boolean,
    onRetryQuote: () -> Unit,
    // Returns to the amount keypad; null when the invoice fixes the amount
    // (no amount step behind this confirm).
    onChangeAmount: (() -> Unit)?,
    confirmError: String?,
    mintBalance: Long,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    onPay: () -> Unit,
    heldMints: List<MintInfo> = emptyList(),
) {
    val isMelt = rail is LockedRail.Melt
    // Sat requests read like every other amount (the wallet's formatter and
    // bitcoin-symbol setting); only another unit keeps the request's own label.
    val cashuAmountLabel = (rail as? LockedRail.Creq)?.decoded?.summary
        ?.takeUnless { it.isSatUnit }
        ?.let(PaymentRequestDecoder::amountLabel)
    val amountUnit = (rail as? LockedRail.Creq)?.decoded?.summary?.unit ?: "sat"
    val creqDescription = (rail as? LockedRail.Creq)?.decoded?.summary?.description
    val total = quote?.totalAmount ?: amountSats
    val insufficient = isMelt && quote != null && total > mintBalance
    val canPayCashuRequest = isCashuRequestPayEnabled(cashuRoute)
    val unsupportedCashuRequestUnit =
        stringResource(R.string.send_cashu_request_unsupported_unit)
    val lightningFallback =
        stringResource(R.string.send_cashu_request_lightning_fallback)
    val quoteLoading = isMelt && quote == null && quoteError == null
    val quoteFailed = isMelt && quote == null && quoteError != null
    // Both shortfall shapes — the mint refusing the quote for balance, and a
    // landed quote the balance can't cover — share one recovery CTA (iOS
    // parity): re-fetching the same quote can never fix either.
    val shortfall = insufficient || (quoteFailed && quoteErrorInsufficient)
    // Status-terminal skeleton (PaymentStatusScreen parity): fixed top
    // fraction, a hero band that swaps amount / spinner / caution face in
    // place, details beneath, CTA pinned at the bottom. The From selector
    // floats over the anchored column (iOS topAccessory) so its presence
    // never shifts the hero; the pinned "To" row sits above this whole face.
    PayReviewScaffold(
        hero = {
            when {
                // One centered spinner — the same wait animation, size, and
                // position the status terminal uses. No skeleton rows.
                quoteLoading -> SpinnerRing(
                    size = ConfirmGlyphSize,
                    color = MaterialTheme.colorScheme.primary,
                )
                // Preflight failure wears the status faces' anatomy: glyph +
                // centered message where the amount sits, never a corner notice.
                quoteFailed -> ConfirmCautionFace(
                    message = quoteError.orEmpty(),
                    detail = if (quoteErrorInsufficient && mint != null) {
                        "You have ${formatter.formatWalletSats(mintBalance, useBitcoinSymbol)} in ${mint.name}."
                    } else {
                        null
                    },
                )
                // A quote that exceeds the mint's balance is the same user
                // situation as a refused quote — the same face, not a banner
                // (iOS renders the identical treatment).
                insufficient -> ConfirmCautionFace(
                    message = "Not enough balance.",
                    detail = "This mint holds ${formatter.formatWalletSats(mintBalance, useBitcoinSymbol)}; " +
                        "the payment reserves up to ${formatter.formatWalletSats(total, useBitcoinSymbol)}.",
                )
                else -> PaymentConfirmationAmount(
                    amount = amountSats,
                    unit = amountUnit,
                    preferredPrimary = preferredPrimary,
                    showFiat = showFiat,
                    btcPrice = btcPrice,
                    currencyCode = currencyCode,
                    useBitcoinSymbol = useBitcoinSymbol,
                    formatter = formatter,
                )
            }
            if (!quoteLoading && mint != null) {
                Spacer(Modifier.height(CashuTheme.spacing.snug))
                AmountEntryMintSelector(
                    direction = MintSelectorDirection.Source,
                    mint = mint,
                    onPickMint = onPickMint.takeIf { canPickMint },
                )
            }
        },
        details = {
            if (!quoteLoading && !quoteFailed && !insufficient) {
                DetailRowGroup(modifier = Modifier.padding(top = CashuTheme.spacing.snug)) {
                    if (isMelt) {
                        // No To row here: the pinned To row above already shows the
                        // address, and a second copy only made the review longer.
                        quote?.let {
                            val summary = MeltPaymentSummary(it)
                            InspectorRow(
                                label = "Network fee",
                                value = "Up to ${formatter.formatWalletSats(it.feeReserve, useBitcoinSymbol)}",
                                valueMonospaced = true,
                            )
                            InspectorRow(
                                label = summary.totalLabel,
                                value = summary.total?.let { total ->
                                    "${formatter.formatWalletSats(total, useBitcoinSymbol)} + mint fees"
                                } ?: "Unavailable",
                                valueMonospaced = true,
                            )
                        }
                    } else {
                        InspectorRow(
                            label = "Amount",
                            value = cashuAmountLabel
                                ?: formatter.formatWalletSats(amountSats, useBitcoinSymbol),
                            valueMonospaced = true,
                        )
                        if (mint != null) {
                            InspectorRow(
                                label = "Mint",
                                value = mint.name,
                            )
                        }
                        if (!creqDescription.isNullOrBlank()) {
                            InspectorRow(label = "Memo", value = creqDescription)
                        }
                        val feePresentation = cashuRequestFeeEstimate.reviewPresentation(
                            usesNetworkRoute = cashuRoute is CashuPaymentRequestRoute.AcquireThenPay ||
                                cashuRoute is CashuPaymentRequestRoute.PayBolt11Fallback,
                        ) { fee ->
                            formatter.formatWalletSats(fee, useBitcoinSymbol)
                        }
                        // The skeleton while the estimate loads; a fee known to
                        // be zero closes the row, keeping its last words as it goes.
                        val shownFee = rememberLastNonNull(feePresentation)
                        QuietReveal(visible = feePresentation != null) {
                            shownFee?.let { fee ->
                                InspectorRow(
                                    label = "Fee",
                                    value = fee.value,
                                    valueMonospaced = fee.valueMonospaced,
                                    loading = fee.loading,
                                    modifier = if (fee.loading) {
                                        Modifier.semantics { stateDescription = "Loading" }
                                    } else {
                                        Modifier
                                    },
                                )
                            }
                        }
                        when (val route = cashuRoute) {
                            is CashuPaymentRequestRoute.PayWithEcash -> {
                                InspectorRow(label = "Route", value = "Pay from ${route.mint.name}")
                            }
                            is CashuPaymentRequestRoute.PayBolt11Fallback -> {
                                InspectorRow(label = "Route", value = "Use Lightning fallback")
                            }
                            is CashuPaymentRequestRoute.AcquireThenPay -> {
                                InspectorRow(
                                    label = "Route",
                                    value = if (route.addsNewMint) "Add requested mint" else "Fund target mint",
                                )
                            }
                            CashuPaymentRequestRoute.MissingAmount,
                            is CashuPaymentRequestRoute.UnsupportedUnit,
                            null -> Unit
                        }
                    }
                }
                // The route's note and a failed payment follow the rows, in their
                // column (iOS `DetailNotes`).
                val routeNote = when (cashuRoute) {
                    is CashuPaymentRequestRoute.UnsupportedUnit -> DetailNote(
                        text = unsupportedCashuRequestUnit,
                        severity = NoticeSeverity.Caution,
                    )
                    CashuPaymentRequestRoute.MissingAmount -> DetailNote(
                        text = "This Cashu Request does not include an amount. Enter an amount before paying.",
                        severity = NoticeSeverity.Caution,
                    )
                    is CashuPaymentRequestRoute.AcquireThenPay -> {
                        val noMintCanFund = cashuRoute.targetMintUrl == null && cashuRoute.mintUrls.isEmpty()
                        DetailNote(
                            text = when {
                                noMintCanFund ->
                                    "This request does not name a mint and no wallet mint can fund it."
                                cashuRoute.addsNewMint ->
                                    "The requested mint will be added and funded before payment."
                                else ->
                                    "The target mint will be funded before payment."
                            },
                            severity = if (noMintCanFund) NoticeSeverity.Caution else NoticeSeverity.Info,
                        )
                    }
                    is CashuPaymentRequestRoute.PayBolt11Fallback -> DetailNote(
                        text = lightningFallback,
                        severity = NoticeSeverity.Info,
                    )
                    is CashuPaymentRequestRoute.PayWithEcash,
                    null -> null
                }
                DetailNotes(
                    notes = listOfNotNull(
                        routeNote,
                        confirmError?.let { DetailNote(text = it, severity = NoticeSeverity.Error) },
                    ),
                )
                if (cashuRoute is CashuPaymentRequestRoute.AcquireThenPay && !cashuRoute.addsNewMint && canPickMint) {
                    GhostButton(context = TextButtonContext.Compact, text = "Choose another mint", onClick = onPickMint)
                }
            }
        },
        footer = {
            // CTA slot. During the quote fetch the footprint is reserved invisibly
            // (status-terminal parity) — the hero spinner owns the wait, so no
            // second spinner in the button.
            // Every button here arrives where Continue (or the button before it)
            // was just tapped, so each one settles before it takes a press.
            when {
                quoteLoading -> PrimaryButton(
                    text = " ",
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .graphicsLayer { alpha = 0f }
                        .clearAndSetSemantics {},
                )
                // A balance shortfall gets the recovery that actually works:
                // re-enter an amount that leaves room for the fee, or — when the
                // invoice fixes the amount — a mint that can cover it (picking
                // re-fetches the quote). Neither state offers a futile retry.
                // A recovery is a second choice, not the payment, so it is the
                // quiet filled button, as on Transfer's review and iOS.
                shortfall && onChangeAmount != null -> SecondaryButton(
                    text = "Change Amount",
                    onClick = onChangeAmount,
                    modifier = Modifier.settlesBeforePresses(),
                )
                shortfall && canPickMint -> SecondaryButton(
                    text = "Choose Another Mint",
                    onClick = onPickMint,
                    modifier = Modifier.settlesBeforePresses(),
                )
                // Retry only where it can work (network, mint down).
                quoteFailed && !quoteErrorInsufficient -> SecondaryButton(
                    text = "Retry Quote",
                    onClick = onRetryQuote,
                    modifier = Modifier.settlesBeforePresses(),
                )
                !isMelt -> SecondaryButton(
                    text = cashuRequestPayButtonText(
                        route = cashuRoute,
                        fallback = "Pay ${cashuAmountLabel ?: formatter.formatWalletSats(amountSats, useBitcoinSymbol)}",
                        heldMints = heldMints,
                    ),
                    onClick = onPay,
                    modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit).settlesBeforePresses(),
                    enabled = canPayCashuRequest && quoteError == null,
                )
                else -> PrimaryButton(
                    text = cashuRequestPayButtonText(
                        route = cashuRoute,
                        fallback = "Pay ${cashuAmountLabel ?: formatter.formatWalletSats(amountSats, useBitcoinSymbol)}",
                        heldMints = heldMints,
                    ),
                    onClick = onPay,
                    modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit).settlesBeforePresses(),
                    enabled = quote != null && !insufficient && quoteError == null,
                )
            }
        },
    )
}

/**
 * An amountless invoice nothing held can pay (iOS `amountlessBlockedStep`):
 * the confirm face's caution anatomy in the amount step's place, so no keypad
 * offers an amount that can't be paid. Its one action, when a held mint can
 * fund one that pays these, opens Transfer.
 */
@Composable
private fun AmountlessBlockedFace(
    presentation: AmountlessMeltBlockPresentation,
    onTransfer: (() -> Unit)?,
) {
    PayReviewScaffold(
        hero = {
            ConfirmCautionFace(message = presentation.headline, detail = presentation.detail)
        },
        footer = {
            val actionTitle = presentation.actionTitle
            if (actionTitle != null && onTransfer != null) {
                // The confirm face's shortfall recovery button.
                SecondaryButton(text = actionTitle, onClick = onTransfer)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopUpQuoteSheet(
    context: CashuRequestTopUpContext,
    walletManager: WalletManager,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    onComplete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var liveQuote by remember(context.quote.id) { mutableStateOf(context.quote) }
    var phase by remember(context.quote.id) {
        mutableStateOf(CashuRequestTopUpPhase.AwaitingPayment)
    }
    var errorMessage by remember(context.quote.id) { mutableStateOf<String?>(null) }
    var errorSeverity by remember(context.quote.id) { mutableStateOf(NoticeSeverity.Error) }
    var retryGeneration by remember(context.quote.id) { mutableStateOf(0) }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        // Only a close is refused while paying; the sheet may always come back up.
        confirmValueChange = { it != SheetValue.Hidden || phase != CashuRequestTopUpPhase.PayingRequest },
    )
    val dismiss = rememberSheetDismissAction(sheetState)
    // The mint can report the top-up paid while a close is already sliding the
    // sheet away; the request payment then starts and the close is refused at
    // its end, which left the sheet hidden over Send, taking every tap.
    KeepSheetUpWhileLocked(sheetState, locked = phase == CashuRequestTopUpPhase.PayingRequest)

    LaunchedEffect(context.quote.id, retryGeneration) {
        phase = CashuRequestTopUpPhase.AwaitingPayment
        errorMessage = null
        val delaysMs = listOf(3_000L, 3_000L, 4_000L, 5_000L, 5_000L, 6_000L, 8_000L)
        var delayIndex = 0
        while (liveQuote.state != MintQuoteState.Paid && liveQuote.state != MintQuoteState.Issued) {
            delay(delaysMs.getOrElse(delayIndex) { 10_000L })
            delayIndex += 1
            liveQuote = try {
                walletManager.pollMintQuote(context.quote.id)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                continue
            }
            if (liveQuote.state == MintQuoteState.Failed || liveQuote.isExpired) {
                errorMessage = "This top-up quote is no longer payable. Close it and try again."
                phase = CashuRequestTopUpPhase.Failed
                return@LaunchedEffect
            }
        }

        phase = CashuRequestTopUpPhase.PayingRequest
        try {
            walletManager.finishCashuRequestTopUpAndPay(
                encoded = context.encodedRequest,
                amountSats = context.requestedAmountSats,
                targetMintUrl = context.targetMintUrl,
                quoteId = context.quote.id,
            )
            phase = CashuRequestTopUpPhase.Done
            // No beat on a greyed "Sent": the receipt goes up behind the sheet
            // and the sheet slides down onto it, then leaves composition.
            onComplete()
            dismiss(onDismiss)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (settling: CashuRequestMintSettling) {
            errorMessage = settling.message
            errorSeverity = NoticeSeverity.Caution
            phase = CashuRequestTopUpPhase.Failed
        } catch (failure: Throwable) {
            errorMessage = failure.userFacingWalletMessage
            errorSeverity = NoticeSeverity.Error
            phase = CashuRequestTopUpPhase.Failed
        }
    }

    val payingRequest = phase == CashuRequestTopUpPhase.PayingRequest
    CashuModalBottomSheet(
        onDismissRequest = {
            when (phase) {
                // The request is already paid: a close while the sheet is on
                // its way down still leaves the receipt in place, never the
                // confirm face (Send back on a live Pay).
                CashuRequestTopUpPhase.Done -> {
                    onComplete()
                    onDismiss()
                }
                CashuRequestTopUpPhase.PayingRequest -> Unit
                else -> onDismiss()
            }
        },
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing && !payingRequest,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !payingRequest,
            shouldDismissOnClickOutside = !payingRequest,
        ),
    ) {
        BackHandler(enabled = payingRequest) {}
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            Text(
                text = "Top up mint",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            liveQuote.amount?.let { amount ->
                AmountText(
                    text = formatter.formatWalletSats(amount, useBitcoinSymbol),
                    style = MaterialTheme.typography.headlineSmall.withMonoDigits(),
                )
            }
            QrCard(
                content = liveQuote.request,
                shareSubject = "Top-up request",
                staticOnly = true,
                confirmationMessage = "Copied payment request",
            )
            Text(
                text = "Pay this invoice to fund the mint and complete the Cashu Request.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (phase != CashuRequestTopUpPhase.AwaitingPayment) {
                Text(
                    text = when (phase) {
                        CashuRequestTopUpPhase.AwaitingPayment -> ""
                        CashuRequestTopUpPhase.PayingRequest -> "Payment received — paying request…"
                        CashuRequestTopUpPhase.Failed -> "Cashu Request payment is not complete."
                        CashuRequestTopUpPhase.Done -> "Payment sent"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            errorMessage?.let {
                InlineNotice(text = it, severity = errorSeverity)
            }
            when (phase) {
                CashuRequestTopUpPhase.AwaitingPayment -> PrimaryButton(text = "Done", onClick = onDismiss)
                CashuRequestTopUpPhase.PayingRequest -> PrimaryButton(
                    text = "Completing payment…",
                    onClick = {},
                    enabled = false,
                )
                CashuRequestTopUpPhase.Failed -> PrimaryButton(
                    text = "Try Again",
                    onClick = { retryGeneration += 1 },
                )
                CashuRequestTopUpPhase.Done -> PrimaryButton(text = "Sent", onClick = {}, enabled = false)
            }
        }
    }
}

/** Explicit method selection makes an opaque backend request unambiguous. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomMeltSheet(walletManager: WalletManager, mint: MintInfo, method: AdvertisedPaymentMethod, onClose: () -> Unit) {
    val wallet by walletManager.state.collectAsState()
    var rawAmount by remember { mutableStateOf("") }
    var request by remember { mutableStateOf("") }
    var requestDraft by remember { mutableStateOf("") }
    var showRequestEditor by remember { mutableStateOf(false) }
    var quote by remember { mutableStateOf<MeltQuoteInfo?>(null) }
    var balance by remember { mutableStateOf<Long?>(null) }
    var working by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(false) }
    var settledFee by remember { mutableStateOf<Long?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val currency = CurrencyRegistry.currencyForMintUnit(method.unit)
    val formatter = remember { AmountFormatter() }
    val amount = UnitAmountEntry.baseUnits(rawAmount, currency.decimals).takeIf { it > 0 }
    val transaction = quote?.let { q ->
        wallet.transactions.firstOrNull { it.quoteId == q.id && it.mintUrl == mint.url && it.unit == method.unit }
    }
    fun formatted(value: Long) = CurrencyAmount(value, currency).formatted()
    val amountWarning = when {
        amount == null -> null
        amount > (balance ?: 0) -> "Insufficient balance."
        method.minAmount?.let { amount < it } == true -> "Minimum: ${formatted(method.minAmount)}"
        method.maxAmount?.let { amount > it } == true -> "Maximum: ${formatted(method.maxAmount)}"
        else -> null
    }
    fun submit() {
        val current = quote
        working = true; error = null
        if (current != null) submitted = true
        // Submission survives dismissal/recreation; CDK owns the durable operation.
        walletManager.launch {
            try {
                if (current == null) quote = walletManager.createCustomMeltQuote(method.method, request, requireNotNull(amount), mint.url, method.unit)
                else {
                    val result = walletManager.meltTokens(current.id, current.mintUrl)
                    settled = result.settlement == MeltSettlement.Settled
                    if (settled) settledFee = result.feePaid
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (failure: Exception) { error = failure.message ?: "Payment could not be completed."
            } finally { working = false }
        }
    }

    LaunchedEffect(mint.url, method.unit) { balance = walletManager.unitBalance(mint.url, method.unit) }
    LaunchedEffect(transaction?.status) {
        if (submitted && transaction?.status == TransactionStatus.Completed) { settled = true; error = null }
    }
    ModalBottomSheet(
        onDismissRequest = { if (!working) onClose() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !working }),
        scrimColor = CashuTheme.colors.sheetScrim,
    ) {
        SheetHeader(title = method.displayName, actions = {
            if (quote == null) {
                IconButton(onClick = { requestDraft = request; showRequestEditor = true }, enabled = !working) {
                    Icon(Icons.Outlined.Edit, contentDescription = "Payment request or memo${if (request.isEmpty()) " (optional)" else ": $request"}")
                }
            }
        })
        val current = quote
        if (settled && current != null) {
            PaymentStatusScreen(phase = PaymentStatusPhase.Success, title = "Payment Sent!", onDone = onClose, rows = {
                InspectorRow(label = "Amount", value = formatted(current.amount))
                InspectorRow(label = "Fee", value = formatted(settledFee ?: transaction?.fee ?: 0))
                InspectorRow(label = "Mint", value = mint.name)
            })
        } else if (current == null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = CashuTheme.spacing.comfortable).imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(CashuTheme.spacing.default))
                Spacer(Modifier.weight(1f))
                Box(Modifier.testTag("custom-payment-amount")) {
                    AmountEntryHero(entryRaw = rawAmount, isSat = method.unit == "sat", unit = method.unit,
                        useBitcoinSymbol = false, formatter = formatter)
                }
                (error ?: amountWarning)?.let {
                    Spacer(Modifier.height(CashuTheme.spacing.default))
                    InlineNotice(text = it, severity = NoticeSeverity.Caution)
                }
                Spacer(Modifier.weight(1f))
                AmountEntryMintSelector(direction = MintSelectorDirection.Source, mint = mint,
                    balanceText = balance?.let(::formatted) ?: "…")
                Spacer(Modifier.height(CashuTheme.spacing.snug))
                NumberPadFooter(amount = rawAmount, onAmountChange = { if (!working) rawAmount = it },
                    decimals = currency.decimals, buttonText = "Create quote", onButtonClick = ::submit,
                    buttonEnabled = !working && amount != null && method.accepts(amount) && amount <= (balance ?: 0),
                    buttonLoading = working, buttonModifier = Modifier.testTag("custom-payment-quote"))
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
                PaymentDetailContent(
                    modifier = Modifier.weight(1f),
                    hero = { qrSize -> QrCard(content = current.id, size = qrSize, staticOnly = true, confirmationMessage = "Copied quote ID") },
                ) {
                    AmountText(text = formatted(current.amount),
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                        semanticsLabel = "Payment amount: ${formatted(current.amount)}")
                    if (submitted && (error == null || transaction != null)) {
                        Text(if (working) "Sending…" else if (transaction?.status == TransactionStatus.Failed) "Payment failed" else "Payment pending",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    QuoteReferenceDetails(current.id)
                    val notice = error ?: when {
                        submitted -> null
                        current.totalAmount > (balance ?: 0) -> "Insufficient balance, including fees."
                        current.isExpired -> "Quote expired. Edit the amount to request a new quote."
                        else -> null
                    }
                    notice?.let { InlineNotice(text = it, severity = NoticeSeverity.Caution) }
                    Column {
                        InspectorRow(label = "Maximum fee", value = formatted(current.feeReserve), valueMonospaced = true)
                        InspectorRow(label = "Total", value = formatted(current.totalAmount), valueMonospaced = true)
                        InspectorRow(label = "Mint", value = mint.name)
                        if (request.isNotEmpty()) DescriptionDetailRow(request)
                    }
                }
                Column(
                    modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable).navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (submitted) {
                        PrimaryButton(text = "Done", enabled = !working, onClick = onClose)
                    } else {
                        PrimaryButton(
                            text = if (working) "Processing…" else "Pay",
                            enabled = !working && !current.isExpired && current.totalAmount <= (balance ?: 0),
                            modifier = Modifier.testTag("custom-payment-pay"),
                            onClick = ::submit,
                        )
                        TextButton(onClick = { quote = null; error = null }, enabled = !working) { Text("Edit amount") }
                    }
                }
            }
        }
    }
    if (showRequestEditor) {
        AlertDialog(
            onDismissRequest = { showRequestEditor = false },
            title = { Text("Payment request or memo") },
            text = {
                OutlinedTextField(requestDraft, { requestDraft = it }, label = { Text("Optional") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().testTag("custom-payment-request"))
            },
            confirmButton = { TextButton(onClick = { request = requestDraft; showRequestEditor = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { showRequestEditor = false }) { Text("Cancel") } },
        )
    }
}
