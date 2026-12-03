package com.kilagbe.fakegps

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Criteria
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.content.pm.ServiceInfo
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.random.Random
import java.io.File
import java.util.Date

class MockLocationService : Service() {

    companion object {
        private const val TAG = "MockLocationService"
        const val ACTION_START = "com.kilagbe.fakegps.action.START"
        const val ACTION_SWITCH = "com.kilagbe.fakegps.action.SWITCH"
        const val ACTION_START_CYCLE = "com.kilagbe.fakegps.action.START_CYCLE"
        const val ACTION_STOP = "com.kilagbe.fakegps.action.STOP"
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LNG = "extra_lng"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_INTERVAL_MINUTES = "extra_interval_minutes"
        const val EXTRA_QUIET = "extra_quiet"
        const val NOTIF_ID = 1001

        private const val PUSH_INTERVAL_MS = 1000L // push a fresh fix every 1 second while mocking
        private const val MOCK_ACCURACY_M = 3f
        private const val WARM_UP_MS = 60_000L

        private const val MSG_MOCK_OFF =
            "Mock Location চালু নেই — Developer Options → Select mock location app থেকে Fake GPS বেছে নিন"
        private const val MSG_FG_FAIL =
            "ব্যাকগ্রাউন্ডে সার্ভিস চালু করা যায়নি — অ্যাপ খুলে আবার চালু করুন"

        private val PROVIDERS: List<String>
            get() = buildList {
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(LocationManager.FUSED_PROVIDER)
                }
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var repo: LocationRepository

    private var feedJob: Job? = null
    private var cycleJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var fusedClient: FusedLocationProviderClient? = null
    private var warmUpListener: LocationListener? = null
    private var warmUpFusedToken: CancellationTokenSource? = null

    @Volatile private var quietFail = false // set for automatic restores: never toast on failure
    @Volatile private var lastForegroundError: String? = null // short "Class: message" of the last enterForeground() failure, for diagnostics

    @Volatile private var fusedMockOn = false
    @Volatile private var fusedMockFailureToastShown = false
    @Volatile private var cyclingActive = false
    @Volatile private var jitterEnabled = false
    @Volatile private var savedCache: List<SavedLocation> = emptyList()
    @Volatile private var currentLat = 23.8103
    @Volatile private var currentLng = 90.4125
    @Volatile private var currentName: String = "কাস্টম"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Promote to foreground FIRST: onStartCommand may be reached after a
        // cold process start (Vivo delays this), and any work done before
        // startForeground() counts against the few-second window Android
        // allows after startForegroundService().
        enterForeground()
        repo = LocationRepository(applicationContext)
        fusedClient = try {
            LocationServices.getFusedLocationProviderClient(this)
        } catch (_: Throwable) {
            null
        }
        scope.launch { repo.jitterFlow.collect { jitterEnabled = it } }
        scope.launch {
            repo.savedLocationsFlow.collect {
                savedCache = it
                if (feedJob?.isActive == true) refreshNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Promote to foreground synchronously FIRST, before any DataStore /
        // suspending read (restoreAfterKill reads DataStore). No suspending
        // work may sit between startForegroundService() and startForeground().
        quietFail = intent?.getBooleanExtra(EXTRA_QUIET, false) ?: true
        if (!enterForeground()) {
            failAndStop(MSG_FG_FAIL)
            return START_NOT_STICKY
        }
        if (intent == null) {
            restoreAfterKill()
            return START_STICKY
        }
        when (intent.action) {
            ACTION_START, ACTION_SWITCH -> {
                cyclingActive = false
                cycleJob?.cancel()
                beginMock(
                    intent.getDoubleExtra(EXTRA_LAT, currentLat),
                    intent.getDoubleExtra(EXTRA_LNG, currentLng),
                    intent.getStringExtra(EXTRA_NAME) ?: currentName,
                    disableCycle = true
                )
            }
            ACTION_START_CYCLE -> {
                val minutes = intent.getIntExtra(EXTRA_INTERVAL_MINUTES, 10).coerceAtLeast(1)
                if (!enterForeground()) {
                    failAndStop(MSG_FG_FAIL)
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                startCycling(minutes)
            }
            ACTION_STOP -> stopEverything()
            else -> {
                enterForeground(active = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun beginMock(lat: Double, lng: Double, name: String, disableCycle: Boolean) {
        currentLat = lat
        currentLng = lng
        currentName = name
        if (!enterForeground()) {
            failAndStop(MSG_FG_FAIL)
            return
        }
        acquireWakeLock()
        if (!startFeeding()) {
            failAndStop(MSG_MOCK_OFF)
            return
        }
        ioScope.launch {
            if (disableCycle) repo.setAutoCycleEnabled(false)
            repo.setActive(true, lat, lng, name)
        }
    }

    private fun stopEverything() {
        cyclingActive = false
        cycleJob?.cancel()
        enterForeground(active = false)
        stopFeeding()
        warmUpRealGps()
        releaseWakeLock()
        val lat = currentLat
        val lng = currentLng
        val name = currentName
        ioScope.launch {
            repo.setActive(false, lat, lng, name)
            repo.setAutoCycleEnabled(false)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun failAndStop(message: String) {
        if (!quietFail) {
            // Diagnostics: name the real exception instead of the generic
            // "background" message, so the user can report what actually failed.
            val displayMessage = if (message == MSG_FG_FAIL && lastForegroundError != null) {
                "সার্ভিস চালু হয়নি: $lastForegroundError"
            } else {
                message
            }
            mainHandler.post { Toast.makeText(applicationContext, displayMessage, Toast.LENGTH_LONG).show() }
        } else {
            Log.w(TAG, "Mock service failed silently (automatic restore): $message")
        }
        cyclingActive = false
        cycleJob?.cancel()
        stopFeeding()
        releaseWakeLock()
        val lat = currentLat
        val lng = currentLng
        val name = currentName
        ioScope.launch {
            repo.setActive(false, lat, lng, name)
            repo.setAutoCycleEnabled(false)
        }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
        stopSelf()
    }

    private fun restoreAfterKill() {
        // Background restart (START_STICKY, null intent): never toast at the
        // user from here — log only. quietFail is already true for a null
        // intent, but set it explicitly so this path can never show a toast.
        quietFail = true
        // The service is already in the foreground by now (see
        // onStartCommand), so these DataStore reads can no longer trip the
        // foreground-service start timeout.
        ioScope.launch {
            val (active, lat, lng) = repo.activeStateFlow.first()
            val name = repo.activeNameFlow.first()
            val (cycleOn, minutes) = repo.autoCycleFlow.first()
            mainHandler.post {
                when {
                    !active -> stopSelf()
                    cycleOn -> {
                        if (enterForeground()) {
                            acquireWakeLock()
                            startCycling(minutes)
                        } else {
                            failAndStop(MSG_FG_FAIL)
                        }
                    }
                    else -> beginMock(lat, lng, name.ifBlank { currentName }, disableCycle = false)
                }
            }
        }
    }

    private fun enterForeground(active: Boolean = true): Boolean {
        return try {
            // The manifest declares foregroundServiceType="location", so on
            // API 29+ startForeground() MUST be given the type explicitly.
            // The old 2-arg startForeground(id, notification) throws
            // MissingForegroundServiceTypeException here, which made EVERY
            // mock start fail with the "background" toast even when the
            // user tapped Set in the foreground app.
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                NotificationHelper.build(this, active, currentName, savedCache),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
            true
        } catch (e: Exception) {
            val shortReason = e.javaClass.simpleName + ": " + (e.message ?: "").take(80)
            lastForegroundError = shortReason
            Log.e(TAG, "enterForeground failed: $shortReason", e)
            // Diagnostics: persist the full stack trace in the same
            // crash_log.txt the app already writes (see MainActivity's
            // uncaught handler), so the user can share it.
            try {
                val f = File(filesDir, "crash_log.txt")
                f.appendText("\n---- " + Date().toString() + " enterForeground ----\n")
                f.appendText(Log.getStackTraceString(e))
            } catch (_: Exception) { }
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshNotification() {
        try {
            NotificationManagerCompat.from(this)
                .notify(NOTIF_ID, NotificationHelper.build(this, true, currentName, savedCache))
        } catch (_: Exception) { }
    }

    private fun startCycling(minutes: Int) {
        cyclingActive = true
        cycleJob?.cancel()
        cycleJob = scope.launch {
            repo.setAutoCycle(true, minutes)
            var index = 0
            while (cyclingActive) {
                val cycleList = repo.getCycleLocations()
                if (cycleList.isEmpty()) {
                    delay(5000)
                    continue
                }
                val loc = cycleList[index % cycleList.size]
                currentLat = loc.lat
                currentLng = loc.lng
                currentName = loc.name
                if (!startFeeding()) {
                    mainHandler.post { failAndStop(MSG_MOCK_OFF) }
                    return@launch
                }
                repo.setActive(true, currentLat, currentLng, currentName)
                refreshNotification()
                index++
                delay(minutes * 60_000L)
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "FakeGPS:MockLocationWakeLock"
        ).apply {
            setReferenceCounted(false)
            // 1-hour cap (was 12 hours): the foreground service itself keeps
            // the process alive, so a long wake lock only drains battery
            // without protecting against Vivo force-stop. Released on stop.
            acquire(60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun startFeeding(): Boolean {
        feedJob?.cancel()
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager

        var denied = false
        for (provider in PROVIDERS) {
            try {
                lm.addTestProvider(
                    provider,
                    false, false, false, false,
                    true, true, true,
                    Criteria.POWER_LOW,
                    Criteria.ACCURACY_FINE
                )
            } catch (_: SecurityException) {
                denied = true
            } catch (_: Exception) {
            }
            try {
                lm.setTestProviderEnabled(provider, true)
            } catch (_: SecurityException) {
                denied = true
            } catch (_: Exception) { }
        }
        if (denied) return false

        enableFusedMock()

        feedJob = scope.launch {
            while (true) {
                pushLocation(lm)
                delay(PUSH_INTERVAL_MS)
            }
        }
        return true
    }

    private fun enableFusedMock() {
        val client = fusedClient ?: return
        try {
            client.setMockMode(true)
                .addOnSuccessListener {
                    fusedMockOn = true
                    fusedMockFailureToastShown = false
                }
                .addOnFailureListener { e ->
                    fusedMockOn = false
                    Log.w(TAG, "Fused mock mode could not be enabled", e)
                    showFusedMockFailure()
                }
        } catch (e: Throwable) {
            fusedMockOn = false
            Log.w(TAG, "Fused mock mode threw", e)
            showFusedMockFailure()
        }
    }

    // Fused mock failure is now visible to the user (one toast per
    // mocking session), not just a log line: without fused mocking some
    // apps fall back to the real fused provider and the fix looks stale.
    private fun showFusedMockFailure() {
        if (fusedMockFailureToastShown) return
        fusedMockFailureToastShown = true
        mainHandler.post {
            Toast.makeText(
                applicationContext,
                "Fused লোকেশন মক চালু করা যায়নি — কিছু অ্যাপে লোকেশন কম নির্ভুল হতে পারে",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun disableFusedMock() {
        fusedMockOn = false
        try { fusedClient?.setMockMode(false) } catch (_: Throwable) { }
    }

    private fun buildLocation(provider: String, lat: Double, lng: Double, timeMs: Long, elapsedNs: Long): Location {
        return Location(provider).apply {
            latitude = lat
            longitude = lng
            altitude = 0.0
            accuracy = MOCK_ACCURACY_M
            speed = 0f
            bearing = 0f
            time = timeMs
            elapsedRealtimeNanos = elapsedNs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                verticalAccuracyMeters = 3f
                speedAccuracyMetersPerSecond = 0.5f
                bearingAccuracyDegrees = 30f
            }
        }
    }

    private fun pushLocation(lm: LocationManager) {
        val jitter = jitterEnabled
        val lat = if (jitter) currentLat + Random.nextDouble(-0.00005, 0.00005) else currentLat
        val lng = if (jitter) currentLng + Random.nextDouble(-0.00005, 0.00005) else currentLng
        val timeMs = System.currentTimeMillis()
        val elapsedNs = SystemClock.elapsedRealtimeNanos()

        for (provider in PROVIDERS) {
            try {
                lm.setTestProviderLocation(provider, buildLocation(provider, lat, lng, timeMs, elapsedNs))
            } catch (_: Exception) { }
        }
        if (fusedMockOn) {
            try {
                fusedClient?.setMockLocation(buildLocation("fused", lat, lng, timeMs, elapsedNs))
            } catch (e: Throwable) {
                Log.w(TAG, "Fused setMockLocation failed", e)
            }
        }
    }

    private fun stopFeeding() {
        feedJob?.cancel()
        feedJob = null
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        for (provider in PROVIDERS) {
            try { lm.removeTestProvider(provider) } catch (_: Exception) { }
        }
        disableFusedMock()
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun Location.isMockCompat(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) isMock
        else @Suppress("DEPRECATION") isFromMockProvider

    @SuppressLint("MissingPermission")
    private fun warmUpRealGps() {
        // After the mock is switched off, Android / Play Services keep
        // returning the last mock fix as "last known location" until a
        // fresh REAL fix arrives. Pull one actively from every source
        // (GPS + Network + Fused) so the map — and other apps — snap back
        // to the real position quickly, instead of waiting for the next
        // passive GPS fix (slow indoors, often no fix at all in 15 s).
        // Stops as soon as a real (non-mock) fix arrives, or after
        // WARM_UP_MS at the latest. Listeners are registered on the main
        // looper, so they keep working after stopSelf(): the service
        // object is gone but the warm-up lives until finishWarmUp()
        // removes it.
        if (!hasLocationPermission()) {
            Log.w(TAG, "warmUpRealGps: no location permission, skipping")
            return
        }
        val lm = applicationContext.getSystemService(LOCATION_SERVICE) as LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                // Ignore any stale mock fix still in the pipeline.
                if (location.isMockCompat()) return
                Log.i(TAG, "warmUpRealGps real fix: ${location.latitude}, ${location.longitude} via ${location.provider}")
                finishWarmUp(lm)
            }
        }
        warmUpListener = listener
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            }
        } catch (_: Exception) { }
        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            }
        } catch (_: Exception) { }
        try {
            val client = fusedClient
            if (client != null) {
                val tokenSource = CancellationTokenSource()
                warmUpFusedToken = tokenSource
                val request = CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .setDurationMillis(WARM_UP_MS)
                    .build()
                client.getCurrentLocation(request, tokenSource.token)
                    .addOnSuccessListener { loc ->
                        if (loc != null && !loc.isMockCompat()) {
                            Log.i(TAG, "warmUpRealGps fused real fix: ${loc.latitude}, ${loc.longitude}")
                            finishWarmUp(lm)
                        }
                    }
                    .addOnFailureListener { e -> Log.w(TAG, "warmUpRealGps fused failed", e) }
            }
        } catch (_: Throwable) { }
        // Hard stop at the timeout so listeners never leak.
        mainHandler.postDelayed({ finishWarmUp(lm) }, WARM_UP_MS)
    }

    private fun finishWarmUp(lm: LocationManager) {
        warmUpListener?.let { listener ->
            try { lm.removeUpdates(listener) } catch (_: Exception) { }
        }
        warmUpListener = null
        try { warmUpFusedToken?.cancel() } catch (_: Exception) { }
        warmUpFusedToken = null
    }

    override fun onDestroy() {
        cyclingActive = false
        cycleJob?.cancel()
        stopFeeding()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }
}
