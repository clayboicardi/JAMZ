/*
 *     Copyright (C) 2025 nift4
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

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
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
        val ret = LastPlayedManager.hasSavedQueue(context)
        Log.i(TAG, "shouldStartForegroundService()=$ret: $intent")
        return ret
    }

    @RequiresApi(Build.VERSION_CODES.S)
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