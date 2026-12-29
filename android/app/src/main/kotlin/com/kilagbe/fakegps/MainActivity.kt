package com.kilagbe.fakegps

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.WindowManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val channelName = "com.kilagbe.fakegps/mock"

    // Pending backup file-picker results (Storage Access Framework).
    private var pendingExportResult: MethodChannel.Result? = null
    private var pendingExportContent: String? = null
    private var pendingImportResult: MethodChannel.Result? = null
    private var pendingPermissionResult: MethodChannel.Result? = null
    // A Start tap that was blocked by permission / mock-app
    // selection: apply it automatically once the user grants /
    // selects and comes back, instead of silently staying OFF
    // until they fiddle and tap Start again.
    private var pendingStart: Intent? = null
    private var pendingStartAtMs = 0L
    @Volatile private var latestReal: Location? = null
    private var realListener: LocationListener? = null

    companion object {
        private const val REQ_EXPORT_BACKUP = 1001
        private const val REQ_IMPORT_BACKUP = 1002
        private const val MAX_BACKUP_BYTES = 5_000_000
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "start" -> {
                        val intent = Intent(this, MockLocationService::class.java).apply {
                            action = MockLocationService.ACTION_START
                            putExtra("lat", call.argument<Double>("lat") ?: 0.0)
                            putExtra("lng", call.argument<Double>("lng") ?: 0.0)
                            putExtra("name", call.argument<String>("name") ?: "")
                            putExtra("intervalMs", (call.argument<Int>("intervalMs") ?: 1000).toLong())
                            putExtra("accuracy", (call.argument<Double>("accuracy") ?: 3.0).toFloat())
                        }
                        if (!hasLocationPermission()) {
                            pendingStart = intent
                            pendingStartAtMs = System.currentTimeMillis()
                            requestPermissions()
                            result.error("PERMISSION", "Location permission needed", null)
                            return@setMethodCallHandler
                        }
                        if (!isMockAppSelected()) {
                            pendingStart = intent
                            pendingStartAtMs = System.currentTimeMillis()
                            result.error(
                                "MOCK_NOT_SELECTED",
                                "Developer options > Select mock location app > Fake GPS",
                                null
                            )
                            return@setMethodCallHandler
                        }
                        pendingStart = null
                        getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                            .putBoolean("running", true).apply()
                        try {
                            ContextCompat.startForegroundService(this, intent)
                            result.success(true)
                        } catch (_: Throwable) {
                            getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                                .putBoolean("running", MockLocationService.isRunning)
                                .apply()
                            result.error(
                                "START_FAILED",
                                "Could not start mock location",
                                null
                            )
                        }
                    }
                    "stop" -> {
                        pendingStart = null
                        getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                            .putBoolean("running", false).apply()
                        val intent = Intent(this, MockLocationService::class.java).apply {
                            action = MockLocationService.ACTION_STOP
                        }
                        try {
                            ContextCompat.startForegroundService(this, intent)
                        } catch (_: Throwable) { }
                        result.success(true)
                    }
                    "isRunning" -> result.success(MockLocationService.isRunning)
                    "syncNative" -> {
                        val sLat = call.argument<Double>("lat") ?: 0.0
                        val sLng = call.argument<Double>("lng") ?: 0.0
                        val prefs = getSharedPreferences("fakegps", MODE_PRIVATE)
                        val editor = prefs.edit()
                            .putString("savedJson", call.argument<String>("savedJson"))
                            .putLong("intervalMs", (call.argument<Int>("intervalMs") ?: 1000).toLong())
                            .putFloat("accuracy", (call.argument<Double>("accuracy") ?: 3.0).toFloat())
                        // While mock is running the service is the
                        // source of truth for the place. A stale
                        // UI save (settings toggle before the 1s
                        // sync caught a floating-button change)
                        // must not overwrite the running place —
                        // a sticky restart would restore the old
                        // place. Same coordinates may still update
                        // the name (Save pin while running).
                        val runLat = prefs.getString("latStr", null)
                            ?.toDoubleOrNull()
                        val runLng = prefs.getString("lngStr", null)
                            ?.toDoubleOrNull()
                        val samePlace = runLat != null && runLng != null &&
                            kotlin.math.abs(sLat - runLat) < 0.00001 &&
                            kotlin.math.abs(sLng - runLng) < 0.00001
                        if (!MockLocationService.isRunning || samePlace) {
                            editor
                                .putString("name", call.argument<String>("name"))
                                .putString("area", call.argument<String>("area"))
                                .putFloat("lat", sLat.toFloat())
                                .putFloat("lng", sLng.toFloat())
                                .putString("latStr", sLat.toString())
                                .putString("lngStr", sLng.toString())
                        }
                        editor.apply()
                        result.success(true)
                    }
                    "getNativeSelected" -> {
                        val p = getSharedPreferences("fakegps", MODE_PRIVATE)
                        result.success(
                            mapOf(
                                "name" to p.getString("name", null),
                                "area" to p.getString("area", null),
                                "lat" to (p.getString("latStr", null)
                                    ?.toDoubleOrNull()
                                    ?: p.getFloat("lat", 0f).toDouble()),
                                "lng" to (p.getString("lngStr", null)
                                    ?.toDoubleOrNull()
                                    ?: p.getFloat("lng", 0f).toDouble()),
                                "running" to MockLocationService.isRunning,
                                // Prefs say running but the service
                                // is dead = system killed it
                                // (HyperOS). The UI revives it on
                                // launch instead of showing OFF.
                                "prefsRunning" to p.getBoolean("running", false),
                                "startedAtMs" to MockLocationService.startedAtMs
                            )
                        )
                    }
                    "hasLocationPermission" -> result.success(hasLocationPermission())
                    "requestLaunchPermissions" -> {
                        val needed = mutableListOf<String>()
                        // Only ask when neither fine nor coarse is
                        // granted: an "Approximate" user must not
                        // be nagged on every launch.
                        if (!hasLocationPermission()) {
                            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
                            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        }
                        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.POST_NOTIFICATIONS)
                        if (needed.isEmpty()) result.success(true)
                        else if (pendingPermissionResult != null) {
                            // A permission dialog is already in
                            // flight: do not overwrite its result
                            // (the first Dart future would hang).
                            result.success(hasLocationPermission())
                        } else if (permissionPermanentlyDenied()) {
                            // "Don't ask again": the system dialog
                            // will never show; Allow used to loop
                            // doing nothing. Open app settings.
                            openAppSettings()
                            result.success(hasLocationPermission())
                        } else {
                            markPermissionRequested()
                            pendingPermissionResult = result
                            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 42)
                        }
                    }
                    "startRealLocation" -> { startRealLocation(); result.success(latestReal?.let { locMap(it) }) }
                    "getRealLocation" -> {
                        val cur = latestReal
                        val fresh = if (cur == null ||
                            System.currentTimeMillis() - cur.time > 30_000L
                        ) lastKnownReal() else null
                        if (fresh != null && (cur == null || fresh.time > cur.time)) {
                            latestReal = fresh
                        }
                        result.success(latestReal?.let { locMap(it) })
                    }
                    "stopRealLocation" -> { stopRealLocation(); result.success(true) }
                    "canOverlay" -> result.success(Settings.canDrawOverlays(this))
                    "mockAppSelected" -> result.success(isMockAppSelected())
                    "batteryExempt" -> result.success(isBatteryExempt())
                    "requestBatteryExempt" -> {
                        // HyperOS battery saver kills the mock
                        // service in the background; the exemption
                        // is the difference between location
                        // holding and silently dying mid-work.
                        try {
                            startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:$packageName")
                                )
                            )
                            result.success(true)
                        } catch (_: Throwable) {
                            try {
                                startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                )
                                result.success(true)
                            } catch (_: Throwable) {
                                result.success(false)
                            }
                        }
                    }
                    "openDevOptions" -> {
                        try {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            result.success(true)
                        } catch (e: Exception) {
                            // Developer options not enabled yet on
                            // some ROMs: fall back to main Settings
                            // (About phone > tap Build number).
                            try {
                                startActivity(Intent(Settings.ACTION_SETTINGS))
                                result.success(true)
                            } catch (e2: Exception) {
                                result.error("DEV", e2.message, null)
                            }
                        }
                    }
                    "overlay" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        val request = call.argument<Boolean>("request") ?: true
                        if (on) {
                            if (!Settings.canDrawOverlays(this)) {
                                if (request) {
                                    val i = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:$packageName")
                                    )
                                    startActivity(i)
                                }
                                result.success(false)
                            } else {
                                try {
                                    ContextCompat.startForegroundService(
                                        this, Intent(this, FloatingBubbleService::class.java)
                                    )
                                    result.success(true)
                                } catch (_: Throwable) {
                                    result.success(false)
                                }
                            }
                        } else {
                            stopService(Intent(this, FloatingBubbleService::class.java))
                            result.success(true)
                        }
                    }
                    "exportBackupFile" -> {
                        // Save backup as a real file on the phone: the
                        // system picker lets the user choose the folder
                        // and file name. No copy-paste, no storage
                        // permission (Storage Access Framework).
                        if (pendingExportResult != null) {
                            result.error("BUSY", "Backup save already open", null)
                            return@setMethodCallHandler
                        }
                        pendingExportResult = result
                        pendingExportContent = call.argument<String>("content") ?: ""
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/json"
                            putExtra(
                                Intent.EXTRA_TITLE,
                                call.argument<String>("fileName")
                                    ?: "fake-gps-backup.json"
                            )
                        }
                        try {
                            startActivityForResult(intent, REQ_EXPORT_BACKUP)
                        } catch (e: Exception) {
                            pendingExportResult = null
                            pendingExportContent = null
                            result.error("NO_PICKER", "No file picker found", null)
                        }
                    }
                    "importBackupFile" -> {
                        // Restore from a backup file the user selects
                        // on the phone (Storage Access Framework).
                        if (pendingImportResult != null) {
                            result.error("BUSY", "Backup import already open", null)
                            return@setMethodCallHandler
                        }
                        pendingImportResult = result
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            putExtra(
                                Intent.EXTRA_MIME_TYPES,
                                arrayOf(
                                    "application/json",
                                    "text/plain",
                                    "application/octet-stream"
                                )
                            )
                        }
                        try {
                            startActivityForResult(intent, REQ_IMPORT_BACKUP)
                        } catch (e: Exception) {
                            pendingImportResult = null
                            result.error("NO_PICKER", "No file picker found", null)
                        }
                    }
                    "keepAwake" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        result.success(true)
                    }
                    else -> result.notImplemented()
                }
            }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        when (requestCode) {
            REQ_EXPORT_BACKUP -> {
                val result = pendingExportResult
                val content = pendingExportContent ?: ""
                pendingExportResult = null
                pendingExportContent = null
                if (result == null) return
                if (resultCode != Activity.RESULT_OK || uri == null) {
                    result.success(null) // user cancelled the picker
                    return
                }
                try {
                    val out = contentResolver.openOutputStream(uri, "wt")
                        ?: throw IllegalStateException("Cannot open file")
                    out.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                    result.success(displayName(uri) ?: "fake-gps-backup.json")
                } catch (e: Exception) {
                    result.error("WRITE_FAILED", "Backup file save failed", null)
                }
            }
            REQ_IMPORT_BACKUP -> {
                val result = pendingImportResult
                pendingImportResult = null
                if (result == null) return
                if (resultCode != Activity.RESULT_OK || uri == null) {
                    result.success(null) // user cancelled the picker
                    return
                }
                try {
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Cannot open file")
                    // Read with a hard cap so a huge wrong file
                    // cannot exhaust memory.
                    val bytes = input.use { stream ->
                        val buffer = ByteArray(8192)
                        val out = java.io.ByteArrayOutputStream()
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            if (out.size() > MAX_BACKUP_BYTES) break
                        }
                        out.toByteArray()
                    }
                    if (bytes.size > MAX_BACKUP_BYTES) {
                        result.error("TOO_BIG", "Backup file too big", null)
                        return
                    }
                    result.success(String(bytes, Charsets.UTF_8))
                } catch (e: Exception) {
                    result.error("READ_FAILED", "Backup file read failed", null)
                }
            }
        }
    }

    private fun displayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun isMockLoc(l: Location): Boolean = if (Build.VERSION.SDK_INT >= 31) l.isMock else l.isFromMockProvider
    private fun locMap(l: Location): Map<String, Any?> = mapOf(
        "lat" to l.latitude, "lng" to l.longitude,
        "accuracy" to if (l.hasAccuracy()) l.accuracy.toDouble() else null,
        "time" to l.time, "provider" to l.provider,
        "isMock" to isMockLoc(l)
    )
    private fun lastKnownReal(): Location? {
        if (!hasLocationPermission()) return null
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Throwable) { null } }
                .filter { !isMockLoc(it) }
                .let { all ->
                    val fresh = all.filter {
                        System.currentTimeMillis() - it.time < 5 * 60_000L
                    }
                    (fresh.ifEmpty { all })
                        .minByOrNull { if (it.hasAccuracy()) it.accuracy else 9999f }
                }
        } catch (_: Throwable) { null }
    }
    private fun startRealLocation() {
        if (!hasLocationPermission()) return
        // Always refresh the cached fix (after mock stops the old
        // pre-mock point is stale); only the listener is one-time.
        lastKnownReal()?.let { fresh ->
            val cur = latestReal
            if (cur == null || fresh.time > cur.time) latestReal = fresh
        }
        if (realListener != null) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val listener = object : LocationListener {
                override fun onLocationChanged(l: Location) {
                    if (isMockLoc(l)) return
                    val cur = latestReal
                    val better = cur == null ||
                        l.time - cur.time > 20_000L ||
                        !l.hasAccuracy() ||
                        !cur.hasAccuracy() ||
                        l.accuracy <= cur.accuracy * 1.5f ||
                        l.accuracy <= 30f
                    if (better) latestReal = l
                }
                @Deprecated("deprecated") override fun onStatusChanged(p: String?, st: Int, e: Bundle?) {}
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {}
            }
            realListener = listener
            for (prov in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                try { if (lm.isProviderEnabled(prov)) lm.requestLocationUpdates(prov, 1000L, 0f, listener, mainLooper) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }
    private fun stopRealLocation() {
        try { realListener?.let { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(it) } } catch (_: Throwable) {}
        realListener = null
    }
    override fun onResume() {
        super.onResume()
        // Returning from Developer options / app settings after
        // a blocked Start tap: apply it now.
        tryPendingStart()
    }

    private fun tryPendingStart() {
        val intent = pendingStart ?: return
        if (System.currentTimeMillis() - pendingStartAtMs > 10 * 60_000L) {
            pendingStart = null
            return
        }
        if (!hasLocationPermission() || !isMockAppSelected()) return
        pendingStart = null
        getSharedPreferences("fakegps", MODE_PRIVATE).edit()
            .putBoolean("running", true).apply()
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Throwable) {
            getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                .putBoolean("running", MockLocationService.isRunning)
                .apply()
        }
    }

    private fun isBatteryExempt(): Boolean {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE)
                as android.os.PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Throwable) {
            false
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 42) { pendingPermissionResult?.success(hasLocationPermission()); pendingPermissionResult = null; if (hasLocationPermission()) { startRealLocation(); tryPendingStart() } }
    }
    override fun onDestroy() { stopRealLocation(); super.onDestroy() }
    private fun isMockAppSelected(): Boolean {
        try {
            val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                ops.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), packageName
                )
            } else {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), packageName
                )
            }
            if (mode == AppOpsManager.MODE_ALLOWED) return true
        } catch (_: Throwable) { }
        // AppOps can false-negative on some ROMs, which would
        // block Start forever even though Fake GPS is selected.
        // Ground truth: a dummy test provider can only be added
        // by the selected mock app. It touches no real provider.
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val probe = "fakegps_probe"
            try { lm.removeTestProvider(probe) } catch (_: Throwable) { }
            if (Build.VERSION.SDK_INT >= 31) {
                lm.addTestProvider(
                    probe,
                    false, false, false, false, true, true, true,
                    android.location.provider.ProviderProperties.POWER_USAGE_LOW,
                    android.location.provider.ProviderProperties.ACCURACY_FINE
                )
            } else {
                @Suppress("DEPRECATION")
                lm.addTestProvider(
                    probe, false, false, false, false, true, true, true, 1, 5
                )
            }
            try { lm.removeTestProvider(probe) } catch (_: Throwable) { }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Fine OR coarse. A user who chose "Approximate" location
     *  used to be treated as no-permission forever: Start always
     *  errored and the permission dialog looped. Coarse is
     *  enough to run the mock service; fine only improves the
     *  real-location dot. */
    private fun hasLocationPermission(): Boolean =
        hasFinePermission() ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun permissionPermanentlyDenied(): Boolean {
        val asked = getSharedPreferences("fakegps", MODE_PRIVATE)
            .getBoolean("permRequested", false)
        return asked && !hasLocationPermission() &&
            !ActivityCompat.shouldShowRequestPermissionRationale(
                this, Manifest.permission.ACCESS_FINE_LOCATION
            )
    }

    private fun markPermissionRequested() {
        getSharedPreferences("fakegps", MODE_PRIVATE).edit()
            .putBoolean("permRequested", true).apply()
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Throwable) { }
    }

    private fun requestPermissions() {
        if (permissionPermanentlyDenied()) {
            openAppSettings()
            return
        }
        markPermissionRequested()
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 42)
    }
}

