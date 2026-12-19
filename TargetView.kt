package com.overtap.autoclicker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** The movable crosshair. Its centre is where the tap lands. */
class TargetView(context: Context, val number: Int) : View(context) {
    private val d = resources.displayMetrics.density
    private val red = Color.parseColor("#FF5252")
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(50, 255, 82, 82) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = red; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = red }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(230, 28, 28, 34) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11f * d; textAlign = Paint.Align.CENTER }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - 3f * d
        c.drawCircle(cx, cy, r, fill)
        c.drawCircle(cx, cy, r, line)
        c.drawLine(cx, cy - r, cx, cy - r * 0.4f, line)
        c.drawLine(cx, cy + r * 0.4f, cx, cy + r, line)
        c.drawLine(cx - r, cy, cx - r * 0.4f, cy, line)
        c.drawLine(cx + r * 0.4f, cy, cx + r, cy, line)
        c.drawCircle(cx, cy, 3f * d, dot)
        val bx = cx + r * 0.72f
        val by = cy - r * 0.72f
        c.drawCircle(bx, by, 8f * d, badge)
        c.drawText(number.toString(), bx, by + 4f * d, txt)
    }
}
