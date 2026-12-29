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
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewConfiguration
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
    // Bubble and menu are SEPARATE overlay windows. They used to
    // share one wrap-content container: opening the 202dp menu
    // widened the container and shoved the 46dp bubble sideways,
    // closing yanked it back — the button never stayed where the
    // finger left it. Now the bubble window only ever moves by
    // dragging; the menu window is positioned around it.
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var bubbleView: View? = null
    private var bubbleSizePx = 0
    private var menuWidthPx = 0
    private var lastScreenW = 0
    private var lastScreenH = 0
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
        // Windows detached underneath us (overlay revoked and
        // re-granted): re-attach scrim, menu, bubble in z-order.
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
            val m = menu
            val mp = menuParams
            if (m != null && mp != null && m.parent == null) {
                windowManager?.addView(m, mp)
            }
            val r = root
            val bp = bubbleParams
            if (r != null && bp != null && r.parent == null) {
                clampBubble(bp)
                windowManager?.addView(r, bp)
            }
        } catch (_: Throwable) { }
        return START_STICKY
    }

    /** Rotation / fold: keep the bubble in the same relative
     *  spot. Raw pixels from portrait put it mid-screen in
     *  landscape and clamping Y lost the portrait spot for good. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val r = root ?: return
        val p = bubbleParams ?: return
        val dm = resources.displayMetrics
        if (lastScreenW > 0 && lastScreenH > 0 &&
            (lastScreenW != dm.widthPixels || lastScreenH != dm.heightPixels)
        ) {
            p.x = remapAxis(p.x, lastScreenW, dm.widthPixels)
            p.y = remapAxis(p.y, lastScreenH, dm.heightPixels)
        }
        lastScreenW = dm.widthPixels
        lastScreenH = dm.heightPixels
        clampBubble(p)
        savePosition()
        try { windowManager?.updateViewLayout(r, p) } catch (_: Throwable) { }
        // Menu height cap depends on screen shape: rebuild and
        // reposition around the (unmoved) bubble.
        if (menu?.visibility == View.VISIBLE) {
            refreshMenu()
            positionMenu()
        }
    }

    /** Map a bubble coordinate from an old screen size to a new
     *  one: near an edge it keeps that edge gap, otherwise it
     *  keeps the same relative position. */
    private fun remapAxis(pos: Int, oldSize: Int, newSize: Int): Int {
        if (oldSize <= 0 || oldSize == newSize) return pos
        val edgeGap = (24 * resources.displayMetrics.density).toInt()
        val farGap = oldSize - (pos + bubbleSizePx)
        return when {
            pos <= edgeGap -> pos
            farGap <= edgeGap -> newSize - bubbleSizePx - farGap
            else -> (pos.toLong() * newSize / oldSize).toInt()
        }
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
        bubbleSizePx = bubbleSize

        // Saved-location list only: tap a place to change to it,
        // Off stops mock. No Next/Open/Hide buttons.
        // Compact spaced panel (approved demo): 202dp, 40dp rows, 7dp gaps.
        val menuWidth = (202 * density).toInt()
        menuWidthPx = menuWidth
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

        // Bubble window: exact size, position is the bubble's
        // own top-left. Restore the saved spot, remapped if the
        // screen shape changed since it was saved (rotation
        // while the service was dead).
        val dm = resources.displayMetrics
        lastScreenW = dm.widthPixels
        lastScreenH = dm.heightPixels
        val savedW = prefs().getInt("bubbleScreenW", 0)
        val savedH = prefs().getInt("bubbleScreenH", 0)
        var startPosX = prefs().getInt("bubbleX", (16 * density).toInt())
        var startPosY = prefs().getInt("bubbleY", (220 * density).toInt())
        if (savedW > 0 && savedH > 0) {
            startPosX = remapAxis(startPosX, savedW, dm.widthPixels)
            startPosY = remapAxis(startPosY, savedH, dm.heightPixels)
        }
        val params = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startPosX
            y = startPosY
        }
        bubbleParams = params
        clampBubble(params)

        // Menu window: own overlay, positioned around the bubble
        // on open. Opening/closing it never touches the bubble.
        val mParams = WindowManager.LayoutParams(
            menuWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        menuParams = mParams

        // Scrim added once, below menu and bubble, toggled by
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
        try { windowManager?.addView(menu, mParams) }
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
                        if (menu?.visibility == View.VISIBLE) closeMenu()
                    }
                    if (dragging) {
                        // Bubble follows the finger 1:1 from where
                        // it was grabbed. No offset, no jump.
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clampBubble(params)
                        scheduleLayout(bubble, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bubble.alpha = 1f
                    if (!dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        if (menu?.visibility == View.VISIBLE) closeMenu() else openMenu()
                    } else if (dragging) {
                        // Stay EXACTLY where the finger released.
                        // No edge glide: Ismail puts it in one
                        // place and it used to run off to another.
                        clampBubble(params)
                        try { windowManager?.updateViewLayout(bubble, params) }
                        catch (_: Throwable) { }
                        savePosition()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }

        root = bubble
        try {
            windowManager?.addView(bubble, params)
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
     *  tapping anywhere outside the menu closes it. The bubble
     *  window is not touched, so it cannot jump. */
    private fun openMenu() {
        refreshMenu()
        // Position first, then show: no one-frame flash at the
        // menu window's previous spot.
        positionMenu()
        scrim?.visibility = View.VISIBLE
        menu?.visibility = View.VISIBLE
    }

    /** Place the menu window next to the bubble: above it when
     *  there is room, below otherwise; aligned to the bubble's
     *  side of the screen and clamped fully on-screen. */
    private fun positionMenu() {
        val wm = windowManager ?: return
        val m = menu ?: return
        val mp = menuParams ?: return
        val bp = bubbleParams ?: return
        val dm = resources.displayMetrics
        m.measure(
            View.MeasureSpec.makeMeasureSpec(menuWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val menuH = m.measuredHeight
        val bubbleCenterX = bp.x + bubbleSizePx / 2
        mp.x = if (bubbleCenterX < dm.widthPixels / 2) bp.x
            else bp.x + bubbleSizePx - menuWidthPx
        mp.x = mp.x.coerceIn(0, (dm.widthPixels - menuWidthPx).coerceAtLeast(0))
        val aboveY = bp.y - menuH
        mp.y = if (aboveY >= 0) aboveY else bp.y + bubbleSizePx
        mp.y = mp.y.coerceIn(0, (dm.heightPixels - menuH).coerceAtLeast(0))
        try { wm.updateViewLayout(m, mp) } catch (_: Throwable) { }
    }

    private fun closeMenu() {
        // Bubble window untouched: closing cannot move it.
        menu?.visibility = View.GONE
        scrim?.visibility = View.GONE
    }

    /** Coalesce drag updates to one layout pass per frame:
     *  raw MOVE events arrive faster than the display refresh
     *  and made the bubble jitter. */
    private fun scheduleLayout(view: View, params: WindowManager.LayoutParams) {
        if (framePending) return
        framePending = true
        Choreographer.getInstance().postFrameCallback {
            framePending = false
            try { windowManager?.updateViewLayout(view, params) }
            catch (_: Throwable) { }
        }
    }

    /** Bubble can never be dragged/lost off-screen. Bounds use
     *  the fixed bubble size, never a stale container size. */
    private fun clampBubble(params: WindowManager.LayoutParams) {
        val dm = resources.displayMetrics
        val size = if (bubbleSizePx > 0) bubbleSizePx
            else (46 * dm.density).toInt()
        params.x = params.x.coerceIn(0, (dm.widthPixels - size).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (dm.heightPixels - size).coerceAtLeast(0))
    }

    /** Remember the exact spot plus the screen shape it was
     *  saved on, so restore can remap after rotation. */
    private fun savePosition() {
        val p = bubbleParams ?: return
        val dm = resources.displayMetrics
        prefs().edit()
            .putInt("bubbleX", p.x)
            .putInt("bubbleY", p.y)
            .putInt("bubbleScreenW", dm.widthPixels)
            .putInt("bubbleScreenH", dm.heightPixels)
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
        scrim?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        scrim = null
        menu?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        menu = null
        root?.let { try { windowManager?.removeView(it) } catch (_: Throwable) { } }
        root = null
        super.onDestroy()
    }
}
