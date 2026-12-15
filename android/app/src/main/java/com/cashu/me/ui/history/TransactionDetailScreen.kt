package com.cashu.me.ui.history

import com.cashu.me.Models.MintUrlIdentity
import com.cashu.me.Core.PendingSendRecovery
import com.cashu.me.ui.send.PendingSendRecoveryContent

import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.detailNote
import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.cashu.me.ui.components.OnchainDepositProgress
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountDisplayText
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.PendingTokenClaimCheckResult
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.OnchainExplorer
import com.cashu.me.Core.ReceiveConfirmationOwner
import com.cashu.me.Core.runPendingTokenClaimCheck
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.shouldOfferManualClaimCheck
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.displayMintUnitAmount
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.Models.liveDetail
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.bitcoin.SpeedUpSheet
import com.cashu.me.ui.bitcoin.collectUnifiedWalletState
import com.cashu.me.ui.components.ActivityDetailSheet
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.components.ExplorerLinkRow
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.DisclosureRow
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.bleedHorizontally
import com.cashu.me.ui.components.InspectorRowStyle
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.testing.UiTestTags
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text

/**
 * Content-fitting bottom sheet for any transaction, settled or live. Every
 * detail opens over the originating list instead of replacing it with a pushed
 * full-screen destination (iOS `TransactionDetailView` parity): a live request
 * shows its QR hero, a completed receipt the green check, a failed one the red
 * X, above the shared rows and actions. Live artifacts share through the
 * visible trailing Share action and the QR long-press menu.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionReceiptSheet(
    transaction: WalletTransaction,
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onDismissRequest: () -> Unit,
    onClaimReceiveToken: ((String) -> Unit)? = null,
    onBackdropVisibilityChanged: (Boolean) -> Unit = {},
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val dismiss = rememberSheetDismissAction(sheetState)
    // On-chain rail rows live only in the unified history.
    val walletState by collectUnifiedWalletState(walletManager)
    val rails = LocalPaymentRails.current
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val formatter = remember { AmountFormatter() }
    val confirmationToastController = LocalConfirmationToastController.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Pending mint-quote rows use id == quoteId; after mint CDK swaps in a new
    // transaction id with the same quoteId. For RBF speed-ups, followedId tracks
    // the replacement txid so the sheet stays open on the bumped payment (iOS parity).
    var followedId by remember(transaction.id) { mutableStateOf(transaction.id) }
    var openSnapshot by remember(transaction.id) { mutableStateOf(transaction) }
    val resolved = remember(walletState.transactions, followedId, openSnapshot) {
        walletState.transactions.liveDetail(
            openId = followedId,
            openQuoteId = openSnapshot.quoteId ?: openSnapshot.id,
        )
    }
    LaunchedEffect(resolved) {
        if (resolved != null) openSnapshot = resolved
    }
    val current = resolved ?: openSnapshot

    var sendRecovery by remember(transaction.id) { mutableStateOf<PendingSendRecovery?>(null) }
    var recoveringSend by remember { mutableStateOf(false) }
    var checkingClaim by remember(transaction.id) { mutableStateOf(false) }
    var showTechnicalDetails by remember(transaction.id) { mutableStateOf(false) }
    var speedUpOpen by remember(transaction.id) { mutableStateOf(false) }
    var manualCheckResult: PendingTokenClaimCheckResult? by remember(transaction.id) {
        mutableStateOf(null)
    }
    // Keep the opening identity through settlement so the final balance and
    // history refresh cannot be cancelled by its own Pending → Completed update.
    LaunchedEffect(transaction.id, lifecycleOwner, walletState.isRuntimeReady) {
        if (!walletState.isRuntimeReady) return@LaunchedEffect
        val quoteId = transaction.mintQuoteIdForStatusRefresh ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (TransactionDisplay.monitorsWhileOpen(transaction)) {
                walletManager.monitorDisplayedMintQuote(
                    quoteId, confirmationOwner = ReceiveConfirmationOwner.Home,
                )
            } else {
                walletManager.refreshPendingMintQuote(
                    quoteId, confirmationOwner = ReceiveConfirmationOwner.Home,
                )
            }
        }
    }

    // An unconfirmed payment of the on-chain rail: sync while it is open, more
    // often while Speed up is, so a confirmation removes Speed up here and
    // settles the sheet instead of waiting for the minute-long poll.
    val watchedOnchainTxid = current.onchainRail?.txid?.takeIf { current.status == TransactionStatus.Pending }
    LaunchedEffect(watchedOnchainTxid, speedUpOpen, lifecycleOwner) {
        val rail = rails?.onchain ?: return@LaunchedEffect
        if (watchedOnchainTxid == null) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                rail.refresh()
                kotlinx.coroutines.delay(if (speedUpOpen) OnchainWatchWhileSpeedingUpMillis else OnchainWatchMillis)
            }
        }
    }

    val showsQr = TransactionDisplay.showsQr(current)
    val qrContent = TransactionDisplay.qrContent(current)
    val copyableContent = TransactionDisplay.copyableContent(current)
    val title = TransactionDisplay.title(current, walletState.mints)
    val description = current.displayDescription?.takeIf { current.descriptionHash == null }
    // A deposit on its way shows its stage under the amount, the same block
    // the receive sheet shows, so the Status row waits for the result.
    val pendingDeposit = current.onchainDeposit?.takeIf { current.isPendingOnchainDeposit && it.isSeen }
    val requiredConfirmations = walletState.mints
        .firstOrNull { m -> current.mintUrl?.let { MintUrlIdentity.normalized(it) } == MintUrlIdentity.normalized(m.url) }
        ?.onchainMintConfirmations
    LaunchedEffect(current.mintUrl, pendingDeposit != null) {
        if (pendingDeposit != null) current.mintUrl?.let(walletManager::refreshOnchainConfirmations)
    }
    val uses24HourClock = DateDisplay.systemUses24HourClock
    // Private: Yes/No appears once the wallet has a second rail to compare with.
    val showsPrivacy = current.onchainRail != null || rails?.isOnchainAvailable == true
    val fields = remember(current, walletState.mints, uses24HourClock, showsPrivacy, settings.useBitcoinSymbol) {
        TransactionDisplay.detailFields(
            current,
            showsPrivacy = showsPrivacy,
            useBitcoinSymbol = settings.useBitcoinSymbol,
        ) {
            com.cashu.me.Core.mintDisplayName(it, walletState.mints)
        }
            .filterNot { it.label == "Memo" }
            .filterNot { it.label == "Status" && current.isPendingOnchainDeposit && current.onchainDeposit?.isSeen == true }
    }
    val explorerUrl = remember(current) { current.explorerUrl() }
    val pendingReceiveToken = current.token?.takeIf {
        current.isPendingReceiveToken &&
            current.type == TransactionType.Incoming &&
            current.status == TransactionStatus.Pending
    }
    val offersManualClaimCheck = shouldOfferManualClaimCheck(
        automaticChecksEnabled = settings.checkSentTokens,
        transaction = current,
    )

    val hero: @Composable (Dp) -> Unit = { qrSize ->
        when {
            showsQr && qrContent != null -> QrCard(
                content = qrContent,
                size = qrSize,
                staticOnly = current.kind != TransactionKind.Ecash,
                shareSubject = title,
                confirmationMessage =
                    "Copied ${TransactionDisplay.qrLabel(current).replaceFirstChar { it.lowercase() }}",
            )
            current.status == TransactionStatus.Completed -> Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "Completed",
                tint = CashuTheme.colors.received,
                // iOS sets the receipt's check 16pt under the title.
                modifier = Modifier.padding(top = CashuTheme.spacing.comfortable).size(COMPLETED_RECEIPT_GLYPH_SIZE),
            )
            current.status == TransactionStatus.Failed -> Icon(
                imageVector = Icons.Filled.Cancel,
                contentDescription = "Failed",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = CashuTheme.spacing.comfortable).size(FAILED_GLYPH_SIZE),
            )
            else -> Unit
        }
    }
    val details: @Composable () -> Unit = {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
        ) {
            // An unfunded deposit address has no amount to show yet.
            if (!current.isUnfundedAddress) Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                // The hero amount's tight leading leaves less room under it than
                // the sheet's amount, so the gap is wider to look the same: about
                // 12dp of clear space above "Pending", as on iOS.
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                HeroAmount(
                    transaction = current,
                    formatter = formatter,
                    preferredPrimary = settings.homeBalancePrimary,
                    useBitcoinSymbol = settings.useBitcoinSymbol,
                    showFiat = settings.showFiatBalance,
                    btcPrice = priceState.btcPrice,
                    currencyCode = priceState.currencyCode,
                    compact = showsQr,
                )
                if (pendingDeposit != null) {
                    val spoken = listOfNotNull(
                        pendingDeposit.progressLine?.lowercase(),
                        pendingDeposit.confirmationLine(requiredConfirmations),
                    ).joinToString(", ")
                    OnchainDepositProgress(
                        status = pendingDeposit,
                        requiredConfirmations = requiredConfirmations,
                        modifier = Modifier.clearAndSetSemantics {
                            contentDescription = spoken
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
            }

            // iOS starts the receipt's rows 24pt from the sheet edge; the sheet's
            // 16dp plus each row's own 16dp put them at 32, so the group bleeds
            // 8dp into the sheet's margin on both sides.
            Column(modifier = Modifier.fillMaxWidth().bleedHorizontally(ReceiptRowBleed)) {
                fields.forEach { field ->
                    InspectorRow(
                        style = InspectorRowStyle.History,
                        label = field.label,
                        value = field.value,
                        valueMonospaced = field.monospaced ?: (
                            field.label !in MintNameLabels &&
                                (field.value.length > 24 || field.label in MonospacedLabels)
                            ),
                        onClick = field.copyValue?.let { full ->
                            {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText(field.label, full)),
                                    )
                                    confirmationToastController?.show(
                                        field.copyMessage ?: copyConfirmationMessage(field.label),
                                    )
                                }
                            }
                        },
                        trailingIcon = field.copyValue?.let { Icons.Outlined.ContentCopy },
                    )
                    if (field.label == "Mint" && description != null) {
                        DescriptionDetailRow(description, style = InspectorRowStyle.History)
                    }
                }
                if (fields.none { it.label == "Mint" } && description != null) {
                    DescriptionDetailRow(description, style = InspectorRowStyle.History)
                }
                // Explorer link joins the detail rows (iOS parity) —
                // it's reference material, not an action.
                if (explorerUrl != null) {
                    ExplorerLinkRow(onClick = { context.openInBrowser(explorerUrl) }, style = InspectorRowStyle.History)
                }
                // Last row: the identifiers behind the payment (quote ID,
                // request, proof) open in a nested full-height sheet, like the
                // description reader (iOS parity).
                // An on-chain rail payment has no mint records behind it; its
                // identifiers are all in the rows above.
                if (current.onchainRail == null) {
                    DisclosureRow(
                        label = "Details",
                        onClick = { showTechnicalDetails = true },
                        modifier = Modifier.testTag(UiTestTags.HistoryTransactionDetails),
                    )
                }
                DetailNotes(
                    notes = listOfNotNull(manualCheckResult.detailNote().takeIf { offersManualClaimCheck }),
                    style = InspectorRowStyle.History,
                )
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            // Speed up (RBF): our own unconfirmed on-chain send.
            val onchainRail = rails?.onchain
            if (current.onchainRail?.canSpeedUp == true && current.status == TransactionStatus.Pending &&
                onchainRail != null
            ) {
                PrimaryButton(
                    text = "Speed up",
                    onClick = { speedUpOpen = true },
                    modifier = Modifier.fillMaxWidth().testTag(UiTestTags.HistoryOnchainSpeedUp),
                )
            }
            if (pendingDeposit?.needsAttention == true) {
                val quoteId = current.quoteId ?: current.id
                PrimaryButton(
                    text = "Retry Now",
                    onClick = {
                        walletManager.launch {
                            walletManager.refreshPendingMintQuote(
                                quoteId,
                                confirmationOwner = ReceiveConfirmationOwner.Home,
                                force = true,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (pendingReceiveToken != null && onClaimReceiveToken != null) {
                PrimaryButton(
                    text = "Receive",
                    onClick = { dismiss { onClaimReceiveToken(pendingReceiveToken) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                if (copyableContent != null) {
                    SecondaryButton(
                        text = "Copy",
                        compact = true,
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText(title, copyableContent)),
                                )
                                confirmationToastController?.show(
                                    "Copied ${TransactionDisplay.qrLabel(current).replaceFirstChar { it.lowercase() }}",
                                )
                            }
                        },
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                if (current.kind == TransactionKind.Ecash && current.type == TransactionType.Outgoing &&
                    current.status == TransactionStatus.Pending && current.sagaId != null && current.mintUrl != null
                ) {
                    SecondaryButton(
                        text = "Manage pending ecash", compact = true,
                        onClick = { sendRecovery = PendingSendRecovery(current.mintUrl, current.unit, listOf(current.sagaId)) },
                        modifier = Modifier.testTag("cashu.history.manage-pending-send"),
                    )
                }
                if (offersManualClaimCheck) {
                    PrimaryButton(
                        text = if (checkingClaim) "Checking…" else "Check Status",
                        onClick = {
                            checkingClaim = true
                            manualCheckResult = null
                            scope.launch {
                                try {
                                    manualCheckResult = runPendingTokenClaimCheck {
                                        walletManager.checkPendingTokenStatus(current)
                                    }
                                } finally {
                                    checkingClaim = false
                                }
                            }
                        },
                        loading = checkingClaim,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.HistoryCheckTokenStatus)
                            .semantics {
                                contentDescription = if (checkingClaim) {
                                    "Checking claim status"
                                } else {
                                    "Check Status"
                                }
                                liveRegion = LiveRegionMode.Polite
                            },
                    )
                }
            }

        }
    }

    ActivityDetailSheet(
        title = title,
        fitsContent = sendRecovery == null && !(showsQr && description != null),
        onDismissRequest = { if (!recoveringSend) onDismissRequest() },
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing && !recoveringSend,
        onBackdropVisibilityChanged = onBackdropVisibilityChanged,
        onShare = if (showsQr && qrContent != null) {
            { context.shareText(qrContent, subject = title) }
        } else null,
        modifier = Modifier.testTag(UiTestTags.TransactionReceiptSheet),
    ) {
        val speedUpRail = rails?.onchain
        val speedUpDetails = current.onchainRail
        if (speedUpOpen && speedUpRail != null && speedUpDetails != null) {
            SpeedUpSheet(
                rail = speedUpRail,
                txid = speedUpDetails.txid,
                currentFeeRate = speedUpDetails.feeRateSatPerVb,
                formatter = formatter,
                useBitcoinSymbol = settings.useBitcoinSymbol,
                btcPrice = priceState.btcPrice.takeIf { settings.showFiatBalance && it > 0 },
                currencyCode = priceState.currencyCode,
                onDone = { result ->
                    speedUpOpen = false
                    confirmationToastController?.show("Payment sped up")
                    // Follow the replacement in place so the user sees its new fee and txid (iOS parity).
                    val replacementTxid = result.txid?.takeIf { it.isNotBlank() }
                    if (replacementTxid != null) {
                        followedId = com.cashu.me.Core.Rails.Onchain.onchainActivityId(replacementTxid)
                    } else {
                        dismiss { onDismissRequest() }
                    }
                },
                onDismiss = { speedUpOpen = false },
            )
        }
        if (showTechnicalDetails) {
            TransactionTechnicalDetailsSheet(
                transaction = current,
                walletManager = walletManager,
                onDismissRequest = { showTechnicalDetails = false },
            )
        }
        if (sendRecovery != null) {
            PendingSendRecoveryContent(
                checkNotNull(sendRecovery), walletManager, settingsManager, priceService, onDone = { sendRecovery = null },
                modifier = Modifier.weight(1f), onWorkingChanged = { recoveringSend = it },
            )
        } else if (showsQr && description != null) {
            PaymentDetailContent(
                modifier = Modifier.weight(1f, fill = false),
                hero = hero,
            ) { details() }
            Column(modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable)) {
                actions()
            }
            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .padding(bottom = CashuTheme.spacing.comfortable),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.comfortable),
                ) {
                    hero(280.dp)
                    details()
                }
                actions()
            }
        }
    }
}

// Status glyphs stay at the same restrained scale for every outcome.
/** How often an open, unconfirmed on-chain rail payment is re-synced. */
private const val OnchainWatchMillis = 30_000L
private const val OnchainWatchWhileSpeedingUpMillis = 15_000L

private val COMPLETED_RECEIPT_GLYPH_SIZE = 64.dp
private val FAILED_GLYPH_SIZE = 64.dp

// A mint's name reads as prose however long it is.
private val MintNameLabels = setOf("Mint", "From", "To")
private val MonospacedLabels = setOf("Request", "Address", "Hash", "Payment Proof", "Transaction ID", "Quote ID", "Mint")

private fun copyConfirmationMessage(label: String): String = when (label) {
    "Address" -> "Copied Bitcoin address"
    "Transaction ID" -> "Copied transaction ID"
    "Payment Proof" -> "Copied payment proof"
    else -> "Copied ${label.lowercase()}"
}

// Static receipt amount pair — direction already lives in the sheet title, so
// historical details keep the settled sat amount quiet and unsigned. Fiat is a
// subordinate live reference, never an interactive display-mode control.


@Composable
private fun HeroAmount(
    transaction: WalletTransaction,
    formatter: AmountFormatter,
    preferredPrimary: String,
    useBitcoinSymbol: Boolean,
    showFiat: Boolean,
    btcPrice: Double,
    currencyCode: String,
    compact: Boolean,
) {
    val display = transactionReceiptAmountDisplay(
        transaction = transaction,
        formatter = formatter,
        preferredPrimary = preferredPrimary,
        showFiat = showFiat,
        btcPrice = btcPrice,
        currencyCode = currencyCode,
        useBitcoinSymbol = useBitcoinSymbol,
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AmountHero(
            parts = display.primaryParts,
            scale = if (compact) AmountScale.Compact else AmountScale.Confirm,
            accessibilityPrefix = "Amount",
        )
        display.secondary?.let { secondary ->
            AmountText(
                text = secondary,
                // iOS `.bodyEmphasis`: 17pt semibold.
                style = CashuTheme.type.amountSecondary,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                animated = false,
            )
        }
    }
}

internal fun transactionReceiptAmountDisplay(
    transaction: WalletTransaction,
    formatter: AmountFormatter,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    useBitcoinSymbol: Boolean,
): AmountDisplayText = formatter.displayMintUnitAmount(
    amount = transaction.amount,
    unit = transaction.unit,
    preferredPrimary = preferredPrimary,
    showFiat = showFiat,
    btcPrice = btcPrice,
    currencyCode = currencyCode,
    useBitcoinSymbol = useBitcoinSymbol,
)

internal fun WalletTransaction.explorerUrl(): String? {
    if (kind != TransactionKind.Onchain) return null
    // The on-chain rail's network decides its explorer, not a mint.
    onchainRail?.let { return it.explorerUrl }
    return preimage?.let {
        OnchainExplorer.transactionWebUrl(txid = it, address = invoice, mintUrl = mintUrl)
    } ?: invoice?.let {
        OnchainExplorer.addressWebUrl(address = it, mintUrl = mintUrl)
    }
}

private val ReceiptRowBleed = 8.dp
