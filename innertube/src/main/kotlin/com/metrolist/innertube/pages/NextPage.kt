package com.metrolist.innertube.pages

import com.metrolist.innertube.models.Album
import com.metrolist.innertube.models.BrowseEndpoint
import com.metrolist.innertube.models.PlaylistPanelRenderer
import com.metrolist.innertube.models.PlaylistPanelVideoRenderer
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.innertube.models.splitBySeparator
import com.metrolist.innertube.utils.parseTime

data class NextResult(
    val title: String? = null,
    val items: List<SongItem>,
    val currentIndex: Int? = null,
    val lyricsEndpoint: BrowseEndpoint? = null,
    val relatedEndpoint: BrowseEndpoint? = null,
    val continuation: String?,
    val endpoint: WatchEndpoint, // current or continuation next endpoint
    /**
     * When the queue panel ended in YouTube's automix (its "autoplay" radio) and those songs were
     * appended to [items], the index of the first automix song. Null when nothing was appended.
     */
    val automixStartIndex: Int? = null,
)

object NextPage {
    /** FletchTunes: the podcast a watch-panel row belongs to, when it is an episode. */
    fun podcastOf(renderer: PlaylistPanelVideoRenderer): Album? =
        PodcastPage.podcastFromRuns(renderer.longBylineText?.runs)
            ?: PodcastPage.podcastIdFromMenu(renderer.menu)?.let { id ->
                Album(name = renderer.longBylineText?.runs?.firstOrNull()?.text.orEmpty(), id = id)
            }

    /** A queue row's song: the version in [wanted] if the row has it, else the one YouTube lists. */
    fun fromPanelContent(
        content: PlaylistPanelRenderer.Content,
        wanted: Collection<String> = emptyList(),
    ): SongItem? =
        content.versions
            .sortedByDescending { it.videoId in wanted }
            .firstNotNullOfOrNull(::fromPlaylistPanelVideoRenderer)

    fun fromPlaylistPanelVideoRenderer(renderer: PlaylistPanelVideoRenderer): SongItem? {
        val longByLineRuns = renderer.longBylineText?.runs?.splitBySeparator() ?: return null

        // Extract library tokens using the new method that properly handles multiple toggle items
        val libraryTokens = PageHelper.extractLibraryTokensFromMenuItems(renderer.menu?.menuRenderer?.items)

        return SongItem(
            id = renderer.videoId
                ?: renderer.navigationEndpoint.watchEndpoint?.videoId
                ?: return null,
            title =
                renderer.title
                    ?.runs
                    ?.firstOrNull()
                    ?.text ?: return null,
            artists = PageHelper.extractArtists(renderer.longBylineText.runs),
            album =
                longByLineRuns
                    .getOrNull(1)
                    ?.firstOrNull()
                    ?.takeIf {
                        it.navigationEndpoint?.browseEndpoint != null
                    }?.let {
                        Album(
                            name = it.text,
                            id = it.navigationEndpoint?.browseEndpoint?.browseId!!,
                        )
                    },
            duration =
                renderer.lengthText
                    ?.runs
                    ?.firstOrNull()
                    ?.text
                    ?.parseTime() ?: return null,
            musicVideoType = renderer.navigationEndpoint.musicVideoType,
            thumbnail =
                renderer.thumbnail.thumbnails
                    .lastOrNull()
                    ?.url ?: return null,
            explicit =
                renderer.badges?.find {
                    it.musicInlineBadgeRenderer?.icon?.iconType == "MUSIC_EXPLICIT_BADGE"
                } != null,
            libraryAddToken = libraryTokens.addToken,
            libraryRemoveToken = libraryTokens.removeToken
        )
    }
}
