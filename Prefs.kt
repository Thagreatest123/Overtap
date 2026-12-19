package com.overtap.autoclicker

import android.content.Context
import android.graphics.Point

/** All persisted settings. The service re-reads these on every click, so edits apply live. */
class Prefs(context: Context) {
    val sp = context.applicationContext.getSharedPreferences("overtap", Context.MODE_PRIVATE)

    /** Time between the start of one click and the start of the next. */
    var intervalMs: Long
        get() = sp.getLong("interval", 200L).coerceIn(MIN_INTERVAL, MAX_INTERVAL)
        set(v) = sp.edit().putLong("interval", v.coerceIn(MIN_INTERVAL, MAX_INTERVAL)).apply()

    /** How long each tap is held down. */
    var holdMs: Long
        get() = sp.getLong("hold", 20L).coerceIn(1L, 5000L)
        set(v) = sp.edit().putLong("hold", v.coerceIn(1L, 5000L)).apply()

    /** Random +/- percentage applied to the interval (0 = exact timing). */
    var timingJitterPct: Int
        get() = sp.getInt("tjit", 0).coerceIn(0, 100)
        set(v) = sp.edit().putInt("tjit", v.coerceIn(0, 100)).apply()

    /** Random +/- pixels applied to the tap position (0 = exact spot). */
    var positionJitterPx: Int
        get() = sp.getInt("pjit", 0).coerceIn(0, 100)
        set(v) = sp.edit().putInt("pjit", v.coerceIn(0, 100)).apply()

    /** Stop automatically after this many clicks (0 = never). */
    var maxClicks: Long
        get() = sp.getLong("max", 0L).coerceAtLeast(0L)
        set(v) = sp.edit().putLong("max", v.coerceAtLeast(0L)).apply()

    var panelX: Int
        get() = sp.getInt("px", -1)
        set(v) = sp.edit().putInt("px", v).apply()

    var panelY: Int
        get() = sp.getInt("py", -1)
        set(v) = sp.edit().putInt("py", v).apply()

    /** Top-left window positions of the cursors. */
    var targets: List<Point>
        get() = (sp.getString("targets", "") ?: "").split(";").mapNotNull { s ->
            val p = s.split(",")
            val x = p.getOrNull(0)?.toIntOrNull()
            val y = p.getOrNull(1)?.toIntOrNull()
            if (p.size == 2 && x != null && y != null) Point(x, y) else null
        }
        set(v) = sp.edit().putString("targets", v.joinToString(";") { "${it.x},${it.y}" }).apply()

    companion object {
        const val MIN_INTERVAL = 1L
        const val MAX_INTERVAL = 3_600_000L
    }
}
