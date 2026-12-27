/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.newreleases

import com.metrolist.music.playback.queue.sync.QueueSyncException
import com.metrolist.music.playback.queue.sync.SyncJson
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.IOException

@Serializable
data class ThisDevice(val id: String, val name: String, val canNotify: Boolean)

/** [ArtistRecord] on the wire. */
@Serializable
data class SharedRecord(
    val artistId: String,
    val checkedAt: Long,
    val triedAt: Long,
    val failures: Int,
    val known: List<String>,
)

/** [FoundRelease] on the wire. */
@Serializable
data class SharedFind(
    val id: String,
    val title: String,
    val kind: String,
    val year: Int? = null,
    val thumbnail: String? = null,
    val artists: List<ReleaseArtist>,
    val foundAt: Long,
    val foundBy: String? = null,
    val notifiedAt: Long = 0,
    val notifiedBy: String? = null,
    val seenAt: Long = 0,
    val openedAt: Long = 0,
    val dismissedAt: Long = 0,
    /** These two are null from a server that does not keep them. */
    val single: Boolean? = null,
    val leftOut: String? = null,
)

@Serializable
data class SyncRequest(
    val device: ThisDevice,
    val since: Long,
    val sentAt: Long,
    val changes: List<ListChange> = emptyList(),
    val report: LibraryReport? = null,
    val checks: List<SharedRecord> = emptyList(),
    val finds: List<SharedFind> = emptyList(),
)

@Serializable
data class SyncReply(
    val serverTime: Long,
    val cursor: Long,
    /** Everything the server has, not only what is new. */
    val full: Boolean,
    val settings: ListSettings = ListSettings(),
    val check: ListCheck = ListCheck(),
    val devices: List<ListDevice> = emptyList(),
    val artists: List<ListArtist> = emptyList(),
    val checks: List<SharedRecord> = emptyList(),
    val finds: List<SharedFind> = emptyList(),
    val history: List<PastChange> = emptyList(),
    /** Set if a report was sent: whether it was taken. */
    val report: String? = null,
    /** Finds the server already had under another id, as sent id to its id. */
    val aliases: Map<String, String> = emptyMap(),
) {
    val artistIds by lazy { artists.mapTo(HashSet()) { it.id } }
}

@Serializable
data class CheckRequest(val device: ThisDevice, val action: String, val force: Boolean = false, val round: Long = 0)

@Serializable
data class CheckReply(
    val serverTime: Long,
    val granted: Boolean = false,
    val round: Long = 0,
    val reason: String? = null,
    val retryIn: Long = 0,
    val finished: Boolean = false,
)

@Serializable
data class AlertsRequest(val device: ThisDevice, val claim: String)

@Serializable
data class AlertsReply(val serverTime: Long, val finds: List<SharedFind> = emptyList())

/** The server is there but has no release list: an older version of it. */
class NoReleaseListException : IOException("No release list on the server")

/** The `fletchtunes-sync` Worker's release calls. [client] is injectable for tests. */
class ReleaseListApi(
    private val baseUrl: String,
    private val token: String,
    private val client: HttpClient,
) {
    suspend fun sync(request: SyncRequest): SyncReply = post("sync", SyncRequest.serializer(), request, SyncReply.serializer())

    suspend fun check(request: CheckRequest): CheckReply = post("check", CheckRequest.serializer(), request, CheckReply.serializer())

    suspend fun alerts(request: AlertsRequest): AlertsReply = post("alerts", AlertsRequest.serializer(), request, AlertsReply.serializer())

    private suspend fun <Q, A> post(path: String, ask: KSerializer<Q>, body: Q, answer: KSerializer<A>): A {
        val response =
            client.post("${baseUrl.trimEnd('/')}/v1/releases/$path") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(SyncJson.encodeToString(ask, body))
            }
        when {
            response.status == HttpStatusCode.NotFound -> throw NoReleaseListException()
            response.status == HttpStatusCode.Unauthorized -> throw QueueSyncException("Token refused")
            response.status.value !in 200..299 -> throw QueueSyncException("HTTP ${response.status.value}")
        }
        return SyncJson.decodeFromString(answer, response.bodyAsText())
    }
}
