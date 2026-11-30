package org.akanework.gramophone

import org.akanework.gramophone.logic.pageOf
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserPagingTest {
    private val items = (0 until 1000).toList()

    @Test
    fun largePagesAreNotTruncatedOrShifted() {
        assertEquals((0 until 500).toList(), pageOf(items, 0, 500))
        // used to start at 200 because the page size was clamped to 200
        assertEquals((500 until 1000).toList(), pageOf(items, 1, 500))
    }

    @Test
    fun smallPagesAndBounds() {
        assertEquals((20 until 30).toList(), pageOf(items, 2, 10))
        assertEquals((990 until 1000).toList(), pageOf(items, 33, 30))
        assertEquals(emptyList<Int>(), pageOf(items, 34, 30))
        assertEquals(emptyList<Int>(), pageOf(items, -1, 10))
        assertEquals(emptyList<Int>(), pageOf(items, 0, 0))
        assertEquals(emptyList<Int>(), pageOf(items, Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
