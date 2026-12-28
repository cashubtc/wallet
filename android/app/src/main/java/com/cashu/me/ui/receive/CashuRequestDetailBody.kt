package com.cashu.me.ui.receive

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.sp
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.ui.bitchat.NearbyReceiveRadar
import com.cashu.me.ui.bitchat.NearbyReceiveActions
import com.cashu.me.ui.bitchat.NearbyReceiveLook
import com.cashu.me.ui.bitchat.connectedLine
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.DetailActionFooter
import com.cashu.me.ui.components.DetailBadge
import com.cashu.me.ui.components.DetailBadges
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNoteText
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.DetailRowMinHeight
import com.cashu.me.ui.components.DisclosureRow
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.LocalActivityDetailPage
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.detailRowColumn
import com.cashu.me.ui.components.lineWithAction
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.receive.nfc.TapReceiveCopy
import com.cashu.me.ui.receive.nfc.TapReceiveLook
import com.cashu.me.ui.receive.nfc.TapReceivePillTag
import com.cashu.me.ui.receive.nfc.supportingLine
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.quietFade

/** The Amount row's value when a request takes any amount and can't be given one. */
internal const val AnyAmountLabel = "Any amount"

/** The Mint row's value when a request takes any mint. */
internal const val AnyMintLabel = "Any mint"

/** The badge for a request or reusable invoice that has no amount and can be given one. */
internal const val SetAmountAction = "Set an amount"

/**
 * What the Cashu Request page shows, worked out by the screen from the
 * request, the wallet and the NFC and Nearby coordinators.
 *
 * @param amount the formatted amount, or null for any amount
 * @param mint the mint's name, or null for any mint
 * @param unit the unit row's value ("SAT"), or null when there is nothing to
 *   say: a mint with one unit, which the amount already reads in, or a
 *   quote-backed invoice or address
 * @param totalReceived the formatted total, or null before the first payment
 * @param canRegenerate only a NUT-18 ecash request can be regenerated in place
 */
@Immutable
internal data class CashuRequestDetailModel(
    val encoded: String,
    val shareSubject: String,
    val tap: TapReceiveLook = TapReceiveLook.Hidden,
    val nearby: NearbyReceiveLook = NearbyReceiveLook.Hidden,
    val nearbyState: BitchatReceiveState = BitchatReceiveState(),
    val deliveryNoticeTitle: String? = null,
    val deliveryNoticeMessage: String? = null,
    val amount: String? = null,
    val amountEditable: Boolean = false,
    val mint: String? = null,
    val mintEditable: Boolean = false,
    val unit: String? = null,
    val unitEditable: Boolean = false,
    val description: String? = null,
    val totalReceived: String? = null,
    val regenerateError: String? = null,
    val canRegenerate: Boolean = false,
    val regenerateEnabled: Boolean = true,
) {
    /** No amount yet, and it can be given one: a badge asks for it and there is no Amount row. */
    val asksForAmount: Boolean get() = amount == null && amountEditable
}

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
 * The Cashu Request page under its top bar, in the app's shared detail rows
 * (as the Lightning and on-chain requests, History and the reviews): the QR,
 * the delivery notice, Nearby's line ("Visible nearby as {name}", which edits
 * the name, or "{sender} connected"; without Bluetooth it says what is missing
 * and fixes it) and what comes next, the button that sets an amount or what Tap
 * says, then the rows, label on the left and value on the right, a chevron on
 * what can be changed. Details opens the technical sheet, a failed New Request
 * says so after the rows, and Copy / New Request stay pinned below.
 *
 * Lines and rows that come or go open and close in place on the quiet spring. [animate]
 * false (while the page is still arriving) lands changes without motion.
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
            // Reopened from History the code keeps its full size and the rows
            // scroll; a request just made in Receive still fits its window.
            fitsContent = LocalActivityDetailPage.current,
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
            // One child, so the details' spacing is this column's own: a line
            // that closes takes its gap with it.
            Column(modifier = Modifier.fillMaxWidth()) {
                // Whether the request can be paid at all comes first, under
                // the code it is about (iOS orders it the same).
                DeliveryNotice(model = model, animate = animate)
                NearbyRadarSection(model = model, actions = actions.nearby, animate = animate)
                RequestBadge(model = model, actions = actions, animate = animate)
                RequestRows(model = model, actions = actions, animate = animate)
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

/**
 * Nearby's radar, centred under the QR: whether payers can see this phone and
 * by what name, and the way to change either ([NearbyReceiveRadar]). A closing
 * radar keeps the face it had.
 */
@Composable
private fun NearbyRadarSection(model: CashuRequestDetailModel, actions: NearbyReceiveActions, animate: Boolean) {
    val look = rememberLastNonNull(model.nearby.takeIf { it != NearbyReceiveLook.Hidden }) ?: NearbyReceiveLook.Visible
    QuietReveal(visible = model.nearby != NearbyReceiveLook.Hidden, animate = animate) {
        NearbyReceiveRadar(
            look = look,
            name = model.nearbyState.localNickname,
            connectedLine = model.nearbyState.connectedLine(),
            actions = actions,
        )
    }
}

/**
 * What comes next, under the code. While the request has no amount and can be
 * given one, the button that sets it, as on iOS; Tap waits for an amount too,
 * so until then it has nothing of its own to say. After that, Tap: how to take
 * the payment, or what is missing. The two trade places where they are, on a
 * line of one height, so the rows under them don't move for it.
 */
@Composable
private fun RequestBadge(model: CashuRequestDetailModel, actions: CashuRequestDetailActions, animate: Boolean) {
    val face = when {
        model.asksForAmount -> RequestBadgeFace.SetAmount
        model.tap.supportingLine() != null -> RequestBadgeFace.Tap(model.tap)
        else -> null
    }
    // A closing badge keeps showing what it said.
    val shown = rememberLastNonNull(face)
    QuietReveal(visible = face != null, animate = animate) {
        DetailBadges {
            AnimatedContent(
                targetState = shown,
                // Here and not on the face, so TalkBack says the next one.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    val swap = if (animate) fadeThrough() else EnterTransition.None togetherWith ExitTransition.None
                    swap using SizeTransform(clip = false)
                },
                label = "creq-badge",
            ) { badge ->
                when (badge) {
                    RequestBadgeFace.SetAmount -> DetailBadge(SetAmountAction, onClick = actions.onEditAmount)
                    is RequestBadgeFace.Tap -> TapLine(badge.look, onOpenNfcSettings = actions.onOpenNfcSettings)
                    null -> Unit
                }
            }
        }
    }
}

/** What [RequestBadge] shows: the button that sets the amount, or what Tap says. */
private sealed interface RequestBadgeFace {
    data object SetAmount : RequestBadgeFace
    data class Tap(val look: TapReceiveLook) : RequestBadgeFace
}

/**
 * What Tap says, set on the page like Nearby's line over it: a small glyph and
 * grey words. A ground would make it look like a button that is switched off.
 * With NFC off the line is the button that opens the phone's switch for it, as
 * Nearby's is when Bluetooth is off.
 */
@Composable
private fun TapLine(look: TapReceiveLook, onOpenNfcSettings: () -> Unit) {
    val isNfcOff = look == TapReceiveLook.NfcOff
    Row(
        modifier = Modifier
            .testTag(TapReceivePillTag)
            .then(
                if (isNfcOff) {
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClickLabel = TapReceiveCopy.NfcOffHint, role = Role.Button, onClick = onOpenNfcSettings)
                        .heightIn(min = DetailRowMinHeight)
                        .padding(horizontal = CashuTheme.spacing.snug)
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Nfc,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            // Grows with the words, as Nearby's rings do.
            modifier = Modifier.size(with(LocalDensity.current) { 18.sp.toDp() }),
        )
        Text(
            text = if (isNfcOff) {
                lineWithAction(TapReceiveCopy.NfcOff, TapReceiveCopy.NfcOffAction)
            } else {
                AnnotatedString(look.supportingLine().orEmpty())
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The request can be shared but this wallet won't hear its payments. Said
 * first, before the rows, in the rows' note style: no glyph, the tier in the
 * title's ink (iOS draws it the same).
 */
@Composable
private fun DeliveryNotice(model: CashuRequestDetailModel, animate: Boolean) {
    val message = rememberLastNonNull(model.deliveryNoticeMessage)
    val title = rememberLastNonNull(model.deliveryNoticeTitle)
    QuietReveal(visible = model.deliveryNoticeMessage != null, animate = animate) {
        DetailNoteText(
            note = DetailNote(text = message.orEmpty(), severity = NoticeSeverity.Caution, title = title),
            // In the rows' column, on their edge.
            modifier = Modifier
                .detailRowColumn()
                .padding(bottom = CashuTheme.spacing.comfortable),
        )
    }
}

/**
 * The request's facts in the shared rows: Amount, Mint, Unit when there is one
 * to choose, the description, the total received, then Details. A chevron marks
 * what can be changed. An amount that can still be added has no row, only its
 * badge ([RequestBadge]); one that can't reads "Any amount". A request open to
 * every mint reads "Any mint".
 *
 * A row that comes or goes (Amount, Unit, Description, Total received) opens
 * and closes in place with [QuietReveal], as iOS reveals its rows; a closing
 * row keeps showing what it said. [animate] false (the page still arriving)
 * lands all of it without motion.
 */
@Composable
private fun RequestRows(
    model: CashuRequestDetailModel,
    actions: CashuRequestDetailActions,
    animate: Boolean,
) {
    val amount = rememberLastNonNull((model.amount ?: AnyAmountLabel).takeUnless { model.asksForAmount })
    val unit = rememberLastNonNull(model.unit)
    val description = rememberLastNonNull(model.description)
    val total = rememberLastNonNull(model.totalReceived)
    DetailRowGroup {
        QuietReveal(visible = !model.asksForAmount, animate = animate) {
            InspectorRow(
                label = "Amount",
                value = amount.orEmpty(),
                valueMonospaced = amount != AnyAmountLabel,
                rollsDigits = true,
                editable = model.amountEditable,
                onClick = actions.onEditAmount.takeIf { model.amountEditable },
            )
        }
        InspectorRow(
            label = "Mint",
            value = model.mint ?: AnyMintLabel,
            editable = model.mintEditable,
            onClick = actions.onEditMint.takeIf { model.mintEditable },
        )
        QuietReveal(visible = model.unit != null, animate = animate) {
            InspectorRow(
                label = "Unit",
                value = unit.orEmpty(),
                editable = model.unitEditable,
                onClick = actions.onEditUnit.takeIf { model.unitEditable },
            )
        }
        QuietReveal(visible = model.description != null, animate = animate) {
            DescriptionDetailRow(description.orEmpty())
        }
        QuietReveal(visible = model.totalReceived != null, animate = animate) {
            InspectorRow(
                label = "Total received",
                value = total.orEmpty(),
                valueMonospaced = true,
                rollsDigits = true,
            )
        }
        // One line at every text size, as on the other request pages: an
        // InspectorRow with no value stacked its chevron under the label.
        DisclosureRow(
            label = "Details",
            onClick = actions.onOpenDetails,
            modifier = Modifier.testTag(UiTestTags.HistoryTransactionDetails),
        )
    }
}
