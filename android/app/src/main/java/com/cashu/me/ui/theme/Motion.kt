package com.cashu.me.ui.theme

import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Choreography constants shared across the app's motion system. Curve *feel*
 * comes from M3 Expressive springs (per DESIGN-ANDROID.md); these values are
 * literal copies of the iOS choreography — stagger cadence and loop periods —
 * which are timing decisions, not curve decisions.
 */
object CashuMotion {
    /** Per-index delay for staggered entrances (chooser cascade, onboarding rise). */
    const val StaggerStepMs = 70

    /** One full rotation of the processing spinner ring (iOS SpinnerRing). */
    const val SpinnerPeriodMs = 900

    /** One beat of a waiting pulse: a loop that says "still looking" (iOS waiting pulse). */
    const val WaitingPulseMs = 1100

    /** One turn of the Nearby radar's sweep (docs/product/nearby-pairing.md). */
    const val NearbySweepMs = 6000

    /** Between one emoji of the Nearby check springing in and the next. */
    const val NearbyEmojiStaggerMs = 80

    /**
     * Soft fade-through between sibling tabs (Wallet / History / Mints).
     * Outgoing empties in [TabFadeOutMs]; incoming settles over [TabFadeInMs]
     * after that delay, scaling from [TabFadeInitialScale].
     */
    const val TabFadeOutMs = 40
    const val TabFadeInMs = 250
    const val TabFadeInitialScale = 0.992f

    /**
     * Material Shared Axis X — push/pop between related destinations.
     * Outgoing fades in [SharedAxisOutMs]; incoming fades over
     * [SharedAxisInMs] after that delay. Total travel ≈ [SharedAxisDurationMs].
     */
    const val SharedAxisOutMs = 90
    const val SharedAxisInMs = 210
    const val SharedAxisDurationMs = 300

    /** A sheet body giving way to the payment status screen, and back. */
    const val StatusFadeInMs = 200
    const val StatusFadeOutMs = 150
}

/**
 * The spring behind every quiet change in place: an amount, a sheet title or a
 * field hint cross-fading, a control dimming. Medium stiffness, no bounce, and
 * a spring rather than a tween so a second change mid-way retargets instead of
 * restarting. Retune the feel here, not at a call site.
 */
fun <T> quietSpec(): FiniteAnimationSpec<T> = spring(stiffness = Spring.StiffnessMedium)

/**
 * [quietSpec] for a block opening or closing its height in place (a line
 * arriving or leaving), with the size threshold so it settles on the
 * last pixel instead of creeping toward it.
 */
fun quietSizeSpec(): FiniteAnimationSpec<IntSize> =
    spring(stiffness = Spring.StiffnessMedium, visibilityThreshold = IntSize.VisibilityThreshold)

/**
 * The Nearby picture's spring: phones arriving on the radar and leaving it,
 * easing to the crowded size, moving rings, the sweep fading while a phone
 * connects, and the radar and rows dimming. Softer than [quietSpec] so the
 * picture drifts rather than snaps, with no bounce.
 */
fun <T> nearbySpec(): FiniteAnimationSpec<T> =
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

/** [nearbySpec] for a height opening or closing, settling on the last pixel. */
fun nearbySizeSpec(): FiniteAnimationSpec<IntSize> =
    spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntSize.VisibilityThreshold,
    )

/**
 * The success grow: a glyph or line that marks something done (the status
 * screen's check, the Nearby check's "Matched", a payment detected, a balance
 * delta) growing in from about 0.9 with one soft overshoot. Lower stiffness
 * than [quietSpec] and a little bounce, so the arrival reads as an event.
 * Retune the feel here, not at a call site.
 */
fun <T> successGrowSpec(): FiniteAnimationSpec<T> =
    spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)

/** [quietSpec] as a ready-made `AnimatedContent` cross-fade (iOS `CashuMotion.crossFade`). */
fun quietFade(): ContentTransform =
    fadeIn(quietSpec()) togetherWith fadeOut(quietSpec())

/**
 * A sheet body giving way to the payment status screen: the arriving face
 * fades in a touch slower than the leaving one fades out, so the two are never
 * equally legible at once.
 */
fun statusSwap(): ContentTransform =
    fadeIn(tween(CashuMotion.StatusFadeInMs)) togetherWith fadeOut(tween(CashuMotion.StatusFadeOutMs))

/**
 * The shared axis's staged fades without the travel (iOS `SharedAxis.fadeThrough`),
 * for faces that replace each other in place: a status face and the form it
 * gives way to, or one status title and the next. Crossed, they shared a slot
 * mid-swap ("Processing…" over the amount, then over "Payment Sent!"). Nothing
 * moves, so it stays under reduced motion.
 */
fun fadeThrough(): ContentTransform =
    fadeIn(tween(CashuMotion.SharedAxisInMs, delayMillis = CashuMotion.SharedAxisOutMs)) togetherWith
        fadeOut(tween(CashuMotion.SharedAxisOutMs))

/**
 * iOS onboarding entrance-stagger twin (`OnboardingView.stagger`): content
 * blocks rise 12dp into place while sharpening from a 3dp blur, 400ms,
 * [CashuMotion.StaggerStepMs] per index. No opacity — the step crossfade owns
 * the fade, and doubling it flickers (binding onboarding decision). The blur
 * needs API 31; below that the rise carries the effect alone — the same
 * degradation `materializeBlur` accepts. Reduce-motion renders the resting
 * state, and inspection mode (Studio previews, screenshot baselines) freezes
 * at the resting state so goldens stay deterministic — the same freeze the
 * hidden-seed grid applies to its blur.
 *
 * Promoted from OnboardingScreen.kt so every onboarding stage (including the
 * restore branch) can share one cascade primitive.
 */
@Composable
fun Modifier.riseIn(appeared: Boolean, index: Int): Modifier {
    if (rememberReducedMotion() || LocalInspectionMode.current) return this
    val progress by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(
            durationMillis = 400,
            delayMillis = index * CashuMotion.StaggerStepMs,
            easing = FastOutSlowInEasing,
        ),
        label = "rise-in-$index",
    )
    val density = LocalDensity.current
    val risePx = with(density) { 12.dp.toPx() }
    val blurPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        with(density) { 3.dp.toPx() }
    } else {
        0f
    }
    return this.graphicsLayer {
        val remaining = 1f - progress
        translationY = risePx * remaining
        val radius = blurPx * remaining
        renderEffect = if (radius > 0.05f) BlurEffect(radius, radius, TileMode.Decal) else null
    }
}

/** One-shot entrance trigger for [riseIn] call sites. */
@Composable
fun rememberAppeared(): Boolean {
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    return appeared
}

/**
 * Ambient reduce-motion flag provided once by [CashuTheme] so the live tree
 * registers a single [ContentObserver] for
 * [Settings.Global.ANIMATOR_DURATION_SCALE]. `null` indicates no provider is in
 * scope (for example standalone previews or tests outside [CashuTheme]), in
 * which case [rememberReducedMotion] falls back to a local observer.
 */
val LocalReducedMotion = compositionLocalOf<Boolean?> { null }

@Composable
internal fun observeReducedMotion(): Boolean {
    val context = LocalContext.current
    val resolver = context.contentResolver

    fun read(): Boolean = Settings.Global.getFloat(
        resolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f

    var reduced by remember(resolver) { mutableStateOf(read()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = read()
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

/**
 * True when the user has disabled system animations (animator duration scale 0)
 * — the Android convention for reduce-motion. Decorative loops (waiting pulses,
 * cascades) should render their resting state instead.
 *
 * Reactive: reads [LocalReducedMotion] provided once at [CashuTheme] so
 * toggling the developer/accessibility setting mid-session is respected without
 * registering a [ContentObserver] per call site, falling back to a local
 * observer only when called outside [CashuTheme].
 */
@Composable
fun rememberReducedMotion(): Boolean =
    LocalReducedMotion.current ?: observeReducedMotion()
