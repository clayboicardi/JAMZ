package org.akanework.gramophone

import androidx.media3.common.MediaItem
import org.akanework.gramophone.logic.parseQueueTitle
import org.akanework.gramophone.logic.queueTitleMediaId
import org.akanework.gramophone.logic.stripQueueTitle
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class QueueTitleIdTest {

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()

    @Test
    fun titleWithColonsRoundTrips() {
        val id = queueTitleMediaId("Live: 2026: Night 2", "album_42")
        assertEquals("album_42" to "Live: 2026: Night 2", parseQueueTitle(item(id)))
    }

    @Test
    fun innerIdMayContainColons() {
        val id = queueTitleMediaId("Some: Artist", "artist_Some: Artist")
        assertEquals("artist_Some: Artist" to "Some: Artist", parseQueueTitle(item(id)))
    }

    @Test
    fun percentAndUnicodeSurvive() {
        val id = queueTitleMediaId("100% Pure — Ünïcode", "genre_7")
        assertEquals("genre_7" to "100% Pure — Ünïcode", parseQueueTitle(item(id)))
    }

    @Test
    fun nullTitleAndPlainIds() {
        assertEquals("album_1" to "", parseQueueTitle(item(queueTitleMediaId(null, "album_1"))))
        assertEquals("MediaStore:5" to null, parseQueueTitle(item("MediaStore:5")))
    }

    @Test
    fun stripForLookups() {
        assertEquals("album_42", stripQueueTitle(queueTitleMediaId("A: B", "album_42")))
        assertEquals("songs", stripQueueTitle("songs"))
    }
}
