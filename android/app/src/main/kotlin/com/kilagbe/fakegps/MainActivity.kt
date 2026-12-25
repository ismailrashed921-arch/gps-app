package com.kilagbe.fakegps

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val channelName = "com.kilagbe.fakegps/mock"

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "start" -> {
                        if (!hasLocationPermission()) {
                            requestPermissions()
                            result.error("PERMISSION", "Location permission needed", null)
                            return@setMethodCallHandler
                        }
                        val intent = Intent(this, MockLocationService::class.java).apply {
                            action = MockLocationService.ACTION_START
                            putExtra("lat", call.argument<Double>("lat") ?: 0.0)
                            putExtra("lng", call.argument<Double>("lng") ?: 0.0)
                            putExtra("name", call.argument<String>("name") ?: "")
                            putExtra("intervalMs", (call.argument<Int>("intervalMs") ?: 1000).toLong())
                            putExtra("accuracy", (call.argument<Double>("accuracy") ?: 3.0).toFloat())
                        }
                        ContextCompat.startForegroundService(this, intent)
                        result.success(true)
                    }
                    "stop" -> {
                        val intent = Intent(this, MockLocationService::class.java).apply {
                            action = MockLocationService.ACTION_STOP
                        }
                        startService(intent)
                        result.success(true)
                    }
                    "isRunning" -> result.success(MockLocationService.isRunning)
                    "syncNative" -> {
                        getSharedPreferences("fakegps", MODE_PRIVATE).edit()
                            .putString("savedJson", call.argument<String>("savedJson"))
                            .putString("name", call.argument<String>("name"))
                            .putString("area", call.argument<String>("area"))
                            .putFloat("lat", (call.argument<Double>("lat") ?: 0.0).toFloat())
                            .putFloat("lng", (call.argument<Double>("lng") ?: 0.0).toFloat())
                            .putLong("intervalMs", (call.argument<Int>("intervalMs") ?: 1000).toLong())
                            .putFloat("accuracy", (call.argument<Double>("accuracy") ?: 3.0).toFloat())
                            .apply()
                        result.success(true)
                    }
                    "getNativeSelected" -> {
                        val p = getSharedPreferences("fakegps", MODE_PRIVATE)
                        result.success(
                            mapOf(
                                "name" to p.getString("name", null),
                                "area" to p.getString("area", null),
                                "lat" to p.getFloat("lat", 0f).toDouble(),
                                "lng" to p.getFloat("lng", 0f).toDouble()
                            )
                        )
                    }
                    "openDevOptions" -> {
                        try {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            result.success(true)
                        } catch (e: Exception) {
                            result.error("DEV", e.message, null)
                        }
                    }
                    "overlay" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        if (on) {
                            if (!Settings.canDrawOverlays(this)) {
                                val i = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName")
                                )
                                startActivity(i)
                                result.success(false)
                            } else {
                                startService(Intent(this, FloatingBubbleService::class.java))
                                result.success(true)
                            }
                        } else {
                            stopService(Intent(this, FloatingBubbleService::class.java))
                            result.success(true)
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

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 42)
    }
}
