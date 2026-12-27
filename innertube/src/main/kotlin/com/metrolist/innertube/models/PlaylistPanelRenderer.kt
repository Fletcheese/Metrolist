package com.metrolist.innertube.models

import kotlinx.serialization.Serializable

@Serializable
data class PlaylistPanelRenderer(
    val title: String?,
    val titleText: Runs?,
    val shortBylineText: Runs?,
    val contents: List<Content>,
    val isInfinite: Boolean?,
    val numItemsToShow: Int?,
    val playlistId: String?,
    val continuations: List<Continuation>?,
) {
    @Serializable
    data class Content(
        val playlistPanelVideoRenderer: PlaylistPanelVideoRenderer?,
        val automixPreviewVideoRenderer: AutomixPreviewVideoRenderer?,
        val playlistPanelVideoWrapperRenderer: VideoWrapper? = null,
    ) {
        /** The row's song, first as YouTube lists it, then as the other version it also exists in (its video, or its audio). */
        val versions: List<PlaylistPanelVideoRenderer>
            get() =
                listOfNotNull(playlistPanelVideoRenderer, playlistPanelVideoWrapperRenderer?.primaryRenderer?.playlistPanelVideoRenderer) +
                    playlistPanelVideoWrapperRenderer?.counterpart.orEmpty().mapNotNull { it.counterpartRenderer?.playlistPanelVideoRenderer }
    }

    /** How YouTube sends a song that exists both as audio and as a video. */
    @Serializable
    data class VideoWrapper(
        val primaryRenderer: Version? = null,
        val counterpart: List<Counterpart>? = null,
    ) {
        @Serializable
        data class Version(
            val playlistPanelVideoRenderer: PlaylistPanelVideoRenderer? = null,
        )

        @Serializable
        data class Counterpart(
            val counterpartRenderer: Version? = null,
        )
    }
}
