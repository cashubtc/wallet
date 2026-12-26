package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where [DetailLines] sets its lines ([detailLineTops]), at one pixel to a dp. */
class DetailLinesTest {
    private fun tops(vararg heights: Int, quotes: Set<Int> = emptySet(), topGap: Float = 0f) = detailLineTops(
        heights = heights.toList(),
        quotes = heights.indices.map { it in quotes },
        topGap = topGap,
        gap = 6f,
        quoteGap = 12f,
        openHeight = 14f,
    )

    @Test
    fun `lines sit together under the gap above them`() {
        assertEquals(listOf(16, 42, 56), tops(20, 14, topGap = 16f))
        assertEquals(listOf(0, 26, 52, 72), tops(20, 20, 20))
    }

    @Test
    fun `a quote stands apart on both sides`() {
        assertEquals(listOf(0, 32, 64, 84), tops(20, 20, 20, quotes = setOf(1)))
        // Nothing stands above the first line.
        assertEquals(listOf(0, 32, 52), tops(20, 20, quotes = setOf(0)))
    }

    @Test
    fun `with nothing to say it takes no room`() {
        assertEquals(listOf(0), tops(topGap = 16f))
        assertEquals(listOf(0, 0, 0), tops(0, 0, topGap = 16f))
    }

    @Test
    fun `a line that is gone leaves no gap behind`() {
        assertEquals(listOf(0, 26, 26, 46), tops(20, 0, 20).let { listOf(it[0], it[2], it[2], it[3]) })
        assertEquals(tops(20, 20).last(), tops(20, 0, 20).last())
        assertEquals(tops(20, 20).last(), tops(0, 20, 20).last())
        assertEquals(tops(20, 20).last(), tops(20, 20, 0).last())
        // A quote that has gone leaves the plain gap between its neighbours.
        assertEquals(tops(20, 20).last(), tops(20, 0, 20, quotes = setOf(1)).last())
    }

    @Test
    fun `a line opening in place brings its gap with it, so nothing below steps`() {
        val open = (0..20).map { tops(20, it, 20).last() }
        assertEquals(tops(20, 20).last(), open.first())
        assertEquals(tops(20, 20, 20).last(), open.last())
        // Each pixel it opens moves what is below by that pixel and its share
        // of the gap, never by the whole gap at once.
        open.zipWithNext { before, after ->
            assertEquals("${after - before} px in one step", true, after - before in 1..2)
        }
    }

    @Test
    fun `the first line opening in place brings the gap above it too`() {
        val open = (0..20).map { tops(it, topGap = 16f).last() }
        assertEquals(0, open.first())
        assertEquals(36, open.last())
        open.zipWithNext { before, after -> assertEquals(true, after - before in 1..3) }
    }
}
