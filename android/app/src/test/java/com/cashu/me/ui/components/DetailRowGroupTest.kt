package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a [DetailRowGroup] draws the hairlines between its rows ([rowDividers]). */
class DetailRowGroupTest {
    private val fade = 50f

    private fun dividers(vararg heights: Int) = rowDividers(heights.toList(), fade)

    @Test
    fun `an empty group and a single row have no dividers`() {
        assertTrue(dividers().isEmpty())
        assertTrue(dividers(0, 0).isEmpty())
        assertTrue(dividers(100).isEmpty())
    }

    @Test
    fun `a divider sits where each row meets the one before it`() {
        assertEquals(
            listOf(RowDivider(top = 100, alpha = 1f), RowDivider(top = 220, alpha = 1f)),
            dividers(100, 120, 100),
        )
    }

    @Test
    fun `a row left out takes no room and has no divider`() {
        assertEquals(listOf(RowDivider(top = 100, alpha = 1f)), dividers(0, 100, 0, 100, 0))
    }

    @Test
    fun `a closing last row takes the divider above it away`() {
        assertEquals(listOf(RowDivider(top = 100, alpha = 0.4f)), dividers(100, 20))
    }

    @Test
    fun `a closing first row leaves no divider at the top edge`() {
        assertEquals(listOf(RowDivider(top = 20, alpha = 0.4f)), dividers(20, 100))
    }

    @Test
    fun `a closing middle row keeps one divider, never two`() {
        // The divider above it fades; the one under it stays and becomes the
        // divider between its neighbours once it has gone.
        assertEquals(
            listOf(RowDivider(top = 100, alpha = 0.4f), RowDivider(top = 120, alpha = 1f)),
            dividers(100, 20, 100),
        )
        assertEquals(listOf(RowDivider(top = 100, alpha = 1f)), dividers(100, 0, 100))
    }

    @Test
    fun `two rows closing at the top leave nothing at the edge`() {
        assertEquals(
            listOf(RowDivider(top = 10, alpha = 0.2f), RowDivider(top = 30, alpha = 0.4f)),
            dividers(10, 20, 100),
        )
    }
}
