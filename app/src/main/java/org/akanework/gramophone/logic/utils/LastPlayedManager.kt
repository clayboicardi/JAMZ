/*
 *     Copyright (C) 2024 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.logic.utils

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.edit
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.BuildConfig
import org.akanework.gramophone.logic.getFile
import org.akanework.gramophone.logic.utils.exoplayer.EndedWorkaroundPlayer
import uk.akane.libphonograph.items.EXTRA_ADD_DATE
import uk.akane.libphonograph.items.EXTRA_ALBUM_ID
import uk.akane.libphonograph.items.EXTRA_ARTIST_ID
import uk.akane.libphonograph.items.EXTRA_CD_TRACK_NUMBER
import uk.akane.libphonograph.items.EXTRA_FILE
import uk.akane.libphonograph.items.EXTRA_HD_ARTWORK_URI
import uk.akane.libphonograph.items.EXTRA_MODIFIED_DATE
import uk.akane.libphonograph.items.addDate
import uk.akane.libphonograph.items.albumId
import uk.akane.libphonograph.items.artistId
import uk.akane.libphonograph.items.cdTrackNumber
import uk.akane.libphonograph.items.hdArtworkUri
import uk.akane.libphonograph.items.modifiedDate
import java.nio.charset.StandardCharsets

class LastPlayedManager(
    context: Context,
    private val controller: EndedWorkaroundPlayer
) {

    companion object {
        private const val TAG = "LastPlayedManager"
        private const val PREFS_NAME = "LastPlayedManager"

        // The queue (which can be the whole ~40k track library) and its shuffle order live in
        // their own file. SharedPreferences rewrites the entire file on every apply(), and save()
        // runs on every play/pause/skip, so keeping them next to the position meant rewriting
        // megabytes of XML each time, and the main thread blocks on pending writes
        // (QueuedWork.waitToFinish) whenever the service receives a start command.
        private const val QUEUE_PREFS_NAME = "LastPlayedManagerQueue"
        private const val KEY_LST = "last_played_lst"
        private const val KEY_GRP = "last_played_grp"
        private const val KEY_SHUFFLE = "shuffle_persist"
        private const val KEY_HAS_QUEUE = "has_queue"

        /** Cheap enough for a BroadcastReceiver on the main thread: never loads the queue file. */
        fun hasSavedQueue(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_NAME, 0)
            return if (prefs.contains(KEY_HAS_QUEUE)) prefs.getBoolean(KEY_HAS_QUEUE, false)
            else !prefs.getString(KEY_GRP, null).isNullOrEmpty() // not migrated yet
        }
    }

    /** Queue data known to be on disk in [queuePrefs], or null if unknown. */
    private data class SavedQueue(val grp: String, val shuffle: String?)

    var allowSavingState = true
    private var job: Job? = null
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, 0) }
    private val queuePrefs by lazy { context.getSharedPreferences(QUEUE_PREFS_NAME, 0) }
    private val saveDispatcher = Dispatchers.Default.limitedParallelism(1)
    @Volatile
    private var savedQueue: SavedQueue? = null

    private fun dumpPlaylist(): MediaItemsWithStartPosition {
        val items = mutableListOf<MediaItem>()
        for (i in 0 until controller.mediaItemCount) {
            items.add(controller.getMediaItemAt(i))
        }
        return MediaItemsWithStartPosition(
            items, controller.currentMediaItemIndex, controller.currentPosition
        )
    }

    fun eraseShuffleOrder() {
        queuePrefs.edit(commit = true) {
            remove(KEY_SHUFFLE)
        }
        prefs.edit(commit = true) {
            remove(KEY_SHUFFLE) // legacy location
        }
        savedQueue = savedQueue?.copy(shuffle = null)
    }

    // Persistent(order) draws a fresh seed from the order's Random every time, so snapshotting on
    // each save made the serialized shuffle differ every time and defeated the "queue unchanged"
    // check. ExoPlayer shuffle orders are immutable (changes create a new instance), so reuse the
    // snapshot while the instance is the same. Main thread only.
    private var lastShuffleOrder: CircularShuffleOrder? = null
    private var lastShuffleSnapshot: CircularShuffleOrder.Persistent? = null

    private fun shuffleSnapshot(order: CircularShuffleOrder): CircularShuffleOrder.Persistent {
        lastShuffleSnapshot?.let { if (order === lastShuffleOrder) return it }
        return CircularShuffleOrder.Persistent(order).also {
            lastShuffleOrder = order
            lastShuffleSnapshot = it
        }
    }

    /** Returns the background write job (for tests), or null if saving is currently disabled. */
    fun save(): Job? {
        if (!allowSavingState) {
            Log.i(TAG, "skipped save")
            return null
        }
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "dumping playlist...")
        }
        val data = dumpPlaylist()
        val repeatMode = controller.repeatMode
        val shuffleModeEnabled = controller.shuffleModeEnabled
        val playbackParameters = controller.playbackParameters
        val persistent = if (controller.shuffleModeEnabled)
            shuffleSnapshot(controller.exoPlayer.shuffleOrder as CircularShuffleOrder)
        else null
        val ended = controller.playbackState == Player.STATE_ENDED
        job?.cancel()
        // Single-threaded so saves never interleave, and a queued stale save is dropped by cancel().
        return CoroutineScope(saveDispatcher).launch {
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG, "saving playlist (${data.mediaItems.size} items, repeat $repeatMode, " +
                            "shuffle $shuffleModeEnabled, ended $ended)..."
                )
            }
            val lastPlayed = PrefsListUtils.dump(
                data.mediaItems.map {
                    val b = SafeDelimitedStringConcat(":")
                    // add new entries at the bottom and remember they are null for upgrade path
                    b.writeStringUnsafe("ver_" + 3)
                    b.writeStringSafe(it.mediaId)
                    b.writeUri(it.localConfiguration?.uri)
                    b.writeStringSafe(it.localConfiguration?.mimeType)
                    b.writeStringSafe(it.mediaMetadata.title)
                    b.writeStringSafe(it.mediaMetadata.artist)
                    b.writeStringSafe(it.mediaMetadata.albumTitle)
                    b.writeStringSafe(it.mediaMetadata.albumArtist)
                    b.writeUri(it.mediaMetadata.artworkUri)
                    b.writeInt(it.mediaMetadata.trackNumber)
                    b.writeInt(it.mediaMetadata.discNumber)
                    b.writeInt(it.mediaMetadata.recordingYear)
                    b.writeInt(it.mediaMetadata.releaseYear)
                    b.writeBool(it.mediaMetadata.isBrowsable)
                    b.writeBool(it.mediaMetadata.isPlayable)
                    b.writeLong(it.mediaMetadata.addDate)
                    b.writeStringSafe(it.mediaMetadata.writer)
                    b.writeStringSafe(it.mediaMetadata.compilation)
                    b.writeStringSafe(it.mediaMetadata.composer)
                    b.writeStringSafe(it.mediaMetadata.genre)
                    b.writeInt(it.mediaMetadata.recordingDay)
                    b.writeInt(it.mediaMetadata.recordingMonth)
                    b.writeLong(it.mediaMetadata.artistId)
                    b.writeLong(it.mediaMetadata.albumId)
                    b.writeStringSafe(it.mediaMetadata.author)
                    b.writeLong(it.mediaMetadata.durationMs)
                    b.writeLong(it.mediaMetadata.modifiedDate)
                    b.writeStringSafe(it.mediaMetadata.cdTrackNumber)
                    b.writeUri(it.mediaMetadata.hdArtworkUri)
                    b.writeStringSafe(it.getFile()?.path)
                    b.toString()
                })
            val shuffle = persistent?.toString()
            val migrating = prefs.contains(KEY_LST) || prefs.contains(KEY_GRP) ||
                    prefs.contains(KEY_SHUFFLE)
            val known = savedQueue
            if (migrating || known == null || known.grp != lastPlayed.second ||
                known.shuffle != shuffle
            ) {
                // apply()s are written to disk in order, so the queue lands before the legacy
                // copy is removed below.
                queuePrefs.edit {
                    putStringSet(KEY_LST, lastPlayed.first)
                    putString(KEY_GRP, lastPlayed.second)
                    putString(KEY_SHUFFLE, shuffle)
                }
                savedQueue = SavedQueue(lastPlayed.second, shuffle)
            }
            prefs.edit {
                if (migrating) {
                    remove(KEY_LST)
                    remove(KEY_GRP)
                    remove(KEY_SHUFFLE)
                }
                putBoolean(KEY_HAS_QUEUE, lastPlayed.second.isNotEmpty())
                putInt("last_played_idx", data.startIndex)
                putLong("last_played_pos", data.startPositionMs)
                putInt("repeat_mode", repeatMode)
                putBoolean("shuffle", shuffleModeEnabled)
                putBoolean("ended", ended)
                putFloat("speed", playbackParameters.speed)
                putFloat("pitch", playbackParameters.pitch)
            }
        }.also { job = it }
    }

    class RestoredPlaylist(
        val items: MediaItemsWithStartPosition, val title: String,
        val seed: CircularShuffleOrder.Persistent?, val isEnded: Boolean, val repeatMode: Int,
        val shuffle: Boolean, val playbackParameters: PlaybackParameters
    )

    suspend fun restore(callback: suspend (RestoredPlaylist?) -> Unit) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "decoding playlist...")
        }
        withContext(Dispatchers.Default) {
            // Prefer the split-out queue file; fall back to the legacy location until the first
            // save after upgrading migrates it.
            val migrated = queuePrefs.contains(KEY_GRP)
            val queueSrc = if (migrated) queuePrefs else prefs
            val shuffleStr = queueSrc.getString(KEY_SHUFFLE, null)
            val seed = try {
                CircularShuffleOrder.Persistent.deserialize(shuffleStr)
            } catch (e: Exception) {
                eraseShuffleOrder()
                throw e
            }
            try {
                val lastPlayedLst = queueSrc.getStringSet(KEY_LST, null)?.toSet()
                val lastPlayedGrp = queueSrc.getString(KEY_GRP, null)
                if (migrated && lastPlayedGrp != null)
                    savedQueue = SavedQueue(lastPlayedGrp, shuffleStr)
                val lastPlayedIdx = prefs.getInt("last_played_idx", 0)
                val lastPlayedPos = prefs.getLong("last_played_pos", 0)
                if (lastPlayedGrp == null || lastPlayedLst == null) {
                    callback(null)
                    return@withContext
                }
                val repeatMode = prefs.getInt("repeat_mode", Player.REPEAT_MODE_OFF)
                val shuffleModeEnabled = prefs.getBoolean("shuffle", false)
                val ended = prefs.getBoolean("ended", false)
                val playbackParameters = PlaybackParameters(
                    prefs.getFloat("speed", 1f),
                    prefs.getFloat("pitch", 1f)
                )
                val data = MediaItemsWithStartPosition(
                    PrefsListUtils.parse(lastPlayedLst, lastPlayedGrp)
                        .map {
                            val b = SafeDelimitedStringDecat(":", it)
                            // add new entries at the bottom and remember they are null for upgrade path
                            val versionStr = b.readStringUnsafe()
                            val version = versionStr.let {
                                if (it?.startsWith("ver_") == true)
                                    it.substring("ver_".length).toInt()
                                else 0
                            }
                            val mediaId = if (version == 0) {
                                "MediaStore:$versionStr" // used to be mediaId
                            } else b.readStringSafe()
                            var uri = b.readUri()
                            if (version == 0 && uri?.toString()?.let {
                                    it.startsWith("/storage/") || it.startsWith("/mnt/")
                                            || (@SuppressLint("SdCardPath")
                                    it.startsWith("/sdcard/"))
                                } == true)
                                uri = uri.buildUpon().scheme("file").build()
                            val mimeType = b.readStringSafe()
                            val title = b.readStringSafe()
                            val artist = b.readStringSafe()
                            val album = b.readStringSafe()
                            val albumArtist = b.readStringSafe()
                            val imgUri = b.readUri()
                            val trackNumber = b.readInt()
                            val discNumber = b.readInt()
                            val recordingYear = b.readInt()
                            val releaseYear = b.readInt()
                            val isBrowsable = b.readBool()
                            val isPlayable = b.readBool()
                            val addDate = b.readLong()
                            val writer = b.readStringSafe()
                            val compilation = b.readStringSafe()
                            val composer = b.readStringSafe()
                            val genre = b.readStringSafe()
                            val recordingDay = b.readInt()
                            val recordingMonth = b.readInt()
                            val artistId = b.readLong()
                            val albumId = b.readLong()
                            if (version < 1)
                                b.skip() // used to be GenreId
                            val author = b.readStringSafe()
                            if (version < 1)
                                b.skip() // used to be CdTrackNumber
                            val duration = b.readLong()
                            if (version < 1)
                                b.skip() // used to be Path
                            val modifiedDate = b.readLong()
                            val cdTrackNumber = b.readStringSafe()
                            if (version < 3)
                                b.skip() // used to be AlbumYear
                            val hdArtworkUri = b.readUri()
                            val file = if (version >= 2) b.readStringSafe() else uri.let {
                                uri = ContentUris.withAppendedId(
                                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                    mediaId!!.substring("MediaStore:".length).toLong())
                                it!!.toFile().path
                            }
                            MediaItem.Builder()
                                .setUri(uri)
                                .setMediaId(mediaId!!)
                                .setMimeType(mimeType)
                                .setMediaMetadata(
                                    MediaMetadata
                                        .Builder()
                                        .setTitle(title)
                                        .setArtist(artist)
                                        .setWriter(writer)
                                        .setAuthor(author)
                                        .setComposer(composer)
                                        .setGenre(genre)
                                        .setCompilation(compilation)
                                        .setRecordingDay(recordingDay)
                                        .setRecordingMonth(recordingMonth)
                                        .setAlbumTitle(album)
                                        .setAlbumArtist(albumArtist)
                                        .setArtworkUri(imgUri)
                                        .setTrackNumber(trackNumber)
                                        .setDiscNumber(discNumber)
                                        .setRecordingYear(recordingYear)
                                        .setReleaseYear(releaseYear)
                                        .setDurationMs(duration)
                                        .setIsBrowsable(isBrowsable)
                                        .setIsPlayable(isPlayable)
                                        .setExtras(Bundle().apply {
                                            if (addDate != null) {
                                                putLong(EXTRA_ADD_DATE, addDate)
                                            }
                                            if (artistId != null) {
                                                putLong(EXTRA_ARTIST_ID, artistId)
                                            }
                                            if (albumId != null) {
                                                putLong(EXTRA_ALBUM_ID, albumId)
                                            }
                                            putString(EXTRA_CD_TRACK_NUMBER, cdTrackNumber)
                                            if (modifiedDate != null) {
                                                putLong(EXTRA_MODIFIED_DATE, modifiedDate)
                                            }
                                            if (hdArtworkUri != null) {
                                                putParcelable(EXTRA_HD_ARTWORK_URI, hdArtworkUri)
                                            }
                                            if (file != null) {
                                                putString(EXTRA_FILE, file)
                                            }
                                        })
                                        .build()
                                )
                                .build()
                        },
                    lastPlayedIdx,
                    lastPlayedPos,
                )
                if (BuildConfig.DEBUG) {
                    Log.d(
                        TAG,
                        "restoring playlist (${data.mediaItems.size} items, repeat $repeatMode, " +
                                "shuffle $shuffleModeEnabled, ended $ended)..."
                    )
                }
                if (seed.data != null && seed.data.size != data.mediaItems.size)
                    throw IllegalStateException("Bad shuffle order size ${seed.data.size} for" +
                            " ${data.mediaItems.size} items")
                callback(RestoredPlaylist(data, "LastPlayedManager" /* TODO(MQ) */,
                    seed, ended, repeatMode, shuffleModeEnabled, playbackParameters))
                return@withContext
            } catch (e: Exception) {
                try {
                    this@LastPlayedManager.eraseShuffleOrder()
                } catch (_: Exception) {
                }
                Log.e(TAG, Log.getThrowableString(e)!!)
                callback(null)
                return@withContext
            }
        }
    }
}

private class SafeDelimitedStringConcat(private val delimiter: String) {
    private val b = StringBuilder()
    private var hadFirst = false

    private fun append(s: String?) {
        if (s?.contains(delimiter, false) == true) {
            throw IllegalArgumentException("argument must not contain delimiter")
        }
        if (hadFirst) {
            b.append(delimiter)
        } else {
            hadFirst = true
        }
        s?.let { b.append(it) }
    }

    override fun toString(): String {
        return b.toString()
    }

    fun writeStringUnsafe(s: CharSequence?) = append(s?.toString())
    fun writeBase64(b: ByteArray?) = append(b?.let { Base64.encodeToString(it, Base64.DEFAULT) })
    fun writeStringSafe(s: CharSequence?) =
        writeBase64(s?.toString()?.toByteArray(StandardCharsets.UTF_8))

    fun writeInt(i: Int?) = append(i?.toString())
    fun writeLong(i: Long?) = append(i?.toString())
    fun writeBool(b: Boolean?) = append(b?.toString())
    fun writeUri(u: Uri?) = writeStringSafe(u?.toString())
    fun skip() = append(null)
}

private class SafeDelimitedStringDecat(delimiter: String, str: String) {
    private val items = str.split(delimiter)
    private var pos = 0

    private fun read(): String? {
        if (pos == items.size) return null
        return items[pos++].ifEmpty { null }
    }

    fun readStringUnsafe(): String? = read()
    fun readBase64(): ByteArray? = read()?.let { Base64.decode(it, Base64.DEFAULT) }
    fun readStringSafe(): String? = readBase64()?.toString(StandardCharsets.UTF_8)
    fun readInt(): Int? = read()?.toInt()
    fun readLong(): Long? = read()?.toLong()
    fun readBool(): Boolean? = read()?.toBooleanStrict()
    fun readUri(): Uri? = readStringSafe()?.toUri()
    fun skip() {
        read()
    }
}

internal object PrefsListUtils {
    fun parse(stringSet: Set<String>, groupStr: String): List<String> {
        if (groupStr.isEmpty()) return emptyList()
        // Index once instead of scanning the whole set per entry: the old lookup was O(n^2) and
        // took tens of seconds for a whole-library (~40k track) queue. putIfAbsent keeps the old
        // "first match in set iteration order wins" behaviour on hash collisions.
        val byHash = HashMap<String, String>(stringSet.size * 2)
        for (s in stringSet) byHash.putIfAbsent(s.hashCode().toString(), s)
        return groupStr.split(",").map { hc ->
            byHash[hc] ?: throw NoSuchElementException(
                "tried to find \"$hc\" in ${stringSet.size} saved entries"
            )
        }
    }

    fun dump(inList: List<String>): Pair<Set<String>, String> {
        val list = inList.map { it.trim() }
        return Pair(list.toSet(), list.joinToString(",") { it.hashCode().toString() })
    }
}