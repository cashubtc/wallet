package com.cashu.me.ui.components

/**
 * One glyph of an amount being typed, named by its place in the typing rather
 * than on screen: how many digits come before it, and what it is (iOS
 * `AmountGlyph`). The nth digit typed keeps its name however the grouping around
 * it changes. A separator is named by the digits before it, so one that moves is
 * a new separator. The unit is one stretch, before or after the number.
 */
internal data class TypedGlyph(val id: Id, val range: IntRange) {
    data class Id(val digitsBefore: Int, val text: String)

    val isUnit: Boolean get() = id.digitsBefore == BeforeTheNumber || id.digitsBefore == AfterTheNumber
}

private const val BeforeTheNumber = -1
private const val AfterTheNumber = Int.MAX_VALUE

/** The glyphs of [text] in order, or null when there is no number in it (a hidden amount). */
internal fun typedGlyphs(text: String): List<TypedGlyph>? {
    val first = text.indexOfFirst(Char::isDigit)
    if (first < 0) return null
    var end = text.indexOfLast(Char::isDigit) + 1
    // "2." is a number still being typed: its separator is part of it, where
    // " sat" or "€" after the digits is the unit.
    while (end < text.length && text[end].isDecimalMark()) end++

    val glyphs = mutableListOf<TypedGlyph>()
    if (first > 0) glyphs += TypedGlyph(TypedGlyph.Id(BeforeTheNumber, text.substring(0, first)), 0 until first)
    var digits = 0
    for (index in first until end) {
        glyphs += TypedGlyph(TypedGlyph.Id(digits, text[index].toString()), index..index)
        if (text[index].isDigit()) digits++
    }
    if (end < text.length) {
        glyphs += TypedGlyph(TypedGlyph.Id(AfterTheNumber, text.substring(end)), end until text.length)
    }
    return glyphs
}

private fun Char.isDecimalMark(): Boolean =
    !isWhitespace() && !isLetterOrDigit() && category != CharCategory.CURRENCY_SYMBOL

/**
 * A glyph where it is drawn right now, mid-change or at rest: [x] is its left
 * edge, [y] its baseline, which differs a little between units (₿ and $), and
 * [size] its text size, which steps down as a long amount runs out of room.
 */
internal data class PlacedGlyph<L>(
    val layout: L,
    val glyph: TypedGlyph,
    val x: Float,
    val y: Float = 0f,
    val size: Float = 1f,
    val alpha: Float = 1f,
)

/** A glyph's way from where it was drawn to where it settles, or to nothing. */
internal data class TypedMove<L>(
    val layout: L,
    val glyph: TypedGlyph,
    val fromX: Float,
    val toX: Float,
    val fromY: Float,
    val toY: Float,
    val fromSize: Float,
    val toSize: Float,
    val fromAlpha: Float,
    val toAlpha: Float,
) {
    fun at(progress: Float): PlacedGlyph<L> = PlacedGlyph(
        layout = layout,
        glyph = glyph,
        x = fromX + (toX - fromX) * progress,
        y = fromY + (toY - fromY) * progress,
        size = fromSize + (toSize - fromSize) * progress,
        alpha = fromAlpha + (toAlpha - fromAlpha) * progress,
    )
}

/**
 * Moves an amount from what is [onScreen] to [next], both in reading order.
 *
 * A glyph in both slides to its new place. One only in [next] fades in, and one
 * only on screen fades out, each keeping its distance from the glyph to its left
 * so nothing overlaps on the way. Starting from what is drawn, rather than from
 * the last amount, is what lets fast typing retarget instead of restarting.
 */
internal fun <L> typedMoves(onScreen: List<PlacedGlyph<L>>, next: List<PlacedGlyph<L>>): List<TypedMove<L>> {
    val byId = onScreen.associateBy { it.glyph.id }
    val kept = next.mapNotNull { target -> byId[target.glyph.id]?.let { it.x to target.x } }

    // How far the kept glyph nearest on the left travels, or the first kept one.
    fun travelBeside(x: Float, side: (Pair<Float, Float>) -> Float): Float {
        val neighbour = kept.filter { side(it) <= x }.maxByOrNull(side) ?: kept.minByOrNull(side) ?: return 0f
        return neighbour.second - neighbour.first
    }

    val old = onScreen.first()
    val new = next.first()
    val leaving = onScreen
        .filter { gone -> next.none { it.glyph.id == gone.glyph.id } }
        .map { gone ->
            TypedMove(
                layout = gone.layout,
                glyph = gone.glyph,
                fromX = gone.x,
                toX = gone.x + travelBeside(gone.x) { k -> k.first },
                fromY = gone.y,
                toY = new.y,
                fromSize = gone.size,
                toSize = new.size,
                fromAlpha = gone.alpha,
                toAlpha = 0f,
            )
        }
    val staying = next.map { target ->
        val current = byId[target.glyph.id]
        TypedMove(
            layout = target.layout,
            glyph = target.glyph,
            fromX = current?.x ?: (target.x - travelBeside(target.x) { k -> k.second }),
            toX = target.x,
            fromY = current?.y ?: old.y,
            toY = target.y,
            fromSize = current?.size ?: old.size,
            toSize = target.size,
            fromAlpha = current?.alpha ?: 0f,
            toAlpha = 1f,
        )
    }
    return leaving + staying
}
