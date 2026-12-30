package com.cashu.me.ui.bitcoin

import com.cashu.me.format.AmountDisplayContext
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.AnnotatedString
import com.cashu.me.format.AmountFormatter
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.rails.onchain.OnchainDirection
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.onchain.OnchainWalletException
import com.cashu.me.rails.RailReceiveRequest
import com.cashu.me.rails.UnifiedWallet
import com.cashu.me.history.TransactionDisplay
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.components.rememberWalletHaptics
import com.cashu.me.model.OnchainRailDetails
import com.cashu.me.ui.components.ExplorerLinkRow
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.OnchainDepositProgress
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.components.onchainDepositSpoken
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.rails.BitcoinValueRow
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlinx.coroutines.CancellationException

/**
 * Receive → Bitcoin address to Savings (§5): this wallet's own next unused
 * address (a BIP21 URI when an amount was entered), in the same face as the
 * mint's deposit address (§8, [BitcoinAddressReceiveFace]). A payment
 * to the address shows in the Amount row as seen and confirming, and as a
 * pending History row.
 */
@Composable
internal fun OnchainOwnAddressFace(
    rail: OnchainPaymentRail,
    amountSat: Long?,
    routeRow: (@Composable () -> Unit)?,
    onRequestChanged: (RailReceiveRequest?) -> Unit,
    modifier: Modifier = Modifier,
    /** The shown address was copied or shared, or a payment to it arrived. */
    onRequestUsed: () -> Unit = {},
    formatSats: (Long) -> String = { "$it sat" },
    showsQr: Boolean = false,
    onDepositSeenChanged: (Boolean) -> Unit = {},
    onDone: (() -> Unit)? = null,
    useBitcoinSymbol: Boolean = false,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val toast = LocalConfirmationToastController.current
    val railState by rail.state.collectAsState()
    var request by remember { mutableStateOf<RailReceiveRequest?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt, amountSat, railState.network) {
        error = null
        try {
            request = rail.receiveRequest(amountSat)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            request = null
            error = (failure as? OnchainWalletException)?.message ?: "Couldn't create an address. Try again."
        }
        onRequestChanged(request)
    }

    val current = request
    // A payment to this address, newest first: seen, then confirming.
    val incoming = current?.let { shown ->
        railState.transactions.firstOrNull {
            it.direction == OnchainDirection.Incoming && it.counterpartyAddress == shown.address
        }
    }
    LaunchedEffect(incoming != null) {
        onDepositSeenChanged(incoming != null)
        if (incoming != null) onRequestUsed()
    }
    // Poll every 30 s while showing our own receive address (matching iOS
    // ReceiveLightningView) so an incoming deposit appears without dismissing.
    LaunchedEffect(current?.address) {
        if (current?.address == null) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            rail.refresh()
        }
    }
    val depositStatus = incoming?.let { tx ->
        val confirmations = tx.confirmations(railState.tipHeight)
        when {
            confirmations >= OnchainRailDetails.SettledConfirmations -> OnchainDepositStatus.Received(tx.amountSat)
            confirmations <= 0 -> OnchainDepositStatus.InMempool(tx.amountSat)
            else -> OnchainDepositStatus.Confirming(tx.amountSat, confirmations)
        }
    }
    val showsPayment = depositStatus != null && !showsQr
    val amountValue = when {
        incoming != null -> {
            val confirmations = incoming.confirmations(railState.tipHeight)
            val status = if (confirmations == 0) {
                "waiting for confirmation"
            } else {
                UnifiedWallet.confirmationsNote(confirmations) ?: "confirmed"
            }
            "${formatSats(incoming.amountSat)} · $status"
        }
        current?.amountSat != null -> formatSats(current.amountSat)
        else -> "Any amount"
    }
    val explorerUrl = incoming?.txid?.let { txid -> railState.network?.explorerTransactionUrl(txid) }
        ?: current?.address?.let { address -> railState.network?.explorerAddressUrl(address) }
    val explorerLabel = if (incoming != null) {
        "View transaction in block explorer"
    } else {
        "View address in block explorer"
    }
    BitcoinAddressReceiveFace(
        qrContent = current?.uri,
        address = current?.address,
        error = error,
        onRetry = { attempt += 1 },
        routeRow = if (showsPayment) null else routeRow,
        amountValue = amountValue,
        explorerUrl = explorerUrl,
        explorerLabel = explorerLabel,
        onOpenExplorer = { url -> context.openInBrowser(url) },
        onCopyAddress = {
            current ?: return@BitcoinAddressReceiveFace
            clipboard.setText(AnnotatedString(current.address))
            toast?.show("Copied Bitcoin address")
            onRequestUsed()
        },
        onCopy = {
            current ?: return@BitcoinAddressReceiveFace
            clipboard.setText(AnnotatedString(current.uri))
            toast?.show(OnchainReceiveCopy.toast(current.uri))
            onRequestUsed()
        },
        onQrUsed = onRequestUsed,
        depositStatus = depositStatus,
        requiredConfirmations = OnchainRailDetails.SettledConfirmations,
        showsPayment = showsPayment,
        useBitcoinSymbol = useBitcoinSymbol,
        onDone = onDone,
        modifier = modifier.testTag(UiTestTags.ReceiveOwnAddress),
    )
}

/**
 * Receive → Bitcoin address, both sources (§8): one sheet at one height — the
 * QR, the To route row ("Spending · <mint>" or "Savings"), Address (copy),
 * Amount ("Any amount"), View in block explorer, and "Copy address" ("Copy request" with an amount). Every row is
 * one line and always present, so picking another source only changes
 * values; the host cross-fades the face in place.
 */
@Composable
internal fun BitcoinAddressReceiveFace(
    /** What the QR, Copy and Share carry; null while it loads. */
    qrContent: String?,
    address: String?,
    /** The To route row; the host always gives one (inert when there is one source). */
    routeRow: (@Composable () -> Unit)?,
    amountValue: String,
    explorerUrl: String?,
    onOpenExplorer: (String) -> Unit,
    onCopyAddress: () -> Unit,
    onCopy: () -> Unit,
    onQrUsed: () -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    enabled: Boolean = true,
    explorerLabel: String = "View address in block explorer",
    depositStatus: OnchainDepositStatus? = null,
    requiredConfirmations: Int? = null,
    showsPayment: Boolean = false,
    useBitcoinSymbol: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val haptics = rememberWalletHaptics()
    val reduceMotion = rememberReducedMotion()
    val depositAmountFormatter = remember { AmountFormatter() }
    Column(modifier = modifier.fillMaxWidth().testTag(BitcoinReceiveTags.Root)) {
        PaymentDetailContent(
            modifier = Modifier.weight(1f, fill = false),
            fitsContent = true,
            hero = { qrSize ->
                Crossfade(
                    targetState = showsPayment && depositStatus != null,
                    animationSpec = if (reduceMotion) snap() else tween(200),
                    label = "bitcoin-receive-hero",
                ) { payment ->
                    if (payment && depositStatus != null) {
                        val spoken = onchainDepositSpoken(depositStatus, requiredConfirmations, AmountDisplayContext(useBitcoinSymbol = useBitcoinSymbol))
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
                            content = qrContent.orEmpty(),
                            size = qrSize,
                            staticOnly = true,
                            loading = qrContent == null || !enabled,
                            shareSubject = "Bitcoin address",
                            confirmationMessage = "Copied Bitcoin address",
                            onContentUsed = onQrUsed,
                            modifier = Modifier.testTag(BitcoinReceiveTags.Qr),
                        )
                    }
                }
            },
        ) {
            routeRow?.let { row -> Box(Modifier.testTag(BitcoinReceiveTags.Route)) { row() } }
            Column(modifier = Modifier.fillMaxWidth()) {
                BitcoinValueRow(
                    label = "Address",
                    // A failure takes the address's place; tapping it tries again.
                    value = error ?: address?.let(TransactionDisplay::middleTruncated),
                    tag = BitcoinReceiveTags.Address,
                    onClick = if (error != null) {
                        onRetry
                    } else {
                        {
                            haptics.perform(WalletHaptic.Success)
                            onCopyAddress()
                        }
                    },
                    trailingIcon = if (error != null) Icons.Outlined.Refresh else Icons.Outlined.ContentCopy,
                    enabled = enabled && (address != null || error != null),
                )
                BitcoinValueRow(label = "Amount", value = amountValue, tag = BitcoinReceiveTags.Amount, monospaced = false)
                // Always present: a network without an explorer (regtest) keeps the row, inert.
                ExplorerLinkRow(
                    label = explorerLabel,
                    enabled = explorerUrl != null,
                    onClick = { explorerUrl?.let(onOpenExplorer) },
                    modifier = Modifier
                        .alpha(if (explorerUrl != null) 1f else 0.38f)
                        .testTag(BitcoinReceiveTags.Explorer),
                )
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            if (showsPayment && depositStatus != null && onDone != null) {
                PrimaryButton(
                    text = "Done",
                    onClick = onDone,
                    colors = neutralActionButtonColors(),
                )
            } else {
                PrimaryButton(
                    text = if (qrContent != null && OnchainReceiveCopy.isPaymentRequest(qrContent)) {
                        "Copy request"
                    } else {
                        "Copy address"
                    },
                    enabled = enabled && qrContent != null,
                    onClick = {
                        haptics.perform(WalletHaptic.Success)
                        onCopy()
                    },
                    colors = neutralActionButtonColors(),
                    modifier = Modifier.testTag(BitcoinReceiveTags.Copy),
                )
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** Test tags of the shared receive face, for the layout-stability test. */
object BitcoinReceiveTags {
    const val Root = "cashu.receive.btc"
    const val Qr = "cashu.receive.btc.qr"
    const val Route = "cashu.receive.btc.route"
    const val Address = "cashu.receive.btc.address"
    const val Amount = "cashu.receive.btc.amount"
    const val Explorer = "cashu.receive.btc.explorer"
    const val Copy = "cashu.receive.btc.copy"
}

/**
 * What Receive's copy actions say they copied (iOS parity): the Address row
 * copies the bare address; the button copies what the QR carries, a BIP21
 * request once it has an amount.
 */
internal object OnchainReceiveCopy {
    fun isPaymentRequest(copied: String): Boolean = copied.startsWith("bitcoin:", ignoreCase = true)

    fun toast(copied: String): String =
        if (isPaymentRequest(copied)) "Copied payment request" else "Copied Bitcoin address"
}
