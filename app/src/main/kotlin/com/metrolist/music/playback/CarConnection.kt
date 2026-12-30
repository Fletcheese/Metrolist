/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.content.Context
import android.net.Uri

/**
 * Whether the phone is connected to a car. This asks what androidx.car.app's CarConnection asks, the
 * provider that Android Auto offers for it, without adding that library for one value.
 */
internal object CarConnection {
    const val NONE = "none"
    private const val COLUMN = "CarConnectionState"
    private val PROVIDER = Uri.parse("content://androidx.car.app.connection")

    /** "projection" (Android Auto), "native" or "none". Can start Android Auto's process: never on the main thread. */
    fun type(context: Context): String =
        context.contentResolver.query(PROVIDER, arrayOf(COLUMN), null, null, null)?.use { row ->
            val column = row.getColumnIndex(COLUMN)
            if (column < 0 || !row.moveToFirst()) NONE else name(row.getInt(column))
        } ?: NONE

    private fun name(type: Int): String =
        when (type) {
            0 -> NONE
            1 -> "native"
            2 -> "projection"
            else -> "type_$type"
        }
}
