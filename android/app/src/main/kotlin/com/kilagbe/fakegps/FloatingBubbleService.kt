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
    private var header: TextView? = null
    private var scrim: View? = null
    private var containerParams: WindowManager.LayoutParams? = null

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
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF0D9488.toInt())
            }
            elevation = 8 * density
        }
        val bubbleSize = (46 * density).toInt()
        bubble.layoutParams = LinearLayout.LayoutParams(bubbleSize, bubbleSize)

        // Saved-location list only: tap a place to change to it,
        // Off stops mock. No Next/Open/Hide buttons.
        // Compact spaced panel (approved demo): 202dp, 40dp rows, 7dp gaps.
        val menuWidth = (202 * density).toInt()
        header = TextView(this).apply {
            text = "● GPS OFF    Saved"
            textSize = 12.5f
            isSingleLine = true
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFF64748B.toInt())
            setPadding((6 * density).toInt(), (2 * density).toInt(),
                (6 * density).toInt(), (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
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
            text = "Turn OFF"
            textSize = 13.5f
            isSingleLine = true
            stateListAnimator = null
            elevation = 0f
            setTextColor(0xFFE11D48.toInt())
            background = GradientDrawable().apply {
                cornerRadius = 13 * density
                setColor(0xFFFFF1F2.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (40 * density).toInt()
            ).apply { topMargin = (7 * density).toInt() }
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
                (8 * density).toInt(), (8 * density).toInt(),
                (8 * density).toInt(), (8 * density).toInt()
            )
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(0xFFFFFFFF.toInt())
            }
            elevation = 10 * density
            addView(header)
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

        containerParams = params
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
                        if (menu?.visibility == View.VISIBLE) closeMenu() else openMenu()
                    }
                    true
                }
                else -> false
            }
        }

        root = container
        windowManager?.addView(container, params)
    }

    /** Open menu with a full-screen transparent scrim behind it:
     *  tapping anywhere outside the menu closes it. */
    private fun openMenu() {
        refreshMenu()
        val wm = windowManager ?: return
        if (scrim == null) {
            val scrimView = View(this).apply {
                setBackgroundColor(0x00000000)
                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_DOWN) closeMenu()
                    true
                }
            }
            val scrimParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            )
            try { wm.addView(scrimView, scrimParams); scrim = scrimView } catch (_: Throwable) { }
            // Re-add container so menu+bubble stay above the scrim.
            val c = root; val cp = containerParams
            if (c != null && cp != null) {
                try { wm.removeView(c); wm.addView(c, cp) } catch (_: Throwable) { }
            }
        }
        menu?.visibility = View.VISIBLE
        root?.requestLayout()
        val cp = containerParams
        if (root != null && cp != null) {
            try { wm.updateViewLayout(root, cp) } catch (_: Throwable) { }
        }
    }

    private fun closeMenu() {
        menu?.visibility = View.GONE
        scrim?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        scrim = null
        root?.requestLayout()
        val cp = containerParams
        if (root != null && cp != null) {
            try { windowManager?.updateViewLayout(root, cp) } catch (_: Throwable) { }
        }
    }

    /** Rebuild the saved-location list from synced prefs. */
    private fun refreshMenu() {
        val box = listBox ?: return
        val density = resources.displayMetrics.density
        box.removeAllViews()
        offBtn?.text = if (MockLocationService.isRunning) "Turn OFF" else "Turn OFF (already off)"
        header?.text = if (MockLocationService.isRunning) "● GPS ON    Saved" else "● GPS OFF    Saved"
        header?.setTextColor(if (MockLocationService.isRunning) 0xFF0D9488.toInt() else 0xFF64748B.toInt())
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
                    text = if (active) "◎  ✓ $name" else "◎  $name"
                    textSize = 13.5f
                    isSingleLine = true
                    stateListAnimator = null
                    elevation = 0f
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setPadding(
                        (14 * density).toInt(), 0, (14 * density).toInt(), 0
                    )
                    if (active) {
                        setTextColor(0xFFFFFFFF.toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 13 * density
                            setColor(0xFF0D9488.toInt())
                        }
                    } else {
                        setTextColor(0xFF102A2A.toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 13 * density
                            setColor(0xFFF1F5F9.toInt())
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (40 * density).toInt()
                    ).apply {
                        if (count > 0) topMargin = (7 * density).toInt()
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
        val maxH = (6 * 47 * density).toInt()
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
            .putBoolean("running", true)
            .apply()
        startMock()
        Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
        closeMenu()
    }

    private fun turnOff() {
        prefs().edit().putBoolean("running", false).apply()
        startService(
            Intent(this, MockLocationService::class.java)
                .setAction(MockLocationService.ACTION_STOP)
        )
        Toast.makeText(this, "Mock off", Toast.LENGTH_SHORT).show()
        closeMenu()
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
        scrim?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        scrim = null
        root?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        root = null
        super.onDestroy()
    }
}
