package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.LedgerLargeTextScale
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.RowAvatarSize
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.nearbySizeSpec
import com.cashu.me.ui.theme.nearbySpec
import com.cashu.me.ui.theme.quietSpec

/** The connecting spinner: the amount line's height, so the row never moves. */
private val ConnectingIndicatorSize = 24.dp

/** Rows other than the one connecting fade back to this, and so do the radar's other phones. */
internal const val WaitingRowAlpha = 0.38f

/** The radar's size: full where the page has room for it, giving way down to the minimum. */
private val RadarMinSide = 200.dp
private val RadarMaxSide = 320.dp
/** Air above and below the radar: at its full size, and once it has given way. */
private val RadarMaxAir = 40.dp
private val RadarMinAir = 8.dp

/** What the docked card needs under the radar: its fixed parts, and its text, which grows with the font scale. */
private val CardFixedRoom = 180.dp
private val CardTextRoom = 72.dp

/** The docked card's corner, its button's corner plus the padding around it. */
private val CardCornerSize = 36.dp

/**
 * The discover face: "You appear as" over your name (with Edit), the radar
 * with you at its centre, then what was found. One phone gets a card docked
 * at the bottom with "Pay {name}"; several are plain rows to tap. The radar
 * holds its place whichever of the two is under it. While a phone is
 * connecting its button (or row) holds a spinner and the rest step back;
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
    BoxWithConstraints(modifier = Modifier.fillMaxSize().navigationBarsPadding().testTag("bitchatNearbyList")) {
        NearbyDiscoverPage(
            pageHeight = maxHeight,
            cardRoom = CardFixedRoom + CardTextRoom * LocalDensity.current.fontScale,
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            header = {
                NearbyNameLockup(
                    name = state.localNickname,
                    onEdit = actions.onEditName,
                    modifier = Modifier.padding(
                        start = CashuTheme.spacing.comfortable,
                        end = CashuTheme.spacing.snug,
                    ),
                )
            },
            radar = { BitchatNearbyRadar(requests = requests, connectingRequestId = connecting?.requestId) },
            found = {
                // The empty line, the one phone's card and the list land in one
                // spot: what leaves is gone before what arrives can be read over
                // it, while the space eases to its new height.
                AnimatedContent(
                    targetState = requests,
                    contentKey = { listed -> discoverFaceKey(listed) },
                    transitionSpec = {
                        fadeThrough() using SizeTransform(clip = false) { _, _ -> nearbySizeSpec() }
                    },
                    contentAlignment = Alignment.TopCenter,
                    label = "nearby-discover-found",
                    modifier = Modifier.fillMaxWidth(),
                ) { listed ->
                    val only = listed.singleOrNull()?.takeIf { BitchatPresentation.showsSingleCard(listed) }
                    Box(
                        contentAlignment = if (only != null) Alignment.BottomCenter else Alignment.TopCenter,
                        modifier = Modifier.fillMaxWidth().then(inertWhileLeaving()),
                    ) {
                        when {
                            listed.isEmpty() -> Text(
                                text = BitchatCopy.Empty,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = CashuTheme.spacing.page)
                                    .padding(bottom = CashuTheme.spacing.section),
                            )
                            only != null -> {
                                val isConnecting = connecting?.requestId == only.requestId
                                BitchatSingleReceiverCard(
                                    request = only,
                                    amountLabel = BitchatPresentation.amountLabel(only, context.formatter, context.display),
                                    connecting = isConnecting,
                                    onPay = { if (isConnecting) actions.onReturnToList() else actions.onSelect(only.requestId) },
                                    modifier = Modifier
                                        .padding(horizontal = CashuTheme.spacing.default)
                                        .padding(bottom = CashuTheme.spacing.default),
                                )
                            }
                            else -> ReceiverRows(
                                requests = listed,
                                connectingId = connecting?.requestId,
                                context = context,
                                actions = actions,
                                modifier = Modifier.padding(bottom = CashuTheme.spacing.section),
                            )
                        }
                    }
                }
            },
        )
    }
}

/**
 * The discover page's three parts, top to bottom: your name, the radar, and
 * what it found. The radar's band depends only on the page and the name, so it
 * never moves as phones come and go. It gives up size on a short screen or at
 * large text, down to [RadarMinSide]; past that the page scrolls. What was
 * found gets at least the rest of the page, so a card can sit at its bottom.
 */
@Composable
private fun NearbyDiscoverPage(
    pageHeight: Dp,
    cardRoom: Dp,
    header: @Composable () -> Unit,
    radar: @Composable () -> Unit,
    found: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val radarInset = CashuTheme.spacing.page
    Layout(contents = listOf(header, radar, found), modifier = modifier) { (headers, radars, founds), constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val headerPlaceable = headers.single().measure(loose)
        val page = pageHeight.roundToPx()
        val band = (page - headerPlaceable.height - cardRoom.roundToPx()).coerceIn(
            (RadarMinSide + RadarMinAir * 2).roundToPx(),
            (RadarMaxSide + RadarMaxAir * 2).roundToPx(),
        )
        val side = minOf(RadarMaxSide.roundToPx(), band - (RadarMinAir * 2).roundToPx(), width - (radarInset * 2).roundToPx())
            .coerceAtLeast(0)
        val radarPlaceable = radars.single().measure(Constraints(maxWidth = side, maxHeight = side))
        val top = headerPlaceable.height + band
        val foundPlaceable = founds.single().measure(loose.copy(minHeight = (page - top).coerceAtLeast(0)))
        layout(width, top + foundPlaceable.height) {
            headerPlaceable.placeRelative(0, 0)
            radarPlaceable.placeRelative((width - radarPlaceable.width) / 2, headerPlaceable.height + (band - radarPlaceable.height) / 2)
            foundPlaceable.placeRelative((width - foundPlaceable.width) / 2, top)
        }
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
    modifier: Modifier = Modifier,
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
    Column(modifier = modifier.fillMaxWidth()) {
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
                        amountLabel = BitchatPresentation.amountLabel(row.request, context.formatter, context.display),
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
 * The one phone found, made prominent: its monogram, name and trust (New,
 * Remembered, or the caution in words), what it is asking for with the memo
 * close under it, and "Pay {name}". While it connects the button holds a spinner.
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
        modifier = modifier.widthIn(max = CardMaxWidth).fillMaxWidth().testTag("bitchatSingleReceiver"),
        shape = RoundedCornerShape(CardCornerSize),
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
                        BitchatPresentation.trustLabel(request.trustState)?.let { ReceiverRowDetailLine(it) }
                    }
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.default))
            Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                // A request open to any amount says so, in grey.
                Text(
                    text = amountLabel ?: BitchatCopy.AnyAmount,
                    style = CashuTheme.type.amountCompact,
                    color = if (amountLabel == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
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
            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
            PrimaryButton(
                text = BitchatCopy.payName(request.displayName),
                onClick = onPay,
                loading = connecting,
                clickableWhileLoading = true,
                loadingStateDescription = BitchatCopy.Connecting,
                loadingOnClickLabel = BitchatCopy.CancelAction,
                // Solid ink, as on iOS: a grey fill all but vanishes on the grey card.
                colors = ButtonDefaults.buttonColors(),
                // The whole name is at the top of the card.
                maxLines = 2,
                modifier = Modifier.testTag("bitchatPaySingle"),
            )
        }
    }
}

private val SingleCardAvatarSize = 48.dp
private val CardMaxWidth = 560.dp

/**
 * One phone asking to be paid: monogram, name and trust, the memo if there
 * is one, and the amount ("Any amount" when the payer chooses it). A bare row
 * on the page, with no box around it.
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
