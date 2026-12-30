package com.cashu.me.ui.history

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.wallet.PendingSendRecovery
import com.cashu.me.ui.send.PendingSendRecoveryContent

import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.detailNote
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.cashu.me.ui.components.OnchainDepositProgress
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.AmountDisplayText
import com.cashu.me.format.DateDisplay
import com.cashu.me.wallet.PendingTokenClaimCheckResult
import com.cashu.me.format.PriceService
import com.cashu.me.quotes.OnchainExplorer
import com.cashu.me.wallet.ReceiveConfirmationOwner
import com.cashu.me.wallet.runPendingTokenClaimCheck
import com.cashu.me.settings.SettingsManager
import com.cashu.me.wallet.shouldOfferManualClaimCheck
import com.cashu.me.history.TransactionDisplay
import com.cashu.me.wallet.WalletManager
import com.cashu.me.format.displayMintUnitAmount
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.model.liveDetail
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.bitcoin.SpeedUpSheet
import com.cashu.me.ui.bitcoin.collectUnifiedWalletState
import com.cashu.me.ui.components.ActivityDetailPage
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.LocalDescriptionReader
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.components.ExplorerLinkRow
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.DisclosureRow
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.InspectorRowStyle
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.ui.components.rememberAccessibilityAnnouncer
import com.cashu.me.ui.components.spokenText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * A transaction's receipt, settled or live, pushed as a page over the list it
 * was opened from (Home or History): a live request shows its QR hero, a
 * completed receipt the green check, a failed one the red X, above the shared
 * rows. Its buttons are pinned under the content, which scrolls above them.
 * Live artifacts share through the trailing Share action and the QR
 * long-press menu. Details, the description reader and Manage pending ecash
 * push pages of their own on the same back stack.
 */
@Composable
fun TransactionReceiptPage(
    transaction: WalletTransaction,
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onBack: () -> Unit,
    onOpenDetails: (WalletTransaction) -> Unit,
    onManagePendingEcash: (WalletTransaction) -> Unit,
    onReadMore: (label: String, description: String) -> Unit,
    onClaimReceiveToken: ((String) -> Unit)? = null,
) {
    // On-chain rail rows live only in the unified history.
    val walletState by collectUnifiedWalletState(walletManager)
    val rails = LocalPaymentRails.current
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val context = LocalContext.current
    val copyAction = rememberCopyAction()
    val confirmationToastController = LocalConfirmationToastController.current
    val scope = rememberCoroutineScope()
    val formatter = remember { AmountFormatter() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Pending mint-quote rows use id == quoteId; after mint CDK swaps in a new
    // transaction id with the same quoteId. Keep the open-time identity so the
    // page can follow Pending → Completed without going blank. For RBF
    // speed-ups, followedId tracks the replacement txid so the page stays on
    // the bumped payment (iOS parity).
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

    var checkingClaim by remember(transaction.id) { mutableStateOf(false) }
    val announce = rememberAccessibilityAnnouncer()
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
                walletManager.watchMintQuote(
                    quoteId, confirmationOwner = ReceiveConfirmationOwner.Home,
                ).collect()
            } else {
                walletManager.refreshPendingMintQuote(
                    quoteId, confirmationOwner = ReceiveConfirmationOwner.Home,
                )
            }
        }
    }

    // An unconfirmed payment of the on-chain rail: sync while it is open, more
    // often while Speed up is, so a confirmation removes Speed up here and
    // settles the page instead of waiting for the minute-long poll.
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

    // A move between Savings and Spending: while the money is on its way,
    // keep its status current (Savings' sync, and the mint's deposit quote
    // for a move to Spending).
    val pendingMove = current.savingsMove?.takeIf { current.status == TransactionStatus.Pending }
    LaunchedEffect(pendingMove?.direction, pendingMove?.quoteId, lifecycleOwner) {
        val move = pendingMove ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                runCatching { rails?.onchain?.refresh() }.onFailure { if (it is CancellationException) throw it }
                val quoteId = move.quoteId
                if (move.direction == com.cashu.me.model.SavingsMoveDirection.ToSpending && quoteId != null) {
                    runCatching { walletManager.refreshPendingMintQuote(quoteId, confirmationOwner = null) }
                        .onFailure { if (it is CancellationException) throw it }
                }
                kotlinx.coroutines.delay(SavingsMoveWatchMillis)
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
            com.cashu.me.mints.mintDisplayName(it, walletState.mints)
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

    val offersPendingRecovery = current.pendingSendRecovery() != null
    val offersClaim = pendingReceiveToken != null && onClaimReceiveToken != null
    // A receipt with nothing to do (a settled payment with no code to copy)
    // has no button bar at all, so its rows run to the bottom of the page.
    // Speed up (RBF): our own unconfirmed on-chain send.
    val offersSpeedUp = current.onchainRail?.canSpeedUp == true &&
        current.status == TransactionStatus.Pending && rails?.onchain != null
    val hasActions = pendingDeposit?.needsAttention == true || offersClaim ||
        copyableContent != null || offersManualClaimCheck || offersSpeedUp

    val hero: @Composable (Dp) -> Unit = { qrSize ->
        when {
            showsQr && qrContent != null -> QrCard(
                content = qrContent,
                size = qrSize,
                staticOnly = current.kind != TransactionKind.Ecash,
                shareSubject = title,
                confirmationMessage = TransactionDisplay.qrCopiedMessage(current),
            )
            current.status == TransactionStatus.Completed -> Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "Completed",
                tint = CashuTheme.colors.received,
                // iOS sets the receipt's check 16pt under the title.
                modifier = Modifier.padding(top = CashuTheme.spacing.comfortable).size(COMPLETED_RECEIPT_GLYPH_SIZE),
            )
            current.showsFailure -> Icon(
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
                    display = AmountDisplayContext.of(settings, priceState, settings.homeBalancePrimary),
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

            // The receipt's rows in one box, in the sheet's 16dp margins, then
            // the notes about them under it.
            Column(modifier = Modifier.fillMaxWidth()) {
                DetailRowGroup {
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
                                    copyAction.copy(
                                        full,
                                        field.copyMessage ?: copyConfirmationMessage(field.label),
                                        label = field.label,
                                    )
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
                    // Ecash the mint hasn't settled can be checked or reclaimed
                    // on a page of its own, reached like Details below it.
                    if (offersPendingRecovery) {
                        DisclosureRow(
                            label = "Manage pending ecash",
                            onClick = { onManagePendingEcash(current) },
                            modifier = Modifier.testTag(UiTestTags.HistoryManagePendingSend),
                        )
                    }
                    // Last row: the identifiers behind the payment (quote ID,
                    // request, proof) push a page of their own, as the
                    // description reader does. An on-chain rail payment has
                    // no mint records behind it; its identifiers are all in
                    // the rows above.
                    if (current.onchainRail == null && current.savingsMove == null) {
                        DisclosureRow(
                            label = "Details",
                            onClick = { onOpenDetails(current) },
                            modifier = Modifier.testTag(UiTestTags.HistoryTransactionDetails),
                        )
                    }
                }
                DetailNotes(
                    notes = listOfNotNull(manualCheckResult.detailNote().takeIf { offersManualClaimCheck }),
                )
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            if (offersSpeedUp) {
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
                        scope.launch {
                            try {
                                walletManager.refreshPendingMintQuote(
                                    quoteId,
                                    confirmationOwner = ReceiveConfirmationOwner.Home,
                                    force = true,
                                )
                            } catch (t: Throwable) {
                                if (t is CancellationException) throw t
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (pendingReceiveToken != null && onClaimReceiveToken != null) {
                PrimaryButton(
                    text = "Receive",
                    onClick = { onClaimReceiveToken(pendingReceiveToken) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                if (copyableContent != null) {
                    SecondaryButton(
                        text = "Copy",
                        compact = true,
                        onClick = {
                            copyAction.copy(copyableContent, TransactionDisplay.qrCopiedMessage(current), label = title)
                        },
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                if (offersManualClaimCheck) {
                    PrimaryButton(
                        text = if (checkingClaim) "Checking…" else "Check Status",
                        onClick = {
                            checkingClaim = true
                            // The last result stays until the new one arrives.
                            scope.launch {
                                try {
                                    val outcome = runPendingTokenClaimCheck {
                                        walletManager.checkPendingTokenStatus(current)
                                    }
                                    if (outcome == manualCheckResult) outcome.spokenText()?.let(announce)
                                    manualCheckResult = outcome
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

    ActivityDetailPage(
        title = title,
        onBack = onBack,
        onShare = if (showsQr && qrContent != null) {
            { context.shareText(qrContent, subject = title) }
        } else null,
        bottomBar = if (hasActions) actions else null,
        modifier = Modifier.testTag(UiTestTags.TransactionReceiptSheet),
    ) { padding ->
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
                        followedId = com.cashu.me.rails.onchain.onchainActivityId(replacementTxid)
                    } else {
                        onBack()
                    }
                },
                onDismiss = { speedUpOpen = false },
            )
        }
        CompositionLocalProvider(LocalDescriptionReader provides onReadMore) {
            // The code always keeps its full size on a page, a description
            // or not; the rows scroll under it instead.
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .then(if (hasActions) Modifier.scrollEndDivider(scroll, CashuTheme.colors.canvasDivider) else Modifier)
                    .verticalScroll(scroll)
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .padding(bottom = CashuTheme.spacing.section),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.comfortable),
            ) {
                hero(280.dp)
                details()
            }
        }
    }
}

/**
 * The pending send a receipt's Manage pending ecash opens: an outgoing ecash
 * payment the mint has not settled, with the saga that can reclaim it.
 */
internal fun WalletTransaction.pendingSendRecovery(): PendingSendRecovery? {
    if (kind != TransactionKind.Ecash || type != TransactionType.Outgoing || status != TransactionStatus.Pending) return null
    val mint = mintUrl ?: return null
    val saga = sagaId ?: return null
    return PendingSendRecovery(mint, unit, listOf(saga))
}

/**
 * Manage pending ecash, pushed over the receipt it was opened from. While a
 * check or reclaim runs, Back waits for it (the content holds the system Back
 * itself), so the result is never lost behind the receipt.
 */
@Composable
fun PendingEcashPage(
    recovery: PendingSendRecovery,
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onBack: () -> Unit,
) {
    var working by remember { mutableStateOf(false) }
    ActivityDetailPage(
        // Named as Recover Deposit names the same screen.
        title = "Pending Ecash",
        onBack = { if (!working) onBack() },
        backEnabled = !working,
        modifier = Modifier.testTag(UiTestTags.PendingEcashPage),
    ) { padding ->
        PendingSendRecoveryContent(
            recovery, walletManager, settingsManager, priceService, onDone = onBack,
            modifier = Modifier.fillMaxSize().padding(padding),
            onWorkingChanged = { working = it },
            showsHeading = false,
        )
    }
}

/** How often an open, unconfirmed on-chain rail payment is re-synced. */
private const val OnchainWatchMillis = 30_000L
private const val OnchainWatchWhileSpeedingUpMillis = 15_000L

// Status glyphs stay at the same restrained scale for every outcome.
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
    display: AmountDisplayContext,
    compact: Boolean,
) {
    val amount = formatter.displayMintUnitAmount(transaction.amount, transaction.unit, display)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AmountHero(
            parts = amount.primaryParts,
            scale = if (compact) AmountScale.Compact else AmountScale.Confirm,
            rollDigits = true,
            accessibilityPrefix = "Amount",
        )
        amount.secondary?.let { secondary ->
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

/** How often a pending move's receipt checks on it. */
private const val SavingsMoveWatchMillis = 30_000L

internal fun WalletTransaction.explorerUrl(): String? {
    if (kind != TransactionKind.Onchain) return null
    // A move names the Savings transaction, on Savings' network.
    savingsMove?.let { return it.explorerUrl }
    // The on-chain rail's network decides its explorer, not a mint.
    onchainRail?.let { return it.explorerUrl }
    return preimage?.let {
        OnchainExplorer.transactionWebUrl(txid = it, address = invoice, mintUrl = mintUrl)
    } ?: invoice?.let {
        OnchainExplorer.addressWebUrl(address = it, mintUrl = mintUrl)
    }
}

