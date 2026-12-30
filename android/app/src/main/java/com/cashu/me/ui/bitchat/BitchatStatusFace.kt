package com.cashu.me.ui.bitchat

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.mints.mintDisplayName
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen

/**
 * The payer's status: Send's processing, sent and failed screens. A payment
 * delivered without a receipt shows the pending clock and says so; a failure
 * before any offer spent nothing, so it is a caution to try again.
 */
@Composable
internal fun BitchatStatusFace(
    state: BitchatSendState,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
) {
    val receiver = state.confirmedOffer ?: state.selectedRequest
    val amountLabel = state.paidAmount?.takeIf { it > 0L }?.let {
        context.formatter.mintUnitText(it, state.paidUnit, context.display.useBitcoinSymbol)
    }
    val mintName = state.paidMintUrl?.let { mintDisplayName(it, context.mints) }
    val failed = state.phase == BitchatSendPhase.Failure
    val terminalFailure = BitchatPresentation.isTerminalFailure(state)
    val settlementPending = BitchatPresentation.settlementPending(state)
    PaymentStatusScreen(
        modifier = Modifier.fillMaxSize().testTag("bitchatStatus"),
        phase = when (state.phase) {
            BitchatSendPhase.Success -> PaymentStatusPhase.Success
            BitchatSendPhase.Failure -> PaymentStatusPhase.Failure
            else -> PaymentStatusPhase.Processing
        },
        title = BitchatPresentation.statusTitle(state),
        detail = BitchatPresentation.statusDetail(state),
        settlementPending = settlementPending,
        caution = BitchatPresentation.failedBeforeOffer(state),
        successAmount = amountLabel,
        doneLabel = if (failed && !terminalFailure) BitchatCopy.TryAgain else BitchatCopy.Done,
        onDone = when {
            state.phase == BitchatSendPhase.Success || terminalFailure -> actions.onClose
            failed -> actions.onRetry
            else -> null
        },
        failureAlternativeLabel = BitchatCopy.Done,
        onFailureAlternative = actions.onClose.takeIf { failed && !terminalFailure },
        rows = if (state.phase == BitchatSendPhase.Success) {
            {
                if (settlementPending) {
                    amountLabel?.let { InspectorRow(label = BitchatCopy.Amount, value = it, valueMonospaced = true) }
                }
                receiver?.let { InspectorRow(label = BitchatCopy.To, value = it.displayName) }
                mintName?.let { InspectorRow(label = BitchatCopy.Mint, value = it) }
            }
        } else {
            null
        },
    )
}
