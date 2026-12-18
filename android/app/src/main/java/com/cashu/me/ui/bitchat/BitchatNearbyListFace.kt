package com.cashu.me.ui.bitchat

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import com.cashu.me.ui.components.RowAvatarSize
import com.cashu.me.ui.theme.CashuTheme

/** The connecting spinner: the amount line's height, so the row never moves. */
private val ConnectingIndicatorSize = 24.dp

/** Rows other than the one connecting fade back to this. */
private const val WaitingRowAlpha = 0.38f

/**
 * The list face: the radar, then one row per phone asking to be paid. While a
 * row is connecting it holds a spinner where its amount was and the others
 * step back; tapping it again (or Back) cancels.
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
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("bitchatNearbyList"),
        contentPadding = PaddingValues(bottom = CashuTheme.spacing.section),
    ) {
        item(key = "radar") {
            BitchatNearbyRadar(
                requests = requests,
                modifier = Modifier.padding(horizontal = CashuTheme.spacing.page, vertical = CashuTheme.spacing.snug),
            )
        }
        if (requests.isEmpty()) {
            item(key = "empty") {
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
        } else {
            items(requests, key = { it.requestId }) { request ->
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
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "nearby-row-alpha",
    )
    val impersonated = BitchatPresentation.impersonatedName(request.trustState)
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
                BitchatPresentation.trustWords(request.trustState)
                    ?.takeIf { impersonated == null }
                    ?.let { stateDescription = it }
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
        supportingContent = if (impersonated != null || memo != null || (stacked && amountLabel != null)) {
            {
                Column {
                    impersonated?.let { CautionLine(BitchatCopy.notTheSaved(it), maxLines = 1) }
                    memo?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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
