package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.theme.scaledBy
import androidx.compose.runtime.getValue

// Full-width CTAs (incl. home Receive/Send). +10% over the original 58/16
// iOS-large glass capsule sizing for a taller Android press target.
internal val ButtonMinHeight = 64.dp
private val ButtonContentVertical = 18.dp
private val ButtonProgressSize = 24.dp
// The small capsule set in a page's content (iOS: 36pt tall, 18pt at the sides).
private val SmallButtonMinHeight = 36.dp
private val SmallButtonContentHorizontal = 18.dp
// Chevron-scale glyph inside GhostButton labels.
private val GhostButtonIconSize = 16.dp
private const val PressedScale = 0.97f
// iOS TextLinkButtonStyle: text links dim to 0.6 while pressed.
private const val TextLinkPressedAlpha = 0.6f
private const val DestructiveActionStateDescription = "Destructive action"

// Content arriving into a CTA grows in from just under full size — never from
// zero, which reads as a pop rather than as the label resolving into place.
private const val MorphInitialScale = 0.96f

// Text links get a lighter cross-fade mask than the CTA's 18sp label.
private val GhostLabelMorphBlur = 1.5.dp

/**
 * Press-scale feedback, **asymmetric on purpose**.
 *
 * A spring carries no direction, so the asymmetry lives in *which spec is
 * selected on the press edge* — `animateFloatAsState` re-reads `animationSpec`
 * when it re-targets. Feedback belongs on pointer-down and has to feel instant;
 * the release is the system responding and can settle. iOS states the same
 * ratio literally, as `.snappy(0.09)` down / `.snappy(0.18)` up in
 * `PressableButtonStyle`.
 *
 * **Effects specs, deliberately, even though scale is nominally spatial.**
 * Expressive's spatial springs are under-damped (`fastSpatial` is 0.6/800,
 * `defaultSpatial` 0.8/380), and a press must not overshoot — DESIGN.md §6
 * classes a press as a *state flip*, not a reflow, and bans bounce; apple-design
 * reserves overshoot for gestures that actually carried momentum, which a
 * finger-down does not. The effects pair is the only critically-damped one in
 * the scheme: `fastEffects` 1.0/3800 down, `defaultEffects` 1.0/1600 up — the
 * latter being the `StiffnessMedium` (1500) this replaces, now named rather
 * than coincidental.
 */
@Composable
private fun rememberPressScale(interactionSource: MutableInteractionSource): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    val reduceMotion = rememberReducedMotion()
    val compress = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val release = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    return animateFloatAsState(
        targetValue = if (pressed && !reduceMotion) PressedScale else 1f,
        animationSpec = if (pressed) compress else release,
        label = "press-scale",
    )
}

/**
 * Pressed-opacity feedback for text-style buttons — the iOS
 * `TextLinkButtonStyle` (opacity 0.6 while pressed), asymmetric for the same
 * reason as [rememberPressScale], and on the same critically-damped pair.
 */
@Composable
private fun rememberPressAlpha(interactionSource: MutableInteractionSource): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    val dim = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val restore = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    return animateFloatAsState(
        targetValue = if (pressed) TextLinkPressedAlpha else 1f,
        animationSpec = if (pressed) dim else restore,
        label = "press-alpha",
    )
}

/**
 * Quiet neutral tonal fill — [PrimaryButton]'s default treatment, the analog
 * of iOS's non-prominent glass capsule (`.glassButton()`). Matches the history
 * row's arrow chips and adapts to light/dark via the theme's surface roles.
 */
@Composable
fun neutralActionButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = MaterialTheme.colorScheme.onSurface,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
)

/**
 * The primary full-width CTA: gray tonal fill by default (iOS parity — every
 * iOS bottom CTA is the non-prominent gray glass capsule), spring press-scale,
 * expressive loading indicator.
 *
 * Pass [colors] to override. Inverted ink (`ButtonDefaults.buttonColors()`) is
 * used only where a sheet's CTA is that sheet's single irreversible commit:
 * Add Mint, the Nostr / P2PK key reveal sheets, and the recovery-phrase
 * reveal sheet; and Nearby's "Pay {name}", which only connects and sits on a
 * grey card where the neutral fill would vanish. Every payment CTA — Pay, Receive —
 * stays on this neutral fill, matching iOS's non-prominent glass capsule.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    clickableWhileLoading: Boolean = false,
    loadingStateDescription: String = "In progress",
    loadingOnClickLabel: String? = null,
    colors: ButtonColors? = null,
    // A label that carries a name ("Pay {name}") stops at this many lines, so
    // a long name at large text can't grow a pinned button over the page.
    maxLines: Int = Int.MAX_VALUE,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scaleState = rememberPressScale(interactionSource)
    // Resolve the enabled/disabled pair first, then ease the two resolved colors:
    // a CTA that keeps its slot across a step change (the onboarding chassis keys
    // its slot cross-fade on style, not on colors) would otherwise hard-cut its
    // fill under the cross-fading label. Baking `active` in is why the disabled
    // entries can carry the same animated values.
    val active = enabled && (!loading || clickableWhileLoading)
    val target = colors ?: neutralActionButtonColors()
    val container by animateColorAsState(
        targetValue = if (active) target.containerColor else target.disabledContainerColor,
        animationSpec = quietSpec(),
        label = "primary-button-container",
    )
    val content by animateColorAsState(
        targetValue = if (active) target.contentColor else target.disabledContentColor,
        animationSpec = quietSpec(),
        label = "primary-button-content",
    )
    // AnimatedContent's transitionSpec lambda is not composable, so the
    // motion-scheme specs are captured here (same device as the onboarding
    // stage swap in OnboardingScreen.kt).
    val morphEnterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val morphScaleSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val morphExitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val morphSizeSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ButtonMinHeight)
            .graphicsLayer {
                val scale = scaleState.value
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (loading) {
                    Modifier.semantics {
                        contentDescription = text
                        stateDescription = loadingStateDescription
                        loadingOnClickLabel?.let { label ->
                            onClick(label = label, action = null)
                        }
                    }
                } else {
                    Modifier
                },
            ),
        enabled = active,
        interactionSource = interactionSource,
        colors = ButtonColors(container, content, container, content),
        contentPadding = PaddingValues(horizontal = CashuTheme.spacing.section, vertical = ButtonContentVertical),
    ) {
        Box(contentAlignment = Alignment.Center) {
            // The label's line box stays laid out, unseen, under whatever is
            // showing, so the button keeps the label's height while the
            // spinner stands in. At a large font scale the label is taller
            // than the spinner, and the button shrank, moving the actions
            // stacked beside it.
            Text(
                text = text,
                modifier = Modifier
                    .graphicsLayer { alpha = 0f }
                    .clearAndSetSemantics {},
                style = CashuTheme.type.buttonLabel,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            // The spinner is a morph *target*, not a branch outside the
            // animation — a `if (loading)` wrapper around this AnimatedContent
            // hard-cut the label away, which was the one place the CTA visibly
            // snapped. `null` means loading, so label→spinner and label→label
            // are the same transition.
            AnimatedContent(
                targetState = if (loading) null else text,
                transitionSpec = {
                    (
                        fadeIn(morphEnterSpec) +
                            scaleIn(
                                animationSpec = morphScaleSpec,
                                initialScale = MorphInitialScale,
                            )
                        )
                        // Exits stay subtler than entrances (DESIGN.md §6):
                        // the outgoing half only fades, and on the fast spec.
                        .togetherWith(fadeOut(morphExitSpec))
                        // clip = false: the default clipping size animation
                        // shears a wide outgoing label mid-fade. Center: the
                        // Box above only centers this node, not its children,
                        // so TopStart would slide both labels sideways as the
                        // box springs between the two label widths. The size
                        // spring is stated rather than left to Compose's
                        // built-in default, so the CTA rides the app's own
                        // curve identity.
                        .using(SizeTransform(clip = false) { _, _ -> morphSizeSpec })
                },
                contentAlignment = Alignment.Center,
                label = "primary-button-content",
            ) { current ->
                // Blur mask: both halves soften toward each other so the swap
                // reads as one object transforming rather than two overlapping.
                val morph = morphBlur()
                if (current == null) {
                    LoadingIndicator(
                        modifier = Modifier
                            .size(ButtonProgressSize)
                            .then(morph)
                            .clearAndSetSemantics {},
                        color = LocalContentColor.current,
                    )
                } else {
                    Text(
                        text = current,
                        modifier = morph,
                        style = CashuTheme.type.buttonLabel,
                        maxLines = maxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * The secondary full-width CTA. Compact receipt actions match the quiet,
 * 56dp capsules used by iOS flatSheetSecondaryButton.
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    SecondaryCapsule(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 56.dp else ButtonMinHeight),
        enabled = enabled,
        colors = if (compact) quietCapsuleColors() else ButtonDefaults.filledTonalButtonColors(),
        contentPadding = PaddingValues(
            horizontal = if (compact) CashuTheme.spacing.comfortable else CashuTheme.spacing.section,
            vertical = ButtonContentVertical,
        ),
    ) {
        Text(
            text = text,
            style = if (compact) CashuTheme.type.compactButtonLabel
                else CashuTheme.type.buttonLabel,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * [SecondaryButton]'s compact capsule, small and as wide as its words: an
 * action set in a page's content instead of in its row of buttons ("Set an
 * amount" under a request's code). 36dp tall, still 48dp to a finger (iOS
 * `flatSheetSecondaryButton(small: true)`).
 */
@Composable
fun SmallSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SecondaryCapsule(
        onClick = onClick,
        modifier = modifier.heightIn(min = SmallButtonMinHeight),
        enabled = enabled,
        colors = quietCapsuleColors(),
        contentPadding = PaddingValues(
            horizontal = SmallButtonContentHorizontal,
            vertical = CashuTheme.spacing.snug,
        ),
    ) {
        Text(
            text = text,
            // The compact label at iOS's 15pt subheadline.
            style = CashuTheme.type.compactButtonLabel.scaledBy(15f / 17f),
            textAlign = TextAlign.Center,
        )
    }
}

/** The quiet capsule's fill and ink: 11% ink, as iOS `flatSheetSecondaryButton`, on any ground. */
@Composable
private fun quietCapsuleColors(): ButtonColors = ButtonDefaults.filledTonalButtonColors(
    containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f),
    contentColor = MaterialTheme.colorScheme.onSurface,
    disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
)

/** The capsule behind the secondary buttons: the press scale, and the eased change of [enabled]. */
@Composable
private fun SecondaryCapsule(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    colors: ButtonColors,
    contentPadding: PaddingValues,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scaleState = rememberPressScale(interactionSource)
    // Eased like PrimaryButton's: a commit held off while its quote is asked
    // for again turns back on without a hard cut.
    val containerInk by animateColorAsState(
        targetValue = if (enabled) colors.containerColor else colors.disabledContainerColor,
        animationSpec = quietSpec(),
        label = "secondary-button-container",
    )
    val contentInk by animateColorAsState(
        targetValue = if (enabled) colors.contentColor else colors.disabledContentColor,
        animationSpec = quietSpec(),
        label = "secondary-button-content",
    )
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.graphicsLayer {
            val scale = scaleState.value
            scaleX = scale
            scaleY = scale
        },
        enabled = enabled,
        interactionSource = interactionSource,
        colors = ButtonColors(containerInk, contentInk, containerInk, contentInk),
        contentPadding = contentPadding,
        content = content,
    )
}

/** Choose by placement so individual screens never supply their own button font. */
enum class TextButtonContext {
    /** Standalone screen actions and alternatives beneath a primary button. */
    Screen,
    /** Field helpers, row actions, and native dialog actions. */
    Compact,
}

private val TextButtonContext.labelStyle: TextStyle
    @Composable get() = when (this) {
        TextButtonContext.Screen -> CashuTheme.type.textButtonLabel
        TextButtonContext.Compact -> MaterialTheme.typography.labelLarge
    }

/** Borderless native text action with centrally owned typography and press feedback. */
@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    context: TextButtonContext,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    contentColor: Color = Color.Unspecified,
    animatedLabel: Boolean = false,
) {
    // Captured outside the non-composable transitionSpec lambda (see PrimaryButton).
    val morphEnterSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val morphExitSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val morphSizeSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    GhostButton(
        onClick = onClick,
        context = context,
        modifier = modifier,
        enabled = enabled,
        contentColor = contentColor,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(GhostButtonIconSize),
            )
            Spacer(Modifier.width(CashuTheme.spacing.tight))
        }
        if (animatedLabel) {
            // Opt-in in-place label cross-fade (the onboarding chassis'
            // tertiary slot swaps "What is ecash?" ↔ "Back" ↔ "Skip for now").
            // clip = false: the default clipping size animation would crop a
            // wide outgoing label mid-fade. Center: the default TopStart would
            // still walk both labels sideways while the box springs between the
            // two widths and the parent re-centers it every frame.
            AnimatedContent(
                targetState = text,
                transitionSpec = {
                    // No scale on the way in — a text link growing into place
                    // reads fussy at this size; the blur mask below does the
                    // work on its own. Exit fades on the fast spec (subtler
                    // than the entrance, DESIGN.md §6).
                    fadeIn(morphEnterSpec)
                        .togetherWith(fadeOut(morphExitSpec))
                        .using(SizeTransform(clip = false) { _, _ -> morphSizeSpec })
                },
                contentAlignment = Alignment.Center,
                label = "ghost-button-text",
            ) { current ->
                // Softer mask than the CTA's — a subheadline needs less
                // bridging than an 18sp label.
                Text(text = current, modifier = morphBlur(GhostLabelMorphBlur))
            }
        } else {
            Text(text = text)
        }
        if (trailingIcon != null) {
            Spacer(Modifier.width(CashuTheme.spacing.micro))
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                modifier = Modifier.size(GhostButtonIconSize),
            )
        }
    }
}

/**
 * The same borderless text action, for a label that is more than a word: one
 * that holds its width while a spinner stands in, or cross-fades between
 * states (Retry on a mint that couldn't refresh, Send Max, the Max pills).
 * Its text takes the [context]'s font, so callers set no font of their own;
 * they may still pass [contentPadding] for a tight pill and their own colours.
 */
@Composable
fun GhostButton(
    onClick: () -> Unit,
    context: TextButtonContext,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = Color.Unspecified,
    disabledContentColor: Color = Color.Unspecified,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val textStyle = context.labelStyle
    val interactionSource = remember { MutableInteractionSource() }
    val alphaState = rememberPressAlpha(interactionSource)
    TextButton(
        onClick = onClick,
        modifier = modifier.graphicsLayer { alpha = alphaState.value },
        enabled = enabled,
        interactionSource = interactionSource,
        colors = ButtonDefaults.textButtonColors(
            contentColor = contentColor,
            disabledContentColor = disabledContentColor,
        ),
        contentPadding = contentPadding,
    ) {
        ProvideTextStyle(textStyle) { content() }
    }
}

/** The same text action, with destructive color and an accessible warning. */
@Composable
fun DestructiveTextButton(
    text: String,
    onClick: () -> Unit,
    context: TextButtonContext,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GhostButton(
        text = text,
        onClick = onClick,
        context = context,
        modifier = modifier.semantics { stateDescription = DestructiveActionStateDescription },
        enabled = enabled,
        contentColor = MaterialTheme.colorScheme.error,
    )
}
