package com.overtap.autoclicker

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var intervalEdit: EditText
    private lateinit var unitSpinner: Spinner
    private lateinit var holdEdit: EditText
    private lateinit var tJitEdit: EditText
    private lateinit var pJitEdit: EditText
    private lateinit var maxEdit: EditText
    private lateinit var diagText: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(s: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(10), 0, dp(2))
    }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setOnClickListener { onClick() }
    }

    private fun numberEdit(value: String, decimal: Boolean = false) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
        setText(value); setSingleLine()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Diag.installCrashHandler(this)
        title = "OverTap Auto Clicker"

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }
        status = label("", 16f, true)
        col.addView(status)

        col.addView(label("Setup (once)", 18f, true))
        col.addView(button("1. Turn on the accessibility service") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Find OverTap and switch it on", Toast.LENGTH_LONG).show()
        })
        col.addView(button("2. Allow notifications (for Show / Quit)") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            else Toast.makeText(this, "Not needed on this Android version", Toast.LENGTH_SHORT).show()
        })
        col.addView(button("3. Set battery to unrestricted (keeps it alive)") { requestBattery() })

        col.addView(label("Controls", 18f, true))
        col.addView(button("Show floating controls") {
            val s = ClickerService.instance
            if (s == null) Toast.makeText(this, "Turn on the accessibility service first", Toast.LENGTH_LONG).show()
            else s.showOverlay()
        })
        col.addView(button("Quit OverTap completely") {
            ClickerService.instance?.quit()
            Toast.makeText(this, "Stopped. Re-enable it in Accessibility settings to use it again.", Toast.LENGTH_LONG).show()
            refresh()
        })

        col.addView(label("Click settings", 18f, true))
        col.addView(label("Interval between clicks"))
        val ms = prefs.intervalMs
        val inSeconds = ms >= 1000
        intervalEdit = numberEdit(if (inSeconds) (ms / 1000.0).toBigDecimal().stripTrailingZeros().toPlainString() else ms.toString(), true)
        unitSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("milliseconds", "seconds"))
            setSelection(if (inSeconds) 1 else 0)
        }
        col.addView(intervalEdit); col.addView(unitSpinner)
        col.addView(label("Tap hold time (ms)"))
        holdEdit = numberEdit(prefs.holdMs.toString()); col.addView(holdEdit)
        col.addView(label("Randomize timing ± % (0 = exact)"))
        tJitEdit = numberEdit(prefs.timingJitterPct.toString()); col.addView(tJitEdit)
        col.addView(label("Randomize position ± pixels (0 = exact)"))
        pJitEdit = numberEdit(prefs.positionJitterPx.toString()); col.addView(pJitEdit)
        col.addView(label("Stop after this many clicks (0 = never)"))
        maxEdit = numberEdit(prefs.maxClicks.toString()); col.addView(maxEdit)
        col.addView(button("Save settings") { save() })

        col.addView(label("Diagnostics", 18f, true))
        diagText = TextView(this).apply { textSize = 11f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        col.addView(diagText)
        col.addView(button("Refresh") { refreshDiag() })
        col.addView(button("Copy diagnostics (to paste to Claude)") {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("OverTap diagnostics", diagText.text))
            toast("Copied")
        })
        col.addView(button("Clear log") { Diag.clear(this); refreshDiag() })

        col.addView(label(
            "Tips: drag the grip on the panel to move it, drag a red cursor to where you want to tap. " +
            "+ Tap adds more cursors; they are tapped in order, one per interval. Hold + or − on the panel to change " +
            "the interval quickly. ✕ hides the panel and stops clicking; use \"Show controls\" in the notification to bring it back.",
            13f
        ))

        setContentView(ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    override fun onResume() { super.onResume(); refresh(); refreshDiag() }

    private fun refreshDiag() {
        diagText.text = "How the process last ended:\n" + Diag.exitReasons(this) +
            "\n\nEvent log (newest last):\n" + Diag.read(this).takeLast(3500)
    }

    private fun refresh() {
        val on = ClickerService.instance != null
        status.text = if (on) "Service: ON — floating controls are available" else "Service: OFF — complete step 1 below"
    }

    private fun requestBattery() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already unrestricted", Toast.LENGTH_SHORT).show()
        } else {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun save() {
        val v = intervalEdit.text.toString().toDoubleOrNull()
        if (v == null || v <= 0) { toast("Enter a valid interval"); return }
        val msVal = (v * (if (unitSpinner.selectedItemPosition == 1) 1000 else 1)).toLong()
        if (msVal < Prefs.MIN_INTERVAL || msVal > Prefs.MAX_INTERVAL) { toast("Interval must be 1 ms to 1 hour"); return }
        prefs.intervalMs = msVal
        prefs.holdMs = holdEdit.text.toString().toLongOrNull() ?: 20L
        prefs.timingJitterPct = tJitEdit.text.toString().toIntOrNull() ?: 0
        prefs.positionJitterPx = pJitEdit.text.toString().toIntOrNull() ?: 0
        prefs.maxClicks = maxEdit.text.toString().toLongOrNull() ?: 0L
        toast("Saved")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
