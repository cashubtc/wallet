package com.cashu.me.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import com.cashu.me.format.DateDisplay
import com.cashu.me.history.TechnicalDetailSection
import com.cashu.me.history.TransactionTechnicalDetails
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.wallet.WalletManager
import com.cashu.me.model.WalletTransaction
import com.cashu.me.ui.components.ActivityDetailPage
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.DisclosureRow
import com.cashu.me.ui.components.ExplorerLinkRow
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.InspectorRowStyle
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.detailGroupWidth
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.components.rememberCopyAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * The identifiers behind a receipt, for support and debugging (iOS
 * `TransactionTechnicalDetailsView` parity). Reads local snapshots only.
 *
 * From a receipt page it is a page of its own ([TransactionTechnicalDetailsPage]);
 * from a live request in the Receive sheet it stays a nested full-height sheet,
 * the description reader precedent, so the request stays put underneath.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionTechnicalDetailsSheet(
    transaction: WalletTransaction,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
    onDismissRequest: () -> Unit,
) {
    val (sections, explorerUrl) = rememberTransactionSections(transaction, walletManager, useBitcoinSymbol)
    TechnicalDetailsSheet(sections, explorerUrl, walletManager, useBitcoinSymbol, onDismissRequest)
}

/** [TransactionTechnicalDetailsSheet] pushed as a page from a receipt page. */
@Composable
fun TransactionTechnicalDetailsPage(
    transaction: WalletTransaction,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
    onBack: () -> Unit,
) {
    val (sections, explorerUrl) = rememberTransactionSections(transaction, walletManager, useBitcoinSymbol)
    TechnicalDetailsPage(sections, explorerUrl, onBack)
}

@Composable
private fun rememberTransactionSections(
    transaction: WalletTransaction,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
): Pair<List<TechnicalDetailSection>, String?> {
    val walletState by walletManager.state.collectAsState()
    val current = walletState.transactions.firstOrNull { it.id == transaction.id } ?: transaction
    val uses24HourClock = DateDisplay.systemUses24HourClock
    var sections by remember(current, uses24HourClock, useBitcoinSymbol) {
        mutableStateOf(TransactionTechnicalDetails.sections(current, useBitcoinSymbol = useBitcoinSymbol))
    }
    LaunchedEffect(current, uses24HourClock, useBitcoinSymbol) {
        sections = walletManager.transactionTechnicalDetails(current, useBitcoinSymbol)
    }
    return sections to TransactionTechnicalDetails.explorerUrl(current, sections)
}

@Composable
fun RequestTechnicalDetailsSheet(
    request: CashuRequest,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
    onDismissRequest: () -> Unit,
) {
    val (sections, payments) = rememberRequestSections(request, walletManager, useBitcoinSymbol)
    TechnicalDetailsSheet(sections, null, walletManager, useBitcoinSymbol, onDismissRequest, payments, UiTestTags.RequestDetailsSheet)
}

/**
 * [RequestTechnicalDetailsSheet] pushed as a page from a request opened in
 * History. Each "Payment N" pushes that payment's Details on top.
 */
@Composable
fun RequestTechnicalDetailsPage(
    request: CashuRequest,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
    onBack: () -> Unit,
    onOpenPayment: (WalletTransaction) -> Unit,
) {
    val (sections, payments) = rememberRequestSections(request, walletManager, useBitcoinSymbol)
    TechnicalDetailsPage(sections, null, onBack, payments, onOpenPayment, UiTestTags.RequestDetailsSheet)
}

@Composable
private fun rememberRequestSections(
    request: CashuRequest,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
): Pair<List<TechnicalDetailSection>, List<Pair<Int, WalletTransaction>>> {
    val walletState by walletManager.state.collectAsState()
    var quote by remember(request.id, request.quoteId) { mutableStateOf<MintQuoteInfo?>(null) }
    LaunchedEffect(request) { quote = walletManager.requestMintQuoteSnapshot(request) }
    val payments = request.receivedPayments.mapIndexedNotNull { index, payment ->
        walletState.transactions.firstOrNull { it.id == payment.transactionId }?.let { index + 1 to it }
    }
    return TransactionTechnicalDetails.requestSections(request, quote, useBitcoinSymbol) to payments
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TechnicalDetailsSheet(
    sections: List<TechnicalDetailSection>,
    explorerUrl: String?,
    walletManager: WalletManager,
    useBitcoinSymbol: Boolean,
    onDismissRequest: () -> Unit,
    payments: List<Pair<Int, WalletTransaction>> = emptyList(),
    testTag: String = UiTestTags.TransactionDetailsSheet,
) {
    val scope = rememberCoroutineScope()
    var selectedPayment by remember { mutableStateOf<WalletTransaction?>(null) }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    CashuModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.section),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
        ) {
            SheetHeader(title = "Details")
            TechnicalDetailsSections(sections, explorerUrl, payments, onOpenPayment = { selectedPayment = it })
            Column(verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default)) {
                CopyAllButton(sections)
                PrimaryButton(
                    "Done",
                    onClick = {
                        // A sheet caught by the finger on its way down stays
                        // open: the interrupted hide is not a dismissal.
                        scope.launch { sheetState.hide() }.invokeOnCompletion {
                            if (!sheetState.isVisible) onDismissRequest()
                        }
                    },
                )
            }
        }
    }
    selectedPayment?.let { payment ->
        TransactionTechnicalDetailsSheet(payment, walletManager, useBitcoinSymbol, onDismissRequest = { selectedPayment = null })
    }
}

/**
 * Details as a page: the sections scroll on the canvas and Copy all is pinned
 * under them. Back closes it, so the sheet's Done is not repeated here.
 */
@Composable
private fun TechnicalDetailsPage(
    sections: List<TechnicalDetailSection>,
    explorerUrl: String?,
    onBack: () -> Unit,
    payments: List<Pair<Int, WalletTransaction>> = emptyList(),
    onOpenPayment: (WalletTransaction) -> Unit = {},
    testTag: String = UiTestTags.TransactionDetailsSheet,
) {
    ActivityDetailPage(
        title = "Details",
        onBack = onBack,
        modifier = Modifier.testTag(testTag),
        bottomBar = { CopyAllButton(sections) },
    ) { padding ->
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider)
                .verticalScroll(scroll)
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.section),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
        ) {
            TechnicalDetailsSections(sections, explorerUrl, payments, onOpenPayment)
        }
    }
}

@Composable
private fun CopyAllButton(sections: List<TechnicalDetailSection>) {
    val copyAction = rememberCopyAction()
    SecondaryButton(
        text = "Copy all",
        compact = true,
        onClick = {
            copyAction.copy(TransactionTechnicalDetails.copyAllText(sections), "Copied details", label = "Details")
        },
        modifier = Modifier.testTag(UiTestTags.HistoryTransactionDetailsCopyAll),
    )
}

@Composable
private fun TechnicalDetailsSections(
    sections: List<TechnicalDetailSection>,
    explorerUrl: String?,
    payments: List<Pair<Int, WalletTransaction>>,
    onOpenPayment: (WalletTransaction) -> Unit,
) {
    val context = LocalContext.current
    val copyAction = rememberCopyAction()
    sections.forEachIndexed { index, section ->
        // Each section's rows in one box, in the sheet's 16dp margins,
        // its header's words lined up with the row text in it.
        Column(modifier = Modifier.detailGroupWidth()) {
            SectionHeader(
                text = section.title,
                contentPadding = SectionHeaderPadding,
            )
            DetailRowGroup {
                section.rows.forEach { row ->
                    InspectorRow(
                        style = InspectorRowStyle.History,
                        label = row.label,
                        value = row.value,
                        valueMonospaced = row.copyable && row.label != "Mint",
                        onClick = if (row.copyable) {
                            {
                                copyAction.copy(
                                    row.fullValue,
                                    TransactionTechnicalDetails.copyConfirmation(row.label),
                                    label = row.label,
                                )
                            }
                        } else null,
                        trailingIcon = if (row.copyable) Icons.Outlined.ContentCopy else null,
                    )
                }
                if (index == sections.lastIndex && explorerUrl != null) {
                    ExplorerLinkRow(
                        onClick = { context.openInBrowser(explorerUrl) },
                        style = InspectorRowStyle.History,
                    )
                }
            }
        }
    }
    if (payments.isNotEmpty()) {
        Column(modifier = Modifier.detailGroupWidth()) {
            SectionHeader(
                text = "Payment details",
                contentPadding = SectionHeaderPadding,
            )
            DetailRowGroup {
                payments.forEach { (number, payment) ->
                    DisclosureRow(
                        label = "Payment $number",
                        onClick = { onOpenPayment(payment) },
                        modifier = Modifier.testTag("cashu.history.details.payment.${payment.id}"),
                    )
                }
            }
        }
    }
}

/** A section's header over its box: its words where the rows' words start. */
private val SectionHeaderPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp)
