package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which rows of a [DetailRowGroup] share a line ([detailRowLines]; iOS `DetailFactsLayout.lines`). */
class DetailRowGroupTest {
    @Test
    fun `two short facts share a line, in order`() {
        assertEquals(listOf(listOf(0, 1), listOf(2)), detailRowLines(listOf(true, true, true)))
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3)), detailRowLines(listOf(false, true, true, false)))
    }

    @Test
    fun `a long fact, or one that can be tapped, keeps a line of its own`() {
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), detailRowLines(listOf(true, false, true)))
        assertEquals(listOf(listOf(0), listOf(1)), detailRowLines(listOf(false, false)))
    }

    @Test
    fun `an empty group has no lines`() {
        assertEquals(emptyList<List<Int>>(), detailRowLines(emptyList()))
    }
}
