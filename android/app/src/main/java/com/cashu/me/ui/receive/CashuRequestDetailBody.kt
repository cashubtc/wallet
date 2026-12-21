package com.cashu.me.ui.receive

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.ui.bitchat.BitchatCopy
import com.cashu.me.ui.bitchat.BreathingDot
import com.cashu.me.ui.bitchat.NearbyReceiveActions
import com.cashu.me.ui.bitchat.NearbyReceiveLook
import com.cashu.me.ui.bitchat.connectedLine
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.components.DescriptionDetailRow
import com.cashu.me.ui.components.DetailActionFooter
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNoteText
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.DisclosureRow
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.LocalActivityDetailPage
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.detailGroupWidth
import com.cashu.me.ui.components.morphBlur
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.receive.nfc.TapReceiveLook
import com.cashu.me.ui.receive.nfc.TapReceivePillTag
import com.cashu.me.ui.receive.nfc.supportingLine
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec

/** The Amount row's value when a request takes any amount and it can't be changed. */
internal const val AnyAmountLabel = "Any amount"

/** The Mint row's value when a request takes any mint and it can't be changed. */
internal const val AnyMintLabel = "Any mint"

/** The Amount row, while it can be changed and no amount is set. */
internal const val SetAmountAction = "Set an amount"

/** The Mint row, while it can be changed and the request takes any mint. */
internal const val ChooseMintAction = "Choose a mint"

/**
 * What the Cashu Request page shows, worked out by the screen from the
 * request, the wallet and the NFC and Nearby coordinators.
 *
 * @param amount the formatted amount, or null for any amount
 * @param mint the mint's name, or null for any mint
 * @param unit the unit row's value ("SAT"), or null when the request has no
 *   unit to change (a quote-backed invoice or address)
 * @param totalReceived the formatted total, or null before the first payment
 * @param tapAction what pressing the Tap line does in its current look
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
    val mint: String? = null,
    val mintEditable: Boolean = false,
    val unit: String? = null,
    val unitEditable: Boolean = false,
    val description: String? = null,
    val totalReceived: String? = null,
    val regenerateError: String? = null,
    val canRegenerate: Boolean = false,
    val regenerateEnabled: Boolean = true,
)

/** What a press on the Tap line does. */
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
 * The Cashu Request page under its top bar, in the app's shared detail rows
 * (as the Lightning and on-chain requests, History and the reviews): the QR,
 * the delivery notice, Nearby's status line ("Visible nearby", or "{sender}
 * connected") and the Tap pill, and the rows in one grouped box, label on
 * the left and value on the right, a pencil on what can be changed. Nearby's
 * name is the first row; without Bluetooth that row says what is missing and
 * fixes it.
 * Details opens the technical sheet, a failed New Request says so after the
 * rows, and Copy / New Request stay pinned below.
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
                NearbyStatusLine(model = model, animate = animate)
                TapPill(model = model, actions = actions, animate = animate)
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
 * Nearby's status, unboxed and centred under the QR: the dot and "Visible
 * nearby", or "{sender} connected" with the dot still while a payer is on the
 * line. Only while this phone is visible; the Bluetooth setup states say what
 * is missing in the Nearby row instead.
 */
@Composable
private fun NearbyStatusLine(model: CashuRequestDetailModel, animate: Boolean) {
    val connected = model.nearbyState.connectedLine()
    QuietReveal(visible = model.nearby == NearbyReceiveLook.Visible, animate = animate) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = CashuTheme.spacing.default)
                .testTag("bitchatReceiveIndicator")
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BreathingDot(breathes = connected == null)
            Spacer(Modifier.width(CashuTheme.spacing.tight))
            AnimatedContent(
                targetState = connected ?: BitchatCopy.VisibleNearby,
                transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
                label = "nearby-status",
            ) { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = morphBlur().then(
                        if (connected != null) Modifier.testTag("bitchatReceiveConnected") else Modifier,
                    ),
                )
            }
        }
    }
}

/**
 * "Receive by tap" as main drew it: a small centred pill with the NFC glyph
 * and what to do. The pill is the way to fix it when it can't take a tap yet
 * (add an amount, turn NFC on).
 */
@Composable
private fun TapPill(model: CashuRequestDetailModel, actions: CashuRequestDetailActions, animate: Boolean) {
    val look = rememberLastNonNull(model.tap.takeIf { it != TapReceiveLook.Hidden }) ?: TapReceiveLook.Ready
    val onClick = when (model.tapAction) {
        TapAction.None -> null
        TapAction.AddAmount -> actions.onEditAmount
        TapAction.OpenNfcSettings -> actions.onOpenNfcSettings
    }
    QuietReveal(visible = model.tap != TapReceiveLook.Hidden, animate = animate) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = CashuTheme.spacing.default),
            contentAlignment = Alignment.Center,
        ) {
            val content: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.snug,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Nfc,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    AnimatedContent(
                        targetState = look.supportingLine(),
                        transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
                        label = "tap-pill",
                    ) { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = morphBlur(),
                        )
                    }
                }
            }
            val pillModifier = Modifier
                .testTag(TapReceivePillTag)
                .semantics { liveRegion = LiveRegionMode.Polite }
            if (onClick != null) {
                Surface(
                    onClick = onClick,
                    modifier = pillModifier,
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    content = content,
                )
            } else {
                Surface(
                    modifier = pillModifier,
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    content = content,
                )
            }
        }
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
            // As wide as the rows' box, its text lined up with the row labels in it.
            modifier = Modifier
                .detailGroupWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.comfortable),
        )
    }
}

/**
 * The request's facts in the shared rows, in one box: Nearby's name (or what
 * Bluetooth needs), Amount, Mint, Unit, the description, the total received,
 * then Details. A pencil marks what can be changed. An Amount or Mint that can
 * be changed and is not set is the action that sets it ("Set an amount",
 * "Choose a mint"); while it can't be changed it reads "Any amount" or "Any mint".
 *
 * A row that comes or goes (Nearby, Unit, Description, Total received) opens
 * and closes in place with [QuietReveal], its hairline fading with it, as iOS
 * reveals its rows; a closing row keeps showing what it said. An Amount or
 * Mint trading its action for a value cross-fades in place. [animate] false
 * (the page still arriving) lands all of it without motion.
 */
@Composable
private fun RequestRows(
    model: CashuRequestDetailModel,
    actions: CashuRequestDetailActions,
    animate: Boolean,
) {
    val unit = rememberLastNonNull(model.unit)
    val description = rememberLastNonNull(model.description)
    val total = rememberLastNonNull(model.totalReceived)
    DetailRowGroup {
        QuietReveal(visible = model.nearby != NearbyReceiveLook.Hidden, animate = animate) {
            NearbyRow(model = model, actions = actions.nearby, animate = animate)
        }
        SwapsInPlace(target = model.amount == null, animate = animate, label = "creq-amount-row") { unset ->
            InspectorRow(
                label = "Amount",
                value = model.amount ?: AnyAmountLabel,
                valueMonospaced = model.amount != null,
                editable = model.amountEditable,
                onClick = actions.onEditAmount.takeIf { model.amountEditable },
                unsetAction = SetAmountAction.takeIf { unset },
            )
        }
        SwapsInPlace(target = model.mint == null, animate = animate, label = "creq-mint-row") { unset ->
            InspectorRow(
                label = "Mint",
                value = model.mint ?: AnyMintLabel,
                editable = model.mintEditable,
                onClick = actions.onEditMint.takeIf { model.mintEditable },
                unsetAction = ChooseMintAction.takeIf { unset },
            )
        }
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

/**
 * One row whose face changes in place: the old face fades out as the new one
 * fades in, the row easing to the new height on the quiet spring.
 */
@Composable
private fun <T> SwapsInPlace(
    target: T,
    animate: Boolean,
    label: String,
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = target,
        transitionSpec = {
            if (animate) {
                quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() }
            } else {
                (EnterTransition.None togetherWith ExitTransition.None) using null
            }
        },
        label = label,
    ) { face -> content(face) }
}

/**
 * Nearby's row. Visible, it is your name as payers see it, with the pencil
 * (Edit rests while a payer is connected, as on iOS). Without Bluetooth it
 * says what is missing and the row fixes it. The faces trade places in one
 * spot; a closing row keeps the face it had.
 */
@Composable
private fun NearbyRow(model: CashuRequestDetailModel, actions: NearbyReceiveActions, animate: Boolean) {
    val look = rememberLastNonNull(model.nearby.takeIf { it != NearbyReceiveLook.Hidden }) ?: return
    SwapsInPlace(target = look, animate = animate, label = "creq-nearby-row") { face ->
        NearbyRowFace(look = face, model = model, actions = actions)
    }
}

@Composable
private fun NearbyRowFace(look: NearbyReceiveLook, model: CashuRequestDetailModel, actions: NearbyReceiveActions) {
    when (look) {
        NearbyReceiveLook.Visible -> {
            val editable = model.nearbyState.connectedLine() == null
            InspectorRow(
                label = BitchatCopy.NearbyNameLabel,
                value = model.nearbyState.localNickname,
                editable = editable,
                onClick = actions.onEditName.takeIf { editable },
                onClickLabel = BitchatCopy.Edit.takeIf { editable },
                modifier = Modifier.testTag("bitchatEditName"),
            )
        }
        NearbyReceiveLook.NeedsPermission -> InspectorRow(
            label = BitchatCopy.NearbyLabel,
            value = BitchatCopy.AllowBluetoothValue,
            onClick = actions.onEnableBluetooth,
            // What the row does, said in full (iOS reads it as the hint).
            onClickLabel = BitchatCopy.AllowBluetooth,
            trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        )
        NearbyReceiveLook.BluetoothOff -> InspectorRow(
            label = BitchatCopy.NearbyLabel,
            value = BitchatCopy.TurnOnBluetoothValue,
            onClick = actions.onOpenBluetoothSettings,
            onClickLabel = BitchatCopy.TurnOnBluetooth,
            trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        )
        NearbyReceiveLook.LocationOff -> InspectorRow(
            label = BitchatCopy.NearbyLabel,
            value = BitchatCopy.TurnOnLocationValue,
            onClick = actions.onOpenBluetoothSettings,
            onClickLabel = BitchatCopy.TurnOnLocation,
            trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        )
        NearbyReceiveLook.Hidden -> Unit
    }
}
