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
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.text.TextUtils
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import kotlin.math.abs

/**
 * Floating button over other apps.
 * Tap: opens the saved-location list. Tap a saved place to
 * change mock location to it; Off stops mock. Drag to move.
 * Place data is synced from Flutter into "fakegps" preferences.
 */
class FloatingBubbleService : Service() {
    private var windowManager: WindowManager? = null
    private var root: View? = null
    private var menu: LinearLayout? = null
    private var listBox: LinearLayout? = null
    private var offBtn: Button? = null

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

        // Saved-location list only: tap a place to change to it,
        // Off stops mock. No Next/Open/Hide buttons.
        // Fixed 248dp wide so names never wrap letter by letter.
        val menuWidth = (248 * density).toInt()
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(listBox)
        }
        offBtn = Button(this).apply {
            text = "Off"
            textSize = 15f
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * density).toInt()
            ).apply { topMargin = (8 * density).toInt() }
            setOnClickListener { turnOff() }
        }
        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                menuWidth, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            minimumWidth = menuWidth
            setPadding(
                (12 * density).toInt(), (12 * density).toInt(),
                (12 * density).toInt(), (12 * density).toInt()
            )
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setColor(0xFFFFFFFF.toInt())
            }
            elevation = 10 * density
            addView(scroll)
            addView(offBtn)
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
                        container.requestLayout()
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

    /** Rebuild the saved-location list from synced prefs. */
    private fun refreshMenu() {
        val box = listBox ?: return
        val density = resources.displayMetrics.density
        box.removeAllViews()
        offBtn?.text = if (MockLocationService.isRunning) "Off" else "Off (already off)"
        val p = prefs()
        val currentName = p.getString("name", "")
        val currentLat = p.getFloat("lat", 0f).toDouble()
        val currentLng = p.getFloat("lng", 0f).toDouble()
        var count = 0
        try {
            val arr = JSONArray(p.getString("savedJson", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val place = arr.getJSONObject(i)
                val name = place.optString("name", "Saved place")
                val area = place.optString("area", "")
                val lat = place.optDouble("lat")
                val lng = place.optDouble("lng")
                val active = MockLocationService.isRunning &&
                    name == currentName &&
                    kotlin.math.abs(lat - currentLat) < 0.00001 &&
                    kotlin.math.abs(lng - currentLng) < 0.00001
                val btn = Button(this).apply {
                    text = if (active) "✓ $name" else name
                    textSize = 15f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setPadding(
                        (14 * density).toInt(), 0, (14 * density).toInt(), 0
                    )
                    if (active) {
                        setTextColor(0xFFFFFFFF.toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 14 * density
                            setColor(0xFF0D9488.toInt())
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (52 * density).toInt()
                    ).apply {
                        if (count > 0) topMargin = (6 * density).toInt()
                    }
                    setOnClickListener { selectPlace(name, area, lat, lng) }
                }
                box.addView(btn)
                count++
            }
        } catch (_: Throwable) { }
        if (count == 0) {
            box.addView(TextView(this).apply {
                text = "No saved locations"
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(0xFF64748B.toInt())
                setPadding(0, (14 * density).toInt(), 0, (14 * density).toInt())
            })
        }
        // Cap list height (~6 rows) and scroll the rest.
        val maxH = (6 * 58 * density).toInt()
        (box.parent as? ScrollView)?.layoutParams =
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (count > 6) maxH else LinearLayout.LayoutParams.WRAP_CONTENT
            )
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

    /** Tap a saved place: change mock location to it right away. */
    private fun selectPlace(name: String, area: String, lat: Double, lng: Double) {
        prefs().edit()
            .putString("name", name)
            .putString("area", area)
            .putFloat("lat", lat.toFloat())
            .putFloat("lng", lng.toFloat())
            .apply()
        startMock()
        Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
        menu?.postDelayed({ refreshMenu() }, 400)
    }

    private fun turnOff() {
        startService(
            Intent(this, MockLocationService::class.java)
                .setAction(MockLocationService.ACTION_STOP)
        )
        Toast.makeText(this, "Mock off", Toast.LENGTH_SHORT).show()
        menu?.postDelayed({ refreshMenu() }, 400)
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
