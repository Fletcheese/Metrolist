/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.logging

import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Tells [starts] when a song's file is read. A start in the middle of a song reads its beginning
 * first and then jumps, so there are two; [Opening] has the byte each begins at, which the player only
 * settles after this. The times are the player's own, taken
 * before the main thread hears of it.
 */
class StartLoads(private val starts: StartTracker) : AnalyticsListener {
    override fun onLoadStarted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        retryCount: Int,
    ) {
        val song = loadEventInfo.dataSpec.key ?: return
        starts.step("load", song = song, at = loadEventInfo.elapsedRealtimeMs)
    }

    override fun onLoadCompleted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
    ) = ended(loadEventInfo)

    override fun onLoadCanceled(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
    ) = ended(loadEventInfo)

    private fun ended(load: LoadEventInfo) {
        val song = load.dataSpec.key ?: return
        starts.step("load_end", song = song, at = load.elapsedRealtimeMs, took = load.loadDurationMs, more = listOf("bytes" to load.bytesLoaded))
    }
}

/** Passes everything on to [sink], and tells [starts] when the speaker output is made and when it starts to run. */
class StartSink(sink: AudioSink, private val starts: StartTracker) : ForwardingAudioSink(sink) {
    override fun setListener(listener: AudioSink.Listener) = super.setListener(noting(listener))

    /** A proxy, so that whatever the player adds to this interface is passed on too. */
    private fun noting(listener: AudioSink.Listener): AudioSink.Listener =
        Proxy.newProxyInstance(AudioSink.Listener::class.java.classLoader, arrayOf(AudioSink.Listener::class.java)) { _, method, args ->
            when (method.name) {
                "onAudioTrackInitialized" -> starts.step("output")
                "onPositionAdvancing" -> starts.step("output_runs")
            }
            try {
                method.invoke(listener, *args.orEmpty())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as AudioSink.Listener
}
