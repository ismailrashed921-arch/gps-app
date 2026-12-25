package com.kilagbe.fakegps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import kotlin.math.abs

/**
 * Floating button over other apps.
 * Tap: opens control menu — Start/Stop mock, next saved place,
 * open app, hide. Drag to move.
 * Place data is synced from Flutter into "fakegps" preferences.
 */
class FloatingBubbleService : Service() {
    private var windowManager: WindowManager? = null
    private var root: View? = null
    private var menu: LinearLayout? = null
    private var toggleBtn: Button? = null
    private var placeLabel: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun prefs() = getSharedPreferences("fakegps", Context.MODE_PRIVATE)

    override fun onCreate() {
        super.onCreate()
        // Foreground service so Android does not kill the bubble
        // while another app is in front.
        startForegroundCompat()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        if (root != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density

        val bubble = TextView(this).apply {
            text = "◎"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF0D9488.toInt())
            }
            elevation = 8 * density
        }
        val bubbleSize = (56 * density).toInt()
        bubble.layoutParams = LinearLayout.LayoutParams(bubbleSize, bubbleSize)

        toggleBtn = Button(this).apply {
            text = if (MockLocationService.isRunning) "■ Stop" else "▶ Start"
            setOnClickListener { toggleMock() }
        }
        placeLabel = TextView(this).apply {
            text = prefs().getString("name", "Mohammadpur")
            setTextColor(0xFF102A2A.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
        }
        val nextBtn = Button(this).apply {
            text = "Next place ›"
            setOnClickListener { nextPlace() }
        }
        val openBtn = Button(this).apply {
            text = "Open app"
            setOnClickListener { openApp() }
        }
        val hideBtn = Button(this).apply {
            text = "Hide"
            setOnClickListener { stopSelf() }
        }
        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(16, 12, 16, 12)
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setColor(0xFFFFFFFF.toInt())
            }
            elevation = 10 * density
            addView(placeLabel)
            addView(toggleBtn)
            addView(nextBtn)
            addView(openBtn)
            addView(hideBtn)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            addView(menu)
            addView(bubble)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (220 * density).toInt()
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downX).toInt()
                    params.y = startY + (event.rawY - downY).toInt()
                    windowManager?.updateViewLayout(container, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(event.rawX - downX) < 12 && abs(event.rawY - downY) < 12) {
                        refreshMenu()
                        menu?.visibility =
                            if (menu?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                        windowManager?.updateViewLayout(container, params)
                    }
                    true
                }
                else -> false
            }
        }

        root = container
        windowManager?.addView(container, params)
    }

    private fun refreshMenu() {
        toggleBtn?.text = if (MockLocationService.isRunning) "■ Stop" else "▶ Start"
        placeLabel?.text = prefs().getString("name", "Mohammadpur")
    }

    private fun startMock() {
        val p = prefs()
        val intent = Intent(this, MockLocationService::class.java).apply {
            action = MockLocationService.ACTION_START
            putExtra("lat", p.getFloat("lat", 23.7662f).toDouble())
            putExtra("lng", p.getFloat("lng", 90.3589f).toDouble())
            putExtra("name", p.getString("name", "Mohammadpur") ?: "")
            putExtra("intervalMs", p.getLong("intervalMs", 1000L))
            putExtra("accuracy", p.getFloat("accuracy", 3f))
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun toggleMock() {
        if (MockLocationService.isRunning) {
            startService(
                Intent(this, MockLocationService::class.java)
                    .setAction(MockLocationService.ACTION_STOP)
            )
            Toast.makeText(this, "Mock off", Toast.LENGTH_SHORT).show()
        } else {
            startMock()
            Toast.makeText(
                this, "Mock on: ${prefs().getString("name", "")}", Toast.LENGTH_SHORT
            ).show()
        }
        toggleBtn?.postDelayed({ refreshMenu() }, 400)
    }

    private fun nextPlace() {
        val p = prefs()
        val raw = p.getString("savedJson", null) ?: return
        try {
            val arr = JSONArray(raw)
            if (arr.length() == 0) return
            val current = p.getString("name", "")
            var index = 0
            for (i in 0 until arr.length()) {
                if (arr.getJSONObject(i).optString("name") == current) {
                    index = (i + 1) % arr.length()
                    break
                }
            }
            val place = arr.getJSONObject(index)
            p.edit()
                .putString("name", place.optString("name"))
                .putString("area", place.optString("area"))
                .putFloat("lat", place.optDouble("lat").toFloat())
                .putFloat("lng", place.optDouble("lng").toFloat())
                .apply()
            refreshMenu()
            Toast.makeText(this, place.optString("name"), Toast.LENGTH_SHORT).show()
            if (MockLocationService.isRunning) startMock()
        } catch (_: Throwable) { }
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(i)
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("floating", "Floating button", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, "floating")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Fake GPS floating button")
            .setContentText("Tap the bubble to control mock location")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1002, notification)
        }
    }

    override fun onDestroy() {
        root?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        root = null
        super.onDestroy()
    }
}
