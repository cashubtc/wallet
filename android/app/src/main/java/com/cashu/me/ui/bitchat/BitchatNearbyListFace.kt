package com.cashu.me.ui.bitchat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.LedgerLargeTextScale
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.RowAvatarSize
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.nearbySpec

/** The connecting spinner: the amount line's height, so the row never moves. */
private val ConnectingIndicatorSize = 24.dp

/** Rows other than the one connecting fade back to this, and so do the radar's other phones. */
internal const val WaitingRowAlpha = 0.38f

/**
 * The discover face: who this phone appears as (with Edit), the radar with
 * you at its centre, then what was found. One phone gets a card of its own
 * with "Pay {name}"; several get the list, as before. While a phone is
 * connecting its button (or row) holds a spinner and the rest step back;
 * tapping it again (or Back) cancels.
 */
@Composable
internal fun BitchatNearbyListFace(
    state: BitchatSendState,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
) {
    val connecting = state.selectedRequest.takeIf { state.phase == BitchatSendPhase.Handshaking }
    // The row being connected stays listed even if its advert lapses mid-handshake.
    val requests = state.nearbyRequests.let { listed ->
        if (connecting != null && listed.none { it.requestId == connecting.requestId }) listed + connecting else listed
    }
    val single = requests.singleOrNull()?.takeIf { BitchatPresentation.showsSingleCard(requests) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("bitchatNearbyList"),
        contentPadding = PaddingValues(bottom = CashuTheme.spacing.section),
    ) {
        item(key = "you") {
            NearbyNameLockup(
                caption = BitchatCopy.YouAppearAs,
                name = state.localNickname,
                onEdit = actions.onEditName,
                modifier = Modifier.padding(
                    start = CashuTheme.spacing.comfortable,
                    end = CashuTheme.spacing.snug,
                    bottom = CashuTheme.spacing.snug,
                ),
            )
        }
        item(key = "radar") {
            BitchatNearbyRadar(
                requests = requests,
                connectingRequestId = connecting?.requestId,
                modifier = Modifier.padding(horizontal = CashuTheme.spacing.page, vertical = CashuTheme.spacing.snug),
            )
        }
        when {
            requests.isEmpty() -> item(key = "empty") {
                Text(
                    text = BitchatCopy.Empty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem()
                        .padding(horizontal = CashuTheme.spacing.page, vertical = CashuTheme.spacing.default),
                )
            }
            single != null -> item(key = "single-${single.requestId}") {
                val isConnecting = connecting?.requestId == single.requestId
                BitchatSingleReceiverCard(
                    request = single,
                    amountLabel = BitchatPresentation.amountLabel(single, context.formatter, context.useBitcoinSymbol),
                    connecting = isConnecting,
                    onPay = { if (isConnecting) actions.onReturnToList() else actions.onSelect(single.requestId) },
                    modifier = Modifier
                        .animateItem()
                        .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
                )
            }
            else -> items(requests, key = { it.requestId }) { request ->
                val isConnecting = connecting?.requestId == request.requestId
                BitchatReceiverRow(
                    request = request,
                    amountLabel = BitchatPresentation.amountLabel(request, context.formatter, context.useBitcoinSymbol),
                    connecting = isConnecting,
                    enabled = connecting == null || isConnecting,
                    onClick = {
                        if (isConnecting) actions.onReturnToList() else actions.onSelect(request.requestId)
                    },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

/**
 * The one phone found, made prominent: its monogram, name and trust (New,
 * Remembered, or the caution in words), what it is asking for, and a
 * primary "Pay {name}". While it connects the button holds a spinner.
 */
@Composable
internal fun BitchatSingleReceiverCard(
    request: NearbyPaymentRequest,
    amountLabel: String?,
    connecting: Boolean,
    onPay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val impersonated = BitchatPresentation.impersonatedName(request.trustState)
    val memo = request.description?.takeIf { it.isNotBlank() }
    Surface(
        modifier = modifier.fillMaxWidth().testTag("bitchatSingleReceiver"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(CashuTheme.spacing.comfortable)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {},
            ) {
                NameMonogram(name = request.displayName, size = SingleCardAvatarSize)
                Spacer(Modifier.width(CashuTheme.spacing.default))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = request.displayName,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        BitchatTrustGlyph(request.trustState, Modifier.padding(start = CashuTheme.spacing.micro))
                    }
                    if (impersonated != null) {
                        CautionLine(BitchatCopy.notTheSaved(impersonated))
                    } else {
                        BitchatPresentation.trustLabel(request.trustState)?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (amountLabel != null || memo != null) {
                Spacer(Modifier.height(CashuTheme.spacing.default))
                Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                    amountLabel?.let {
                        Text(text = it, style = CashuTheme.type.amountCompact, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                    }
                    memo?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
            PrimaryButton(
                text = BitchatCopy.payName(request.displayName),
                onClick = onPay,
                loading = connecting,
                clickableWhileLoading = true,
                loadingStateDescription = BitchatCopy.Connecting,
                loadingOnClickLabel = BitchatCopy.CancelAction,
                modifier = Modifier.fillMaxWidth().testTag("bitchatPaySingle"),
            )
        }
    }
}

private val SingleCardAvatarSize = 48.dp

/**
 * One phone asking to be paid: monogram, name and trust, the memo if there
 * is one, and the amount (nothing when the payer chooses it).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BitchatReceiverRow(
    request: NearbyPaymentRequest,
    amountLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    connecting: Boolean = false,
    enabled: Boolean = true,
) {
    val alpha by animateFloatAsState(
        targetValue = if (enabled) 1f else WaitingRowAlpha,
        animationSpec = nearbySpec(),
        label = "nearby-row-alpha",
    )
    val impersonated = BitchatPresentation.impersonatedName(request.trustState)
    val remembered = BitchatPresentation.trustMark(request.trustState) == BitchatTrustMark.Remembered
    val memo = request.description?.takeIf { it.isNotBlank() }
    // At large text the amount moves under the name (the ledger rows' rule),
    // so neither the name nor the amount is cut to a stub.
    val stacked = LocalDensity.current.fontScale >= LedgerLargeTextScale
    val amountBeside = amountLabel.takeUnless { stacked }
    val amountText: @Composable (Modifier) -> Unit = { textModifier ->
        Text(
            text = amountLabel.orEmpty(),
            style = CashuTheme.type.amountRow,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = textModifier,
        )
    }
    ListItem(
        modifier = modifier
            .graphicsLayer { this.alpha = alpha }
            .clickable(
                enabled = enabled,
                onClickLabel = if (connecting) BitchatCopy.CancelAction else BitchatCopy.PayAction,
                onClick = onClick,
            )
            .semantics {
                if (connecting) stateDescription = BitchatCopy.Connecting
            }
            .testTag("bitchatReceiver"),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { NameMonogram(name = request.displayName, size = RowAvatarSize) },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = request.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = if (stacked) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                BitchatTrustGlyph(request.trustState, Modifier.padding(start = CashuTheme.spacing.micro))
            }
        },
        supportingContent = if (impersonated != null || remembered || memo != null || (stacked && amountLabel != null)) {
            {
                Column {
                    if (impersonated != null) {
                        CautionLine(BitchatCopy.notTheSaved(impersonated))
                    } else if (remembered) {
                        ReceiverRowDetailLine(BitchatCopy.Remembered)
                    }
                    memo?.let { ReceiverRowDetailLine(it) }
                    if (stacked && amountLabel != null) amountText(Modifier)
                }
            }
        } else {
            null
        },
        trailingContent = if (amountBeside != null || connecting) {
            {
                // The spinner takes the amount's place without changing its size.
                Box(contentAlignment = Alignment.CenterEnd) {
                    if (amountBeside != null) {
                        amountText(Modifier.graphicsLayer { this.alpha = if (connecting) 0f else 1f })
                    }
                    if (connecting) {
                        LoadingIndicator(
                            modifier = Modifier.size(ConnectingIndicatorSize),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            null
        },
    )
}

/** A receiver row's second line, "Remembered" or the memo: one line in the memo's grey, cut at the end. */
@Composable
private fun ReceiverRowDetailLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
