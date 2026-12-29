package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountDisplayText
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.displayText
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.withMonoDigits
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Hero amount whose whole primary/secondary pair toggles units, matching Home.
 * The swap cross-fades through [AmountText], and the pair stays visually plain
 * rather than assigning the affordance to a separate icon or support-line button.
 *
 * With no conversion (no price, or a mint's own [unit]) the control is omitted
 * and the amount renders plain. [primaryScale] uses the shared amount lockup
 * for display-only payment heroes, including unit alignment and proportional
 * sizing for long amounts. An amount being typed is [AmountEntryHero]'s.
 */
@Composable
fun AmountFlipDisplay(
    amount: Long,
    display: AmountDisplayContext,
    onFlip: (AmountDisplayPrimary) -> Unit,
    modifier: Modifier = Modifier,
    unit: String = "sat",
    primaryTextStyle: TextStyle? = null,
    primaryScale: AmountScale? = null,
    primaryAccessibilityPrefix: String? = null,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val formatter = remember { AmountFormatter() }
    val text = formatter.displayText(amount, display, unit)
    AmountPair(
        text = text,
        onFlip = onFlip,
        lineGap = CashuTheme.spacing.micro,
        modifier = modifier,
    ) {
        // The amount is the same either way round, so cross-fade units while
        // each side keeps its own formatting.
        AnimatedContent(
            targetState = text.effectivePrimary,
            transitionSpec = {
                quietFade()
            },
            label = "amount-flip-hero",
        ) { primary ->
            val shown = formatter.displayText(amount, display.copy(preferredPrimary = primary), unit)
            if (primaryScale != null) {
                AmountHero(
                    parts = shown.primaryParts,
                    scale = primaryScale,
                    color = color,
                    rollDigits = true,
                    accessibilityPrefix = primaryAccessibilityPrefix,
                )
            } else {
                AmountText(
                    text = shown.primary,
                    modifier = if (primaryAccessibilityPrefix != null) {
                        Modifier.semantics {
                            contentDescription = "$primaryAccessibilityPrefix: ${shown.primary}"
                        }
                    } else {
                        Modifier
                    },
                    style = (primaryTextStyle ?: MaterialTheme.typography.displayMedium).withMonoDigits(),
                    color = color,
                    rollDigits = true,
                )
            }
        }
    }
}

/**
 * An amount over its conversion, the pair being one button that swaps them. A
 * [note] about the amount takes the conversion's line while it shows (iOS
 * `CurrencyAmountDisplay` parity). With no conversion there is nothing to swap,
 * so the amount is plain.
 */
@Composable
internal fun AmountPair(
    text: AmountDisplayText,
    onFlip: (AmountDisplayPrimary) -> Unit,
    lineGap: Dp,
    modifier: Modifier = Modifier,
    // Said in the secondary line's place: the line is there already, so the
    // note costs no room.
    note: AmountNote? = null,
    // Holds the secondary line's height when there is no price to show, so a
    // note appearing never moves the amount. For screens that pass [note].
    holdsNoteLine: Boolean = false,
    hero: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val secondary = text.secondary
    val flip = {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onFlip(
            if (text.effectivePrimary == AmountDisplayPrimary.Fiat) {
                AmountDisplayPrimary.Sats
            } else {
                AmountDisplayPrimary.Fiat
            },
        )
    }
    val toggleModifier = if (secondary != null) {
        Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = "Make $secondary primary",
                onClick = flip,
            )
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription =
                    "Amount: ${text.primary}. Tap to make $secondary primary."
                onClick(label = "Make $secondary primary") {
                    flip()
                    true
                }
            }
            .sizeIn(minHeight = 48.dp)
    } else {
        Modifier
    }
    // Set after the first frame. The conversion line composed after it (back
    // from under a note, or a price arriving) fades in rather than popping.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { settled = true }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(lineGap),
    ) {
        Column(
            modifier = Modifier.then(toggleModifier),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(lineGap),
        ) {
            hero()
            if (secondary != null && note == null) {
                // AnimatedContent never animates its first content, so a line
                // coming back when a note clears would cut in. It fades in on
                // the note's own spec instead (iOS `CurrencyAmountDisplay`);
                // at first composition it is simply there.
                val entrance = remember { Animatable(if (settled) 0f else 1f) }
                LaunchedEffect(Unit) {
                    entrance.animateTo(1f, quietSpec())
                }
                // Cross-fades when the units trade places, and only then. A new
                // value of the same unit is simply there, as on iOS: it changes
                // on every key, and the typed amount is what to watch.
                AnimatedContent(
                    targetState = text.effectivePrimary to secondary,
                    contentKey = { it.first },
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.graphicsLayer { alpha = entrance.value },
                    transitionSpec = {
                        // No size transform: it would clip a value that
                        // just grew until its own width caught up.
                        quietFade().using(null)
                    },
                    label = "amount-flip-control",
                ) { (_, shown) ->
                    Text(
                        text = shown,
                        style = CashuTheme.type.amountSecondary,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        // Outside the toggle, whose semantics are cleared, so TalkBack reads it
        // as its own line. The two lines trade places without overlapping, so
        // the amount holds still.
        if (note != null) {
            AmountNoteLine(note)
        } else if (holdsNoteLine && secondary == null) {
            AmountNoteLinePlaceholder()
        }
    }
}

/** A note about an amount being entered: why it can't go as typed (iOS `AmountNote`). */
data class AmountNote(
    val text: String,
    val severity: NoticeSeverity = NoticeSeverity.Error,
    // What TalkBack reads in place of [text], when the line is a shortened
    // form of a longer message (a wallet error's {what broke} sentence).
    val spoken: String? = null,
)

/**
 * A note in the secondary line's place under an amount (Family's pattern):
 * plain words with no glyph, red for an error, the caution ink for a caution
 * ([noteColor]) and secondary otherwise. It wraps rather than truncating.
 * Announced politely when it appears or changes, as `InlineNotice` is.
 */
@Composable
fun AmountNoteLine(note: AmountNote, modifier: Modifier = Modifier) {
    val color = noteColor(note.severity)
    // Previews and screenshot tests draw one frame, so there the note starts
    // shown rather than at the first frame of its fade.
    val inspectionMode = LocalInspectionMode.current
    var shown by remember { mutableStateOf(inspectionMode) }
    LaunchedEffect(Unit) { shown = true }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = quietSpec(),
        label = "amount-note",
    )
    Text(
        text = note.text,
        style = AmountNoteStyle,
        color = color,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { this.alpha = alpha }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                note.spoken?.let { contentDescription = it }
            },
    )
}

/** The note line's height with nothing in it. */
@Composable
fun AmountNoteLinePlaceholder(modifier: Modifier = Modifier) {
    Text(
        text = " ",
        style = AmountNoteStyle,
        modifier = modifier.alpha(0f).clearAndSetSemantics {},
    )
}

/**
 * The secondary line's size and leading, at regular weight (iOS `.body`). For
 * screens that measure how many lines a note will take.
 */
internal val AmountNoteStyle: TextStyle
    @Composable get() = CashuTheme.type.amountSecondary.copy(fontWeight = FontWeight.Normal)

/**
 * The room under an entry amount: the gap and its note or conversion line,
 * plus the lines a note adds when it wraps at [width].
 */
@Composable
fun entryNoteRoom(note: AmountNote?, width: Dp): Dp {
    val density = LocalDensity.current
    val noteStyle = AmountNoteStyle
    val textMeasurer = rememberTextMeasurer()
    val noteLines = note?.let {
        textMeasurer.measure(
            text = it.text,
            style = noteStyle,
            constraints = Constraints(maxWidth = with(density) { width.roundToPx() }.coerceAtLeast(0)),
        ).lineCount
    } ?: 1
    return CashuTheme.spacing.default + with(density) { noteStyle.lineHeight.toDp() } * noteLines
}

/**
 * The largest entry rung whose amount and [noteRoom] fit in [height], for a
 * screen whose amount cell is all the room it has. A short cell steps the
 * amount down rather than squeezing its note line out (Transfer budgets the
 * same way; iOS picks with ViewThatFits). Below Compact the keypad gives up
 * height instead: see [leavingRoomAbove].
 */
@Composable
fun fittingEntryScale(height: Dp, noteRoom: Dp): AmountScale =
    listOf(AmountScale.Hero, AmountScale.Confirm)
        .firstOrNull { amountHeroHeight(it) + noteRoom <= height }
        ?: AmountScale.Compact
