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
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices

/**
 * Mock engine: GPS + Network + Passive test providers, plus Google
 * Fused mock mode, so every location API sees the same place.
 * Requires this app selected as mock location app in Developer options.
 *
 * Reliability rules (2026-12-29 fix — "sometimes does not work until
 * fiddled with"):
 *  - Fused mock mode is retried until it actually turns on; one
 *    failed setMockMode call no longer disables Fused forever.
 *  - A failed provider push re-adds that test provider and retries
 *    instead of failing silently forever.
 *  - Healthy test providers are NOT torn down on every start/place
 *    change, so other apps do not lose their location listener.
 *  - A sticky restart after process death restores the place from
 *    preferences instead of pushing 0,0.
 *  - A partial wake lock keeps the 1s push loop alive with the
 *    screen off, so other apps never see a stale location.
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
    @Volatile private var fusedSetupInFlight = false
    // Bumped on every stop: a setMockMode(true) that completes
    // AFTER Stop must turn mock mode back off, otherwise Fused
    // keeps serving the mock place after the user pressed Stop.
    private var fusedGeneration = 0
    private var foregroundFailed = false
    private var tickCount = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private val providers = listOf(
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
        LocationManager.PASSIVE_PROVIDER
    )
    private val addedProviders = mutableSetOf<String>()

    private val tick = object : Runnable {
        override fun run() {
            tickCount++
            // Fused mock mode can fail on the first attempt (Play
            // services busy, permission race). Keep retrying every
            // few seconds until it is really on — most apps read
            // Fused, so without this the mock looks "not working".
            if (!fusedMockOn && tickCount % 3L == 0L) setupFused()
            // Wake lock is taken with a timeout (never forever);
            // renew it here so long sessions stay fresh.
            if (wakeLock?.isHeld != true) acquireWakeLock()
            pushLocation()
            // Anchor to elapsed time so handler drift never
            // accumulates into a stale-fix gap.
            val drift = (SystemClock.elapsedRealtime() % intervalMs)
            handler.postDelayed(this, intervalMs - drift)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // Foreground immediately: Android kills background-started
        // services that do not call startForeground in time.
        // Guarded: a sticky restart after the user revoked the
        // location permission makes startForeground(location)
        // throw on Android 14+ — crash-looping helps nobody.
        if (!startForegroundCompat(buildNotification("Starting…"))) {
            foregroundFailed = true
            stopSelf()
            return
        }
        fusedClient = try {
            LocationServices.getFusedLocationProviderClient(this)
        } catch (_: Throwable) { null }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (foregroundFailed) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopMocking()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val prefs = getSharedPreferences("fakegps", MODE_PRIVATE)
                if (intent != null && intent.hasExtra("lat")) {
                    lat = intent.getDoubleExtra("lat", lat)
                    lng = intent.getDoubleExtra("lng", lng)
                    placeName = intent.getStringExtra("name") ?: placeName
                    intervalMs = intent.getLongExtra("intervalMs", 1000L)
                    accuracyM = intent.getFloatExtra("accuracy", 3f)
                } else {
                    // Sticky restart after the system killed us
                    // (HyperOS does this often): the intent is null.
                    // Restore the last place from prefs instead of
                    // pushing 0,0 into every app.
                    if (!prefs.getBoolean("running", false)) {
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    // String storage keeps full double precision;
                    // float prefs shifted the place by ~1 m.
                    lat = prefs.getString("latStr", null)?.toDoubleOrNull()
                        ?: prefs.getFloat("lat", 0f).toDouble()
                    lng = prefs.getString("lngStr", null)?.toDoubleOrNull()
                        ?: prefs.getFloat("lng", 0f).toDouble()
                    placeName = prefs.getString("name", "") ?: ""
                    intervalMs = prefs.getLong("intervalMs", 1000L)
                    accuracyM = prefs.getFloat("accuracy", 3f)
                    startedAtMs = prefs.getLong("startedAtMs", 0L)
                }
                if (!lat.isFinite() || !lng.isFinite() ||
                    lat < -90.0 || lat > 90.0 ||
                    lng < -180.0 || lng > 180.0 ||
                    (lat == 0.0 && lng == 0.0)
                ) {
                    // No valid place: never push 0,0 or NaN
                    // (corrupt saved data used to push NaN every
                    // second and fail silently forever).
                    stopSelf()
                    return START_NOT_STICKY
                }
                intervalMs = intervalMs.coerceIn(200L, 60_000L)
                accuracyM = if (accuracyM.isFinite()) {
                    accuracyM.coerceIn(1f, 100f)
                } else 3f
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
                if (!isRunning && startedAtMs == 0L) {
                    // Revived after a system kill (bubble/app
                    // start with intent): keep the original
                    // start time if prefs say it was running.
                    val savedStart = prefs.getLong("startedAtMs", 0L)
                    startedAtMs = if (prefs.getBoolean("running", false) &&
                        savedStart > 0L
                    ) savedStart else System.currentTimeMillis()
                }
                isRunning = true
                // Authoritative state: app UI syncs from these prefs
                // (floating-button changes included).
                prefs.edit()
                    .putString("name", placeName)
                    .putFloat("lat", lat.toFloat())
                    .putFloat("lng", lng.toFloat())
                    .putString("latStr", lat.toString())
                    .putString("lngStr", lng.toString())
                    .putLong("intervalMs", intervalMs)
                    .putFloat("accuracy", accuracyM)
                    .putBoolean("running", true)
                    .putLong("startedAtMs", startedAtMs)
                    .apply()
                acquireWakeLock()
                startForegroundCompat(buildNotification(placeName.ifEmpty { "Mock location on" }))
                handler.removeCallbacks(tick)
                // Push right away, then keep the loop going.
                pushLocation()
                handler.postDelayed(tick, intervalMs)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopMocking()
        super.onDestroy()
    }

    /** Android 15+ foreground-service time limits: stop cleanly
     *  instead of being crashed by the system. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopMocking()
        stopSelf()
    }

    /** Add a test provider only if it is not already working.
     *  Tearing down healthy providers on every start/place change
     *  made other apps lose location until the user fiddled. */
    private fun ensureProvider(lm: LocationManager, provider: String): Boolean {
        if (provider in addedProviders) {
            try {
                lm.setTestProviderEnabled(provider, true)
                return true
            } catch (_: Throwable) {
                addedProviders.remove(provider)
            }
        }
        return addProvider(lm, provider)
    }

    private fun addProvider(lm: LocationManager, provider: String): Boolean {
        return try {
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
            // Report AVAILABLE explicitly: some location clients
            // ignore providers whose status was never set.
            try {
                @Suppress("DEPRECATION")
                lm.setTestProviderStatus(
                    provider,
                    android.location.LocationProvider.AVAILABLE,
                    Bundle().apply { putInt("satellites", 12) },
                    System.currentTimeMillis()
                )
            } catch (_: Throwable) { }
            addedProviders.add(provider)
            true
        } catch (e: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun setupProviders(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // One working provider (GPS or Network) plus Fused is
        // enough to run. Before, a single provider failure
        // killed the whole mock even though the other provider
        // and Fused would have carried it. When the mock app is
        // not selected, every provider fails — that still stops.
        var anyMain = false
        for (provider in providers) {
            if (ensureProvider(lm, provider) &&
                provider != LocationManager.PASSIVE_PROVIDER
            ) {
                anyMain = true
            }
        }
        return anyMain
    }

    private fun setupFused() {
        if (fusedMockOn || fusedSetupInFlight) return
        val client = fusedClient ?: run {
            fusedClient = try {
                LocationServices.getFusedLocationProviderClient(this)
            } catch (_: Throwable) { null }
            fusedClient
        } ?: return
        fusedSetupInFlight = true
        val generation = fusedGeneration
        try {
            client.setMockMode(true)
                .addOnSuccessListener {
                    fusedSetupInFlight = false
                    if (generation != fusedGeneration || !isRunning) {
                        // Stop was pressed while this was in
                        // flight: mock mode just turned ON after
                        // Stop. Turn it straight back off or
                        // Fused keeps serving the mock place.
                        fusedMockOn = false
                        try { client.setMockMode(false) } catch (_: Throwable) { }
                        return@addOnSuccessListener
                    }
                    fusedMockOn = true
                    // Push immediately so Fused readers see the
                    // place without waiting for the next tick.
                    try {
                        client.setMockLocation(buildLocation("fused"))
                    } catch (_: Throwable) { }
                }
                .addOnFailureListener {
                    fusedSetupInFlight = false
                    if (generation == fusedGeneration) fusedMockOn = false
                    // Tick loop retries — no silent permanent off.
                }
        } catch (_: Throwable) {
            fusedSetupInFlight = false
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
            if (Build.VERSION.SDK_INT >= 29) {
                elapsedRealtimeUncertaintyNanos = 1_000_000.0
            }
            // Satellites extra is a GPS-provider convention.
            if (provider == LocationManager.GPS_PROVIDER) {
                extras = Bundle().apply { putInt("satellites", 12) }
            }
        }
    }

    private fun pushLocation() {
        // Never push when stopped or with invalid coordinates:
        // a place change to corrupt data mutates lat/lng before
        // validation, and a queued tick must not push it.
        if (!isRunning) return
        if (!lat.isFinite() || !lng.isFinite() ||
            lat < -90.0 || lat > 90.0 ||
            lng < -180.0 || lng > 180.0 ||
            (lat == 0.0 && lng == 0.0)
        ) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        for (provider in providers) {
            if (provider !in addedProviders) continue
            try {
                lm.setTestProviderLocation(provider, buildLocation(provider))
            } catch (_: Throwable) {
                // Provider was removed underneath us (developer
                // options toggled, system cleanup). Re-add it and
                // push again instead of failing silently forever.
                addedProviders.remove(provider)
                if (addProvider(lm, provider)) {
                    try {
                        lm.setTestProviderLocation(provider, buildLocation(provider))
                    } catch (_: Throwable) { }
                }
            }
        }
        if (fusedMockOn) {
            try {
                fusedClient?.setMockLocation(buildLocation("fused"))
                    ?.addOnFailureListener { fusedMockOn = false }
            } catch (_: Throwable) {
                fusedMockOn = false
            }
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "FakeGPS:MockLocation"
            ).apply {
                setReferenceCounted(false)
                // Timeout, never forever: if stopMocking is ever
                // missed the lock still dies; the tick renews it.
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Throwable) { }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) { }
        wakeLock = null
    }

    private fun stopMocking() {
        handler.removeCallbacks(tick)
        isRunning = false
        // Invalidate any in-flight setMockMode(true): its
        // success listener will turn mock mode back off.
        fusedGeneration++
        startedAtMs = 0L
        releaseWakeLock()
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
        // Always ask Fused to leave mock mode, even if our flag
        // says off (a failed push clears the flag while mock
        // mode itself may still be on).
        fusedMockOn = false
        // Return-to-real was slow: Fused kept serving the cached
        // mock fix. Ask for one fresh real fix right away so the
        // cache flips back to the true place within seconds.
        // Chained AFTER setMockMode(false) completes: asking
        // while mock mode is still on returns the mock fix and
        // the cache stays wrong.
        try {
            val client = fusedClient
            if (client != null) {
                client.setMockMode(false).addOnCompleteListener {
                    try {
                        client.getCurrentLocation(
                            com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY,
                            null
                        )
                    } catch (_: Throwable) { }
                }
            }
        } catch (_: Throwable) { }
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
        // getForegroundService: a plain startService from the
        // notification can be blocked as a background start on
        // newer Android; onCreate calls startForeground, so the
        // foreground-service contract is always satisfied.
        val stop = PendingIntent.getForegroundService(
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

    private fun startForegroundCompat(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }
}
