package com.cashu.me.ui.receive

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.ui.bitchat.NearbyReceiveActions
import com.cashu.me.ui.bitchat.NearbyReceiveLook
import com.cashu.me.ui.bitchat.NearbyReceiveSegment
import com.cashu.me.ui.bitchat.rememberLastNonNull
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.DescriptionReaderSheet
import com.cashu.me.ui.components.DetailActionFooter
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.SegmentItem
import com.cashu.me.ui.components.SegmentedGroup
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.descriptionPreviewLines
import com.cashu.me.ui.components.morphBlur
import com.cashu.me.ui.components.plainTextSemantics
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.components.withHostBreaks
import com.cashu.me.ui.receive.nfc.TapReceiveLook
import com.cashu.me.ui.receive.nfc.TapReceiveSegment
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion

/** The Amount row's value when a request takes any amount. */
internal const val AnyAmountLabel = "Any amount"

/** The Mint row's value when a request takes any mint. */
internal const val AnyMintLabel = "Any mint"

/**
 * What the Cashu Request page shows, worked out by the screen from the
 * request, the wallet and the NFC and Nearby coordinators.
 *
 * @param amount the formatted amount, or null for any amount
 * @param unit the unit row's value ("SAT"), or null when the request has no
 *   unit to change (a quote-backed invoice or address)
 * @param totalReceived the formatted total, or null before the first payment
 * @param tapAction what pressing the Tap segment does in its current look
 * @param canRegenerate only a NUT-18 ecash request can be regenerated in place
 */
@Immutable
internal data class CashuRequestDetailModel(
    val encoded: String,
    val shareSubject: String,
    val tap: TapReceiveLook = TapReceiveLook.Hidden,
    val tapAction: TapAction = TapAction.None,
    val nearby: NearbyReceiveLook = NearbyReceiveLook.Hidden,
    val nearbyState: BitchatReceiveState = BitchatReceiveState(),
    val deliveryNoticeTitle: String? = null,
    val deliveryNoticeMessage: String? = null,
    val amount: String? = null,
    val amountEditable: Boolean = false,
    val mint: String = AnyMintLabel,
    val mintEditable: Boolean = false,
    val unit: String? = null,
    val unitEditable: Boolean = false,
    val description: String? = null,
    val totalReceived: String? = null,
    val regenerateError: String? = null,
    val canRegenerate: Boolean = false,
    val regenerateEnabled: Boolean = true,
)

/** What a press on the Tap segment does. */
internal enum class TapAction { None, AddAmount, OpenNfcSettings }

/** The page's callbacks. */
@Immutable
internal class CashuRequestDetailActions(
    val onEditAmount: () -> Unit = {},
    val onEditMint: () -> Unit = {},
    val onEditUnit: () -> Unit = {},
    val onOpenNfcSettings: () -> Unit = {},
    val nearby: NearbyReceiveActions = NearbyReceiveActions(),
    val onOpenDetails: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onNewRequest: () -> Unit = {},
)

/**
 * The Cashu Request page under its top bar ("go with grouped lists",
 * 2026-12-18): the QR, then two Material 3 Expressive segmented groups. The
 * first says how someone can pay you (Nearby, Tap) and is absent when neither
 * applies; the second says what you are asking for (Amount, Mint, Unit,
 * Description, Total received), label over value, a chevron on what can be
 * changed. "Request details" opens the technical sheet, a failed New Request
 * says so after it, and Copy / New Request stay pinned below.
 *
 * Everything that comes or goes opens and closes in place on the quiet
 * spring, the groups' corners following; values change in place with a
 * cross-fade. [animate] false (while the page is still arriving) lands
 * changes without motion.
 */
@Composable
internal fun CashuRequestDetailBody(
    model: CashuRequestDetailModel,
    actions: CashuRequestDetailActions,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    Column(modifier = modifier.fillMaxSize()) {
        PaymentDetailContent(
            modifier = Modifier.weight(1f),
            endsAboveButtons = true,
            hero = { qrSize ->
                // A new request (New Request, or an edit) cross-fades in where
                // the old one was.
                AnimatedContent(
                    targetState = model.encoded,
                    transitionSpec = { quietFade() using SizeTransform(clip = false) },
                    label = "creq-qr",
                ) { encoded ->
                    QrCard(
                        content = encoded,
                        size = qrSize,
                        shareSubject = model.shareSubject,
                        staticOnly = true,
                        confirmationMessage = "Copied Cashu request",
                    )
                }
            },
        ) {
            // One child, so the details' spacing is this column's own: a block
            // that closes takes its gap with it.
            Column(modifier = Modifier.fillMaxWidth()) {
                PayYouGroup(model = model, actions = actions, animate = animate)
                DeliveryNotice(model = model, animate = animate)
                AskingForGroup(model = model, actions = actions, animate = animate)
                RequestDetailsLink(onClick = actions.onOpenDetails)
                // New Request failed: after the rows, by the actions (iOS places it the same).
                DetailNotes(
                    notes = listOfNotNull(
                        model.regenerateError?.let { DetailNote(text = it, severity = NoticeSeverity.Error) },
                    ),
                )
            }
        }
        DetailActionFooter {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                maxItemsInEachRow = if (LocalConfiguration.current.fontScale > 1.3f) 1 else 2,
            ) {
                SecondaryButton(
                    text = "Copy",
                    onClick = actions.onCopy,
                    // Back where Done was tapped on a reusable
                    // request's receipt, so it settles first.
                    modifier = Modifier.weight(1f).settlesBeforePresses(),
                    compact = true,
                )
                // Quote-backed invoices/addresses cannot be regenerated in
                // place; only a NUT-18 ecash request owns this action.
                if (model.canRegenerate) {
                    SecondaryButton(
                        text = "New Request",
                        onClick = actions.onNewRequest,
                        modifier = Modifier.weight(1f).settlesBeforePresses(),
                        enabled = model.regenerateEnabled,
                        compact = true,
                    )
                }
            }
        }
    }
}

/** Group A, how someone can pay you: Nearby, then Tap. Absent when neither applies. */
@Composable
private fun PayYouGroup(model: CashuRequestDetailModel, actions: CashuRequestDetailActions, animate: Boolean) {
    val nearbyShown = model.nearby != NearbyReceiveLook.Hidden
    val tapShown = model.tap != TapReceiveLook.Hidden
    QuietReveal(visible = nearbyShown || tapShown, animate = animate) {
        SegmentedGroup(
            modifier = Modifier.padding(bottom = CashuTheme.spacing.comfortable),
            animate = animate,
        ) {
            segment(key = "nearby", visible = nearbyShown) { shape ->
                NearbyReceiveSegment(
                    state = model.nearbyState,
                    look = model.nearby,
                    shape = shape,
                    actions = actions.nearby,
                )
            }
            segment(key = "tap", visible = tapShown) { shape ->
                TapReceiveSegment(
                    look = model.tap,
                    shape = shape,
                    onClick = when (model.tapAction) {
                        TapAction.None -> null
                        TapAction.AddAmount -> actions.onEditAmount
                        TapAction.OpenNfcSettings -> actions.onOpenNfcSettings
                    },
                )
            }
        }
    }
}

/** The request can be shared but this wallet won't hear its payments. Between the groups. */
@Composable
private fun DeliveryNotice(model: CashuRequestDetailModel, animate: Boolean) {
    val message = rememberLastNonNull(model.deliveryNoticeMessage)
    val title = rememberLastNonNull(model.deliveryNoticeTitle)
    QuietReveal(visible = model.deliveryNoticeMessage != null, animate = animate) {
        InlineNotice(
            title = title,
            text = message.orEmpty(),
            severity = NoticeSeverity.Caution,
            modifier = Modifier.padding(bottom = CashuTheme.spacing.comfortable),
        )
    }
}

/** Group B, what you are asking for. Every request shows its Amount and Mint. */
@Composable
private fun AskingForGroup(model: CashuRequestDetailModel, actions: CashuRequestDetailActions, animate: Boolean) {
    // A closing row keeps showing what it said.
    val unit = rememberLastNonNull(model.unit)
    val description = rememberLastNonNull(model.description)
    val total = rememberLastNonNull(model.totalReceived)
    SegmentedGroup(animate = animate) {
        segment(key = "amount") { shape ->
            RequestDetailRow(
                label = "Amount",
                shape = shape,
                onClick = actions.onEditAmount.takeIf { model.amountEditable },
            ) {
                RowAmount(model.amount ?: AnyAmountLabel)
            }
        }
        segment(key = "mint") { shape ->
            RequestDetailRow(
                label = "Mint",
                shape = shape,
                onClick = actions.onEditMint.takeIf { model.mintEditable },
            ) {
                RowText(model.mint, hostBreaks = true)
            }
        }
        segment(key = "unit", visible = model.unit != null) { shape ->
            RequestDetailRow(
                label = "Unit",
                shape = shape,
                onClick = actions.onEditUnit.takeIf { model.unitEditable },
            ) {
                RowText(unit.orEmpty())
            }
        }
        segment(key = "description", visible = model.description != null) { shape ->
            DescriptionSegment(description = description.orEmpty(), shape = shape)
        }
        segment(key = "total", visible = model.totalReceived != null) { shape ->
            RequestDetailRow(label = "Total received", shape = shape, onClick = null) {
                RowAmount(total.orEmpty())
            }
        }
    }
}

/**
 * A row of the request: its label over its value, the whole row the button
 * when the value can be changed, with a chevron that fades in and out as it
 * becomes changeable or stops being so. No leading icon (the Iconless-Row
 * Rule).
 */
@Composable
private fun RequestDetailRow(
    label: String,
    shape: Shape,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    value: @Composable () -> Unit,
) {
    SegmentItem(
        shape = shape,
        modifier = modifier,
        onClick = onClick,
        overlineContent = { RowLabel(label) },
        trailingContent = { EditChevron(visible = onClick != null) },
        content = value,
    )
}

@Composable
private fun RowLabel(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Money, in mono digits, through the app's amount cross-fade. */
@Composable
private fun RowAmount(value: String) {
    AmountText(
        text = value,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** A value that changes in place (a mint's name, a unit): a cross-fade masked with `morphBlur`. */
@Composable
private fun RowText(value: String, hostBreaks: Boolean = false) {
    AnimatedContent(
        targetState = value,
        transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
        label = "request-row-value",
    ) { shown ->
        val drawn = if (hostBreaks) withHostBreaks(shown) else shown
        Text(
            text = drawn,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = morphBlur().plainTextSemantics(shown, drawn),
        )
    }
}

@Composable
private fun EditChevron(visible: Boolean) {
    val moves = !rememberReducedMotion()
    AnimatedVisibility(
        visible = visible,
        enter = if (moves) fadeIn(quietSpec()) + expandHorizontally(quietSizeSpec()) else fadeIn(quietSpec()),
        exit = if (moves) fadeOut(quietSpec()) + shrinkHorizontally(quietSizeSpec()) else fadeOut(quietSpec()),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The request's description, read-only. When it runs past its preview lines
 * the whole row opens the full text, and says so with "Read more".
 */
@Composable
private fun DescriptionSegment(description: String, shape: Shape) {
    var overflowing by remember(description) { mutableStateOf(false) }
    var reading by remember(description) { mutableStateOf(false) }
    val preview: @Composable () -> Unit = {
        Text(
            text = description,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = descriptionPreviewLines(),
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { overflowing = it.hasVisualOverflow },
            modifier = Modifier.testTag("payment-description-preview"),
        )
    }
    SegmentItem(
        shape = shape,
        onClick = if (overflowing) ({ reading = true }) else null,
        onClickLabel = ReadMoreLabel.takeIf { overflowing },
        overlineContent = { RowLabel(DescriptionLabel) },
        trailingContent = if (overflowing) {
            {
                Text(
                    text = ReadMoreLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            null
        },
    ) {
        // Short enough to show whole, it can be selected and copied in place.
        if (overflowing) preview() else SelectionContainer { preview() }
    }
    if (reading) {
        DescriptionReaderSheet(label = DescriptionLabel, description = description, onDismiss = { reading = false })
    }
}

private const val DescriptionLabel = "Description"
private const val ReadMoreLabel = "Read more"

/** "Request details ›": a quiet centred text link to the technical sheet. */
@Composable
private fun RequestDetailsLink(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = CashuTheme.spacing.snug),
        contentAlignment = Alignment.Center,
    ) {
        GhostButton(
            onClick = onClick,
            context = TextButtonContext.Compact,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(UiTestTags.HistoryTransactionDetails),
        ) {
            Text("Request details")
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
