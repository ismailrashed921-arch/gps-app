package com.kilagbe.fakegps

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.app.NotificationCompat

object NotificationHelper {
    // v2 channel: the old "fake_gps_channel" was created with IMPORTANCE_LOW
    // and a channel's importance cannot be lowered after creation. The old
    // code tried to delete + recreate it on every build() call, but Android
    // throws SecurityException ("Not allowed to delete channel") for that,
    // which broke every mock start. So: never delete a channel — use a new
    // channel id created once with IMPORTANCE_MIN and leave it alone.
    private const val CHANNEL_ID = "fake_gps_channel_v2"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // A foreground service MUST show a notification — Android does not
        // allow removing it while the service runs. The quietest the OS
        // allows is IMPORTANCE_MIN: no status-bar icon, no sound, no
        // vibration, collapsed in the shade. Only create the channel if it
        // does not exist yet; never delete it (deleting throws
        // SecurityException and breaks the foreground service start).
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID, "Fake GPS Status", NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "মক লোকেশন সার্ভিস চলছে"
            lightColor = Color.parseColor("#0D9488")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun build(
        context: Context,
        active: Boolean,
        activeName: String,
        saved: List<SavedLocation> = emptyList()
    ): android.app.Notification {
        ensureChannel(context)

        val openAppIntent = Intent(context, MainActivity::class.java)
        val openAppPending = PendingIntent.getActivity(
            context, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Minimal foreground notification: small icon + one short line,
        // silent, no action buttons. The service is controlled from the
        // app / floating bubble instead.
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_location)
            .setContentTitle("Fake GPS")
            .setContentText(if (active) "সক্রিয় — $activeName" else "বন্ধ আছে")
            .setContentIntent(openAppPending)
            .setOngoing(active)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setColor(Color.parseColor("#10B981"))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}
