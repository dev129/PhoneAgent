package com.dev129.phoneagent

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps a small log of crashes and freezes on the phone, so the app can show
 * "PhoneAgent closed last time" with a Share button instead of failing silently.
 *
 * It holds only stack traces, the app version and the phone model: no screen text,
 * no task text and nothing you typed.
 */
class CrashLog(private val ctx: Context) {

    private val file: File get() = File(ctx.filesDir, "crash-log.txt")
    private val seenFile: File get() = File(ctx.filesDir, "crash-log.seen")
    /** Touched only for real crashes, freezes and app deaths, so a caught error doesn't show the red card. */
    private val alertFile: File get() = File(ctx.filesDir, "crash-log.alert")
    private val prefs get() = ctx.getSharedPreferences("crashlog", Context.MODE_PRIVATE)

    /** Catches crashes on any thread and starts the freeze watchdog. Call once from Application.onCreate. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { write("Crash on thread \"${t.name}\"", stack(e), alert = true) } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
        Watchdog(this).start()
        // Android's own record of how the app ended last time catches what the handler above can't:
        // native crashes, "not responding" kills and out-of-memory kills.
        Thread({ try { recordPastExits() } catch (_: Throwable) {} }, "PhoneAgent-exits").start()
    }

    /** Copies new crash, native crash and "not responding" records from Android into the log (Android 11+). */
    fun recordPastExits() {
        if (Build.VERSION.SDK_INT < 30) return
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return
        val since = prefs.getLong(KEY_LAST_EXIT, 0L)
        val list = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
        var newest = since
        for (info in list.sortedBy { it.timestamp }) {
            if (info.timestamp <= since) continue
            newest = maxOf(newest, info.timestamp)
            val kind = exitKind(info.reason) ?: continue
            val trace = if (info.reason == ApplicationExitInfo.REASON_ANR) readTrace(info) else ""
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(info.timestamp))
            val body = buildString {
                append("When: ").append(stamp).append('\n')
                append("Android says: ").append(info.description ?: "(no details)").append('\n')
                append("Process: ").append(info.processName).append(", status ").append(info.status)
                append(", memory ").append(info.pss / 1024).append(" MB\n")
                if (trace.isNotEmpty()) append(trace)
            }
            write(kind, body, alert = true)
        }
        if (newest > since) prefs.edit().putLong(KEY_LAST_EXIT, newest).apply()
    }

    private fun readTrace(info: ApplicationExitInfo): String = try {
        info.traceInputStream?.bufferedReader()?.use { r ->
            // Only the app's own threads matter; keep the start of the dump, where the screen thread is.
            val sb = StringBuilder()
            while (sb.length < MAX_TRACE) { val l = r.readLine() ?: break; sb.append(l).append('\n') }
            sb.toString()
        } ?: ""
    } catch (_: Throwable) { "" }

    /** Logs an error the app caught and showed you, so it is in the shared log too. */
    fun caught(where: String, e: Throwable) {
        try { write("Error in $where (shown in the app, no crash)", stack(e)) } catch (_: Throwable) {}
    }

    /** Logs a freeze: the screen thread was stuck for [ms] milliseconds at [trace]. */
    fun freeze(ms: Long, trace: Array<StackTraceElement>) {
        val text = trace.joinToString("\n") { "    at $it" }
        try { write("Freeze: the screen was stuck for ${ms / 1000.0} s", text, alert = true) } catch (_: Throwable) {}
    }

    /** The whole log, newest last, or "" if nothing went wrong. */
    fun text(): String = try { if (file.isFile) file.readText() else "" } catch (_: Throwable) { "" }

    /** True when something new was logged since you last dismissed the card. */
    fun hasNew(): Boolean = alertFile.isFile && alertFile.lastModified() > seenFile.lastModified()

    fun markSeen() { try { seenFile.writeText("seen"); seenFile.setLastModified(System.currentTimeMillis()) } catch (_: Throwable) {} }

    fun clear() { file.delete(); seenFile.delete(); alertFile.delete() }

    /** A share sheet with the log as plain text (no file permissions needed). */
    fun shareIntent(): Intent {
        val body = header() + "\n\n" + text().takeLast(MAX_SHARE)
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "PhoneAgent crash log")
                putExtra(Intent.EXTRA_TEXT, body)
            },
            "Share crash log",
        )
    }

    private fun header(): String {
        val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Throwable) { "?" }
        return "PhoneAgent $v · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    }

    @Synchronized private fun write(title: String, body: String, alert: Boolean = false) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val entry = format(stamp, header(), title, body)
        val old = text()
        // Keep the file small: the newest entries win.
        file.writeText((old + entry).takeLast(MAX_FILE))
        if (alert) { alertFile.writeText(stamp); alertFile.setLastModified(System.currentTimeMillis()) }
    }

    /** Watches the screen thread. If it doesn't answer for [FREEZE_MS], logs where it is stuck. */
    private class Watchdog(private val log: CrashLog) : Thread("PhoneAgent-watchdog") {
        init { isDaemon = true }
        private val main = Handler(Looper.getMainLooper())
        @Volatile private var answered = true

        override fun run() {
            while (true) {
                try {
                    answered = false
                    val sent = SystemClock.uptimeMillis()
                    main.post { answered = true }
                    sleep(FREEZE_MS)
                    if (!answered) {
                        val trace = Looper.getMainLooper().thread.stackTrace
                        val stuck = SystemClock.uptimeMillis() - sent
                        // uptime stops in deep sleep, so a sleeping phone doesn't count as a freeze
                        if (stuck >= FREEZE_MS) log.freeze(stuck, trace)
                        while (!answered) sleep(500) // one entry per freeze
                    }
                    sleep(1000)
                } catch (_: Throwable) { return }
            }
        }
    }

    companion object {
        const val FREEZE_MS = 4000L
        const val MAX_FILE = 64_000
        const val MAX_SHARE = 30_000
        const val MAX_TRACE = 12_000
        private const val KEY_LAST_EXIT = "last_exit_ts"

        /** The log title for an Android exit reason worth showing, or null for a normal exit. */
        fun exitKind(reason: Int): String? = when (reason) {
            ApplicationExitInfo.REASON_CRASH -> "Android record: the app crashed"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Android record: native crash"
            ApplicationExitInfo.REASON_ANR -> "Android record: app not responding"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "Android record: closed for low memory"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Android record: app failed to start"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android record: closed for using too much power"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "Android record: a part the app needs stopped"
            else -> null
        }

        fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

        fun format(stamp: String, header: String, title: String, body: String): String =
            "=== $stamp\n$header\n$title\n${body.trimEnd()}\n\n"
    }
}
