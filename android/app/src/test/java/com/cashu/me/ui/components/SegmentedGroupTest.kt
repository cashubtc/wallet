package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a [SegmentedGroup] lays its rows out ([segmentBounds]). */
class SegmentedGroupTest {
    private val gap = 5
    private val outer = 60f
    private val inner = 10f

    private fun bounds(vararg heights: Int) = segmentBounds(heights.toList(), gap, outer, inner)

    @Test
    fun `an empty group has no segments`() {
        assertTrue(bounds().isEmpty())
        assertTrue(bounds(0, 0).isEmpty())
    }

    @Test
    fun `one row rounds every corner`() {
        assertEquals(listOf(SegmentBounds(0, 0, 100, outer, outer)), bounds(100))
    }

    @Test
    fun `rows sit a gap apart with small corners where they meet`() {
        assertEquals(
            listOf(
                SegmentBounds(index = 0, top = 0, height = 100, topCorner = outer, bottomCorner = inner),
                SegmentBounds(index = 1, top = 105, height = 120, topCorner = inner, bottomCorner = inner),
                SegmentBounds(index = 2, top = 230, height = 100, topCorner = inner, bottomCorner = outer),
            ),
            bounds(100, 120, 100),
        )
    }

    @Test
    fun `a row left out takes no room and no gap`() {
        val segments = bounds(0, 100, 0, 100, 0)
        assertEquals(listOf(1, 3), segments.map { it.index })
        assertEquals(listOf(0, 105), segments.map { it.top })
        assertEquals(outer, segments.first().topCorner)
        assertEquals(outer, segments.last().bottomCorner)
    }

    @Test
    fun `a row opening or closing brings its gap and rounds its neighbour on the way`() {
        // Closing, 20 tall: the gap holds, and the row above rounds by as much as it has gone.
        val closing = bounds(100, 20)
        assertEquals(105, closing[1].top)
        assertEquals(outer - 20, closing[0].bottomCorner)
        // Nearly gone: the gap shrinks with it, and the row above is all but round.
        val nearlyGone = bounds(100, 2)
        assertEquals(102, nearlyGone[1].top)
        assertEquals(outer - 2, nearlyGone[0].bottomCorner)
    }
}
