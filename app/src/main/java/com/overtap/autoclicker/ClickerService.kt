package com.overtap.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.random.Random

/**
 * Runs for as long as the accessibility service is enabled (Android keeps it alive).
 * Draws the control panel and cursors as accessibility overlays, which sit above all
 * other apps (including games) and need no extra "draw over apps" permission.
 */
class ClickerService : AccessibilityService() {

    companion object {
        @Volatile var instance: ClickerService? = null
        const val ACTION_SHOW = "com.overtap.autoclicker.SHOW"
        const val ACTION_QUIT = "com.overtap.autoclicker.QUIT"
        private const val CHANNEL_ID = "overtap"
        private const val NOTIF_ID = 1
        private const val MAX_TARGETS = 8
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())

    private var panel: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var statusText: TextView? = null
    private var playButton: TextView? = null
    private var playBg: GradientDrawable? = null
    private var intervalText: TextView? = null
    private val targetViews = mutableListOf<TargetView>()
    private val targetParams = mutableListOf<WindowManager.LayoutParams>()

    private var overlayVisible = false
    private var running = false
    private var clicks = 0L
    private var nextTarget = 0

    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

    private val tick = Runnable { doClick() }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != "hb" && key != "run") updateUi()
    }

    /** While clicking, stamp the time so we can tell "restarted by the system" from "user turned it off". */
    private val heartbeat = object : Runnable {
        override fun run() {
            prefs.sp.edit().putLong("hb", System.currentTimeMillis()).apply()
            if (running) handler.postDelayed(this, 3000)
        }
    }
    private var cancelled = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_SHOW -> showOverlay()
                ACTION_QUIT -> quit()
            }
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = Prefs(this)
        Diag.installCrashHandler(this)
        Diag.log(this, "service connected, pid ${android.os.Process.myPid()}")
        prefs.sp.registerOnSharedPreferenceChangeListener(prefListener)
        val f = IntentFilter().apply { addAction(ACTION_SHOW); addAction(ACTION_QUIT) }
        ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        postNotification()
        showOverlay()

        // If the system restarted us while clicking, carry on automatically.
        val wasRunning = prefs.sp.getBoolean("run", false)
        val age = System.currentTimeMillis() - prefs.sp.getLong("hb", 0L)
        if (wasRunning && age < 30_000) {
            Diag.log(this, "restarted while clicking ($age ms ago) - auto-resuming")
            handler.postDelayed({ startClicking() }, 2000)
        } else {
            prefs.sp.edit().putBoolean("run", false).apply()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { Diag.log(this, "onInterrupt") }

    override fun onUnbind(intent: Intent?): Boolean {
        Diag.log(this, "onUnbind")
        return super.onUnbind(intent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Diag.log(this, "onTrimMemory level=$level")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Diag.log(this, "onLowMemory")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Diag.log(this, "config changed, orientation=${newConfig.orientation}")
        // Screen rotated: pull everything back on screen once the new size is known.
        handler.postDelayed({ clampAll() }, 400)
    }

    override fun onDestroy() {
        Diag.log(this, "onDestroy")
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (!::wm.isInitialized) return
        stopClicking(false)
        hideOverlay()
        try { prefs.sp.unregisterOnSharedPreferenceChangeListener(prefListener) } catch (_: Exception) {}
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        try { stopForeground(Service.STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        if (instance === this) instance = null
    }

    /** Fully shut down; the user has to switch the service on again in Accessibility settings. */
    fun quit() {
        Diag.log(this, "quit by user")
        prefs.sp.edit().putBoolean("run", false).apply()
        cleanup()
        disableSelf()
    }

    // ---------------------------------------------------------------- notification

    private fun postNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "OverTap", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(a: String, code: Int) = PendingIntent.getBroadcast(
            this, code, Intent(a).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("OverTap is running")
            .setContentText("Use Show controls if the panel is hidden")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Show controls", action(ACTION_SHOW, 1))
            .addAction(0, "Quit", action(ACTION_QUIT, 2))
            .build()
        // Running as a foreground service makes Android much less willing to kill us when a heavy game needs memory.
        try {
            startForeground(NOTIF_ID, n)
            Diag.log(this, "foreground mode on")
        } catch (e: Exception) {
            Diag.log(this, "foreground failed: ${e.javaClass.simpleName}")
            try { nm.notify(NOTIF_ID, n) } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- overlay

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun screenSize(): Point =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            Point(m.widthPixels, m.heightPixels)
        }

    private fun newParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, baseFlags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun clamp(lp: WindowManager.LayoutParams, w: Int, h: Int) {
        val s = screenSize()
        lp.x = lp.x.coerceIn(0, max(0, s.x - w))
        lp.y = lp.y.coerceIn(0, max(0, s.y - h))
    }

    private fun clampAll() {
        if (!overlayVisible) return
        panel?.let { v -> panelParams?.let { lp ->
            clamp(lp, if (v.width > 0) v.width else dp(220), if (v.height > 0) v.height else dp(140))
            wm.updateViewLayout(v, lp)
        } }
        targetViews.forEachIndexed { i, v ->
            clamp(targetParams[i], dp(56), dp(56))
            wm.updateViewLayout(v, targetParams[i])
        }
    }

    fun showOverlay() {
        if (overlayVisible) return
        overlayVisible = true
        buildPanel()
        val saved = prefs.targets
        if (saved.isEmpty()) {
            val s = screenSize()
            addTargetAt(s.x / 2 - dp(28), s.y / 2 - dp(28))
        } else {
            saved.forEach { addTargetAt(it.x, it.y) }
        }
        updateUi()
    }

    private fun hideOverlay() {
        if (!overlayVisible) return
        saveTargets(); savePanel()
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        targetViews.forEach { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null; panelParams = null
        targetViews.clear(); targetParams.clear()
        overlayVisible = false
    }

    private fun saveTargets() { prefs.targets = targetParams.map { Point(it.x, it.y) } }
    private fun savePanel() { panelParams?.let { prefs.panelX = it.x; prefs.panelY = it.y } }

    private fun addTargetAt(x: Int, y: Int) {
        val size = dp(56)
        val v = TargetView(this, targetViews.size + 1)
        val lp = newParams(size, size).apply { this.x = x; this.y = y }
        clamp(lp, size, size)
        if (running) { lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; v.alpha = 0.45f }
        wm.addView(v, lp)
        makeDraggable(v, v, lp) { saveTargets() }
        targetViews.add(v); targetParams.add(lp)
    }

    private fun addTarget() {
        if (targetViews.size >= MAX_TARGETS) return
        val s = screenSize()
        val n = targetViews.size
        addTargetAt(s.x / 2 - dp(28) + (n % 4) * dp(70), s.y / 2 - dp(28) + (n / 4) * dp(70))
        saveTargets(); updateUi()
    }

    private fun removeTarget() {
        if (targetViews.size <= 1) return
        val v = targetViews.removeAt(targetViews.lastIndex)
        targetParams.removeAt(targetParams.lastIndex)
        try { wm.removeView(v) } catch (_: Exception) {}
        if (nextTarget >= targetViews.size) nextTarget = 0
        saveTargets(); updateUi()
    }

    private fun setTargetsTouchable(touchable: Boolean) {
        targetViews.forEachIndexed { i, v ->
            val lp = targetParams[i]
            lp.flags = if (touchable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            v.alpha = if (touchable) 1f else 0.45f
            wm.updateViewLayout(v, lp)
        }
    }

    private fun makeDraggable(handle: View, window: View, lp: WindowManager.LayoutParams, onEnd: () -> Unit) {
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = e.rawX; ty = e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = sx + (e.rawX - tx).toInt()
                    lp.y = sy + (e.rawY - ty).toInt()
                    clamp(lp, if (window.width > 0) window.width else dp(48), if (window.height > 0) window.height else dp(48))
                    try { wm.updateViewLayout(window, lp) } catch (_: Exception) {}
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onEnd()
            }
            true
        }
    }

    /** Fires once on touch, then repeats while held. */
    private fun repeatable(v: View, action: () -> Unit) {
        val r = object : Runnable {
            override fun run() { action(); handler.postDelayed(this, 90) }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { action(); handler.postDelayed(r, 450) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(r)
            }
            true
        }
    }

    private fun chip(label: String, minW: Int = 44, color: Int = 0x33FFFFFF): TextView {
        val bg = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(color) }
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            minWidth = dp(minW)
            setPadding(dp(8), 0, dp(8), 0)
            background = bg
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
        }
    }

    private fun buildPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat(); setColor(Color.argb(235, 28, 28, 34))
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        header.addView(TextView(this).apply {
            text = "⠿"; setTextColor(Color.LTGRAY); textSize = 20f; setPadding(0, 0, dp(8), 0)
        })
        statusText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f }
        header.addView(statusText)
        root.addView(header)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val play = chip("▶", 52, Color.parseColor("#2E7D32"))
        playButton = play
        playBg = play.background as GradientDrawable
        play.setOnClickListener { if (running) stopClicking() else startClicking() }
        val minus = chip("−"); val plus = chip("+")
        repeatable(minus) { bump(false) }
        repeatable(plus) { bump(true) }
        val interval = chip("", 78)
        intervalText = interval
        interval.setOnClickListener { openApp() }
        row1.addView(play); row1.addView(minus); row1.addView(interval); row1.addView(plus)
        root.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val add = chip("+ Tap", 52); val del = chip("− Tap", 52)
        val gear = chip("⚙"); val close = chip("✕", 44, Color.parseColor("#B71C1C"))
        add.setOnClickListener { addTarget() }
        del.setOnClickListener { removeTarget() }
        gear.setOnClickListener { openApp() }
        close.setOnClickListener { stopClicking(); hideOverlay() } // clicking stops; bring it back from the notification
        row2.addView(add); row2.addView(del); row2.addView(gear); row2.addView(close)
        root.addView(row2)

        val lp = newParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            x = if (prefs.panelX >= 0) prefs.panelX else dp(16)
            y = if (prefs.panelY >= 0) prefs.panelY else dp(80)
        }
        wm.addView(root, lp)
        makeDraggable(header, root, lp) { savePanel() }
        panel = root; panelParams = lp
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun stepFor(ms: Long) = when {
        ms < 100 -> 10L
        ms < 1_000 -> 50L
        ms < 10_000 -> 250L
        ms < 60_000 -> 1_000L
        else -> 5_000L
    }

    private fun bump(up: Boolean) {
        val cur = prefs.intervalMs
        prefs.intervalMs = if (up) {
            val s = stepFor(cur); (cur / s + 1) * s
        } else {
            val s = stepFor(cur - 1); max(Prefs.MIN_INTERVAL, ((cur - 1) / s) * s)
        }
    }

    private fun formatInterval(ms: Long): String =
        if (ms < 1000) "$ms ms" else "${(ms / 1000.0).toBigDecimal().stripTrailingZeros().toPlainString()} s"

    private fun updateUi() {
        if (!overlayVisible) return
        playButton?.text = if (running) "❚❚" else "▶"
        playBg?.setColor(Color.parseColor(if (running) "#F9A825" else "#2E7D32"))
        statusText?.text = "${targetViews.size} target${if (targetViews.size == 1) "" else "s"}  ·  $clicks clicks"
        intervalText?.text = formatInterval(prefs.intervalMs)
    }

    // ---------------------------------------------------------------- clicking

    private fun startClicking() {
        if (running || targetViews.isEmpty()) return
        running = true
        prefs.sp.edit().putBoolean("run", true).apply()
        handler.post(heartbeat)
        Diag.log(this, "clicking started")
        clicks = 0
        nextTarget = 0
        setTargetsTouchable(false)
        updateUi()
        handler.postDelayed(tick, 150) // tiny delay so the overlay change settles first
    }

    private fun stopClicking(byUser: Boolean = true) {
        if (!running) return
        running = false
        if (byUser) {
            prefs.sp.edit().putBoolean("run", false).apply()
            Diag.log(this, "clicking stopped")
        }
        handler.removeCallbacks(heartbeat)
        handler.removeCallbacks(tick)
        if (overlayVisible) setTargetsTouchable(true)
        updateUi()
    }

    private fun doClick() {
        if (!running || targetViews.isEmpty()) return
        val idx = nextTarget % targetViews.size
        val lp = targetParams[idx]
        val half = dp(56) / 2f
        var x = lp.x + half
        var y = lp.y + half
        val pj = prefs.positionJitterPx
        if (pj > 0) {
            x += Random.nextInt(-pj, pj + 1)
            y += Random.nextInt(-pj, pj + 1)
        }
        val path = Path().apply { moveTo(x.coerceAtLeast(0f), y.coerceAtLeast(0f)) }
        val stroke = GestureDescription.StrokeDescription(path, 0, prefs.holdMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val started = SystemClock.uptimeMillis()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) = afterClick(started, true)
            override fun onCancelled(g: GestureDescription?) = afterClick(started, false)
        }, null)
        if (!accepted) afterClick(started, false)
    }

    private fun afterClick(started: Long, success: Boolean) {
        if (!running) return
        if (!success) { cancelled++; if (cancelled == 1 || cancelled == 20) Diag.log(this, "gesture cancelled x$cancelled") }
        if (success) {
            clicks++
            nextTarget++
            updateUi()
            val limit = prefs.maxClicks
            if (limit > 0 && clicks >= limit) { stopClicking(); return }
        }
        val base = prefs.intervalMs
        val tj = prefs.timingJitterPct
        val jitter = if (tj > 0) (base * tj / 100.0 * (Random.nextDouble() * 2 - 1)).toLong() else 0L
        val interval = max(1L, base + jitter)
        val wait = max(0L, interval - (SystemClock.uptimeMillis() - started))
        handler.postDelayed(tick, wait)
    }
}
