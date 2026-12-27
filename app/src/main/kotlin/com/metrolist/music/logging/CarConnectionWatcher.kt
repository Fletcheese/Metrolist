/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

/**
 * Notes when the phone connects to a car and leaves it. This asks what androidx.car.app's
 * CarConnection asks, the provider and broadcast that Android Auto offers for it, without adding
 * that library for one value. It can only see this while the app is running.
 */
internal class CarConnectionWatcher(private val context: Context) {
    private var state: String? = null
    private var since = 0L

    fun start() {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = check()
            }
        // Android Auto is another app, so the receiver is exported. A forged broadcast only makes it look again.
        runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_UPDATED), ContextCompat.RECEIVER_EXPORTED)
        }
        check()
    }

    // Asking can start Android Auto's process, so never on the main thread.
    private fun check() {
        thread(name = "app-log-car", isDaemon = true) { runCatching { readAndLog() } }
    }

    // One at a time, reading included, so an older answer cannot land after a newer one.
    @Synchronized
    private fun readAndLog() {
        val before = state
        val now = read()
        if (now == before) return
        state = now
        AppLog.car = now
        val clock = SystemClock.elapsedRealtime()
        if (now != "none") {
            since = clock
            val age = AppLog.appAgeMs()
            AppLog.event(
                "car.connected",
                "type" to now,
                // Cold: the app was started by the car, or just before it.
                "app" to if (age < COLD_MS) "cold" else "warm",
                "app_age_ms" to age,
                // Already connected when the app first looked.
                "at_first_look" to (before == null).takeIf { it },
            )
        } else if (before != null) {
            AppLog.event("car.disconnected", "after_ms" to clock - since)
        }
    }

    private fun read(): String =
        context.contentResolver.query(PROVIDER, arrayOf(COLUMN), null, null, null)?.use { row ->
            val column = row.getColumnIndex(COLUMN)
            if (column < 0 || !row.moveToFirst()) "none" else name(row.getInt(column))
        } ?: "none"

    companion object {
        private const val ACTION_UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
        private const val COLUMN = "CarConnectionState"
        private const val COLD_MS = 15_000L
        private val PROVIDER = Uri.parse("content://androidx.car.app.connection")

        private fun name(type: Int): String =
            when (type) {
                0 -> "none"
                1 -> "native"
                2 -> "projection"
                else -> "type_$type"
            }
    }
}
