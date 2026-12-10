package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import com.cashu.me.Core.Rails.Onchain.OnchainDirection
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import com.cashu.me.Core.Rails.RailReceiveRequest
import com.cashu.me.Core.Rails.UnifiedWallet
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.ui.components.ExplorerLinkRow
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import kotlinx.coroutines.CancellationException

/**
 * Receive → on-chain address with Private off (§5): this wallet's own next
 * unused address (a BIP21 URI when an amount was entered). The Private row
 * sits under the QR; Copy and Share carry whatever the QR shows. A payment to
 * the address shows here as seen and confirming, and as a pending History row.
 */
@Composable
internal fun OnchainOwnAddressFace(
    rail: OnchainPaymentRail,
    amountSat: Long?,
    privacyRow: (@Composable () -> Unit)?,
    onRequestChanged: (RailReceiveRequest?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val toast = LocalConfirmationToastController.current
    val haptics = rememberWalletHaptics()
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
    Column(modifier = modifier.fillMaxWidth().testTag(UiTestTags.ReceiveOwnAddress)) {
        PaymentDetailContent(
            modifier = Modifier.weight(1f, fill = false),
            fitsContent = true,
            hero = { qrSize ->
                QrCard(
                    content = current?.uri.orEmpty(),
                    size = qrSize,
                    staticOnly = true,
                    loading = current == null,
                    shareSubject = "Bitcoin address",
                    confirmationMessage = "Copied Bitcoin address",
                )
            },
        ) {
            privacyRow?.invoke()
            error?.let {
                InlineNotice(text = it, severity = NoticeSeverity.Error)
                GhostButton(text = "Try again", onClick = { attempt += 1 }, context = TextButtonContext.Compact)
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (current != null) {
                    InspectorRow(
                        label = "Address",
                        value = TransactionDisplay.middleTruncated(current.address),
                        valueMonospaced = true,
                        onClick = {
                            haptics.perform(WalletHaptic.Success)
                            clipboard.setText(AnnotatedString(current.address))
                            toast?.show("Copied Bitcoin address")
                        },
                        trailingIcon = Icons.Outlined.ContentCopy,
                    )
                }
                if (incoming != null) {
                    val confirmations = incoming.confirmations(railState.tipHeight)
                    InspectorRow(
                        label = "Status",
                        value = if (confirmations == 0) {
                            "Payment seen, waiting for confirmation"
                        } else {
                            UnifiedWallet.confirmationsNote(confirmations) ?: "Confirmed"
                        },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                val explorer = current?.address?.let { address -> railState.network?.explorerAddressUrl(address) }
                if (explorer != null) {
                    ExplorerLinkRow(
                        label = "View address in block explorer",
                        onClick = { context.openInBrowser(explorer) },
                    )
                }
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            PrimaryButton(
                text = "Copy address",
                enabled = current != null,
                onClick = {
                    current ?: return@PrimaryButton
                    clipboard.setText(AnnotatedString(current.uri))
                    toast?.show("Copied Bitcoin address")
                },
                colors = neutralActionButtonColors(),
            )
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}
