package com.kilagbe.fakegps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices

/**
 * Mock engine: GPS + Network + Passive test providers, plus Google
 * Fused mock mode, so every location API sees the same place.
 * Requires this app selected as mock location app in Developer options.
 */
class MockLocationService : Service() {
    companion object {
        const val ACTION_START = "com.kilagbe.fakegps.START"
        const val ACTION_STOP = "com.kilagbe.fakegps.STOP"
        @Volatile var isRunning = false
        @Volatile var startedAtMs = 0L
        private const val CHANNEL_ID = "mock_location"
        private const val NOTIF_ID = 1001
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lat = 0.0
    private var lng = 0.0
    private var placeName = ""
    private var intervalMs = 1000L
    private var accuracyM = 3f
    private var fusedClient: FusedLocationProviderClient? = null
    @Volatile private var fusedMockOn = false
    private val providers = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.PASSIVE_PROVIDER
    )
    private val addedProviders = mutableSetOf<String>()

    private val tick = object : Runnable {
        override fun run() {
            pushLocation()
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // Foreground immediately: Android kills background-started
        // services that do not call startForeground in time.
        startForegroundCompat(buildNotification("Starting…"))
        fusedClient = try {
            LocationServices.getFusedLocationProviderClient(this)
        } catch (_: Throwable) { null }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMocking()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                lat = intent?.getDoubleExtra("lat", lat) ?: lat
                lng = intent?.getDoubleExtra("lng", lng) ?: lng
                placeName = intent?.getStringExtra("name") ?: placeName
                intervalMs = intent?.getLongExtra("intervalMs", 1000L) ?: 1000L
                accuracyM = intent?.getFloatExtra("accuracy", 3f) ?: 3f
                if (!setupProviders()) {
                    Toast.makeText(
                        this,
                        "Select Fake GPS as mock location app in Developer options",
                        Toast.LENGTH_LONG
                    ).show()
                    stopSelf()
                    return START_NOT_STICKY
                }
                setupFused()
                if (!isRunning) startedAtMs = System.currentTimeMillis()
                isRunning = true
                // Authoritative state: app UI syncs from these prefs
                // (floating-button changes included).
                getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                    .putString("name", placeName)
                    .putFloat("lat", lat.toFloat())
                    .putFloat("lng", lng.toFloat())
                    .putBoolean("running", true)
                    .putLong("startedAtMs", startedAtMs)
                    .apply()
                startForegroundCompat(buildNotification(placeName.ifEmpty { "Mock location on" }))
                handler.removeCallbacks(tick)
                handler.post(tick)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopMocking()
        super.onDestroy()
    }

    private fun setupProviders(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var ok = true
        for (provider in providers) {
            try {
                try { lm.removeTestProvider(provider) } catch (_: Throwable) { }
                if (Build.VERSION.SDK_INT >= 31) {
                    lm.addTestProvider(
                        provider,
                        false, false, false, false, true, true, true,
                        ProviderProperties.POWER_USAGE_LOW,
                        ProviderProperties.ACCURACY_FINE
                    )
                } else {
                    @Suppress("DEPRECATION")
                    lm.addTestProvider(
                        provider, false, false, false, false, true, true, true, 1, 5
                    )
                }
                lm.setTestProviderEnabled(provider, true)
                addedProviders.add(provider)
            } catch (e: SecurityException) {
                ok = false
            } catch (_: Throwable) {
                // Passive may be unavailable on some devices; GPS/Network matter.
                if (provider != LocationManager.PASSIVE_PROVIDER) ok = false
            }
        }
        return ok
    }

    private fun setupFused() {
        val client = fusedClient ?: return
        try {
            client.setMockMode(true)
                .addOnSuccessListener { fusedMockOn = true }
                .addOnFailureListener { fusedMockOn = false }
        } catch (_: Throwable) {
            fusedMockOn = false
        }
    }

    private fun buildLocation(provider: String): Location {
        val now = System.currentTimeMillis()
        return Location(provider).apply {
            latitude = lat
            longitude = lng
            altitude = 10.0
            accuracy = accuracyM
            speed = 0f
            bearing = 0f
            time = now
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            if (Build.VERSION.SDK_INT >= 26) {
                verticalAccuracyMeters = accuracyM
                speedAccuracyMetersPerSecond = 0.1f
                bearingAccuracyDegrees = 1f
            }
            extras = Bundle().apply { putInt("satellites", 12) }
        }
    }

    private fun pushLocation() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (provider in addedProviders) {
            try {
                lm.setTestProviderLocation(provider, buildLocation(provider))
            } catch (_: Throwable) { }
        }
        if (fusedMockOn) {
            try {
                fusedClient?.setMockLocation(buildLocation("fused"))
            } catch (_: Throwable) { }
        }
    }

    private fun stopMocking() {
        handler.removeCallbacks(tick)
        isRunning = false
        startedAtMs = 0L
        try {
            getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                .putBoolean("running", false)
                .putLong("startedAtMs", 0L)
                .apply()
        } catch (_: Throwable) { }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (provider in addedProviders) {
            try { lm.setTestProviderEnabled(provider, false) } catch (_: Throwable) { }
            try { lm.removeTestProvider(provider) } catch (_: Throwable) { }
        }
        addedProviders.clear()
        if (fusedMockOn) {
            try { fusedClient?.setMockMode(false) } catch (_: Throwable) { }
            fusedMockOn = false
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Mock location", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, MockLocationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Fake GPS")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }
}
