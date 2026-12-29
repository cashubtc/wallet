package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TypedAmountTest {
    private fun ids(text: String) = typedGlyphs(text)!!.map { it.id.digitsBefore to it.id.text }

    /** Lays [text] out ten wide per glyph, centred on zero as the hero centres its amount. */
    private fun placed(text: String): List<PlacedGlyph<String>> {
        val glyphs = typedGlyphs(text)!!
        return glyphs.mapIndexed { i, glyph -> PlacedGlyph(text, glyph, x = i * 10f - glyphs.size * 5f, alpha = 1f) }
    }

    private fun List<TypedMove<String>>.of(text: String, digitsBefore: Int) =
        single { it.glyph.id == TypedGlyph.Id(digitsBefore, text) }

    @Test
    fun `a typed digit keeps its name when the grouping moves`() {
        assertEquals(listOf(-1 to "₿", 0 to "2", 1 to "1", 2 to "0"), ids("₿210"))
        assertEquals(listOf(-1 to "₿", 0 to "2", 1 to ",", 1 to "1", 2 to "0", 3 to "0"), ids("₿2,100"))
    }

    @Test
    fun `a trailing decimal mark is part of the number and a unit is not`() {
        assertEquals(listOf(-1 to "$", 0 to "2", 1 to "."), ids("$2."))
        assertEquals(listOf(0 to "2", 1 to ",", Int.MAX_VALUE to " EUR"), ids("2, EUR"))
        assertEquals(listOf(0 to "2", Int.MAX_VALUE to "€"), ids("2€"))
        assertEquals(listOf(0 to "1", 1 to " ", 1 to "3", 2 to "3", 3 to "7", Int.MAX_VALUE to " sat"), ids("1 337 sat"))
    }

    @Test
    fun `a hidden amount has no glyphs to follow`() {
        assertNull(typedGlyphs("****"))
    }

    @Test
    fun `only the typed digit and the separator arrive`() {
        val moves = typedMoves(placed("₿210"), placed("₿2,100"))
        val arriving = moves.filter { it.fromAlpha == 0f }.map { it.glyph.id }
        assertEquals(listOf(TypedGlyph.Id(1, ","), TypedGlyph.Id(3, "0")), arriving)
        assertTrue("nothing leaves", moves.none { it.toAlpha == 0f })
    }

    @Test
    fun `an arriving digit starts beside the one before it`() {
        val moves = typedMoves(placed("₿21"), placed("₿215"))
        val before = moves.of("1", 1)
        val typed = moves.of("5", 2)
        assertEquals(10f, typed.fromX - before.fromX, 0.001f)
        assertEquals(10f, typed.toX - before.toX, 0.001f)
    }

    @Test
    fun `a deleted digit fades out beside the one before it`() {
        val moves = typedMoves(placed("₿215"), placed("₿21"))
        val gone = moves.of("5", 2)
        assertEquals(0f, gone.toAlpha, 0f)
        assertEquals(10f, gone.toX - moves.of("1", 1).toX, 0.001f)
    }

    @Test
    fun `a flip holds the digits both units share`() {
        val moves = typedMoves(placed("₿2,150"), placed("$2.15"))
        val held = moves.filter { it.fromAlpha == 1f && it.toAlpha == 1f }.map { it.glyph.id.text }
        assertEquals(listOf("2", "1", "5"), held)
    }

    @Test
    fun `a key pressed mid-change carries on from what is drawn`() {
        val half = typedMoves(placed("₿21"), placed("₿215")).map { it.at(0.5f) }
        val next = typedMoves(half, placed("₿2,150"))
        for (glyph in half) {
            val move = next.of(glyph.glyph.id.text, glyph.glyph.id.digitsBefore)
            assertEquals(glyph.x, move.fromX, 0.001f)
            assertEquals(glyph.alpha, move.fromAlpha, 0.001f)
        }
    }

    @Test
    fun `glyphs glide between the baselines of two units`() {
        val from = placed("₿2,150").map { it.copy(y = 60f) }
        val moves = typedMoves(from, placed("$2.15").map { it.copy(y = 58f) })
        assertTrue(moves.all { it.fromY == 60f && it.toY == 58f })
    }

    @Test
    fun `an amount that runs out of room shrinks in place`() {
        val moves = typedMoves(placed("₿215").map { it.copy(size = 64f) }, placed("₿2,150").map { it.copy(size = 56f) })
        assertTrue(moves.all { it.fromSize == 64f && it.toSize == 56f })
        assertEquals(60f, moves.first().at(0.5f).size, 0.001f)
    }

    @Test
    fun `a digit deleted and typed again comes back from where it was`() {
        val fading = typedMoves(placed("₿215"), placed("₿21")).map { it.at(0.5f) }
        val back = typedMoves(fading, placed("₿215")).of("5", 2)
        assertEquals(0.5f, back.fromAlpha, 0.001f)
        assertEquals(1f, back.toAlpha, 0f)
    }
}
