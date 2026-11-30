package org.akanework.gramophone

import org.akanework.gramophone.logic.utils.PrefsListUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsListUtilsTest {

    @Test
    fun roundTripPreservesOrderAndDuplicates() {
        val input = listOf("b", "a", "c", "a", "b", "  padded  ")
        val (set, grp) = PrefsListUtils.dump(input)
        assertEquals(listOf("b", "a", "c", "a", "b", "padded"), PrefsListUtils.parse(set, grp))
    }

    @Test
    fun emptyGroupParsesToEmptyList() {
        assertEquals(emptyList<String>(), PrefsListUtils.parse(emptySet(), ""))
    }

    @Test(expected = NoSuchElementException::class)
    fun missingEntryThrows() {
        PrefsListUtils.parse(setOf("a"), "b".hashCode().toString())
    }

    @Test
    fun firstMatchInSetIterationOrderWinsOnHashCollision() {
        // "Aa" and "BB" share String.hashCode(); old implementation returned the first match in
        // the set's iteration order, keep that behaviour.
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val set = linkedSetOf("Aa", "BB")
        assertEquals(listOf("Aa"), PrefsListUtils.parse(set, "Aa".hashCode().toString()))
    }

    @Test
    fun largeLibraryQueueParsesQuickly() {
        // JAMZ's shuffle-all queue can hold the whole ~40k-track library. The old O(n^2) lookup
        // took far longer than this budget, which stalled service start / playback resumption.
        val input = List(40_000) { "ver_1:$it:content://media/external/audio/media/$it:title$it" }
        val (set, grp) = PrefsListUtils.dump(input)
        val start = System.nanoTime()
        val out = PrefsListUtils.parse(set, grp)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(input, out)
        assertTrue("parse took ${elapsedMs}ms", elapsedMs < 2_000)
    }
}
