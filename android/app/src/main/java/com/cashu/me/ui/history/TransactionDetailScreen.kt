package com.cashu.me.ui.history

import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintUrlIdentity
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Core.PendingSendRecovery
import com.cashu.me.ui.send.PendingSendRecoveryContent

import com.cashu.me.ui.components.DetailChip
import com.cashu.me.ui.components.DetailChips
import com.cashu.me.ui.components.DetailFee
import com.cashu.me.ui.components.DetailLine
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailQuote
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.components.DetailsChip
import com.cashu.me.ui.components.ExplorerChip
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.AmountDisplayText
import com.cashu.me.Core.PendingTokenClaimCheckResult
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.OnchainExplorer
import com.cashu.me.Core.ReceiveConfirmationOwner
import com.cashu.me.Core.formatMintUnitAmount
import com.cashu.me.Core.mintDisplayName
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
import com.cashu.me.ui.components.ActivityDetailPage
import com.cashu.me.ui.components.LocalDescriptionReader
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.AmountHero
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.SecondaryButton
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
 * completed receipt the green check, a failed one the red X, above the facts in
 * words. Its buttons are pinned under the content, which scrolls above them.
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
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val context = LocalContext.current
    val copyAction = rememberCopyAction()
    val scope = rememberCoroutineScope()
    val formatter = remember { AmountFormatter() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Pending mint-quote rows use id == quoteId; after mint CDK swaps in a new
    // transaction id with the same quoteId. Keep the open-time identity so the
    // page can follow Pending → Completed without going blank.
    var openSnapshot by remember(transaction.id) { mutableStateOf(transaction) }
    val resolved = remember(walletState.transactions, transaction.id, openSnapshot) {
        walletState.transactions.liveDetail(
            openId = transaction.id,
            openQuoteId = openSnapshot.quoteId ?: openSnapshot.id,
        )
    }
    LaunchedEffect(resolved) {
        if (resolved != null) openSnapshot = resolved
    }
    val current = resolved ?: openSnapshot

    var checkingClaim by remember(transaction.id) { mutableStateOf(false) }
    val announce = rememberAccessibilityAnnouncer()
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

    val showsQr = TransactionDisplay.showsQr(current)
    val qrContent = TransactionDisplay.qrContent(current)
    val copyableContent = TransactionDisplay.copyableContent(current)
    val title = TransactionDisplay.title(current, walletState.mints)
    val pendingDeposit = current.pendingDeposit
    LaunchedEffect(current.mintUrl, pendingDeposit != null) {
        if (pendingDeposit != null) current.mintUrl?.let(walletManager::refreshOnchainConfirmations)
    }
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
    // has no button bar at all, so its content runs to the bottom of the page.
    val hasActions = pendingDeposit?.needsAttention == true || offersClaim ||
        copyableContent != null || offersManualClaimCheck

    val actions: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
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
        CompositionLocalProvider(LocalDescriptionReader provides onReadMore) {
            // The code always keeps its full size on a page, a description
            // or not; the page scrolls instead.
            val scroll = rememberScrollState()
            TransactionReceiptBody(
                transaction = current,
                mints = walletState.mints,
                amount = transactionReceiptAmountDisplay(
                    transaction = current,
                    formatter = formatter,
                    preferredPrimary = settings.homeBalancePrimary,
                    showFiat = settings.showFiatBalance,
                    btcPrice = priceState.btcPrice,
                    currencyCode = priceState.currencyCode,
                    useBitcoinSymbol = settings.useBitcoinSymbol,
                ),
                useBitcoinSymbol = settings.useBitcoinSymbol,
                note = manualCheckResult.detailNote().takeIf { offersManualClaimCheck },
                onManagePendingEcash = { onManagePendingEcash(current) }.takeIf { offersPendingRecovery },
                onOpenDetails = { onOpenDetails(current) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .then(if (hasActions) Modifier.scrollEndDivider(scroll, CashuTheme.colors.canvasDivider) else Modifier)
                    .verticalScroll(scroll),
            )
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

private val RECEIPT_QR_SIZE = 280.dp

// Status glyphs stay at the same restrained scale for every outcome.
private val RECEIPT_GLYPH_SIZE = 64.dp

/**
 * What a receipt shows: its code or its state's glyph, the amount, the facts in
 * lines, then chips for what can be opened. The identifiers and proofs behind
 * the payment are on Details. iOS: `TransactionDetailView`.
 *
 * @param note the answer to Check Status: last, so nothing above it moves when
 *   it arrives.
 */
@Composable
internal fun TransactionReceiptBody(
    transaction: WalletTransaction,
    mints: List<MintInfo>,
    amount: AmountDisplayText,
    useBitcoinSymbol: Boolean,
    note: DetailNote?,
    onManagePendingEcash: (() -> Unit)?,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatter = remember { AmountFormatter() }
    val showsQr = TransactionDisplay.showsQr(transaction)
    val qrContent = TransactionDisplay.qrContent(transaction).takeIf { showsQr }
    Column(
        modifier = modifier
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(bottom = CashuTheme.spacing.section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.comfortable),
    ) {
        when {
            qrContent != null -> QrCard(
                content = qrContent,
                size = RECEIPT_QR_SIZE,
                staticOnly = transaction.kind != TransactionKind.Ecash,
                shareSubject = TransactionDisplay.title(transaction, mints),
                confirmationMessage = TransactionDisplay.qrCopiedMessage(transaction),
            )
            transaction.status == TransactionStatus.Completed ->
                ReceiptGlyph(Icons.Filled.CheckCircle, "Completed", CashuTheme.colors.received)
            transaction.showsFailure ->
                ReceiptGlyph(Icons.Filled.Cancel, "Failed", MaterialTheme.colorScheme.error)
            // Still pending, or neither failed nor paid: the date line says so.
            else -> Unit
        }

        // An unfunded deposit address has no amount to show yet.
        if (!transaction.isUnfundedAddress) Column(
            // First on the page, it sits as far under the title as a glyph does.
            modifier = Modifier.padding(
                top = CashuTheme.spacing.comfortable.takeIf {
                    qrContent == null && transaction.status != TransactionStatus.Completed && !transaction.showsFailure
                } ?: 0.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            // The hero amount's tight leading leaves less room under it than
            // the sheet's amount, so the gap is wider to look the same: about
            // 12dp of clear space above "Pending", as on iOS.
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            ReceiptAmount(amount, compact = showsQr)
            transaction.pendingDeposit?.let { deposit ->
                val requiredConfirmations = transaction.requiredConfirmations(mints)
                val spoken = listOfNotNull(
                    deposit.progressLine?.lowercase(),
                    deposit.confirmationLine(requiredConfirmations),
                ).joinToString(", ")
                OnchainDepositProgress(
                    status = deposit,
                    requiredConfirmations = requiredConfirmations,
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = spoken
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            // What happened and when, which mint holds the money, and what the
            // payment was for.
            DetailLines {
                // An address still on show says which one it is.
                transaction.invoice
                    ?.takeIf { showsQr && transaction.kind == TransactionKind.Onchain && transaction.type == TransactionType.Incoming }
                    ?.let(TransactionDisplay::middleTruncated)
                    ?.let { DetailLine(it, spoken = "Address, $it") }
                DetailLine(DetailWords.receipt(transaction, date = DetailWords.date(transaction.dateEpochMillis)))
                receiptParties(
                    transaction = transaction,
                    mintName = { mintDisplayName(it, mints) },
                    formatFee = { formatter.formatMintUnitAmount(it, transaction.unit, useBitcoinSymbol) },
                ).forEach { DetailLine(it) }
                transaction.displayDescription
                    ?.takeIf { transaction.descriptionHash == null }
                    ?.let { DetailQuote(it) }
            }
            // With the touch room over the chips this is 20 dp to their faces.
            DetailChips(topGap = CashuTheme.spacing.comfortable) {
                // Ecash the mint hasn't settled can be checked or reclaimed on a
                // page of its own, reached like Details beside it.
                if (onManagePendingEcash != null) {
                    DetailChip(
                        title = "Manage",
                        onClick = onManagePendingEcash,
                        modifier = Modifier.testTag(UiTestTags.HistoryManagePendingSend),
                        trailingIcon = Icons.AutoMirrored.Outlined.Undo,
                        spokenTitle = "Manage pending ecash",
                        onClickLabel = "Open the pending ecash screen",
                    )
                }
                transaction.explorerUrl()?.let { ExplorerChip(it) }
                DetailsChip(onClick = onOpenDetails)
            }
            DetailNotes(notes = listOfNotNull(note))
        }
    }
}

/**
 * Which mint the money left or reached, with the fee, and the address an
 * on-chain payment went to. Both ends of a transfer are the user's own mints.
 */
internal fun receiptParties(
    transaction: WalletTransaction,
    mintName: (String) -> String,
    formatFee: (Long) -> String,
): List<String> {
    // Money that left a mint over Lightning or Bitcoin paid the network;
    // anything else is what the mint charged.
    val fee = transaction.fee.takeIf { it > 0 }?.let {
        DetailFee.Amount(
            fee = formatFee(it),
            isNetwork = transaction.kind != TransactionKind.Ecash && transaction.type == TransactionType.Outgoing,
        )
    }
    transaction.transfer?.let { transfer ->
        return DetailWords.parties(
            to = mintName(transfer.destinationMintUrl),
            from = mintName(transfer.sourceMintUrl),
            fee = fee,
        )
    }
    val mint = transaction.mintUrl?.let(mintName)
    if (transaction.type == TransactionType.Incoming) return DetailWords.parties(to = mint, fee = fee)
    val address = transaction.invoice
        ?.takeIf { transaction.kind == TransactionKind.Onchain }
        ?.let(TransactionDisplay::middleTruncated)
    return DetailWords.parties(to = address, from = mint, fee = fee)
}

/**
 * The stage of an incoming deposit that has been seen but not added yet. The
 * receipt shows it under the amount, the same block the receive sheet shows.
 */
private val WalletTransaction.pendingDeposit: OnchainDepositStatus?
    get() = onchainDeposit?.takeIf { isPendingOnchainDeposit && it.isSeen }

private fun WalletTransaction.requiredConfirmations(mints: List<MintInfo>): Int? {
    val url = MintUrlIdentity.normalized(mintUrl ?: return null)
    return mints.firstOrNull { MintUrlIdentity.normalized(it.url) == url }?.onchainMintConfirmations
}

/** The state's glyph, still: the receipt is a record, not the moment of payment. */
@Composable
private fun ReceiptGlyph(icon: ImageVector, description: String, tint: Color) {
    Icon(
        imageVector = icon,
        contentDescription = description,
        tint = tint,
        // iOS sets the receipt's glyph 16pt under the title.
        modifier = Modifier.padding(top = CashuTheme.spacing.comfortable).size(RECEIPT_GLYPH_SIZE),
    )
}

/**
 * The receipt's amount and its fiat reference. Direction already lives in the
 * title, so the amount stays unsigned, and neither line is a control.
 */
@Composable
private fun ReceiptAmount(display: AmountDisplayText, compact: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AmountHero(
            parts = display.primaryParts,
            scale = if (compact) AmountScale.Compact else AmountScale.Confirm,
            rollDigits = true,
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
    return preimage?.let {
        OnchainExplorer.transactionWebUrl(txid = it, address = invoice, mintUrl = mintUrl)
    } ?: invoice?.let {
        OnchainExplorer.addressWebUrl(address = it, mintUrl = mintUrl)
    }
}

