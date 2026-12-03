package com.kilagbe.fakegps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val serviceIntent = Intent(context, MockLocationService::class.java).apply {
            action = intent.action
            putExtras(intent)
        }
        // Notification actions are user interaction, but a background start
        // can still be refused on Android 12+ — never let it crash the
        // receiver; the service itself reports the failure to the user.
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Exception) {
        }
    }
}
