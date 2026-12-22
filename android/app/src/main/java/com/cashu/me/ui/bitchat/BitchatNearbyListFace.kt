package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.LedgerLargeTextScale
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.RowAvatarSize
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.send.PayReviewScaffold
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.nearbySizeSpec
import com.cashu.me.ui.theme.nearbySpec
import com.cashu.me.ui.theme.quietSpec

/** The connecting spinner: the amount line's height, so the row never moves. */
private val ConnectingIndicatorSize = 24.dp

/** Rows other than the one connecting fade back to this, and so do the radar's other phones. */
internal const val WaitingRowAlpha = 0.38f

/** The radar's side on the pay screen: a share of the window's height, within these bounds. */
private const val RadarWindowFraction = 0.38f
private val RadarMinSide = 200.dp
private val RadarMaxSide = 320.dp

/**
 * The discover face, in the pay screens' own layout ([PayReviewScaffold]):
 * the radar as the hero, with you at the centre of its rings and a
 * monogram for each phone asking to be paid; then the facts in the shared
 * detail rows; then, when one phone is found, "Pay {name}" pinned at the
 * bottom in the confirm step's quiet button. Several phones are rows to tap.
 * While a phone
 * is connecting its button (or row) holds a spinner and the rest step back;
 * tapping it again (or Back) cancels. iOS draws the same (`NearbyListView`).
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
    // The radar gives way on a short screen, so the rows under it clear the
    // pinned Pay button (iOS sizes it the same way).
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val radarSide = if (windowHeight > 0.dp) (windowHeight * RadarWindowFraction).coerceIn(RadarMinSide, RadarMaxSide) else RadarMaxSide
    Box(modifier = Modifier.fillMaxSize().testTag("bitchatNearbyList")) {
        PayReviewScaffold(
            hero = {
                BitchatNearbyRadar(
                    requests = requests,
                    connectingRequestId = connecting?.requestId,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.default)
                        .fillMaxWidth()
                        .wrapContentWidth(Alignment.CenterHorizontally)
                        .widthIn(max = radarSide),
                )
            },
            details = {
                // The empty line, the one phone's facts and the list land in one
                // spot: what leaves is gone before what arrives can be read over
                // it, while the space eases to its new height.
                AnimatedContent(
                    targetState = requests,
                    contentKey = { listed -> discoverFaceKey(listed) },
                    transitionSpec = {
                        fadeThrough() using SizeTransform(clip = false) { _, _ -> nearbySizeSpec() }
                    },
                    contentAlignment = Alignment.TopCenter,
                    label = "nearby-discover-details",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = CashuTheme.spacing.snug),
                ) { listed ->
                    val only = listed.singleOrNull()?.takeIf { BitchatPresentation.showsSingleCard(listed) }
                    Box(modifier = Modifier.fillMaxWidth().then(inertWhileLeaving())) {
                        when {
                            listed.isEmpty() -> Text(
                                text = BitchatCopy.Empty,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = CashuTheme.spacing.default),
                            )
                            only != null -> BitchatSingleReceiverDetails(
                                request = only,
                                amountLabel = BitchatPresentation.amountLabel(only, context.formatter, context.useBitcoinSymbol),
                                modifier = Modifier.animateContentSize(nearbySizeSpec()),
                            )
                            else -> ReceiverRows(
                                requests = listed,
                                connectingId = connecting?.requestId,
                                context = context,
                                actions = actions,
                            )
                        }
                    }
                }
            },
            footer = {
                // The button keeps the name it had while it fades out.
                val shown = rememberLastNonNull(single)
                AnimatedVisibility(
                    visible = single != null,
                    enter = fadeIn(nearbySpec()),
                    exit = fadeOut(tween(CashuMotion.SharedAxisOutMs)),
                    label = "nearby-pay-single",
                ) {
                    if (shown != null) {
                        val isConnecting = connecting?.requestId == shown.requestId
                        // The confirm step's quiet filled Pay, with the spinner it needs while connecting.
                        PrimaryButton(
                            text = BitchatCopy.payName(shown.displayName),
                            onClick = { if (isConnecting) actions.onReturnToList() else actions.onSelect(shown.requestId) },
                            loading = isConnecting,
                            clickableWhileLoading = true,
                            loadingStateDescription = BitchatCopy.Connecting,
                            loadingOnClickLabel = BitchatCopy.CancelAction,
                            colors = ButtonDefaults.filledTonalButtonColors(),
                            // The whole name is in the To row above.
                            maxLines = 2,
                            modifier = Modifier.testTag("bitchatPaySingle").then(inertWhileLeaving()),
                        )
                    }
                }
            },
        )
    }
}

/** Which discover face [requests] draws: a change of phones within the list is not a change of face. */
private fun discoverFaceKey(requests: List<NearbyPaymentRequest>): String = when {
    requests.isEmpty() -> "empty"
    BitchatPresentation.showsSingleCard(requests) -> "single-${requests.first().requestId}"
    else -> "list"
}

/** A phone in the list and whether it is arriving, there or leaving. */
private class ReceiverRowEntry(val request: NearbyPaymentRequest, val visible: MutableTransitionState<Boolean>)

/**
 * Several phones, a row each. A phone that turns up opens its row and one that
 * stops asking closes it, fading, while the others move to make room; the
 * phones there when the list opens are simply there.
 */
@Composable
private fun ReceiverRows(
    requests: List<NearbyPaymentRequest>,
    connectingId: String?,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
) {
    val entries = remember { mutableListOf<ReceiverRowEntry>() }
    var opened by remember { mutableStateOf(false) }
    var closed by remember { mutableIntStateOf(0) }
    val rows = remember(requests, closed) {
        val merged = mergeReceiverRows(
            shown = entries.filterNot { it.visible.isIdle && !it.visible.currentState }.map { it.request },
            current = requests,
        )
        val known = entries.associateBy { it.request.requestId }
        val present = requests.mapTo(HashSet()) { it.requestId }
        entries.clear()
        merged.mapTo(entries) { request ->
            val state = known[request.requestId]?.visible ?: MutableTransitionState(!opened)
            ReceiverRowEntry(request, state.apply { targetState = request.requestId in present })
        }
        entries.toList()
    }
    LaunchedEffect(Unit) { opened = true }
    DetailRowGroup {
        rows.forEach { row ->
            key(row.request.requestId) {
                val gone = row.visible.isIdle && !row.visible.currentState
                LaunchedEffect(gone) { if (gone) closed++ }
                AnimatedVisibility(
                    visibleState = row.visible,
                    enter = fadeIn(nearbySpec()) + expandVertically(nearbySizeSpec(), expandFrom = Alignment.Top),
                    exit = fadeOut(nearbySpec()) + shrinkVertically(nearbySizeSpec(), shrinkTowards = Alignment.Top),
                    label = "nearby-receiver-row",
                ) {
                    val isConnecting = connectingId == row.request.requestId
                    BitchatReceiverRow(
                        request = row.request,
                        amountLabel = BitchatPresentation.amountLabel(row.request, context.formatter, context.useBitcoinSymbol),
                        connecting = isConnecting,
                        enabled = connectingId == null || isConnecting,
                        onClick = { if (isConnecting) actions.onReturnToList() else actions.onSelect(row.request.requestId) },
                        modifier = inertWhileLeaving(),
                    )
                }
            }
        }
    }
}

/**
 * The rows to draw: [current] in its own order, with each phone of [shown]
 * that has left kept after the row it followed, so it closes where it was.
 */
internal fun mergeReceiverRows(
    shown: List<NearbyPaymentRequest>,
    current: List<NearbyPaymentRequest>,
): List<NearbyPaymentRequest> {
    val present = current.mapTo(HashSet()) { it.requestId }
    val merged = current.toMutableList()
    shown.forEachIndexed { index, request ->
        if (request.requestId in present) return@forEachIndexed
        val before = shown.getOrNull(index - 1)?.requestId
        merged.add(merged.indexOfFirst { it.requestId == before } + 1, request)
    }
    return merged
}

/**
 * The one phone found, in the shared detail rows: who it is ("Bakery,
 * remembered" for a receiver you remember; a new one is checked by emoji
 * next), what it asks for and its memo. A phone borrowing a saved receiver's
 * name says so after the rows, in caution ink.
 */
@Composable
internal fun BitchatSingleReceiverDetails(
    request: NearbyPaymentRequest,
    amountLabel: String?,
    modifier: Modifier = Modifier,
) {
    val impersonated = BitchatPresentation.impersonatedName(request.trustState)
    val remembered = BitchatPresentation.trustMark(request.trustState) == BitchatTrustMark.Remembered
    val memo = request.description?.takeIf { it.isNotBlank() }
    Column(modifier = modifier.fillMaxWidth().testTag("bitchatSingleReceiver")) {
        DetailRowGroup {
            InspectorRow(
                label = BitchatCopy.To,
                value = if (remembered) BitchatCopy.rememberedName(request.displayName) else request.displayName,
            )
            InspectorRow(
                label = BitchatCopy.Amount,
                value = amountLabel ?: BitchatCopy.AnyAmount,
                valueMonospaced = amountLabel != null,
            )
            memo?.let { InspectorRow(label = BitchatCopy.Memo, value = it) }
        }
        DetailNotes(
            notes = listOfNotNull(
                impersonated?.let { DetailNote(text = BitchatCopy.notTheSaved(it), severity = NoticeSeverity.Caution) },
            ),
        )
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
        animationSpec = nearbySpec(),
        label = "nearby-row-alpha",
    )
    // The amount goes before the spinner comes, so the two never overlap, and
    // a cancel half way turns back from where it is.
    val spin by animateFloatAsState(
        targetValue = if (connecting) 1f else 0f,
        animationSpec = quietSpec(),
        label = "nearby-row-spinner",
    )
    val spinnerShown by remember { derivedStateOf { spin > 0f } }
    val impersonated = BitchatPresentation.impersonatedName(request.trustState)
    val remembered = BitchatPresentation.trustMark(request.trustState) == BitchatTrustMark.Remembered
    val memo = request.description?.takeIf { it.isNotBlank() }
    // At large text the amount moves under the name (the ledger rows' rule),
    // so neither the name nor the amount is cut to a stub.
    val stacked = LocalDensity.current.fontScale >= LedgerLargeTextScale
    // A request open to any amount says so, in grey, rather than leaving the space empty.
    val amountShown = amountLabel ?: BitchatCopy.AnyAmount
    val amountBeside = amountShown.takeUnless { stacked }
    val amountText: @Composable (Modifier) -> Unit = { textModifier ->
        Text(
            text = amountShown,
            style = CashuTheme.type.amountRow,
            color = if (amountLabel == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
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
        supportingContent = if (impersonated != null || remembered || memo != null || stacked) {
            {
                Column {
                    if (impersonated != null) {
                        CautionLine(BitchatCopy.notTheSaved(impersonated))
                    } else if (remembered) {
                        ReceiverRowDetailLine(BitchatCopy.Remembered)
                    }
                    memo?.let { ReceiverRowDetailLine(it) }
                    if (stacked) amountText(Modifier)
                }
            }
        } else {
            null
        },
        trailingContent = if (amountBeside != null || connecting || spinnerShown) {
            {
                // The spinner takes the amount's place without changing its size.
                Box(contentAlignment = Alignment.CenterEnd) {
                    if (amountBeside != null) {
                        amountText(Modifier.graphicsLayer { this.alpha = (1f - 2f * spin).coerceIn(0f, 1f) })
                    }
                    if (connecting || spinnerShown) {
                        LoadingIndicator(
                            modifier = Modifier
                                .size(ConnectingIndicatorSize)
                                .graphicsLayer { this.alpha = (2f * spin - 1f).coerceIn(0f, 1f) },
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
