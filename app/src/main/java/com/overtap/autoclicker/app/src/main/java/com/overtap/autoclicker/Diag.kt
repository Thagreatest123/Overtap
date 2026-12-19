package com.overtap.autoclicker

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tiny on-device log so we can see why the service stopped. */
object Diag {
    private const val FILE = "overtap_log.txt"
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun log(ctx: Context, msg: String) {
        try {
            val f = File(ctx.applicationContext.filesDir, FILE)
            if (f.length() > 60_000) f.writeText(f.readText().takeLast(30_000))
            f.appendText("${fmt.format(Date())}  $msg\n")
        } catch (_: Exception) {}
    }

    fun read(ctx: Context): String = try {
        File(ctx.applicationContext.filesDir, FILE).readText().ifBlank { "(empty)" }
    } catch (_: Exception) { "(no log yet)" }

    fun clear(ctx: Context) {
        try { File(ctx.applicationContext.filesDir, FILE).delete() } catch (_: Exception) {}
    }

    fun installCrashHandler(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is CrashHandler) return
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(ctx.applicationContext, prev))
    }

    private class CrashHandler(
        val ctx: Context,
        val prev: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            log(ctx, "CRASH on ${t.name}: ${Log.getStackTraceString(e).take(1500)}")
            prev?.uncaughtException(t, e)
        }
    }

    fun exitReasons(ctx: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "(not available before Android 11)"
        return try { exitReasonsR(ctx) } catch (e: Exception) { "(unavailable: ${e.javaClass.simpleName})" }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitReasonsR(ctx: Context): String {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val list = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 6)
        if (list.isEmpty()) return "(none recorded yet)"
        return list.joinToString("\n") {
            "${fmt.format(Date(it.timestamp))}  ${reasonName(it.reason)}  ${it.description ?: ""}"
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (Android closed it to free memory)"
        ApplicationExitInfo.REASON_CRASH -> "CRASH (app error)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR (app froze)"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (killed by system or another app)"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED (force stopped)"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "reason $r"
    }
}
