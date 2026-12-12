package com.cashu.me.ui.rails

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.theme.CashuTheme

/** One row of a [PaymentChoiceSheet]. */
data class PaymentChoiceRow(
    val id: String,
    val title: String,
    /** One secondary line under the title. */
    val supporting: String? = null,
    /** A quiet trailing fact (a fee, a rate). */
    val trailing: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    /** Replaces what TalkBack reads for the row, when its text doesn't read well aloud. */
    val contentDescription: String? = null,
    /** The row's test tag; its [id] when null. */
    val tag: String? = null,
)

/** A row under the choices that opens something deeper (Custom, Coins). */
data class PaymentChoiceLink(
    val id: String,
    val title: String,
    /** What it is set to now ("5 sat/vB", "Automatic"). */
    val value: String? = null,
    /** What TalkBack says a double tap does. */
    val actionLabel: String? = null,
    /** The link's test tag; its [id] when null. */
    val tag: String? = null,
)

/**
 * The one sheet every payment choice uses (docs/product/onchain-wallet.md §9:
 * source, speed): a Material bottom sheet with a centered title that hugs its
 * rows, a check on the current choice, an optional group of deeper links
 * under a hairline and one footnote. Picking a row or a link closes the
 * sheet, then [onPick] or [onLink] runs with its id.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentChoiceSheet(
    title: String,
    rows: List<PaymentChoiceRow>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    links: List<PaymentChoiceLink> = emptyList(),
    onLink: (String) -> Unit = {},
    footnote: String? = null,
    tag: String = PaymentChoiceTags.List,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            PaymentChoiceList(
                title = title,
                rows = rows,
                onPick = { id -> dismiss { onPick(id) } },
                links = links,
                onLink = { id -> dismiss { onLink(id) } },
                footnote = footnote,
                tag = tag,
                modifier = Modifier.navigationBarsPadding(),
            )
        }
    }
}

/**
 * The sheet's content: its title, one [ListItem] per choice, the links and
 * the footnote. The rows scroll under the title when large text outgrows the
 * screen.
 */
@Composable
internal fun PaymentChoiceList(
    title: String,
    rows: List<PaymentChoiceRow>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    links: List<PaymentChoiceLink> = emptyList(),
    onLink: (String) -> Unit = {},
    footnote: String? = null,
    tag: String = PaymentChoiceTags.List,
) {
    val haptics = rememberWalletHaptics()
    Column(modifier = modifier.fillMaxWidth().testTag(tag)) {
        FlowSheetTitle(title = title)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                rows.forEach { row ->
                    ChoiceItem(
                        row = row,
                        onClick = {
                            haptics.perform(WalletHaptic.Selection)
                            onPick(row.id)
                        },
                    )
                }
            }
            if (links.isNotEmpty()) {
                HorizontalDivider(
                    thickness = ChoiceHairline,
                    color = CashuTheme.colors.canvasDivider,
                    modifier = Modifier.padding(
                        horizontal = CashuTheme.spacing.comfortable,
                        vertical = CashuTheme.spacing.micro,
                    ),
                )
                links.forEach { link ->
                    LinkItem(
                        link = link,
                        onClick = {
                            haptics.perform(WalletHaptic.Selection)
                            onLink(link.id)
                        },
                    )
                }
            }
            if (footnote != null) {
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = CashuTheme.spacing.comfortable,
                            end = CashuTheme.spacing.comfortable,
                            top = CashuTheme.spacing.default,
                        )
                        .testTag(PaymentChoiceTags.Footnote),
                )
            }
        }
        Spacer(Modifier.height(CashuTheme.spacing.default))
    }
}

@Composable
private fun ChoiceItem(row: PaymentChoiceRow, onClick: () -> Unit) {
    val alpha = if (row.enabled) 1f else DisabledChoiceAlpha
    // One line at default text sizes, so every row is the same height; large
    // text gets the whole line instead of an ellipsis.
    val supportingLines = if (LocalDensity.current.fontScale > 1.3f) Int.MAX_VALUE else 2
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ChoiceRowMinHeight)
            .selectable(
                selected = row.selected,
                enabled = row.enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { row.contentDescription?.let { contentDescription = it } }
            .testTag(row.tag ?: row.id),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = {
            Text(
                text = row.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
        },
        supportingContent = row.supporting?.let { supporting ->
            {
                Text(
                    text = supporting,
                    maxLines = supportingLines,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                )
            }
        },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                row.trailing?.let { trailing ->
                    Text(
                        text = trailing,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                        maxLines = 1,
                    )
                }
                // Reserved on every row, so the trailing column lines up and
                // a new selection moves only the check.
                Box(Modifier.size(CashuTheme.spacing.section), contentAlignment = Alignment.Center) {
                    if (row.selected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(CashuTheme.spacing.section),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun LinkItem(link: PaymentChoiceLink, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = link.actionLabel, role = Role.Button, onClick = onClick)
            .testTag(link.tag ?: link.id),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = {
            Text(
                text = link.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                link.value?.let { value ->
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                // The check slot's width, so links line up with the choices.
                Box(Modifier.size(CashuTheme.spacing.section), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(CashuTheme.spacing.loose),
                    )
                }
            }
        },
    )
}

/** Test tags of the shared choice sheet. */
object PaymentChoiceTags {
    const val List = "cashu.payment.choices"
    const val Footnote = "cashu.payment.choices.footnote"
}

private val ChoiceRowMinHeight = 56.dp
// Matches iOS Color(.separator) at @2x, as the canvas dividers do.
private val ChoiceHairline = 0.5.dp
private const val DisabledChoiceAlpha = 0.38f
