package org.akanework.gramophone.logic.utils

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.util.Log
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.GramophonePlaybackService.Companion.NOTIFY_CHANNEL_ID
import org.akanework.gramophone.logic.GramophonePlaybackService.Companion.NOTIFY_ID
import org.akanework.gramophone.logic.GramophonePlaybackService.Companion.PENDING_INTENT_NOTIFY_ID
import org.akanework.gramophone.logic.hasNotificationPermission
import org.akanework.gramophone.logic.supportsNotificationPermission
import org.akanework.gramophone.ui.MainActivity

/**
 * Shown when the system refuses to (re)start the playback foreground service from the background
 * (ForegroundServiceStartNotAllowedException). Upstream Gramophone assumes this can only happen on
 * Android 12/12L and deliberately crashes on 13+, but it does happen on 13+ (e.g. resuming from the
 * lock screen / notification after the service left the foreground, or Bluetooth media keys while
 * the process is dead). Crashing helps nobody: instead, tell the user and let them resume with a
 * tap, which starts playback from a visible activity where FGS start is always allowed.
 */
object FgsFailedNotification {
    private const val TAG = "FgsFailedNotification"

    fun ensureChannel(context: Context) {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(
                NOTIFY_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH
            ).apply {
                setName(context.getString(R.string.fgs_failed_channel))
                setVibrationEnabled(true)
                setVibrationPattern(longArrayOf(0L, 200L))
                setLightsEnabled(false)
                setShowBadge(false)
                setSound(null, null)
            }.build()
        )
    }

    fun post(context: Context) {
        if (supportsNotificationPermission() && !context.hasNotificationPermission()) {
            Log.w(TAG, "foreground service start was denied, but cannot notify user (no permission)")
            return
        }
        ensureChannel(context)
        @SuppressLint("MissingPermission") // checked above
        NotificationManagerCompat.from(context).notify(
            NOTIFY_ID, NotificationCompat.Builder(context, NOTIFY_CHANNEL_ID).apply {
                setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                setAutoCancel(true)
                setCategory(NotificationCompat.CATEGORY_ERROR)
                setSmallIcon(R.drawable.ic_error)
                setContentTitle(context.getString(R.string.fgs_failed_title))
                setContentText(context.getString(R.string.fgs_failed_text))
                setContentIntent(
                    PendingIntent.getActivity(
                        context,
                        PENDING_INTENT_NOTIFY_ID,
                        Intent(context, MainActivity::class.java)
                            .putExtra(MainActivity.PLAYBACK_AUTO_START_FOR_FGS, true),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                )
                setVibrate(longArrayOf(0L, 200L))
                setLights(0, 0, 0)
                setBadgeIconType(NotificationCompat.BADGE_ICON_NONE)
                setSound(null)
            }.build()
        )
    }
}
