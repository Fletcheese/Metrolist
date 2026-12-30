/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Who sent a request to the media session, by the package name Android gives. [kind] is only as sure
 * as that name: Android passes some headset and steering-wheel presses on under its own name, and
 * those are "unknown". [packageName] is logged beside it.
 */
data class Caller(val kind: String, val packageName: String?) {
    val isCar: Boolean get() = kind == "car" || kind == "car_built_in"

    companion object {
        fun of(session: MediaSession, controller: MediaSession.ControllerInfo, appPackage: String): Caller =
            // Logging must never break a request.
            runCatching {
                of(
                    controller.packageName,
                    appPackage,
                    androidAuto = session.isAutoCompanionController(controller),
                    carItself = session.isAutomotiveController(controller),
                    notification = session.isMediaNotificationController(controller),
                )
            }.getOrDefault(Caller("unknown", null))

        internal fun of(
            name: String,
            appPackage: String,
            androidAuto: Boolean = false,
            carItself: Boolean = false,
            notification: Boolean = false,
        ): Caller {
            val kind =
                when {
                    androidAuto || name == ANDROID_AUTO -> "car"
                    carItself -> "car_built_in"
                    notification -> "notification"
                    name == appPackage -> "app"
                    "bluetooth" in name -> "bluetooth"
                    name in ASSISTANTS -> "assistant"
                    name == "com.android.systemui" -> "system_controls"
                    name == "android" || name == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME -> "unknown"
                    else -> "other_app"
                }
            return Caller(kind, name)
        }

        private const val ANDROID_AUTO = "com.google.android.projection.gearhead"
        private val ASSISTANTS =
            setOf(
                "com.google.android.googlequicksearchbox",
                "com.google.android.carassistant",
                "com.google.android.apps.googleassistant",
                "com.google.android.apps.bard",
            )
    }
}

/** What went on inside a browse or search request whose errors the app turns into an empty list. */
internal class BrowseNote : AbstractCoroutineContextElement(BrowseNote) {
    @Volatile
    var error: String? = null

    @Volatile
    var local: Int? = null

    @Volatile
    var online: Int? = null

    companion object Key : CoroutineContext.Key<BrowseNote>
}

/** The name of a player command worth a line, or null (reading the player, volume, setting songs). */
internal fun controlAction(command: Int): String? =
    when (command) {
        Player.COMMAND_PLAY_PAUSE -> "play_pause"
        Player.COMMAND_STOP -> "stop"
        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> "next"
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> "previous"
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> "seek"
        Player.COMMAND_SEEK_TO_MEDIA_ITEM -> "seek_to_song"
        Player.COMMAND_SEEK_FORWARD -> "forward"
        Player.COMMAND_SEEK_BACK -> "back"
        Player.COMMAND_SET_SHUFFLE_MODE -> "shuffle"
        Player.COMMAND_SET_REPEAT_MODE -> "repeat"
        else -> null
    }

/** What Android says about the sound: another app needs it, or it is free again. */
internal fun audioFocusName(change: Int): String =
    when (change) {
        AudioManager.AUDIOFOCUS_LOSS -> "lost"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "lost_for_a_moment"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "quieter_for_a_moment"
        AudioManager.AUDIOFOCUS_GAIN,
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
        -> "back"
        else -> "other_$change"
    }

internal fun playWhenReadyReason(reason: Int): String =
    when (reason) {
        Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "asked"
        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "another_app_took_the_sound"
        Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "speaker_or_headset_gone"
        Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
        Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end_of_song"
        else -> "other_$reason"
    }

/** Why the player went to another song. */
internal fun songChangeReason(reason: Int): String =
    when (reason) {
        Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "ended"
        Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeated"
        // Next, previous, or picked from the queue.
        Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "skipped"
        Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "queue_changed"
        else -> "other_$reason"
    }

/** The kinds of speaker or headset in [devices]. Never their names. */
internal fun audioOutputs(devices: Array<out AudioDeviceInfo>?): List<String> =
    devices.orEmpty().filter { it.isSink }.map { audioOutput(it.type) }.distinct()

private fun audioOutput(type: Int): String =
    when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "phone"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth_call"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET -> "usb"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "remote"
        else -> "type_$type"
    }
