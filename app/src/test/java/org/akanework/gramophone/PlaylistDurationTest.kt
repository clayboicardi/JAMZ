package org.akanework.gramophone

import android.net.Uri
import org.akanework.gramophone.logic.isSuggestPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import uk.akane.libphonograph.manipulator.PlaylistSerializer
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PlaylistDurationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun roundTrip(ext: String): Pair<String, ULong?> {
        val dir = tmp.newFolder()
        val song = File(dir, "song.flac").apply { writeText("") }
        val out = File(dir, "list.$ext")
        val playlist = PlaylistSerializer.Playlist(
            listOf(PlaylistSerializer.Entry(listOf(Uri.fromFile(song)), title = "Song",
                durationMs = 180_000uL))
        )
        PlaylistSerializer.write(RuntimeEnvironment.getApplication(), out, Uri.fromFile(out),
            playlist)
        return out.readText() to PlaylistSerializer.read(out).entries.single().durationMs
    }

    @Test
    fun m3uWritesSecondsAndRoundTrips() {
        val (text, readBack) = roundTrip("m3u")
        assertTrue(text, text.contains("#EXTINF:180,"))
        assertEquals(180_000uL, readBack)
    }

    @Test
    fun plsWritesSecondsAndRoundTrips() {
        val (text, readBack) = roundTrip("pls")
        assertTrue(text, text.contains("Length1=180"))
        assertEquals(180_000uL, readBack)
    }

    @Test
    fun wplRoundTripsWithTitle() {
        // the reader used to advance past </title> and </seq> and reject every valid WPL file
        val dir = tmp.newFolder()
        val songs = listOf("a.flac", "b.flac").map { File(dir, it).apply { writeText("") } }
        val out = File(dir, "list.wpl")
        PlaylistSerializer.write(RuntimeEnvironment.getApplication(), out, Uri.fromFile(out),
            PlaylistSerializer.Playlist(songs.map {
                PlaylistSerializer.Entry(listOf(Uri.fromFile(it)), title = it.name)
            }, title = "Mix"))
        val read = PlaylistSerializer.read(out)
        assertEquals("Mix", read.title)
        assertEquals(songs.map { Uri.fromFile(it) }, read.entries.map { it.locations.first() })
    }

    @Test
    fun xspfWithExtensionsKeepsItsEntries() {
        // tagDeepToUtf8() used to read past </extension>, failing the whole playlist
        val dir = tmp.newFolder()
        val out = File(dir, "list.xspf")
        out.writeText("""
            <?xml version="1.0" encoding="UTF-8"?>
            <playlist version="1" xmlns="http://xspf.org/ns/0/">
              <title>Mix</title>
              <extension application="http://example.com/app"><foo a="1">bar</foo></extension>
              <trackList>
                <track>
                  <location>a.flac</location>
                  <extension application="http://example.com/app"><x/></extension>
                </track>
                <track><location>b.flac</location></track>
              </trackList>
            </playlist>
        """.trimIndent())
        val read = PlaylistSerializer.read(out)
        assertEquals("Mix", read.title)
        // File.name, not Uri.lastPathSegment: on a Windows host the path has no '/' to split on
        assertEquals(listOf("a.flac", "b.flac"),
            read.entries.map { File(it.locations.first().path!!).name })
    }

    @Test
    fun m3uLocationsAreDecodedOnlyOnce() {
        // "%2520" decodes to the literal file name "song%20mix.flac", not "song mix.flac"
        val dir = tmp.newFolder()
        val out = File(dir, "list.m3u")
        out.writeText("#EXTM3U\nsong%2520mix.flac\n")
        // compare as Files: on a Windows host the Uri path is "/C:\...", which File normalizes
        assertEquals(File(dir, "song%20mix.flac"),
            File(PlaylistSerializer.read(out).entries.single().locations.first().path!!))
    }

    @Test
    fun searchSuggestionPathsMatchDespiteLeadingSlash() {
        val q = Uri.parse("content://com.clayboi.player.search/search_suggest_query/abc?limit=5")
        assertTrue(isSuggestPath(q, "search_suggest_query"))
        assertFalse(isSuggestPath(q, "search_suggest_shortcut"))
        assertFalse(isSuggestPath(Uri.parse("content://x/other"), "search_suggest_query"))
    }
}
