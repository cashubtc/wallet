package com.cashu.me.ui.receive

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.ui.bitchat.NearbyReceiveRadar
import com.cashu.me.ui.bitchat.NearbyReceiveActions
import com.cashu.me.ui.bitchat.NearbyReceiveLook
import com.cashu.me.ui.bitchat.connectedLine
import com.cashu.me.ui.components.DetailChip
import com.cashu.me.ui.components.DetailChips
import com.cashu.me.ui.components.DetailLine
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailQuote
import com.cashu.me.ui.components.DetailsChip
import com.cashu.me.ui.components.ReachLine
import com.cashu.me.ui.components.appendAction
import com.cashu.me.ui.components.detailLineColumn
import com.cashu.me.ui.components.detailQuoteLine
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.components.DetailActionFooter
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNoteText
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentDetailContent
import com.cashu.me.ui.components.LocalActivityDetailPage
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.receive.nfc.TapReceiveLook
import com.cashu.me.ui.receive.nfc.TapReceiveLineTag
import com.cashu.me.ui.receive.nfc.actionWords
import com.cashu.me.ui.receive.nfc.supportingLine
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec

/**
 * What the Cashu Request page shows, worked out by the screen from the
 * request, the wallet and the NFC and Nearby coordinators.
 *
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
    val facts: CashuRequestFacts = CashuRequestFacts(),
    val regenerateError: String? = null,
    val canRegenerate: Boolean = false,
    val regenerateEnabled: Boolean = true,
)

/** What a press on the Tap line does. */
internal enum class TapAction { None, AddAmount, OpenNfcSettings }

/** The page's callbacks. */
@Immutable
internal class CashuRequestDetailActions(
    val onEdit: (CashuRequestChoice.Field) -> Unit = {},
    val onOpenNfcSettings: () -> Unit = {},
    val nearby: NearbyReceiveActions = NearbyReceiveActions(),
    val onOpenDetails: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onNewRequest: () -> Unit = {},
)

/**
 * The Cashu Request page under its top bar: the QR, the delivery notice,
 * Nearby's line ("Visible nearby as" your name, or "{sender} connected") and
 * the tap line, what can be changed or opened on chips, what there is to know
 * in centred lines, and why New Request failed. Copy / New Request stay pinned
 * below. iOS: `CashuRequestInspectorDetails`.
 *
 * What comes or goes opens and closes in place on the quiet spring. [animate]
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
            // Reopened from History the code keeps its full size and the
            // details scroll; a request just made in Receive still fits its window.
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
                TapLine(model = model, actions = actions, animate = animate)
                RequestChips(facts = model.facts, actions = actions, animate = animate)
                RequestLines(facts = model.facts, animate = animate)
                // New Request failed: said last, by the actions (iOS places it the same).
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
 * Nearby's radar, centred under the QR: whether payers can see this phone,
 * and the way to fix it when they can't ([NearbyReceiveRadar]). A closing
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
 * Receiving by tap, as a line of its own under Nearby's: the NFC mark and what
 * to do. While something is missing (an amount, NFC itself) the line is the way
 * to fix it.
 */
@Composable
private fun TapLine(model: CashuRequestDetailModel, actions: CashuRequestDetailActions, animate: Boolean) {
    val look = rememberLastNonNull(model.tap.takeIf { it != TapReceiveLook.Hidden }) ?: TapReceiveLook.Ready
    val onClick = when (model.tapAction) {
        TapAction.None -> null
        TapAction.AddAmount -> { { actions.onEdit(CashuRequestChoice.Field.Amount) } }
        TapAction.OpenNfcSettings -> actions.onOpenNfcSettings
    }
    val ink = MaterialTheme.colorScheme.onSurface
    QuietReveal(visible = model.tap != TapReceiveLook.Hidden, animate = animate) {
        ReachLine(
            line = buildAnnotatedString {
                val words = look.supportingLine()
                val action = look.actionWords()?.takeIf { onClick != null }.orEmpty()
                if (action.isNotEmpty()) appendAction(action, ink)
                append(words.removePrefix(action))
            },
            tag = TapReceiveLineTag,
            onClickLabel = look.actionWords(),
            onClick = onClick,
        ) { mark ->
            Icon(
                imageVector = Icons.Outlined.Nfc,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = mark,
            )
        }
    }
}

/**
 * The request can be shared but this wallet won't hear its payments. Said
 * first, in the lines' own note style: centred, no glyph, the tier in the
 * title's ink (iOS draws it the same).
 */
@Composable
private fun DeliveryNotice(model: CashuRequestDetailModel, animate: Boolean) {
    val message = rememberLastNonNull(model.deliveryNoticeMessage)
    val title = rememberLastNonNull(model.deliveryNoticeTitle)
    QuietReveal(visible = model.deliveryNoticeMessage != null, animate = animate) {
        DetailNoteText(
            note = DetailNote(text = message.orEmpty(), severity = NoticeSeverity.Caution, title = title),
            modifier = Modifier.detailLineColumn().padding(bottom = CashuTheme.spacing.default),
        )
    }
}

/**
 * What can be changed, then Details. A chip arriving or leaving (Unit, with a
 * mint that has several) eases the height it takes.
 */
@Composable
private fun RequestChips(facts: CashuRequestFacts, actions: CashuRequestDetailActions, animate: Boolean) {
    DetailChips(modifier = if (animate) Modifier.animateContentSize(quietSizeSpec()) else Modifier) {
        facts.choices.forEach { choice ->
            key(choice.field) {
                val label = choice.field.label
                DetailChip(
                    title = choice.title,
                    onClick = { actions.onEdit(choice.field) },
                    trailingIcon = Icons.Outlined.Edit,
                    label = label.takeUnless { choice.isPrompt },
                    onClickLabel = "Edit the ${label.lowercase()}",
                    enabled = facts.choicesEnabled,
                    rollsDigits = choice.field == CashuRequestChoice.Field.Amount,
                )
            }
        }
        DetailsChip(onClick = actions.onOpenDetails)
    }
}

/**
 * What there is to know: how a request that can't be changed is paid, its
 * description, and what it has received. A line that comes or goes opens and
 * closes in place, and a closing one keeps showing what it said.
 */
@Composable
private fun RequestLines(facts: CashuRequestFacts, animate: Boolean) {
    val line = rememberLastNonNull(facts.line).orEmpty()
    val description = rememberLastNonNull(facts.description).orEmpty()
    val received = rememberLastNonNull(facts.received).orEmpty()
    // With the touch room under the chips this is 12 dp from their faces.
    DetailLines(topGap = CashuTheme.spacing.snug) {
        QuietReveal(visible = facts.line != null, animate = animate) { DetailLine(line) }
        QuietReveal(visible = facts.description != null, modifier = Modifier.detailQuoteLine(), animate = animate) {
            DetailQuote(description)
        }
        QuietReveal(visible = facts.received != null, animate = animate) { DetailLine(received) }
    }
}
