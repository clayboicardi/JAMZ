package org.akanework.gramophone

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import androidx.preference.PreferenceManager
import org.akanework.gramophone.logic.GramophonePlaybackService
import org.akanework.gramophone.logic.QueueBoard
import org.akanework.gramophone.logic.utils.CircularShuffleOrder
import org.akanework.gramophone.logic.utils.LastPlayedManager
import org.akanework.gramophone.logic.utils.exoplayer.EndedWorkaroundPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class LastPlayedManagerTest {

    private lateinit var context: Context
    private lateinit var exoPlayer: ExoPlayer
    private lateinit var player: EndedWorkaroundPlayer

    private val main get() = context.getSharedPreferences("LastPlayedManager", 0)
    private val queue get() = context.getSharedPreferences("LastPlayedManagerQueue", 0)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        exoPlayer = ExoPlayer.Builder(context).build()
        // Service instance only backs QueueBoard; it is never started (no onCreate()).
        val service = Robolectric.buildService(GramophonePlaybackService::class.java).get()
        player = EndedWorkaroundPlayer(
            context, PreferenceManager.getDefaultSharedPreferences(context), exoPlayer,
            { null }, QueueBoard(service)
        )
    }

    @After
    fun tearDown() {
        exoPlayer.release()
    }

    private fun items(n: Int) = List(n) {
        MediaItem.Builder()
            .setMediaId("MediaStore:$it")
            .setUri("content://media/external/audio/media/$it")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song $it").setArtist("A").build())
            .build()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!cond()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out: $what")
            Thread.sleep(10)
        }
    }

    private fun restore(lpm: LastPlayedManager): MediaItemsWithStartPosition? {
        var done = false
        var result: MediaItemsWithStartPosition? = null
        CoroutineScope(Dispatchers.Default).launch {
            lpm.restore { restored ->
                result = restored?.items
                done = true
            }
        }
        waitFor("restore") { done }
        return result
    }

    @Test
    fun saveWritesQueueToSeparateFileAndRestores() {
        exoPlayer.setMediaItems(items(50), 7, 1234L)
        shadowOf(Looper.getMainLooper()).idle()
        val lpm = LastPlayedManager(context, player)
        lpm.save()
        waitFor("queue saved") { queue.contains("last_played_grp") && main.contains("has_queue") }

        assertFalse(main.contains("last_played_lst"))
        assertFalse(main.contains("last_played_grp"))
        assertTrue(LastPlayedManager.hasSavedQueue(context))

        val restored = restore(LastPlayedManager(context, player))
        assertNotNull(restored)
        assertEquals(50, restored!!.mediaItems.size)
        assertEquals("MediaStore:7", restored.mediaItems[restored.startIndex].mediaId)
        assertEquals((0 until 50).map { "MediaStore:$it" }, restored.mediaItems.map { it.mediaId })
    }

    @Test
    fun legacySingleFileQueueIsRestoredAndMigrated() {
        // Produce a queue, then move it to where older JAMZ versions kept it.
        exoPlayer.setMediaItems(items(20), 3, 0L)
        shadowOf(Looper.getMainLooper()).idle()
        LastPlayedManager(context, player).save()
        waitFor("queue saved") { queue.contains("last_played_grp") && main.contains("has_queue") }
        val lst = queue.getStringSet("last_played_lst", null)!!.toSet()
        val grp = queue.getString("last_played_grp", null)!!
        queue.edit().clear().commit()
        main.edit().remove("has_queue").putStringSet("last_played_lst", lst)
            .putString("last_played_grp", grp).commit()
        assertTrue(LastPlayedManager.hasSavedQueue(context)) // legacy check still works

        val lpm = LastPlayedManager(context, player)
        val restored = restore(lpm)
        assertEquals((0 until 20).map { "MediaStore:$it" }, restored!!.mediaItems.map { it.mediaId })

        // First save after upgrade moves the queue and drops the legacy copy.
        lpm.save()
        waitFor("migrated") { queue.contains("last_played_grp") && !main.contains("last_played_grp") }
        assertFalse(main.contains("last_played_lst"))
        assertEquals(grp, queue.getString("last_played_grp", null))

        val again = restore(LastPlayedManager(context, player))
        assertEquals((0 until 20).map { "MediaStore:$it" }, again!!.mediaItems.map { it.mediaId })
    }

    @Test
    fun unchangedShuffledQueueIsNotRewrittenOnEverySave() {
        exoPlayer.setMediaItems(items(30), 0, 0L)
        exoPlayer.setShuffleOrder(CircularShuffleOrder(player, 0, 30, 42L))
        exoPlayer.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()
        val lpm = LastPlayedManager(context, player)
        runBlocking { lpm.save()!!.join() }
        assertTrue(queue.contains("shuffle_persist"))

        val rewritten = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            rewritten.add(key)
        }
        queue.registerOnSharedPreferenceChangeListener(listener)
        // play/pause/skip without changing the queue or its shuffle order
        runBlocking { lpm.save()!!.join() }
        runBlocking { lpm.save()!!.join() }
        shadowOf(Looper.getMainLooper()).idle()
        queue.unregisterOnSharedPreferenceChangeListener(listener)
        assertEquals(emptyList<String?>(), rewritten)

        // ...but a new shuffle order is persisted
        exoPlayer.setShuffleOrder(CircularShuffleOrder(player, 5, 30, 7L))
        runBlocking { lpm.save()!!.join() }
        val restored = restore(LastPlayedManager(context, player))
        assertEquals(30, restored!!.mediaItems.size)
    }

    @Test
    fun settingAnEmptyListClearsTheQueue() {
        // Play All / Shuffle All on an empty list used to throw NoSuchElementException
        player.setMediaItems(items(3))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, exoPlayer.mediaItemCount)
        player.setMediaItems(emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, exoPlayer.mediaItemCount)
    }

    @Test
    fun emptyQueueReportsNoSavedQueue() {
        LastPlayedManager(context, player).save()
        waitFor("saved") { main.contains("has_queue") }
        assertFalse(LastPlayedManager.hasSavedQueue(context))
    }
}
