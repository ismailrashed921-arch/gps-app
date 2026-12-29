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
import android.animation.ValueAnimator
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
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
    private var bubbleView: View? = null
    private var snapAnimator: ValueAnimator? = null
    private var framePending = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Overlay permission revoked while we were running: the
        // system removes our windows but the service stays alive
        // with a dead root. Detect and stop cleanly instead of
        // leaving a ghost notification with no bubble.
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val r = root
        if (r != null && r.parent == null) {
            // Window was detached underneath us: re-attach.
            try {
                scrim?.let {
                    if (it.parent == null) {
                        windowManager?.addView(
                            it,
                            WindowManager.LayoutParams(
                                WindowManager.LayoutParams.MATCH_PARENT,
                                WindowManager.LayoutParams.MATCH_PARENT,
                                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                                PixelFormat.TRANSLUCENT
                            )
                        )
                    }
                }
                containerParams?.let { p ->
                    clampToScreen(p, r)
                    windowManager?.addView(r, p)
                }
            } catch (_: Throwable) { }
        }
        return START_STICKY
    }

    /** Rotation / fold: keep the bubble on-screen. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val r = root ?: return
        val p = containerParams ?: return
        // Rotation changes the menu height cap too: rebuild the
        // list so it still fits the new screen shape.
        if (menu?.visibility == View.VISIBLE) refreshMenu()
        clampToScreen(p, r)
        try { windowManager?.updateViewLayout(r, p) } catch (_: Throwable) { }
    }

    /** Android 15+ foreground-service time limits. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    private fun prefs() = getSharedPreferences("fakegps", Context.MODE_PRIVATE)

    override fun onCreate() {
        super.onCreate()
        // Foreground service so Android does not kill the bubble
        // while another app is in front. Guarded: never crash
        // the process if the system refuses the FGS start.
        if (!startForegroundCompat()) {
            stopSelf()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        if (root != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density

        val bubble = TextView(this).apply {
            text = "◎"
            contentDescription = "Fake GPS floating button"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF0D9488.toInt())
            }
            elevation = 8 * density
        }
        bubbleView = bubble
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
            x = prefs().getInt("bubbleX", (16 * density).toInt())
            y = prefs().getInt("bubbleY", (220 * density).toInt())
        }

        containerParams = params
        clampToScreen(params, container)
        // Scrim added once, below the container, toggled by
        // visibility: no remove/re-add flicker when the menu opens.
        val scrimView = View(this).apply {
            setBackgroundColor(0x00000000)
            visibility = View.GONE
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
        try { windowManager?.addView(scrimView, scrimParams); scrim = scrimView }
        catch (_: Throwable) { }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                    bubble.alpha = 0.85f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging &&
                        (abs(dx) > touchSlop || abs(dy) > touchSlop)
                    ) {
                        dragging = true
                        if (menu?.visibility == View.VISIBLE) {
                            closeMenu()
                            // closeMenu shifts params.y to keep
                            // the bubble still; rebase the drag
                            // origin or the bubble jumps by the
                            // menu height on the next MOVE.
                            startX = params.x - dx.toInt()
                            startY = params.y - dy.toInt()
                        }
                    }
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clampToScreen(params, container)
                        scheduleLayout(container, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bubble.alpha = 1f
                    if (!dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        if (menu?.visibility == View.VISIBLE) closeMenu() else openMenu()
                    } else if (dragging) {
                        snapToEdge(container, params)
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }

        root = container
        try {
            windowManager?.addView(container, params)
        } catch (_: Throwable) {
            // Overlay revoked between the permission check and
            // here: addView throws BadTokenException, which
            // would crash the whole process — mock service
            // included. Stop cleanly instead.
            root = null
            stopSelf()
        }
    }

    /** Open menu with a full-screen transparent scrim behind it:
     *  tapping anywhere outside the menu closes it. */
    private fun openMenu() {
        refreshMenu()
        val wm = windowManager ?: return
        val c = root ?: return
        val cp = containerParams ?: return
        scrim?.visibility = View.VISIBLE
        val beforeH = c.height
        menu?.visibility = View.VISIBLE
        c.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        // Keep the bubble where the finger left it: the menu grows
        // above it instead of pushing the bubble down the screen.
        cp.y -= (c.measuredHeight - beforeH).coerceAtLeast(0)
        clampToScreen(cp, c)
        try { wm.updateViewLayout(c, cp) } catch (_: Throwable) { }
    }

    private fun closeMenu() {
        val wm = windowManager ?: return
        val c = root ?: return
        val cp = containerParams ?: return
        if (menu?.visibility != View.VISIBLE) {
            scrim?.visibility = View.GONE
            return
        }
        val beforeH = c.height
        menu?.visibility = View.GONE
        scrim?.visibility = View.GONE
        c.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        cp.y += (beforeH - c.measuredHeight).coerceAtLeast(0)
        clampToScreen(cp, c)
        try { wm.updateViewLayout(c, cp) } catch (_: Throwable) { }
    }

    /** Coalesce drag updates to one layout pass per frame:
     *  raw MOVE events arrive faster than the display refresh
     *  and made the bubble jitter. */
    private fun scheduleLayout(container: View, params: WindowManager.LayoutParams) {
        if (framePending) return
        framePending = true
        Choreographer.getInstance().postFrameCallback {
            framePending = false
            try { windowManager?.updateViewLayout(container, params) }
            catch (_: Throwable) { }
        }
    }

    /** Bubble can never be dragged/lost off-screen. */
    private fun clampToScreen(params: WindowManager.LayoutParams, container: View) {
        val dm = resources.displayMetrics
        val w = if (container.width > 0) container.width
            else (46 * dm.density).toInt()
        val h = if (container.height > 0) container.height
            else (46 * dm.density).toInt()
        params.x = params.x.coerceIn(0, (dm.widthPixels - w).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
    }

    /** On release, glide to the nearest screen edge and remember
     *  the spot for the next time the service starts. */
    private fun snapToEdge(container: View, params: WindowManager.LayoutParams) {
        val dm = resources.displayMetrics
        val w = if (container.width > 0) container.width
            else (46 * dm.density).toInt()
        val margin = (8 * dm.density).toInt()
        val targetX = if (params.x + w / 2 < dm.widthPixels / 2) margin
            else (dm.widthPixels - w - margin).coerceAtLeast(0)
        clampToScreen(params, container)
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                try { windowManager?.updateViewLayout(container, params) }
                catch (_: Throwable) { }
            }
            start()
        }
        prefs().edit()
            .putInt("bubbleX", targetX)
            .putInt("bubbleY", params.y)
            .apply()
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
        val currentLat = p.getString("latStr", null)?.toDoubleOrNull()
            ?: p.getFloat("lat", 0f).toDouble()
        val currentLng = p.getString("lngStr", null)?.toDoubleOrNull()
            ?: p.getFloat("lng", 0f).toDouble()
        var count = 0
        try {
            val arr = JSONArray(p.getString("savedJson", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val place = arr.getJSONObject(i)
                val name = place.optString("name", "Saved place")
                    .ifBlank { "Saved place" }
                val area = place.optString("area", "")
                val lat = place.optDouble("lat")
                val lng = place.optDouble("lng")
                if (!lat.isFinite() || !lng.isFinite() ||
                    lat < -90.0 || lat > 90.0 ||
                    lng < -180.0 || lng > 180.0
                ) continue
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
        // Cap list height (~6 rows, never more than 45% of the
        // screen so the menu fits small/landscape displays) and
        // scroll the rest. Cap applies at ANY count: 6 rows on a
        // landscape phone already overflowed and pushed the
        // Turn OFF button off-screen.
        val maxH = minOf(
            (6 * 47 * density).toInt(),
            (resources.displayMetrics.heightPixels * 0.45).toInt()
        )
        val contentH = if (count == 0) {
            LinearLayout.LayoutParams.WRAP_CONTENT
        } else {
            minOf((count * 47 * density).toInt(), maxH)
        }
        (box.parent as? ScrollView)?.layoutParams =
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                contentH
            )
    }

    private fun startMock(): Boolean {
        val p = prefs()
        val intent = Intent(this, MockLocationService::class.java).apply {
            action = MockLocationService.ACTION_START
            putExtra(
                "lat",
                p.getString("latStr", null)?.toDoubleOrNull()
                    ?: p.getFloat("lat", 23.7662f).toDouble()
            )
            putExtra(
                "lng",
                p.getString("lngStr", null)?.toDoubleOrNull()
                    ?: p.getFloat("lng", 90.3589f).toDouble()
            )
            putExtra("name", p.getString("name", "Mohammadpur") ?: "")
            putExtra("intervalMs", p.getLong("intervalMs", 1000L))
            putExtra("accuracy", p.getFloat("accuracy", 3f))
        }
        return try {
            ContextCompat.startForegroundService(this, intent)
            true
        } catch (_: Throwable) {
            Toast.makeText(
                this, "Open Fake GPS and tap Start", Toast.LENGTH_LONG
            ).show()
            false
        }
    }

    /** Tap a saved place: change mock location to it right away. */
    private fun selectPlace(name: String, area: String, lat: Double, lng: Double) {
        if (!lat.isFinite() || !lng.isFinite() ||
            lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0
        ) {
            // Corrupt saved entry: never push NaN/out-of-range.
            Toast.makeText(this, "Bad saved place", Toast.LENGTH_SHORT).show()
            return
        }
        prefs().edit()
            .putString("name", name)
            .putString("area", area)
            .putFloat("lat", lat.toFloat())
            .putFloat("lng", lng.toFloat())
            .putString("latStr", lat.toString())
            .putString("lngStr", lng.toString())
            .putBoolean("running", true)
            .apply()
        if (!startMock() && !MockLocationService.isRunning) {
            // Service never started: do not leave prefs claiming
            // running (app launch would revive a mock the user
            // never actually got).
            prefs().edit().putBoolean("running", false).apply()
        }
        Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
        closeMenu()
    }

    private fun turnOff() {
        prefs().edit().putBoolean("running", false).apply()
        try {
            // startForegroundService, not startService: from over
            // another app a plain background startService throws
            // IllegalStateException on newer Android (crash).
            ContextCompat.startForegroundService(
                this,
                Intent(this, MockLocationService::class.java)
                    .setAction(MockLocationService.ACTION_STOP)
            )
        } catch (_: Throwable) { }
        Toast.makeText(this, "Mock off", Toast.LENGTH_SHORT).show()
        closeMenu()
    }

    private fun startForegroundCompat(): Boolean {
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
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1002, notification)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun onDestroy() {
        snapAnimator?.cancel()
        scrim?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        scrim = null
        root?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        root = null
        super.onDestroy()
    }
}
