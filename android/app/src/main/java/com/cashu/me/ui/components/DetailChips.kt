package com.cashu.me.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowOutward
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion

private val DetailChipHeight = 40.dp

/** Beside the words it grows with them, as an SF Symbol does. */
private val DetailChipGlyphSize = 16.sp

/**
 * The things under a payment's lines that can be changed or opened, centred
 * and wrapping onto more rows. With no chips it takes no room, and neither
 * does its [topGap]. iOS: `DetailChips`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailChips(
    modifier: Modifier = Modifier,
    topGap: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier.topGapUnlessEmpty(topGap).detailColumn(),
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(detailChipRowGap()),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/**
 * Rows stand as far apart as the chips in them. The touch room above and below
 * a face is that gap already, until larger type makes the face fill it.
 */
@Composable
private fun detailChipRowGap(): Dp {
    val gap = CashuTheme.spacing.snug
    val face = with(LocalDensity.current) { MaterialTheme.typography.labelLarge.lineHeight.toDp() } + gap * 2
    return (face - DetailChipHeight).coerceIn(0.dp, gap)
}

/**
 * One thing that can be changed (pencil), copied, or opened (chevron, or an
 * arrow for a page in the browser): Material's small tonal button with the
 * glyph after its words. A chip that edits a fact shows the fact itself, and
 * its [label] names it for TalkBack. iOS: `DetailChip`.
 *
 * @param label the fact the chip shows, when [title] is that fact's value.
 * @param spokenTitle what TalkBack says for a title that is short for more.
 * @param onClickLabel what a double tap does, for TalkBack.
 * @param rollsDigits the title is money that can change while the chip is on
 *   screen, so its digits roll.
 */
@Composable
fun DetailChip(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    label: String? = null,
    spokenTitle: String? = null,
    onClickLabel: String? = null,
    enabled: Boolean = true,
    rollsDigits: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale by rememberPressScale(interactionSource)
    // The canvas's tonal fill all but vanishes on a sheet's own grey.
    val fill = if (LocalOnSheetGround.current) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val words = spokenTitle ?: DetailWords.spoken(title)
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = DetailChipHeight)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .semantics {
                contentDescription = if (label == null) words else "$label, $words"
                if (onClickLabel != null) onClick(label = onClickLabel, action = null)
            },
        enabled = enabled,
        interactionSource = interactionSource,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = fill,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
    ) {
        val style = MaterialTheme.typography.labelLarge
        val maxLines = if (LocalDensity.current.fontScale > 1.3f) 3 else 1
        // The words give way before the glyph does.
        val titleModifier = Modifier.weight(1f, fill = false)
        if (rollsDigits && maxLines == 1 && !rememberReducedMotion()) {
            RollingAmountText(
                text = AnnotatedString(title),
                style = style.copy(color = MaterialTheme.colorScheme.onSurface),
                modifier = titleModifier,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                autoSize = null,
            )
        } else {
            Text(
                text = title,
                modifier = titleModifier,
                style = style,
                textAlign = TextAlign.Center,
                maxLines = maxLines,
                overflow = if (maxLines == 1) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
            )
        }
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                modifier = Modifier
                    .padding(start = CashuTheme.spacing.tight)
                    .size(with(LocalDensity.current) { DetailChipGlyphSize.toDp() }),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Opens the page of identifiers behind a payment, a request or a mint. */
@Composable
fun DetailsChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Details",
    onClickLabel: String = "Show the quote, request and proof identifiers",
) {
    DetailChip(
        title = title,
        onClick = onClick,
        modifier = modifier.testTag(UiTestTags.HistoryTransactionDetails),
        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        onClickLabel = onClickLabel,
    )
}

/** Opens the block explorer's page for an on-chain payment in the browser. */
@Composable
fun ExplorerChip(
    url: String,
    modifier: Modifier = Modifier,
    spokenTitle: String = "View in block explorer",
) {
    val context = LocalContext.current
    DetailChip(
        title = "Explorer",
        onClick = { context.openInBrowser(url) },
        modifier = modifier,
        trailingIcon = Icons.Outlined.ArrowOutward,
        spokenTitle = spokenTitle,
        onClickLabel = "Open the block explorer in your browser",
    )
}

internal fun Context.openInBrowser(url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    startActivity(intent)
}
