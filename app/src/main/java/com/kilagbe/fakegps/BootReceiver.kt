package com.kilagbe.fakegps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        // NOTE: Android 12+ forbids starting a foreground service from the
        // background, and BOOT_COMPLETED is not in the exemption list. The
        // previous code started FloatingBubbleService and MockLocationService
        // here, which crashed on Vivo/OriginOS with
        // ForegroundServiceDidNotStartInTimeException (the cold process
        // start alone can eat the few-second window). So this receiver
        // deliberately starts NOTHING. The persisted state (bubble enabled /
        // mock active) is left as-is and MainActivity restores it the next
        // time the user opens the app in the foreground.
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = LocationRepository(appContext)
                val (wasActive, lat, lng) = repo.activeStateFlow.first()
                if (!wasActive) return@launch
                val name = repo.activeNameFlow.first().ifBlank { "কাস্টম" }

                if (!repo.autoStartFlow.first()) {
                    // User disabled auto-start: clear the stale active flag
                    // so the app does not try to restore it later.
                    repo.setActive(false, lat, lng, name)
                }
                // Otherwise the active flag stays set; MainActivity will
                // restart the mock (and the bubble) when next opened.
            } finally {
                pending.finish()
            }
        }
    }
}
