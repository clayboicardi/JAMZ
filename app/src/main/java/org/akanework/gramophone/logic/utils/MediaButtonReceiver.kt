package org.akanework.gramophone.logic.utils

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import androidx.media3.common.util.Log
import androidx.media3.session.MediaButtonReceiver

class MediaButtonReceiver : MediaButtonReceiver() {

    companion object {
        private const val TAG = "MediaButtonReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        Log.i(TAG, "+onReceive(): $intent")
        super.onReceive(context, intent)
        Log.i(TAG, "-onReceive(): $intent")
    }

    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val prefs = context.getSharedPreferences("LastPlayedManager", 0)
        val ret = !prefs.getString("last_played_grp", null).isNullOrEmpty()
        Log.i(TAG, "shouldStartForegroundService()=$ret: $intent")
        return ret
    }

    override fun onForegroundServiceStartNotAllowedException(
        context: Context,
        intent: Intent,
        e: ForegroundServiceStartNotAllowedException
    ) {
        // Upstream crashes on purpose here on Android 13+; this does happen on 13+ (e.g. a
        // Bluetooth media key while the process is dead), so recover instead of crashing.
        Log.w(TAG, "Failed to resume playback :/", e)
        FgsFailedNotification.post(context)
    }
}