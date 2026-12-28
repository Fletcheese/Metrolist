/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.metrolist.music.BuildConfig
import java.io.File
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * FletchTunes: the app's own lasting log, read over adb. One JSON object per line in
 * `no_backup/logs`, which Android leaves out of backups. Installed in debug builds only; until
 * [install] runs, every call here does nothing.
 *
 * An event is a name and named fields, chosen where it is logged. Never log cookies, tokens, stream
 * addresses, request or reply bodies, or device names. [LogRedactor] checks every text again on the
 * way to the file.
 */
object AppLog {
    internal fun interface Sink {
        fun add(name: String, fields: List<Pair<String, Any?>>)
    }

    @Volatile
    internal var sink: Sink? = null

    @Volatile
    private var writer: LogWriter? = null

    /** What the phone says about a car: "projection" (Android Auto), "native", "none", or null if not known yet. */
    @Volatile
    var car: String? = null
        internal set

    @Volatile
    private var connectivity: ConnectivityManager? = null

    val enabled: Boolean get() = sink != null

    val starts = StartTracker(::add, { enabled }, { SystemClock.elapsedRealtime() }, ::later, ::surroundings, beat = ::later)
    val controls = ControlTracker(::add, { enabled }, { SystemClock.elapsedRealtime() }, ::later)
    val stalls = StallTracker(::add, { enabled }, { SystemClock.elapsedRealtime() }, ::later, ::network)

    fun install(context: Context) {
        if (writer != null) return
        val app = context.applicationContext
        val logWriter = LogWriter({ File(app.noBackupFilesDir, "logs") }, run = "%04x".format(Random.nextInt(0x10000)))
        writer = logWriter
        connectivity = app.getSystemService(ConnectivityManager::class.java)
        sink = Sink { name, fields -> logWriter.add(name, urgent = isUrgent(name, fields), fields = fields) }
        event("app.start", "version" to BuildConfig.VERSION_NAME, "android" to Build.VERSION.SDK_INT, "net" to network())
        thread(name = "app-log-start", isDaemon = true) {
            runCatching { logExits(app) }.onFailure { event("app.exits_unread", "error" to it.javaClass.simpleName) }
        }
        CarConnectionWatcher(app).start()
    }

    fun event(name: String, vararg fields: Pair<String, Any?>) {
        sink?.add(name, fields.asList())
    }

    private fun add(name: String, fields: List<Pair<String, Any?>>) {
        sink?.add(name, fields)
    }

    /** Events still written once a day's limit is reached: the app's own life and starts that went wrong. */
    internal fun isUrgent(name: String, fields: List<Pair<String, Any?>>): Boolean =
        name.startsWith("app.") ||
            (name == "start.end" && fields.any { (key, value) -> key == "result" && (value == "failed" || value == "never_played") })

    /** Called on the crashing thread, which is about to be killed: writes what is waiting, then the crash. */
    fun crash(thread: Thread, error: Throwable) {
        val logWriter = writer ?: return
        runCatching { logWriter.addNow("app.crash", listOf<Pair<String, Any?>>("thread" to thread.name) + describe(error), CRASH_WAIT_MS) }
    }

    fun appAgeMs(): Long = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()

    /** The kind of network in use. Never its name. */
    fun network(): String {
        val manager = connectivity ?: return "unknown"
        return try {
            val now = manager.activeNetwork?.let(manager::getNetworkCapabilities)
            when {
                now == null -> "none"
                now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                else -> "other"
            }
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun surroundings(): List<Pair<String, Any?>> =
        listOf("net" to network(), "car" to car, "app_age_ms" to appAgeMs())

    private fun later(delayMs: Long, action: () -> Unit) {
        Handler(Looper.getMainLooper()).postDelayed({ action() }, delayMs)
    }

    /** Why Android says earlier runs of the app ended, each once. Android 11 and later. */
    private fun logExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val seenFile = File(context.noBackupFilesDir, "log_last_exit")
        val seen = seenFile.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() ?: 0L
        val exits =
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
                .filter { it.timestamp > seen && isOwnProcess(it.processName) }
                .sortedBy { it.timestamp }
        for (exit in exits) {
            event(
                "app.exit",
                "at_ms" to exit.timestamp,
                "reason" to exitReason(exit.reason),
                "status" to exit.status,
                "importance" to exit.importance,
                "memory_kb" to exit.pss,
                "process" to exit.processName?.substringAfter(':', "main"),
                "why" to exit.description,
            )
        }
        exits.lastOrNull()?.let { seenFile.writeText(it.timestamp.toString()) }
    }

    /** False for the web view's helpers, which Android starts and stops as it likes. */
    internal fun isOwnProcess(name: String?): Boolean = name == null || "sandboxed_process" !in name && "webview" !in name

    private fun exitReason(reason: Int): String =
        when (reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
            ApplicationExitInfo.REASON_SIGNALED -> "signal"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
            ApplicationExitInfo.REASON_ANR -> "not_responding"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed_to_start"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too_much_resource_use"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
            ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
            else -> "other_$reason"
        }

    /** An error as fields: its type, message and frames, and those of its causes. */
    internal fun describe(error: Throwable): List<Pair<String, Any?>> {
        val stack = ArrayList<String>()
        generateSequence(error) { it.cause }.take(MAX_CAUSES).forEachIndexed { depth, cause ->
            if (depth > 0) stack += "caused by ${cause.javaClass.name}: ${cause.message}"
            cause.stackTrace.take(MAX_FRAMES).forEach { stack += "${it.className}.${it.methodName}:${it.lineNumber}" }
        }
        return listOf("error" to error.javaClass.name, "message" to error.message, "stack" to stack)
    }

    private const val CRASH_WAIT_MS = 1_000L
    private const val MAX_EXITS = 20
    private const val MAX_CAUSES = 4
    private const val MAX_FRAMES = 25
}
