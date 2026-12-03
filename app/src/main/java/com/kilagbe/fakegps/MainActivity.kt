package com.kilagbe.fakegps

import android.Manifest
import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.kilagbe.fakegps.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Required for targetSdk 35: activities are edge-to-edge by default.
        // Scaffold already applies the system-bar insets to its content.
        enableEdgeToEdge()

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val f = File(filesDir, "crash_log.txt")
                f.appendText("\n---- " + Date().toString() + " ----\n")
                f.appendText(android.util.Log.getStackTraceString(throwable))
            } catch (_: Exception) { }
            defaultHandler?.uncaughtException(thread, throwable)
        }

        Configuration.getInstance().userAgentValue = packageName
        setContent {
            FakeGPSTheme {
                AppRoot()
            }
        }
    }
}

class JumpTarget(val point: GeoPoint)

fun isMockLocationAllowed(context: Context): Boolean {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val probeProvider = "fakegps_probe_provider"
    return try {
        lm.addTestProvider(
            probeProvider,
            false, false, false, false, false, false, false,
            android.location.Criteria.POWER_LOW,
            android.location.Criteria.ACCURACY_FINE
        )
        try { lm.removeTestProvider(probeProvider) } catch (_: Exception) { }
        true
    } catch (e: SecurityException) {
        false
    } catch (_: Exception) {
        true
    }
}

fun openDeveloperOptions(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) { }
    }
}

@Composable
fun MockNotEnabledDialog(onDismiss: () -> Unit, onOpenSettings: () -> Unit) {
    AlertDialog(
        containerColor = SurfaceRaised,
        onDismissRequest = onDismiss,
        title = { Text("Mock Location চালু নাই") },
        text = {
            Text(
                "এই অ্যাপ কাজ করার জন্য Developer Options এ গিয়ে \"Select mock location app\" থেকে " +
                    "এই অ্যাপটা বেছে নিতে হবে। একবার বেছে নিলেই বাকি সব ফিচার ঠিকমতো কাজ করবে।\n\n" +
                    "ব্যবহার শেষে এই সেটিং বন্ধ করে রাখাই ভালো, যাতে ভুলবশত অন্য কোনো অ্যাপে সমস্যা না হয়।",
                fontSize = 13.sp,
                color = TextSecondary
            )
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) { Text("ডেভেলপার অপশনে যান", color = Emerald, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("বাতিল") }
        }
    )
}

@Composable
fun CrashLogDialog(context: Context) {
    val crashLogFile = remember { File(context.filesDir, "crash_log.txt") }
    var crashLogContent by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (crashLogFile.exists()) {
            val text = crashLogFile.readText()
            if (text.isNotBlank()) crashLogContent = text
        }
    }

    val content = crashLogContent
    if (content != null) {
        AlertDialog(
            containerColor = SurfaceRaised,
            onDismissRequest = { },
            title = { Text("ক্র্যাশ লগ পাওয়া গেছে") },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(content, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("crash log", content))
                }) { Text("কপি করুন", color = Emerald) }
            },
            dismissButton = {
                TextButton(onClick = {
                    crashLogFile.delete()
                    crashLogContent = null
                }) { Text("মুছে ফেলুন", color = Danger) }
            }
        )
    }
}

fun hasLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

fun requiredPermissions(): List<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

fun openAppSettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) { }
}

@Composable
fun PermissionRequestScreen(onRequestClick: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgColor)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Filled.LocationOn,
            contentDescription = null,
            tint = Emerald,
            modifier = Modifier.size(56.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "লোকেশন পারমিশন দরকার",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "অ্যাপটি চালাতে লোকেশন পারমিশন দিতে হবে। এরপর Developer Options থেকে " +
                "\"Select mock location app\"-এ গিয়ে এই অ্যাপ বেছে নিতে হবে।",
            fontSize = 13.sp,
            color = TextSecondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onRequestClick,
            colors = ButtonDefaults.buttonColors(containerColor = Emerald)
        ) {
            Text("পারমিশন দিন")
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onOpenSettings) {
            Text("অ্যাপ সেটিংস খুলুন", color = Emerald)
        }
        Text(
            "পারমিশন ডায়ালগ না এলে: সেটিংস → পারমিশন → লোকেশন → \"অ্যাপ ব্যবহারের সময়\" বা \"সবসময়\" বেছে নিন।",
            fontSize = 11.sp,
            color = TextSecondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val repo = remember { LocationRepository(context) }

    CrashLogDialog(context)

    var permissionsGranted by remember { mutableStateOf(hasLocationPermission(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        permissionsGranted = hasLocationPermission(context)
    }

    fun requestPermissions() {
        permissionLauncher.launch(requiredPermissions().toTypedArray())
    }

    LaunchedEffect(Unit) {
        if (!permissionsGranted) requestPermissions()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isResumed = true
                permissionsGranted = hasLocationPermission(context)
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                isResumed = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Restore a mock that was active before a reboot / process kill.
    // BootReceiver deliberately does not start services from the background
    // (Android 12+), so the foreground app restores it here, once.
    var mockRestored by remember { mutableStateOf(false) }
    LaunchedEffect(permissionsGranted, isResumed) {
        // Only restore while the app is RESUMED (foreground). Restoring
        // while the app is still backgrounded makes the service start
        // fail and shows the "background" toast on every app open.
        // The effect re-runs when the app resumes, so a skipped restore
        // is retried then instead of being lost.
        if (permissionsGranted && isResumed) {
            val restored = repo.restoreFromBackupIfEmpty()
            if (restored) {
                Toast.makeText(context, "আগের সেভ করা লোকেশন ফিরিয়ে আনা হয়েছে", Toast.LENGTH_LONG).show()
            }
            if (!mockRestored) {
                mockRestored = true
                val (active, lat, lng) = repo.activeStateFlow.first()
                val name = repo.activeNameFlow.first()
                if (active && isMockLocationAllowed(context)) {
                    startMock(context, lat, lng, name.ifBlank { "কাস্টম" }, quiet = true)
                }
            }
        }
    }

    val bubbleEnabledRoot by repo.bubbleEnabledFlow.collectAsState(initial = false)
    LaunchedEffect(bubbleEnabledRoot) {
        if (bubbleEnabledRoot && Settings.canDrawOverlays(context)) {
            // Only start the bubble while the app is in the foreground.
            // This effect also fires when the process is recreated in the
            // background (e.g. after Vivo killed it); starting a foreground
            // service from there crashes on Android 12+.
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                startBubble(context)
            }
        } else {
            stopBubble(context)
        }
    }

    if (!permissionsGranted) {
        PermissionRequestScreen(
            onRequestClick = { requestPermissions() },
            onOpenSettings = { openAppSettings(context) }
        )
        return
    }

    var tab by remember { mutableStateOf("map") }
    var showMockWarning by remember { mutableStateOf(false) }
    val saved by repo.savedLocationsFlow.collectAsState(initial = emptyList())

    val onMockDisabled: () -> Unit = { showMockWarning = true }

    Scaffold(
        containerColor = BgColor,
        bottomBar = {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
                shape = RoundedCornerShape(50),
                color = GlassCard.copy(alpha = 0.72f),
                border = glassBorder(),
                shadowElevation = 12.dp
            ) {
                NavigationBar(
                    containerColor = Color.Transparent,
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = tab == "map",
                        onClick = { tab = "map" },
                        icon = { Icon(Icons.Filled.Map, contentDescription = null) },
                        label = { Text("ম্যাপ") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Emerald,
                            selectedTextColor = Emerald,
                            unselectedIconColor = Muted,
                            unselectedTextColor = Muted,
                            indicatorColor = Emerald.copy(alpha = 0.15f)
                        )
                    )
                    NavigationBarItem(
                        selected = tab == "saved",
                        onClick = { tab = "saved" },
                        icon = { Icon(Icons.Filled.Bookmark, contentDescription = null) },
                        label = { Text("সেভড") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Emerald,
                            selectedTextColor = Emerald,
                            unselectedIconColor = Muted,
                            unselectedTextColor = Muted,
                            indicatorColor = Emerald.copy(alpha = 0.15f)
                        )
                    )
                    NavigationBarItem(
                        selected = tab == "settings",
                        onClick = { tab = "settings" },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text("সেটিংস") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Emerald,
                            selectedTextColor = Emerald,
                            unselectedIconColor = Muted,
                            unselectedTextColor = Muted,
                            indicatorColor = Emerald.copy(alpha = 0.15f)
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                "map" -> MapScreen(repo, onMockDisabled)
                "saved" -> SavedScreen(repo = repo, saved = saved, onMockDisabled = onMockDisabled)
                "settings" -> SettingsScreen(repo)
            }
        }
    }

    if (showMockWarning) {
        MockNotEnabledDialog(
            onDismiss = { showMockWarning = false },
            onOpenSettings = {
                showMockWarning = false
                openDeveloperOptions(context)
            }
        )
    }

}

fun trySetMock(context: Context, lat: Double, lng: Double, name: String, onMockDisabled: () -> Unit) {
    if (!isMockLocationAllowed(context)) {
        onMockDisabled()
        return
    }
    startMock(context, lat, lng, name)
}

fun startMock(context: android.content.Context, lat: Double, lng: Double, name: String, quiet: Boolean = false) {
    val intent = Intent(context, MockLocationService::class.java).apply {
        action = MockLocationService.ACTION_START
        putExtra(MockLocationService.EXTRA_LAT, lat)
        putExtra(MockLocationService.EXTRA_LNG, lng)
        putExtra(MockLocationService.EXTRA_NAME, name)
        putExtra(MockLocationService.EXTRA_QUIET, quiet)
    }
    try {
        ContextCompat.startForegroundService(context, intent)
    } catch (_: ForegroundServiceStartNotAllowedException) {
        // App is in the background (Android 12+): the service cannot be
        // started from here. The user must open the app and try again.
        Toast.makeText(context, "অ্যাপ খুলে আবার চালু করুন", Toast.LENGTH_LONG).show()
    } catch (_: Exception) {
    }
}

fun stopMock(context: android.content.Context) {
    val intent = Intent(context, MockLocationService::class.java).apply {
        action = MockLocationService.ACTION_STOP
    }
    try {
        context.startService(intent)
    } catch (_: Exception) {
        try { ContextCompat.startForegroundService(context, intent) } catch (_: Exception) { }
    }
}

fun startAutoCycle(context: android.content.Context, minutes: Int) {
    val intent = Intent(context, MockLocationService::class.java).apply {
        action = MockLocationService.ACTION_START_CYCLE
        putExtra(MockLocationService.EXTRA_INTERVAL_MINUTES, minutes)
    }
    try {
        ContextCompat.startForegroundService(context, intent)
    } catch (_: ForegroundServiceStartNotAllowedException) {
        Toast.makeText(context, "অ্যাপ খুলে আবার চালু করুন", Toast.LENGTH_LONG).show()
    } catch (_: Exception) {
    }
}

fun startBubble(context: android.content.Context) {
    try {
        ContextCompat.startForegroundService(context, Intent(context, FloatingBubbleService::class.java))
    } catch (_: Exception) {
        // Starting from the background is refused on Android 12+; the
        // bubble is restored the next time the app is opened.
    }
}

fun stopBubble(context: android.content.Context) {
    context.stopService(Intent(context, FloatingBubbleService::class.java))
}

@Composable
fun MapScreen(repo: LocationRepository, onMockDisabled: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var centerLat by remember { mutableStateOf(23.8103) }
    var centerLng by remember { mutableStateOf(90.4125) }
    var showDialog by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var jumpTarget by remember { mutableStateOf<JumpTarget?>(null) }
    var gpsAccuracy by remember { mutableStateOf<Float?>(null) }
    var activeMarker by remember { mutableStateOf<Marker?>(null) }
    var initialCentered by remember { mutableStateOf(false) }
    var mockElapsedSec by remember { mutableStateOf(0) }
    val savedLocations by repo.savedLocationsFlow.collectAsState(initial = emptyList())

    val activeState by repo.activeStateFlow.collectAsState(initial = Triple(false, 23.8103, 90.4125))
    val locked = activeState.first
    LaunchedEffect(locked) {
        if (!locked) return@LaunchedEffect
        mockElapsedSec = 0
        while (true) {
            delay(1000)
            mockElapsedSec++
        }
    }
    // Mock বন্ধ হতেই ম্যাপটা আসল লোকেশনে ফিরিয়ে আনো: বন্ধ করার পর
    // এতদিন কিছুই করা হতো না, তাই ম্যাপ মক জায়গাতেই আটকে থাকত যতক্ষণ
    // না ব্যবহারকারী নিজে MyLocation চাপত বা অ্যাপ আবার খুলত। এখন বন্ধ
    // হওয়ার মুহূর্তেই নতুন আসল লোকেশন টেনে ম্যাপ সেন্টার করা হয়।
    var wasLocked by remember { mutableStateOf(false) }
    LaunchedEffect(locked) {
        if (wasLocked && !locked) {
            fetchBestLocation(context) { loc ->
                gpsAccuracy = loc.accuracy
                centerLat = loc.latitude
                centerLng = loc.longitude
                jumpTarget = JumpTarget(GeoPoint(loc.latitude, loc.longitude))
                scope.launch { repo.setRealLocation(loc.latitude, loc.longitude) }
            }
        }
        wasLocked = locked
    }
    val activePinLatLng: Pair<Double, Double>? =
        if (activeState.first) Pair(activeState.second, activeState.third) else null
    val activeName = savedLocations.firstOrNull {
        activeState.first && kotlin.math.abs(it.lat - activeState.second) < 0.00001 && kotlin.math.abs(it.lng - activeState.third) < 0.00001
    }?.name ?: "কাস্টম"

    LaunchedEffect(activeState) {
        if (initialCentered) return@LaunchedEffect
        initialCentered = true
        if (activeState.first) {
            centerLat = activeState.second
            centerLng = activeState.third
            jumpTarget = JumpTarget(GeoPoint(activeState.second, activeState.third))
        } else {
            fetchBestLocation(context) { loc ->
                val lat = loc.latitude
                val lng = loc.longitude
                gpsAccuracy = loc.accuracy
                centerLat = lat
                centerLng = lng
                jumpTarget = JumpTarget(GeoPoint(lat, lng))
                scope.launch { repo.setRealLocation(lat, lng) }
            }
        }
    }

    LaunchedEffect(jumpTarget, mapViewRef) {
        val target = jumpTarget ?: return@LaunchedEffect
        mapViewRef?.controller?.animateTo(target.point)
    }

    LaunchedEffect(savedLocations, mapViewRef) {
        val map = mapViewRef ?: return@LaunchedEffect
        map.overlays.removeAll { it is Marker && it.relatedObject == "saved" }
        val pinDrawable = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_map_pin)
        savedLocations.forEach { loc ->
            val marker = Marker(map).apply {
                position = GeoPoint(loc.lat, loc.lng)
                title = loc.name
                snippet = "ট্যাপ করে এই লোকেশন সেট করুন"
                icon = pinDrawable
                relatedObject = "saved"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                setOnMarkerClickListener { m, _ ->
                    centerLat = loc.lat
                    centerLng = loc.lng
                    jumpTarget = JumpTarget(GeoPoint(loc.lat, loc.lng))
                    trySetMock(context, loc.lat, loc.lng, loc.name, onMockDisabled)
                    m.showInfoWindow()
                    true
                }
            }
            map.overlays.add(marker)
        }
        map.invalidate()
    }

    LaunchedEffect(activePinLatLng, mapViewRef) {
        val map = mapViewRef ?: return@LaunchedEffect
        activeMarker?.let { map.overlays.remove(it) }
        activeMarker = null
        activePinLatLng?.let { (lat, lng) ->
            val activeIcon = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_map_pin_active)
            val marker = Marker(map).apply {
                position = GeoPoint(lat, lng)
                title = "সক্রিয় লোকেশন"
                icon = activeIcon
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            map.overlays.add(marker)
            activeMarker = marker
        }
        map.invalidate()
    }

    // Map takes only the top ~55% of the screen now; the controls live in
    // a solid panel below it instead of floating over the map.
    fun goToRealLocation() {
        scope.launch {
            if (locked) {
                val real = repo.getRealLocation()
                if (real != null) {
                    centerLat = real.first
                    centerLng = real.second
                    jumpTarget = JumpTarget(GeoPoint(real.first, real.second))
                } else {
                    fetchBestLocation(context) { loc ->
                        val lat = loc.latitude
                        val lng = loc.longitude
                        gpsAccuracy = loc.accuracy
                        centerLat = lat
                        centerLng = lng
                        jumpTarget = JumpTarget(GeoPoint(lat, lng))
                    }
                }
            } else {
                fetchBestLocation(context) { loc ->
                    val lat = loc.latitude
                    val lng = loc.longitude
                    gpsAccuracy = loc.accuracy
                    centerLat = lat
                    centerLng = lng
                    jumpTarget = JumpTarget(GeoPoint(lat, lng))
                    scope.launch { repo.setRealLocation(lat, lng) }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(BgColor)) {
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1.2f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MapView(ctx).apply {
                        try {
                            // Plain key-free tiles, standard z/x/y order.
                            // The wmflabs bw-mapnik grayscale tiles were tried first
                            // but the host is unreachable, so standard OpenStreetMap
                            // MAPNIK tiles are used instead (verified live, no key,
                            // no watermark). The dark V2 theme is kept around the map.
                            // CARTO dark_all is NOT used: it now returns an
                            // "API KEY REQUIRED" watermark tile without a key.
                            setTileSource(
                                XYTileSource(
                                    "OSMMapnik", 0, 19, 256, ".png",
                                    arrayOf("https://tile.openstreetmap.org/")
                                )
                            )
                        } catch (_: Exception) {
                            setTileSource(TileSourceFactory.MAPNIK)
                        }
                        setMultiTouchControls(true)
                        controller.setZoom(15.0)
                        controller.setCenter(GeoPoint(centerLat, centerLng))
                        addMapListener(object : org.osmdroid.events.MapListener {
                            override fun onScroll(event: org.osmdroid.events.ScrollEvent?): Boolean {
                                val c = mapCenter
                                centerLat = c.latitude
                                centerLng = c.longitude
                                return true
                            }
                            override fun onZoom(event: org.osmdroid.events.ZoomEvent?): Boolean = false
                        })
                        mapViewRef = this
                    }
                }
            )

            Icon(
                Icons.Filled.LocationOn,
                contentDescription = null,
                tint = if (locked) Emerald else Muted,
                modifier = Modifier.align(Alignment.Center).size(40.dp)
            )
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = SurfaceRaised,
            shadowElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Status card — used to float over the map as a glass pill.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(if (locked) Emerald else Muted, CircleShape)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (locked) "সক্রিয় — $activeName" else "লাইভ লোকেশন",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            if (locked) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Amber.copy(alpha = 0.15f)
                                ) {
                                    Text(
                                        "● LIVE " + String.format(
                                            java.util.Locale.US,
                                            "%02d:%02d",
                                            mockElapsedSec / 60,
                                            mockElapsedSec % 60
                                        ),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Amber,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            String.format(java.util.Locale.US, "%.5f, %.5f", centerLat, centerLng),
                            fontSize = 10.5.sp,
                            color = TextSecondary
                        )
                        val acc = gpsAccuracy
                        if (locked) {
                            Text(
                                "Accuracy ±3 মি.",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Emerald
                            )
                        } else if (acc != null) {
                            Text(
                                "GPS accuracy: ±${acc.toInt()} মি." + if (acc > 30f) " (সিগন্যাল দুর্বল)" else "",
                                fontSize = 10.sp,
                                color = if (acc > 30f) Danger else Emerald
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                if (locked) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .background(Amber, CircleShape)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "মক চলছে — " + String.format(
                                java.util.Locale.US,
                                "%02d:%02d",
                                mockElapsedSec / 60,
                                mockElapsedSec % 60
                            ),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Amber
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (locked) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .shadow(6.dp, RoundedCornerShape(14.dp))
                                .background(GlassCard, RoundedCornerShape(14.dp))
                                .clickable { showSaveDialog = true }
                        ) {
                            Icon(Icons.Filled.Star, contentDescription = "সেভ করুন", tint = Amber, modifier = Modifier.size(20.dp))
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(48.dp)
                                .shadow(8.dp, RoundedCornerShape(50), ambientColor = Danger, spotColor = Danger)
                                .background(DangerGradient, RoundedCornerShape(50))
                                .clickable { stopMock(context) }
                                .padding(horizontal = 22.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("বন্ধ করুন", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(48.dp)
                                .shadow(8.dp, RoundedCornerShape(50), ambientColor = Emerald, spotColor = Emerald)
                                .background(PrimaryGradient, RoundedCornerShape(50))
                                .clickable { trySetMock(context, centerLat, centerLng, "কাস্টম", onMockDisabled) }
                                .padding(horizontal = 24.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.MyLocation, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("সেট করুন", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Map tools — used to float over the map as a glass rail.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = { showDialog = true },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, BorderColor),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Emerald)
                    ) {
                        Icon(Icons.Filled.Tag, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("কোঅর্ডিনেট", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { goToRealLocation() },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, BorderColor),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Emerald)
                    ) {
                        Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("আমার লোকেশন", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        SaveNameDialog(
            onDismiss = { showSaveDialog = false },
            onConfirm = { name ->
                scope.launch {
                    repo.addLocation(SavedLocation(name, centerLat, centerLng))
                }
                showSaveDialog = false
            }
        )
    }

    if (showDialog) {
        CoordinateDialog(
            initialLat = centerLat,
            initialLng = centerLng,
            onDismiss = { showDialog = false },
            onConfirm = { lat, lng ->
                centerLat = lat
                centerLng = lng
                jumpTarget = JumpTarget(GeoPoint(lat, lng))
                showDialog = false
            }
        )
    }
}

@Composable
fun SaveNameDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        containerColor = SurfaceRaised,
        onDismissRequest = onDismiss,
        title = { Text("লোকেশনের নাম দিন") },
        text = {
            OutlinedTextField(
                colors = darkTextFieldColors(),
                value = name,
                onValueChange = { name = it },
                placeholder = { Text("যেমন: বাসা, অফিস") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) { Text("সেভ করুন", color = Emerald) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("বাতিল") }
        }
    )
}

@Composable
fun CoordinateDialog(
    initialLat: Double,
    initialLng: Double,
    onDismiss: () -> Unit,
    onConfirm: (Double, Double) -> Unit
) {
    var latStr by remember { mutableStateOf(initialLat.toString()) }
    var lngStr by remember { mutableStateOf(initialLng.toString()) }
    val latNum = latStr.toDoubleOrNull()
    val lngNum = lngStr.toDoubleOrNull()
    val valid = latNum != null && lngNum != null && latNum in -90.0..90.0 && lngNum in -180.0..180.0

    AlertDialog(
        containerColor = SurfaceRaised,
        onDismissRequest = onDismiss,
        title = { Text("কোঅর্ডিনেট দিয়ে সেট করুন") },
        text = {
            Column {
                OutlinedTextField(
                    colors = darkTextFieldColors(),
                    value = latStr,
                    onValueChange = { latStr = it },
                    label = { Text("Latitude") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    colors = darkTextFieldColors(),
                    value = lngStr,
                    onValueChange = { lngStr = it },
                    label = { Text("Longitude") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!valid) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "সঠিক লেটিটিউড (-৯০ থেকে ৯০) ও লঙ্গিটিউড (-১৮০ থেকে ১৮০) দিন",
                        color = Danger,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (valid) onConfirm(latNum!!, lngNum!!) },
                enabled = valid
            ) { Text("ঠিক আছে", color = Emerald) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("বাতিল") }
        }
    )
}

@Composable
fun AddLocationDialog(onDismiss: () -> Unit, onConfirm: (String, Double, Double) -> Unit) {
    var name by remember { mutableStateOf("") }
    var latStr by remember { mutableStateOf("") }
    var lngStr by remember { mutableStateOf("") }
    val latNum = latStr.toDoubleOrNull()
    val lngNum = lngStr.toDoubleOrNull()
    val valid = name.isNotBlank() && latNum != null && lngNum != null &&
        latNum in -90.0..90.0 && lngNum in -180.0..180.0

    AlertDialog(
        containerColor = SurfaceRaised,
        onDismissRequest = onDismiss,
        title = { Text("নতুন লোকেশন যোগ করুন") },
        text = {
            Column {
                OutlinedTextField(
                    colors = darkTextFieldColors(),
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("নাম") },
                    placeholder = { Text("যেমন: বাসা") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    colors = darkTextFieldColors(),
                    value = latStr,
                    onValueChange = { latStr = it },
                    label = { Text("Latitude") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    colors = darkTextFieldColors(),
                    value = lngStr,
                    onValueChange = { lngStr = it },
                    label = { Text("Longitude") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (valid) onConfirm(name.trim(), latNum!!, lngNum!!) },
                enabled = valid
            ) { Text("যোগ করুন", color = Emerald) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("বাতিল") }
        }
    )
}

@Composable
fun CycleLocationPickerDialog(
    allLocations: List<SavedLocation>,
    initialSelection: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit
) {
    var selection by remember { mutableStateOf(initialSelection) }

    AlertDialog(
        containerColor = SurfaceRaised,
        onDismissRequest = onDismiss,
        title = { Text("অটো সাইকেলের ক্রম বাছাই করুন") },
        text = {
            Column {
                Text(
                    "যেই ক্রমে ট্যাপ করবে সেই ক্রমেই ঘুরবে — প্রথমটা Start, শেষেরটা End। কিছু বাছাই না করলে সব লোকেশন দিয়ে ঘুরবে।",
                    fontSize = 11.5.sp,
                    color = TextSecondary,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                Column(
                    Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    allLocations.forEach { loc ->
                        val order = selection.indexOf(loc.name)
                        val isSelected = order >= 0
                        val label = when {
                            !isSelected -> null
                            order == 0 -> "Start"
                            order == selection.size - 1 -> "End"
                            else -> "${order + 1}"
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selection = if (isSelected) {
                                        selection.filterNot { it == loc.name }
                                    } else {
                                        selection + loc.name
                                    }
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(28.dp)
                                    .background(
                                        if (isSelected) Emerald else SurfaceRaised,
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (label != null) {
                                    Text(label, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                } else {
                                    Icon(Icons.Filled.LocationOn, contentDescription = null, tint = Emerald, modifier = Modifier.size(14.dp))
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                loc.name,
                                fontSize = 13.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) TextPrimary else TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                if (selection.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { selection = emptyList() }) {
                        Text("বাছাই মুছে ফেলুন (সব লোকেশন ব্যবহার হবে)", fontSize = 11.5.sp, color = Danger)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selection) }) { Text("সেভ করুন", color = Emerald) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("বাতিল") }
        }
    )
}

@Composable
fun SavedScreen(repo: LocationRepository, saved: List<SavedLocation>, onMockDisabled: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    val activeState by repo.activeStateFlow.collectAsState(initial = Triple(false, 23.8103, 90.4125))

    val filtered = if (query.isBlank()) saved else saved.filter {
        it.name.contains(query, ignoreCase = true)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp, 18.dp, 16.dp, 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("সেভ করা লোকেশন", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    Spacer(Modifier.width(10.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Emerald.copy(alpha = 0.15f)
                    ) {
                        Text(
                            "${saved.size}টি",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Emerald,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Text(
                    "${saved.size}টি লোকেশন সেভ আছে",
                    fontSize = 11.5.sp,
                    color = Muted,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = GlassCard.copy(alpha = 0.72f),
                border = glassBorder(),
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp)
                    .fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = Color(0xFF94A3B8), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.foundation.text.BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = TextPrimary),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (query.isEmpty()) {
                                Text("লোকেশন খুঁজুন", fontSize = 13.sp, color = Color(0xFF94A3B8))
                            }
                            inner()
                        }
                    )
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(filtered) { loc ->
                    val isActive = activeState.first &&
                        kotlin.math.abs(loc.lat - activeState.second) < 0.00001 &&
                        kotlin.math.abs(loc.lng - activeState.third) < 0.00001

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = GlassCard.copy(alpha = 0.72f),
                        border = if (isActive) BorderStroke(1.dp, Amber.copy(alpha = 0.5f)) else glassBorder(),
                        shadowElevation = if (isActive) 8.dp else 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier
                                .padding(13.dp)
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .then(
                                        if (isActive) Modifier.background(PrimaryGradient, RoundedCornerShape(12.dp))
                                        else Modifier.background(SurfaceRaised, RoundedCornerShape(12.dp))
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.LocationOn,
                                    contentDescription = null,
                                    tint = if (isActive) Color.White else Emerald,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f).clickable { trySetMock(context, loc.lat, loc.lng, loc.name, onMockDisabled) }) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(loc.name, fontWeight = FontWeight.Bold, fontSize = 13.5.sp, color = TextPrimary)
                                    if (isActive) {
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Amber.copy(alpha = 0.15f)
                                        ) {
                                            Text(
                                                "সক্রিয়",
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Amber,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    String.format(java.util.Locale.US, "%.5f, %.5f", loc.lat, loc.lng),
                                    fontSize = 11.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                            IconButton(onClick = { scope.launch { repo.removeLocation(loc.name) } }) {
                                Icon(Icons.Filled.Delete, contentDescription = null, tint = Danger, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(70.dp)) }
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
                .size(56.dp)
                .shadow(10.dp, CircleShape, ambientColor = Emerald, spotColor = Emerald)
                .background(PrimaryGradient, CircleShape)
                .clickable { showAddDialog = true }
        ) {
            Icon(Icons.Filled.Add, contentDescription = "নতুন লোকেশন যোগ করুন", tint = Color.White, modifier = Modifier.size(24.dp))
        }
    }

    if (showAddDialog) {
        AddLocationDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { name, lat, lng ->
                scope.launch { repo.addLocation(SavedLocation(name, lat, lng)) }
                showAddDialog = false
            }
        )
    }
}

@Composable
fun SettingsSectionLabel(text: String) {
    Text(
        text.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = Muted,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp)
    )
}

@Composable
fun SettingsIconRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String? = null,
    checked: Boolean,
    tileColor: Color = Emerald,
    onChange: (Boolean) -> Unit
) {
    Row(
        Modifier
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(36.dp)
                .background(tileColor.copy(alpha = 0.15f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tileColor, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            description?.let {
                Text(it, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 1.dp))
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Emerald)
        )
    }
}

@Composable
fun SettingsActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String? = null,
    buttonText: String,
    tileColor: Color = Emerald,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(36.dp)
                .background(tileColor.copy(alpha = 0.15f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tileColor, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            description?.let {
                Text(it, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 1.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = onClick,
            border = BorderStroke(1.dp, Emerald.copy(alpha = 0.4f)),
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Text(buttonText, color = Emerald, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun SettingsScreen(repo: LocationRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val autoStart by repo.autoStartFlow.collectAsState(initial = true)
    val jitter by repo.jitterFlow.collectAsState(initial = false)
    val autoCycleState by repo.autoCycleFlow.collectAsState(initial = Pair(false, 10))
    var minutesText by remember(autoCycleState.second) { mutableStateOf(autoCycleState.second.toString()) }
    val savedLocations by repo.savedLocationsFlow.collectAsState(initial = emptyList())
    val cycleNames by repo.cycleLocationNamesFlow.collectAsState(initial = emptyList())
    val bubbleEnabled by repo.bubbleEnabledFlow.collectAsState(initial = false)
    var showCyclePicker by remember { mutableStateOf(false) }

    LaunchedEffect(minutesText) {
        val minutes = minutesText.toIntOrNull()
        if (minutes != null && minutes > 0 && minutes != autoCycleState.second) {
            delay(800)
            repo.setAutoCycle(autoCycleState.first, minutes)
            if (autoCycleState.first) startAutoCycle(context, minutes)
        }
    }
    var batteryExempt by remember { mutableStateOf(BatteryOptHelper.isIgnoringBatteryOptimizations(context)) }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(context)) {
            scope.launch { repo.setBubbleEnabled(true) }
            Toast.makeText(context, "ফ্লোটিং বাটন চালু হয়েছে", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                context,
                "অনুমতি দেওয়া হয়নি — ফ্লোটিং বাটন চালু হবে না",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val count = repo.restoreFromUri(uri)
                Toast.makeText(
                    context,
                    when {
                        count < 0 -> "ফাইল পড়া যায়নি — এটা কি সঠিক ব্যাকআপ ফাইল?"
                        count == 0 -> "নতুন কিছু পাওয়া যায়নি (সব আগে থেকেই আছে)"
                        else -> "$count টি লোকেশন ফিরিয়ে আনা হয়েছে"
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text("সেটিংস", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary, modifier = Modifier.padding(top = 18.dp))

        if (!batteryExempt) {
            SettingsSectionLabel("ব্যাটারি")
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Amber.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, Amber.copy(alpha = 0.4f)),
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                SettingsActionRow(
                    icon = Icons.Filled.BatteryAlert,
                    title = "ব্যাটারি অপ্টিমাইজেশন বন্ধ করুন",
                    description = "নাহলে সার্ভিস মাঝে মাঝে নিজে বন্ধ/চালু হতে পারে",
                    buttonText = "ঠিক করুন",
                    tileColor = Amber
                ) {
                    BatteryOptHelper.requestIgnoreBatteryOptimizations(context)
                }
            }
        }

        SettingsSectionLabel("সাধারণ")
        Surface(shape = RoundedCornerShape(20.dp), color = GlassCard.copy(alpha = 0.72f), border = glassBorder(), modifier = Modifier.fillMaxWidth()) {
            Column {
                SettingsIconRow(Icons.Filled.PowerSettingsNew, "ফোন চালু হলে অটো-স্টার্ট", checked = autoStart, tileColor = Emerald) {
                    scope.launch { repo.setAutoStart(it) }
                }
                HorizontalDivider(color = BorderColor)
                SettingsIconRow(Icons.Filled.Shuffle, "র‍্যান্ডম জিটার", "±৫ মিটার এলোমেলো ভ্যারিয়েশন", checked = jitter, tileColor = DeepTeal) {
                    scope.launch { repo.setJitter(it) }
                }
            }
        }

        SettingsSectionLabel("ফ্লোটিং বাটন")
        Surface(shape = RoundedCornerShape(20.dp), color = GlassCard.copy(alpha = 0.72f), border = glassBorder(), modifier = Modifier.fillMaxWidth()) {
            SettingsIconRow(
                Icons.Filled.TouchApp,
                "ফ্লোটিং বাটন চালু করুন",
                "অন্য অ্যাপের উপরে ভেসে থাকা টগল বাটন",
                checked = bubbleEnabled,
                tileColor = Amber
            ) { checked ->
                if (checked) {
                    if (Settings.canDrawOverlays(context)) {
                        scope.launch { repo.setBubbleEnabled(true) }
                    } else {
                        // After a reinstall the overlay permission is gone,
                        // so the toggle would otherwise look dead: it opens
                        // settings but never explains why. Tell the user
                        // what to do before sending them there.
                        Toast.makeText(
                            context,
                            "অন্য অ্যাপের উপরে দেখানোর অনুমতি দিন, তারপর ফিরে আসুন",
                            Toast.LENGTH_LONG
                        ).show()
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        overlayPermissionLauncher.launch(intent)
                    }
                } else {
                    scope.launch { repo.setBubbleEnabled(false) }
                }
            }
        }

        SettingsSectionLabel("অটো সাইকেল")
        Surface(shape = RoundedCornerShape(20.dp), color = GlassCard.copy(alpha = 0.72f), border = glassBorder(), modifier = Modifier.fillMaxWidth()) {
            Column {
                SettingsIconRow(
                    Icons.Filled.Autorenew,
                    "অটো সাইকেল চালু করুন",
                    "সেভ করা লোকেশন পালাক্রমে বদলাবে",
                    checked = autoCycleState.first,
                    tileColor = Violet
                ) { checked ->
                    val minutes = minutesText.toIntOrNull()?.coerceAtLeast(1) ?: 10
                    if (checked) {
                        if (savedLocations.isEmpty()) return@SettingsIconRow
                        scope.launch { repo.setAutoCycle(true, minutes) }
                        startAutoCycle(context, minutes)
                    } else {
                        scope.launch { repo.setAutoCycle(false, minutes) }
                        stopMock(context)
                    }
                }
                if (savedLocations.isEmpty()) {
                    Text(
                        "প্রথমে অন্তত একটা লোকেশন সেভ করুন",
                        color = Danger,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 14.dp, bottom = 8.dp)
                    )
                }
                HorizontalDivider(color = BorderColor)
                Row(
                    Modifier.padding(14.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("কত মিনিট পরপর বদলাবে", color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    OutlinedTextField(
                        colors = darkTextFieldColors(),
                        value = minutesText,
                        onValueChange = { text -> minutesText = text.filter { it.isDigit() } },
                        suffix = { Text("মিনিট", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.width(110.dp)
                    )
                }
                HorizontalDivider(color = BorderColor)
                SettingsActionRow(
                    icon = Icons.Filled.Route,
                    tileColor = DeepTeal,
                    title = "লোকেশন বাছাই করুন (Start → End)",
                    description = if (cycleNames.isEmpty())
                        "এখন সব লোকেশন দিয়ে ঘুরছে"
                    else
                        "${cycleNames.size}টি লোকেশন বাছাই করা: ${cycleNames.joinToString(" → ")}",
                    buttonText = "বাছাই করুন"
                ) {
                    showCyclePicker = true
                }
            }
        }

        SettingsSectionLabel("ব্যাকআপ")
        Surface(shape = RoundedCornerShape(20.dp), color = GlassCard.copy(alpha = 0.72f), border = glassBorder(), modifier = Modifier.fillMaxWidth()) {
            Column {
                SettingsActionRow(
                    icon = Icons.Filled.Save,
                    tileColor = Coral,
                    title = "এখনই ব্যাকআপ করুন",
                    description = "Download/FakeGPS ফোল্ডারে JSON ফাইলে সেভ করবে",
                    buttonText = "ব্যাকআপ"
                ) {
                    scope.launch {
                        val ok = repo.backupNow()
                        Toast.makeText(
                            context,
                            if (ok) "ব্যাকআপ সফল হয়েছে" else "ব্যাকআপ ব্যর্থ: ${LocalBackupManager.lastError}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                HorizontalDivider(color = BorderColor)
                SettingsActionRow(
                    icon = Icons.Filled.Restore,
                    tileColor = Amber,
                    title = "স্বয়ংক্রিয় রিস্টোর",
                    description = "ফোন নিজে থেকে ব্যাকআপ ফাইল খুঁজে বের করবে",
                    buttonText = "রিস্টোর"
                ) {
                    scope.launch {
                        val count = repo.restoreFromBackupMerge()
                        Toast.makeText(
                            context,
                            when {
                                count < 0 -> "ব্যাকআপ ফাইল খুঁজে পাওয়া যায়নি — নিচের অপশন দিয়ে ম্যানুয়ালি বেছে নাও"
                                count == 0 -> "নতুন কিছু পাওয়া যায়নি (সব আগে থেকেই আছে)"
                                else -> "$count টি লোকেশন ফিরিয়ে আনা হয়েছে"
                            },
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                HorizontalDivider(color = BorderColor)
                SettingsActionRow(
                    icon = Icons.Filled.FolderOpen,
                    tileColor = Violet,
                    title = "ব্যাকআপ ফাইল থেকে বেছে নিন",
                    description = "স্বয়ংক্রিয় রিস্টোর কাজ না করলে এটা ব্যবহার করো (১০০% কাজ করে)",
                    buttonText = "বেছে নিন"
                ) {
                    filePickerLauncher.launch(arrayOf("application/json", "*/*"))
                }
            }
        }

        Text(
            "সেভ করা লোকেশন প্রতিবার আপডেট হওয়ার সময় Download/FakeGPS ফোল্ডারে অটোমেটিক ব্যাকআপ হয় — অ্যাপ আনইনস্টল করলেও হারাবে না। কোনো কারণে স্বয়ংক্রিয় রিস্টোর কাজ না করলে \"ব্যাকআপ ফাইল থেকে বেছে নিন\" ব্যবহার করো।",
            fontSize = 10.5.sp,
            color = Color(0xFF94A3B8),
            modifier = Modifier.padding(top = 16.dp, bottom = 24.dp)
        )
    }

    if (showCyclePicker) {
        CycleLocationPickerDialog(
            allLocations = savedLocations,
            initialSelection = cycleNames,
            onDismiss = { showCyclePicker = false },
            onConfirm = { names ->
                scope.launch { repo.setCycleLocationNames(names) }
                showCyclePicker = false
            }
        )
    }
}
