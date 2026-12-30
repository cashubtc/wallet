package com.cashu.me.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.cashu.me.format.AmountFormatter
import com.cashu.me.history.TransactionDisplay
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits

// Leading muted directional arrow on a soft circle: iOS `TransactionIcon`'s
// 36pt circle. A Material arrow fills two thirds of its box, so a 20dp icon
// draws about the same arrow as the iOS 16pt symbol.
internal val DirectionIconCircle = 36.dp
private val DirectionIconSize = 20.dp

// iOS rows sit 20pt in from the screen edge (16 list inset + 4 row inset),
// with 14pt between the icon and the title.
internal val LedgerRowHorizontalPadding = 20.dp
internal val LedgerRowIconGap = 14.dp

// iOS pads a row 16pt and puts 4pt between the title and the time, but SF text
// lines are tight. Material's body lines carry more leading, so copying those
// numbers made Android rows about 9dp taller than iOS's. With no extra gap and
// 14dp above and below, a two-line row is iOS's height.
internal val LedgerRowVerticalPadding = 14.dp

data class TransactionRowModel(
    val transaction: WalletTransaction,
    val title: String,
    val timestamp: String,
    val primaryAmount: String,
    val secondaryAmount: String?,
    /**
     * Private mode: the amount becomes fixed asterisks with no sign (the colour
     * stays) and reads "Amount hidden", so the real strings never reach the
     * screen or the semantics tree.
     */
    val amountHidden: Boolean = false,
)

/**
 * Canonical timeline row. Leading muted directional arrow (direction is the
 * arrow's orientation, never colour); kind is named in the title. The amount is
 * the ledger signal: received is green with a plus, sent is primary with no
 * sign, and failed/pending/expired are muted with no sign. Failed uses an X.
 * Status remains in accessibility semantics without adding another visible line.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TransactionRow(
    model: TransactionRowModel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val tx = model.transaction
    val incoming = tx.type == TransactionType.Incoming
    // A transfer between the user's own mints, or a move between Savings and Spending.
    val isTransfer = tx.isOwnTransfer
    val unsettled = tx.isUnsettled
    val amountColor = when {
        unsettled || tx.status == TransactionStatus.Failed -> MaterialTheme.colorScheme.onSurfaceVariant
        // Match iOS TransactionAmountColumn's .green ledger amounts.
        incoming -> CashuTheme.colors.received
        else -> MaterialTheme.colorScheme.onSurface
    }
    val hidden = model.amountHidden
    val amountText = when {
        hidden -> AmountFormatter.HiddenDigits
        tx.status == TransactionStatus.Completed && incoming -> "+${model.primaryAmount}"
        else -> model.primaryAmount
    }
    // An unfunded deposit address has no amount yet: no trailing element, like
    // an any-amount Cashu Request that is still waiting.
    val showsAmount = !tx.isUnfundedAddress
    val semanticAmount = (if (hidden) AmountFormatter.HiddenAmountLabel else amountText).takeIf { showsAmount }
    val semanticParts = listOfNotNull(
        model.title,
        // A transfer is neither; its title already says what it is.
        if (isTransfer) null else if (incoming) "Incoming" else "Outgoing",
        tx.displayStatusText,
        semanticAmount,
        model.secondaryAmount?.takeIf { showsAmount && !hidden },
        model.timestamp,
    )
    // The row's own description already says "Amount hidden"; keep the
    // fading-out digits from being read alongside it. On a wrapper, not on
    // the text: on the text itself it would also drop the text's own
    // semantics, so the hidden "****" could no longer be found in the tree.
    val amountSemantics = if (hidden) Modifier.clearAndSetSemantics {} else Modifier
    LedgerRowLayout(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = semanticParts.joinToString(", ")
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
            )
            .padding(horizontal = LedgerRowHorizontalPadding, vertical = LedgerRowVerticalPadding),
        icon = {
            DirectionIcon(incoming = incoming, isTransfer = isTransfer, isFailed = tx.showsFailure)
        },
        title = {
            Text(
                text = model.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (LocalDensity.current.fontScale >= LedgerLargeTextScale) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        subtitle = {
            Text(
                // A deposit still on its way says so where its time sits; the time
                // stays in the spoken label (iOS `TransactionRowView` parity).
                text = TransactionDisplay.rowSubtitle(tx, model.timestamp),
                style = CashuTheme.type.metadata,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        amount = {
            if (showsAmount) Box(amountSemantics) {
                AmountText(
                    text = amountText,
                    style = MaterialTheme.typography.bodyLarge
                        .copy(fontWeight = FontWeight.Medium)
                        .withMonoDigits(),
                    color = amountColor,
                    animated = false,
                    rollDigits = true,
                    maxLines = 1,
                )
            }
        },
        secondaryAmount = {
            if (showsAmount && model.secondaryAmount != null) Box(amountSemantics) {
                AmountText(
                    // A no-break space, not nothing: the line keeps its height
                    // and the fiat value fades out rather than snapping away.
                    text = if (hidden) "\u00A0" else model.secondaryAmount,
                    style = MaterialTheme.typography.bodyMedium
                        .copy(fontWeight = FontWeight.Normal)
                        .withMonoDigits(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    animated = false,
                    maxLines = 1,
                )
            }
        },
    )
}

/** The text size from which ledger rows stack and titles get two lines (iOS: the accessibility sizes). */
internal const val LedgerLargeTextScale = 1.3f

/**
 * A ledger row's parts: the icon, the title over the time, and the amount over
 * its fiat value at the end (iOS `TransactionRowView`). The amount and the time are
 * never cut short: the title gives way first, ending in an ellipsis. When even
 * the time can't fit beside the amount (a big amount on a small phone, or the
 * largest text), the amount moves under the time, at the start, and the title
 * takes the whole width.
 */
@Composable
internal fun LedgerRowLayout(
    icon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    subtitle: @Composable () -> Unit,
    amount: @Composable () -> Unit,
    secondaryAmount: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gap = LedgerRowIconGap
    val stackedGap = CashuTheme.spacing.micro
    Layout(
        contents = listOf(icon, title, subtitle, amount, secondaryAmount),
        modifier = modifier,
    ) { slots, constraints ->
        val (iconSlot, titleSlot, subtitleSlot, amountSlot, secondarySlot) = slots
        val width = constraints.maxWidth
        val gapPx = gap.roundToPx()
        val loose = Constraints(maxWidth = width)
        val iconPlaceable = iconSlot.firstOrNull()?.measure(loose)
        val iconWidth = iconPlaceable?.width ?: 0
        val textStart = iconWidth + gapPx
        val textRoom = (width - textStart).coerceAtLeast(0)

        val amountPlaceables = (amountSlot + secondarySlot).map { it.measure(Constraints(maxWidth = textRoom)) }
        val amountWidth = amountPlaceables.maxOfOrNull { it.width } ?: 0
        val besideRoom = textRoom - if (amountWidth > 0) amountWidth + gapPx else 0
        val subtitleNeeds = subtitleSlot.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        // At large text the amount always moves under the time and the title
        // takes the whole width, as iOS does at the accessibility sizes;
        // beside it the title was cut to a word ("Lightning …").
        val stacked = fontScale >= LedgerLargeTextScale || besideRoom < subtitleNeeds

        val textWidth = if (stacked) textRoom else besideRoom.coerceAtLeast(0)
        val textConstraints = Constraints(maxWidth = textWidth)
        val titlePlaceables = titleSlot.map { it.measure(textConstraints) }
        val subtitlePlaceables = subtitleSlot.map { it.measure(textConstraints) }
        val textPlaceables = titlePlaceables + subtitlePlaceables
        val textHeight = textPlaceables.sumOf { it.height }
        val amountHeight = amountPlaceables.sumOf { it.height }
        val iconHeight = iconPlaceable?.height ?: 0

        if (stacked) {
            val amountTop = textHeight + if (amountHeight > 0) stackedGap.roundToPx() else 0
            val height = maxOf(iconHeight, amountTop + amountHeight)
            layout(width, height) {
                // The icon sits on the title's first line, as it sits on the row's middle beside.
                val firstLine = titlePlaceables.firstOrNull()?.height ?: iconHeight
                iconPlaceable?.placeRelative(0, ((firstLine - iconHeight) / 2).coerceAtLeast(0))
                var y = 0
                textPlaceables.forEach { it.placeRelative(textStart, y); y += it.height }
                y = amountTop
                amountPlaceables.forEach { it.placeRelative(textStart, y); y += it.height }
            }
        } else {
            val height = maxOf(iconHeight, textHeight, amountHeight)
            layout(width, height) {
                iconPlaceable?.placeRelative(0, (height - iconHeight) / 2)
                var y = (height - textHeight) / 2
                textPlaceables.forEach { it.placeRelative(textStart, y); y += it.height }
                y = (height - amountHeight) / 2
                amountPlaceables.forEach { it.placeRelative(width - it.width, y); y += it.height }
            }
        }
    }
}

/**
 * Muted directional arrow, or failure X, on a soft neutral circle (iOS
 * TransactionIcon). A transfer between the user's own mints is neither
 * received nor sent, so it takes a two-way arrow.
 */
@Composable
internal fun DirectionIcon(incoming: Boolean, isTransfer: Boolean = false, isFailed: Boolean = false) {
    val (glyph, description) = when {
        // The row already announces failure; keep the X decorative.
        isFailed -> Icons.Filled.Close to null
        // The title already opens with "Transfer"; the glyph adds nothing to hear.
        isTransfer -> Icons.Filled.SwapHoriz to null
        incoming -> Icons.Filled.ArrowDownward to "Incoming"
        else -> Icons.Filled.ArrowUpward to "Outgoing"
    }
    Box(
        modifier = Modifier
            .size(DirectionIconCircle)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = glyph,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(DirectionIconSize)
                .then(if (isFailed) Modifier.testTag("transaction-failure-icon") else Modifier),
        )
    }
}
