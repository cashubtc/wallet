package com.cashu.me.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import com.cashu.me.ui.testing.UiTestTags
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.theme.withMonoDigits
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// Inspector leading icon stays at 18dp (a touch smaller than the 20dp body icon size)
// so the inspector reads as denser metadata, not list-row chrome.
private val InspectorLeadingIconSize = 18.dp
private val InspectorEditHintSize = 16.dp

/**
 * A payment row on its own shares an inset column; compact History receipts
 * use the full sheet width. In a [DetailRowGroup] the group sets the width.
 */
internal val PaymentDetailMaxWidth = 320.dp

enum class InspectorRowStyle { Payment, History, Standard }

/**
 * True under the status screen's rows (PaymentStatusScreen provides it), and
 * under a review whose rows the status screen takes over in place (Transfer).
 * Payment rows there use the body style of the status screen's message, so
 * the face keeps to two text styles (iOS `PaymentDetailLayout.status`).
 */
internal val LocalStatusDetailRows = staticCompositionLocalOf { false }

// A bodyLarge line and this padding make a 44dp row, as iOS's status rows.
private val StatusRowVerticalPadding = 10.dp

internal fun Modifier.paymentDetailWidth(): Modifier = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = PaymentDetailMaxWidth)
    .fillMaxWidth()

/**
 * Two-column metadata row used inside Cashu Request / Transaction Detail inspector
 * groups. Optional leading icon, optional pencil affordance for editable rows
 * (which trigger a sub-sheet on tap), optional quiet trailing affordance for
 * other tappable rows (e.g. tap-to-copy: ContentCopy → green Check).
 *
 * In a [DetailRowGroup] it fills the box's width with the group's measures
 * (16dp in from the sides, 12dp above and below, at least 48dp tall), whatever
 * its [style]; on its own it keeps its style's.
 *
 * @param loading skeleton fill-in (iOS `.redacted(.placeholder)` on confirm fee
 *   rows): while true a quiet placeholder bar holds the value slot, then the
 *   real value crossfades in place when it lands.
 * @param secondaryValue optional caption beneath the value (iOS mint detail's
 *   fiat conversion under the sat balance), always quiet onSurfaceVariant.
 * @param unsetAction what an [editable] row says while its value is not set
 *   ("Set an amount"): that one action at the label's place, in the primary
 *   ink, with no value, and the pencil. TalkBack hears a button by that name.
 *   Pass it only while nothing is set. A row that is not [editable] has no
 *   action to offer, so it ignores this and shows its [label] and [value].
 * @param rollsDigits the value is money that can change while the row is on
 *   screen, so its digits roll (iOS `rollsDigits(of:)`). Stacked under its
 *   label the value may wrap, and then it changes in place.
 */
@Composable
fun InspectorRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    editable: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailingIcon: ImageVector? = null,
    trailingIconTint: Color? = null,
    valueMonospaced: Boolean = false,
    valueColor: Color? = null,
    secondaryValue: String? = null,
    loading: Boolean = false,
    style: InspectorRowStyle = InspectorRowStyle.Payment,
    // A tap-to-copy row (the ContentCopy trailing icon) tells TalkBack what
    // the tap does, instead of the generic "double tap to activate".
    onClickLabel: String? = if (trailingIcon == Icons.Outlined.ContentCopy) "Copy" else null,
    // Standard rows stay on one line by default. A row whose value must stay
    // whole (an amount) opts in to stacking the label above the value when
    // the two do not fit side by side, as the other styles always do.
    canStack: Boolean = style != InspectorRowStyle.Standard,
    unsetAction: String? = null,
    rollsDigits: Boolean = false,
) {
    val statusRow = style == InspectorRowStyle.Payment && LocalStatusDetailRows.current
    val rowStyle = if (style == InspectorRowStyle.Standard || statusRow) {
        MaterialTheme.typography.bodyLarge
    } else {
        MaterialTheme.typography.bodyMedium
    }
    val columnModifier = when {
        LocalInDetailRowGroup.current -> modifier.fillMaxWidth()
        style == InspectorRowStyle.Payment -> modifier.paymentDetailWidth()
        style == InspectorRowStyle.History -> modifier.fillMaxWidth().heightIn(min = 48.dp)
        else -> modifier.fillMaxWidth()
    }
    // Nothing set yet: the row is the action that sets it. One line whatever
    // the text size, since there is no value to put under it.
    val action = unsetAction?.takeIf { editable }
    if (action != null) {
        InspectorRowContent(
            label = action,
            value = "",
            rowStyle = rowStyle,
            style = style,
            stacked = false,
            leadingIcon = leadingIcon,
            editable = true,
            enabled = enabled,
            onClick = onClick,
            onClickLabel = onClickLabel,
            trailingIcon = null,
            trailingIconTint = null,
            valueMonospaced = false,
            valueColor = null,
            secondaryValue = null,
            loading = false,
            isAction = true,
            statusRow = statusRow,
            modifier = columnModifier,
        )
        return
    }
    // Standard rows keep to one line at ordinary text sizes, so they bypass
    // BoxWithConstraints subcomposition and TextMeasurer text measurement on
    // this hot path. They stack like the others when asked to ([canStack]),
    // at large text, and when an amount can't fit beside its label, since an
    // amount is never cut short.
    val largeText = LocalDensity.current.fontScale > 1.3f
    if (!canStack && !largeText && !valueMonospaced) {
        InspectorRowContent(
            label = label,
            value = value,
            rowStyle = rowStyle,
            style = style,
            statusRow = statusRow,
            stacked = false,
            leadingIcon = leadingIcon,
            editable = editable,
            enabled = enabled,
            onClick = onClick,
            onClickLabel = onClickLabel,
            trailingIcon = trailingIcon,
            trailingIconTint = trailingIconTint,
            valueMonospaced = valueMonospaced,
            valueColor = valueColor,
            secondaryValue = secondaryValue,
            loading = loading,
            modifier = columnModifier,
        )
        return
    }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier = columnModifier) {
        val gapCount = 1 + (if (leadingIcon != null) 1 else 0) + (if (editable || trailingIcon != null) 1 else 0)
        val decorationWidth = CashuTheme.spacing.default * gapCount +
            (if (leadingIcon != null) InspectorLeadingIconSize else 0.dp) +
            (if (editable || trailingIcon != null) InspectorEditHintSize else 0.dp)
        val availableWidth = with(density) {
            (maxWidth - CashuTheme.spacing.comfortable * 2 - decorationWidth).roundToPx()
        }
        val labelWidth = textMeasurer.measure(AnnotatedString(label), rowStyle, maxLines = 1, softWrap = false).size.width
        val valueWidth = textMeasurer.measure(
            AnnotatedString(value),
            if (valueMonospaced) rowStyle.withMonoDigits() else rowStyle,
            maxLines = 1,
            softWrap = false,
        ).size.width
        val stacked = density.fontScale > 1.3f || labelWidth + valueWidth > availableWidth
        InspectorRowContent(
            label = label,
            value = value,
            rowStyle = rowStyle,
            style = style,
            statusRow = statusRow,
            stacked = stacked,
            leadingIcon = leadingIcon,
            editable = editable,
            enabled = enabled,
            onClick = onClick,
            onClickLabel = onClickLabel,
            trailingIcon = trailingIcon,
            trailingIconTint = trailingIconTint,
            valueMonospaced = valueMonospaced,
            valueColor = valueColor,
            secondaryValue = secondaryValue,
            loading = loading,
            rollsDigits = rollsDigits,
            modifier = Modifier,
        )
    }
}

@Composable
private fun InspectorRowContent(
    label: String,
    value: String,
    rowStyle: TextStyle,
    style: InspectorRowStyle,
    statusRow: Boolean,
    stacked: Boolean,
    leadingIcon: ImageVector?,
    editable: Boolean,
    enabled: Boolean,
    onClick: (() -> Unit)?,
    onClickLabel: String?,
    trailingIcon: ImageVector?,
    trailingIconTint: Color?,
    valueMonospaced: Boolean,
    valueColor: Color?,
    secondaryValue: String?,
    loading: Boolean,
    modifier: Modifier = Modifier,
    // The row is one action with no value (InspectorRow's unsetAction).
    isAction: Boolean = false,
    rollsDigits: Boolean = false,
) {
    val grouped = LocalInDetailRowGroup.current
    val paymentDetails = style == InspectorRowStyle.Payment
    // In a group the row fills the box's width and is never shorter than its
    // neighbours; its words sit in the middle of it.
    val sized = if (grouped) modifier.fillMaxWidth().heightIn(min = DetailRowMinHeight) else modifier
    val rowMod = if (onClick != null) {
        sized
            .heightIn(min = 48.dp)
            .clickable(
                enabled = enabled,
                onClickLabel = onClickLabel,
                role = if (isAction) Role.Button else null,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.5f)
    } else {
        sized
    }
    Column(
        modifier = rowMod.padding(
            horizontal = CashuTheme.spacing.comfortable,
            vertical = when {
                statusRow -> StatusRowVerticalPadding
                paymentDetails && !grouped -> CashuTheme.spacing.snug
                else -> CashuTheme.spacing.default
            },
        ),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterVertically),
    ) {
        val leadingIconView: @Composable () -> Unit = {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(InspectorLeadingIconSize),
                )
            }
        }
        if (isAction) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                leadingIconView()
                Text(
                    text = label,
                    style = rowStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                // The action's name is all TalkBack needs; "Edit" would repeat it.
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(InspectorEditHintSize),
                )
            }
            return@Column
        }
        if (stacked) {
            // The icon stays with its label on the top line, and the value below
            // starts at the row's edge, as the mint page's Connection row does.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                leadingIconView()
                Text(label, style = rowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            if (!stacked) {
                leadingIconView()
            }
            if (!stacked) {
                Text(
                    text = label,
                    style = rowStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Values align to the trailing edge in columns, or to the label
            // above when a row stacks for long values or accessibility text.
            Box(modifier = Modifier.weight(1f), contentAlignment = if (stacked) Alignment.CenterStart else Alignment.CenterEnd) {
                SkeletonValue(loading = loading) {
                    Column(horizontalAlignment = if (stacked) Alignment.Start else Alignment.End) {
                        // Stacked, a long value wraps: a mint's host at its dots and
                        // hyphens, not mid-word.
                        val drawnValue = if (stacked) withHostBreaks(value) else value
                        if (rollsDigits && !stacked && !rememberReducedMotion()) {
                            RollingAmountText(
                                text = AnnotatedString(value),
                                style = (if (valueMonospaced) rowStyle.withMonoDigits() else rowStyle).copy(
                                    color = valueColor ?: MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.End,
                                ),
                                modifier = Modifier,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis,
                                autoSize = null,
                            )
                        } else Text(
                            text = drawnValue,
                            modifier = if (stacked) Modifier.fillMaxWidth().plainTextSemantics(value, drawnValue) else Modifier,
                            style = if (valueMonospaced) {
                                rowStyle.withMonoDigits()
                            } else rowStyle,
                            color = valueColor ?: MaterialTheme.colorScheme.onSurface,
                            maxLines = if (stacked) Int.MAX_VALUE else if (style == InspectorRowStyle.Standard) 1 else 2,
                            overflow = if (stacked) TextOverflow.Clip else TextOverflow.MiddleEllipsis,
                            textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                        )
                        if (secondaryValue != null) {
                            Text(
                                text = secondaryValue,
                                modifier = if (stacked) Modifier.fillMaxWidth() else Modifier,
                                style = if (valueMonospaced) {
                                    MaterialTheme.typography.bodyMedium.withMonoDigits()
                                } else MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (stacked) Int.MAX_VALUE else 1,
                                overflow = if (stacked) TextOverflow.Clip else TextOverflow.MiddleEllipsis,
                                textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                            )
                        }
                    }
                }
            }
            if (editable) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = "Edit $label",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(InspectorEditHintSize),
                )
            } else if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = trailingIconTint ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(InspectorEditHintSize),
                )
            }
        }
    }
}


/**
 * Prose belongs to the inspector, with a native reader for longer descriptions.
 * A short one ("Coffee") sits beside its label like any other row; one that
 * doesn't fit on that line goes under the label, with Read more when cut.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DescriptionDetailRow(
    description: String,
    label: String = "Description",
    style: InspectorRowStyle = InspectorRowStyle.Payment,
) {
    var overflowing by remember(description) { mutableStateOf(false) }
    var showFullDescription by remember(description) { mutableStateOf(false) }
    val previewLines = descriptionPreviewLines()
    val grouped = LocalInDetailRowGroup.current
    val frame = when {
        grouped -> Modifier.fillMaxWidth().heightIn(min = DetailRowMinHeight)
        style == InspectorRowStyle.Payment -> Modifier.paymentDetailWidth()
        else -> Modifier.fillMaxWidth()
    }
    val padding = Modifier.padding(
        horizontal = CashuTheme.spacing.comfortable,
        vertical = if (style == InspectorRowStyle.Payment && !grouped) CashuTheme.spacing.snug else CashuTheme.spacing.default,
    )
    val rowStyle = MaterialTheme.typography.bodyMedium
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // On a receipt page "Read more" pushes the reader as a page of its own.
    val pageReader = LocalDescriptionReader.current

    BoxWithConstraints(modifier = frame, contentAlignment = Alignment.CenterStart) {
        // Beside the label when the whole description fits there on one line,
        // as InspectorRow places other values; stacked at large text and for
        // text that breaks lines of its own.
        val available = with(density) {
            (maxWidth - CashuTheme.spacing.comfortable * 2 - CashuTheme.spacing.default).roundToPx()
        }
        val inline = density.fontScale <= 1.3f && '\n' !in description &&
            textMeasurer.measure(AnnotatedString(label), rowStyle, maxLines = 1, softWrap = false).size.width +
            textMeasurer.measure(AnnotatedString(description), rowStyle, maxLines = 1, softWrap = false).size.width <= available
        if (inline) {
            Row(
                modifier = Modifier.fillMaxWidth().then(padding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                Text(label, modifier = Modifier.weight(1f), style = rowStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    Text(
                        text = description,
                        style = rowStyle,
                        maxLines = 1,
                        modifier = Modifier.testTag("payment-description-preview"),
                    )
                }
            }
        } else Column(
            modifier = Modifier.fillMaxWidth().then(padding),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterVertically),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (overflowing) {
                    GhostButton(
                        "Read more",
                        onClick = {
                            if (pageReader != null) pageReader(label, description) else showFullDescription = true
                        },
                        context = TextButtonContext.Compact,
                    )
                }
            }
            SelectionContainer {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = previewLines,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { overflowing = it.hasVisualOverflow },
                    modifier = Modifier.testTag("payment-description-preview"),
                )
            }
        }
    }
    if (showFullDescription) {
        DescriptionReaderSheet(label = label, description = description, onDismiss = { showFullDescription = false })
    }
}

/** The whole of a description that its row shows only the start of ("Read more"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DescriptionReaderSheet(label: String, description: String, onDismiss: () -> Unit) {
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.section),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.section),
        ) {
            SheetHeader(title = label)
            SelectionContainer {
                Text(description, style = MaterialTheme.typography.bodyLarge)
            }
            PrimaryButton("Done", onClick = onDismiss)
        }
    }
}

/**
 * The whole of a description, pushed as a page from a receipt page's "Read
 * more". Back closes it, so it has no Done of its own.
 */
@Composable
fun DescriptionReaderPage(label: String, description: String, onBack: () -> Unit) {
    ActivityDetailPage(title = label, onBack = onBack, modifier = Modifier.testTag(UiTestTags.DescriptionPage)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.section),
        ) {
            SelectionContainer {
                Text(description, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** How many lines a description shows before "Read more": one when room is short. */
@Composable
internal fun descriptionPreviewLines(): Int {
    val configuration = LocalConfiguration.current
    return if (LocalCompactPaymentDetails.current || configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.fontScale > 1.3f) 1 else 3
}

/**
 * A row that opens something else ("Details ›", "Payment 1 ›"). It has no value
 * to stack under its label, so unlike [InspectorRow] it stays on one line at
 * every font scale — the chevron never drops onto a line of its own (iOS keeps
 * these on one line at accessibility sizes too). Styled like a History row,
 * which are a [DetailRowGroup]'s measures too.
 */
@Composable
fun DisclosureRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.default),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(InspectorEditHintSize),
        )
    }
}
