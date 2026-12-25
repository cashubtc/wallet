package com.cashu.me.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.util.lerp
import com.cashu.me.ui.theme.quietSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * How far a changed digit travels as it rolls, as a fraction of the line box.
 * Short enough that the old and new digit overlap mid-roll, as `.numericText`'s
 * do, rather than reading as two separate slides, and that neither reaches the
 * converted amount on the line below.
 */
private const val RollTravel = 0.28f

/**
 * The iOS `.snappy` response without its bounce: a balance that overshoots
 * reads as a miscount.
 */
private val RollSpec = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

/**
 * The roll runs through the changed digits from left to right, as `.numericText`
 * does: each starts this long after the one before it. A long amount closes the
 * gap up instead of running past [RollMaxRippleMs].
 */
private const val RollRippleMs = 80f
private const val RollMaxRippleMs = 240f

/** [AmountText]'s cross-fade, for changes that are not a value change within one format. */
private val CrossFadeSpec = spring<Float>(stiffness = Spring.StiffnessMedium)

/**
 * [AmountText] whose digits roll on a value change, the Android twin of iOS
 * `.contentTransition(.numericText(value:))`: digits that changed roll up as the
 * amount grows and down as it shrinks, everything else holds and slides as the
 * centred amount re-centres, and a glyph the amount gains or loses on the left
 * fades. A change of format (sats ↔ fiat, another unit) cross-fades as before.
 *
 * [typed] is an amount on a keypad, where no value changes: each digit keeps its
 * place in the typing, so the one just typed fades in at the end, the others
 * slide aside, and a separator that moves fades from one place to the other. See
 * [typedMoves].
 *
 * The one [Text] stays the single source of truth: it lays out (including
 * [TextAutoSize]), owns the semantics and draws the amount at rest. Only while a
 * change animates does this draw instead — the outgoing and incoming layouts it
 * captured, clipped glyph by glyph to the same positions the [Text] put them —
 * so the resting render is pixel-for-pixel the plain [Text].
 */
@Composable
internal fun RollingAmountText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier,
    maxLines: Int,
    overflow: TextOverflow,
    autoSize: TextAutoSize?,
    typed: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val roll = remember { DigitRollState(scope) }
    roll.typed = typed
    roll.color = style.color
    Text(
        text = text,
        style = style,
        modifier = modifier
            .onPlaced { roll.coordinates = it }
            .drawWithContent { roll.draw(this) },
        maxLines = maxLines,
        overflow = overflow,
        autoSize = autoSize,
        onTextLayout = roll::onTextLayout,
    )
}

private sealed interface AmountChange {
    data class Roll(val plan: DigitRollPlan, val clock: RollClock) : AmountChange
    data class Typed(val moves: List<TypedMove<TextLayoutResult>>) : AmountChange
    data object CrossFade : AmountChange
}

/**
 * Times a roll of [rolls] digits. The transition's own progress is plain time
 * from 0 to 1; each digit reads its spring off it, later the further right it is.
 */
private class RollClock(rolls: Int) {
    private val spring = TargetBasedAnimation(RollSpec, Float.VectorConverter, 0f, 1f)
    private val stepMs = if (rolls > 1) minOf(RollRippleMs, RollMaxRippleMs / (rolls - 1)) else 0f
    val durationMs: Int = (spring.durationNanos / 1_000_000f + stepMs * (rolls - 1).coerceAtLeast(0)).toInt()

    /** How far the [order]th rolling digit is; 0 is also the pace of everything that only slides. */
    fun progress(time: Float, order: Int = 0): Float {
        val ms = time * durationMs - order * stepMs
        return if (ms <= 0f) 0f else spring.getValueFromNanos((ms * 1_000_000f).toLong())
    }
}

private class AmountTransition(
    val from: TextLayoutResult,
    val to: TextLayoutResult,
    val change: AmountChange,
    /** Where the outgoing layout was drawn, in root coordinates. */
    val fromRootX: Float,
    val progress: Animatable<Float, AnimationVector1D>,
    /**
     * The change this one cut short, held where it was drawn. It fades out in
     * place of [from], so a new amount mid-change leaves from what was on
     * screen instead of jumping to the amount that was arriving.
     */
    val interrupted: Interrupted? = null,
    /**
     * A roll still running when this one began. This one draws it wherever it
     * would draw [from], so a second value landing mid-roll turns only its own
     * digits and the rest finish what they were doing. Only a roll whose digits
     * stand still can be cut up by digit like that; see [canStayUnderway].
     */
    val underway: AmountTransition? = null,
)

/**
 * Whether another roll can start on top. A change that is sliding or cross-fading
 * has its glyphs away from where they settle, so cutting it at the settled digits
 * would slice through them.
 */
private val AmountTransition.canStayUnderway: Boolean
    get() = interrupted == null && (change as? AmountChange.Roll)?.plan?.keepsLength == true

private class Interrupted(val transition: AmountTransition, val progress: Float)

private class DigitRollState(private val scope: CoroutineScope) {
    var coordinates: LayoutCoordinates? = null
    var typed = false

    /**
     * The ink as it is now. A captured layout keeps the colour it was measured
     * with, and an amount can dim (over balance) on the key that changes it.
     */
    var color: Color = Color.Unspecified
    private var laidOut: TextLayoutResult? = null
    private var lastDrawnRootX = Float.NaN
    private var transition by mutableStateOf<AmountTransition?>(null)
    private val jobs = mutableListOf<Job>()

    fun onTextLayout(result: TextLayoutResult) {
        val previous = laidOut
        laidOut = result
        if (previous == null) return
        if (previous.layoutInput.text.text == result.layoutInput.text.text) {
            // Same amount, new constraints: keep animating toward the fresh layout.
            transition?.let {
                val change = when (val change = it.change) {
                    is AmountChange.Typed -> AmountChange.Typed(change.moves.settlingInto(it.to, result))
                    else -> change
                }
                transition = AmountTransition(it.from, result, change, it.fromRootX, it.progress, it.interrupted, it.underway)
            }
            return
        }
        // A new amount mid-change leaves from what is on screen (see start).
        start(from = previous, to = result)
    }

    private fun start(from: TextLayoutResult, to: TextLayoutResult) {
        // A layout that ran out of room has no glyphs to move, and a roll needs
        // them at one size too: cross-fade the rest.
        val wholeLines = from.lineCount == 1 && to.lineCount == 1 &&
            !from.isLineEllipsized(0) && !to.isLineEllipsized(0) &&
            from.size.height == to.size.height
        val sameLine = wholeLines && from.textSize == to.textSize &&
            from.getLineBaseline(0) == to.getLineBaseline(0)
        if (typed && wholeLines && startTyped(from, to)) return
        val plan = digitRollPlan(from.layoutInput.text.text, to.layoutInput.text.text)
        val current = transition?.takeIf { it.progress.value < 1f }
        if (plan != null && sameLine && (current == null || current.canStayUnderway)) {
            val clock = RollClock(rolls = plan.pieces.count { it is DigitRollPiece.Roll })
            run(
                AmountTransition(
                    from, to, AmountChange.Roll(plan, clock), lastDrawnRootX, Animatable(0f), underway = current,
                ),
                tween(clock.durationMs, easing = LinearEasing),
            )
        } else {
            // Mid-change, what is on screen is neither amount: freeze it and fade
            // it out under the new one rather than snapping to the arriving amount
            // first (the hero's bitcoin, fiat and private taps in quick succession).
            val interrupted = current?.let { Interrupted(it, it.progress.value) }
            run(
                AmountTransition(from, to, AmountChange.CrossFade, lastDrawnRootX, Animatable(0f), interrupted),
                CrossFadeSpec,
            )
        }
    }

    /** Starts from the glyphs as drawn, so a key pressed mid-change carries on from there. */
    private fun startTyped(from: TextLayoutResult, to: TextLayoutResult): Boolean {
        val next = to.placedGlyphs() ?: return false
        val current = transition?.takeIf { it.progress.value < 1f }
        val onScreen = when (val change = current?.change) {
            null -> from.placedGlyphs() ?: return false
            is AmountChange.Typed -> change.moves.map { it.at(current.progress.value) }.filter { it.alpha > 0f }
            // A cross-fade has no glyphs to carry on from.
            else -> return false
        }
        // The amount fills its width, so both layouts share their coordinates.
        run(
            AmountTransition(from, to, AmountChange.Typed(typedMoves(onScreen, next)), lastDrawnRootX, Animatable(0f)),
            quietSpec(),
        )
        return true
    }

    private fun run(next: AmountTransition, spec: AnimationSpec<Float>) {
        transition = next
        // A change this one still draws keeps running to its own end.
        if (next.underway == null) jobs.forEach(Job::cancel)
        jobs.removeAll { !it.isActive }
        jobs += scope.launch {
            next.progress.animateTo(1f, spec)
            if (transition?.progress === next.progress) transition = null
        }
    }

    fun draw(scope: ContentDrawScope) = with(scope) {
        val rootX = coordinates?.takeIf { it.isAttached }?.positionInRoot()?.x ?: 0f
        val current = transition
        if (current == null) {
            drawContent()
        } else {
            drawTransition(current, current.progress.value, rootX)
        }
        lastDrawnRootX = rootX
    }

    private fun DrawScope.drawTransition(t: AmountTransition, p: Float, rootX: Float) {
        // The outgoing layout was drawn where this node used to sit; a
        // wrap-content amount re-centres its node the moment it re-measures.
        val shift = if (t.fromRootX.isNaN() || rootX.isNaN()) 0f else t.fromRootX - rootX
        val interrupted = t.interrupted
        if (interrupted != null) {
            translate(left = shift) {
                withAlpha(1f - p) {
                    drawTransition(interrupted.transition, interrupted.progress, rootX = t.fromRootX)
                }
            }
            drawLayer(t.to, alpha = p)
            return
        }
        when (val change = t.change) {
            AmountChange.CrossFade -> {
                translate(left = shift) { drawLayer(t.from, alpha = 1f - p) }
                drawLayer(t.to, alpha = p)
            }
            is AmountChange.Roll -> drawRoll(t, change.plan, change.clock, shift, time = p)
            is AmountChange.Typed -> change.moves.forEach { drawTyped(it.at(p)) }
        }
    }

    private fun DrawScope.drawTyped(placed: PlacedGlyph<TextLayoutResult>) {
        if (placed.alpha <= 0f) return
        val band = placed.layout.band(placed.glyph.range)
        val baseline = placed.layout.getLineBaseline(0)
        val scale = placed.size / placed.layout.textSize
        withTransform({
            translate(left = placed.x - band.left, top = placed.y - baseline)
            scale(scale, pivot = Offset(band.left, baseline))
        }) {
            when {
                placed.alpha >= 1f -> drawGlyphs(placed.layout, band, dx = 0f)
                // A unit may wear its own ink, which only a layer fades.
                placed.glyph.isUnit -> withAlpha(placed.alpha) { drawGlyphs(placed.layout, band, dx = 0f) }
                else -> drawGlyphs(placed.layout, band, dx = 0f, alpha = placed.alpha)
            }
        }
    }

    private fun DrawScope.drawRoll(t: AmountTransition, plan: DigitRollPlan, clock: RollClock, shift: Float, time: Float) {
        // Everything that slides moves as one; only the rolls ripple.
        val p = clock.progress(time)
        var order = 0
        val travel = (t.to.getLineBottom(0) - t.to.getLineTop(0)) * RollTravel
        // Up: the new digit rises from below while the old one leaves upward.
        val sign = if (plan.direction == DigitRollDirection.Up) 1f else -1f
        for (piece in plan.pieces) {
            when (piece) {
                is DigitRollPiece.Hold -> {
                    val from = t.from.band(piece.from)
                    val to = t.to.band(piece.to)
                    val x = lerp(from.left + shift, to.left, p)
                    if (t.underway != null) {
                        drawOutgoing(t, from, dx = x - from.left)
                    } else {
                        drawGlyphs(t.to, to, dx = x - to.left)
                    }
                }
                is DigitRollPiece.Roll -> {
                    val from = t.from.band(piece.from..piece.from)
                    val to = t.to.band(piece.to..piece.to)
                    val x = lerp(from.left + shift, to.left, p)
                    val roll = clock.progress(time, order++)
                    drawOutgoing(t, from, dx = x - from.left, dy = -sign * travel * roll, alpha = 1f - roll)
                    drawGlyphs(t.to, to, dx = x - to.left, dy = sign * travel * (1f - roll), alpha = roll)
                }
                is DigitRollPiece.Enter -> {
                    val anchorFrom = t.from.band(piece.anchor.from..piece.anchor.from)
                    val anchorTo = t.to.band(piece.anchor.to..piece.anchor.to)
                    val dx = (anchorFrom.left + shift - anchorTo.left) * (1f - p)
                    drawGlyphs(t.to, t.to.band(piece.to..piece.to), dx = dx, alpha = p)
                }
                is DigitRollPiece.Exit -> {
                    val anchorFrom = t.from.band(piece.anchor.from..piece.anchor.from)
                    val anchorTo = t.to.band(piece.anchor.to..piece.anchor.to)
                    val x = lerp(anchorFrom.left + shift, anchorTo.left, p)
                    drawOutgoing(t, t.from.band(piece.from..piece.from), dx = x - anchorFrom.left, alpha = 1f - p)
                }
            }
        }
    }

    /** [band] of what the roll [t] leaves behind: its old amount, or the change still arriving at it. */
    private fun DrawScope.drawOutgoing(t: AmountTransition, band: Rect, dx: Float, dy: Float = 0f, alpha: Float = 1f) {
        val underway = t.underway
        if (underway == null) {
            drawGlyphs(t.from, band, dx, dy, alpha)
            return
        }
        if (alpha <= 0f) return
        translate(left = dx, top = dy) {
            clipRect(left = band.left, top = -size.height, right = band.right, bottom = size.height * 2) {
                val picture: DrawScope.() -> Unit = { drawTransition(underway, underway.progress.value, rootX = t.fromRootX) }
                if (alpha >= 1f) picture() else withAlpha(alpha, picture)
            }
        }
    }

    /**
     * Paints only [band] of [layout], moved by [dx], [dy]. Clipping the whole
     * layout keeps the glyphs exactly as the [Text] shaped them — kerning, the
     * `₿` face, the unit's styled run — rather than re-measuring each one.
     */
    private fun DrawScope.drawGlyphs(
        layout: TextLayoutResult,
        band: Rect,
        dx: Float,
        dy: Float = 0f,
        alpha: Float = Float.NaN,
    ) {
        translate(left = dx, top = dy) {
            clipRect(left = band.left, top = -size.height, right = band.right, bottom = size.height * 2) {
                // The value's own glyphs carry only the base colour, which the
                // alpha modulates; held runs (the unit) draw untouched.
                drawText(layout, color = color, alpha = alpha)
            }
        }
    }

    /**
     * A whole layout at [alpha], through a layer so styled runs fade with the
     * rest: `drawText`'s alpha reaches only the base colour, not a span's.
     */
    private fun DrawScope.drawLayer(layout: TextLayoutResult, alpha: Float) {
        val bounds = Rect(0f, -size.height, size.width.coerceAtLeast(layout.size.width.toFloat()), size.height * 2)
        drawIntoCanvas { canvas ->
            canvas.saveLayer(bounds, Paint().apply { this.alpha = alpha.coerceIn(0f, 1f) })
            drawText(layout, color = color)
            canvas.restore()
        }
    }

    /** Whatever [block] draws, at [alpha] as one layer (a frozen mid-change amount). */
    private fun DrawScope.withAlpha(alpha: Float, block: DrawScope.() -> Unit) {
        val bounds = Rect(-size.width, -size.height, size.width * 2, size.height * 2)
        drawIntoCanvas { canvas ->
            canvas.saveLayer(bounds, Paint().apply { this.alpha = alpha.coerceIn(0f, 1f) })
            block()
            canvas.restore()
        }
    }
}

/** The size this layout settled on, after any auto-sizing. */
private val TextLayoutResult.textSize: Float get() = layoutInput.style.fontSize.value

/** This layout's glyphs at rest, or null when it holds no number. */
private fun TextLayoutResult.placedGlyphs(): List<PlacedGlyph<TextLayoutResult>>? =
    typedGlyphs(layoutInput.text.text)
        ?.map { PlacedGlyph(this, it, x = band(it.range).left, y = getLineBaseline(0), size = textSize) }

/** The same moves, ending in [fresh], a new layout of the amount [settled] holds. */
private fun List<TypedMove<TextLayoutResult>>.settlingInto(
    settled: TextLayoutResult,
    fresh: TextLayoutResult,
): List<TypedMove<TextLayoutResult>> = map { move ->
    if (move.layout !== settled || move.toAlpha == 0f) return@map move
    move.copy(
        layout = fresh,
        toX = fresh.band(move.glyph.range).left,
        toY = fresh.getLineBaseline(0),
        toSize = fresh.textSize,
    )
}

/** The horizontal stretch [range] occupies in this layout. */
private fun TextLayoutResult.band(range: IntRange): Rect {
    val first = getBoundingBox(range.first)
    val last = getBoundingBox(range.last)
    return Rect(first.left, first.top, last.right, last.bottom)
}
