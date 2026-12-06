package com.ytmkmp.api

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@Immutable
@Serializable
data class RemotePlaylist(
    val id: String,
    val title: String,
    val trackCountHint: Int = 0,
    val thumbnailUrl: String? = null,
    val isEditable: Boolean = true,
)

@Immutable
@Serializable
data class RemoteTrack(
    val videoId: String,
    val setVideoId: String? = null,
    val title: String,
    val artistName: String,
    val duration: String,
    val durationSeconds: Int,
    val thumbnailUrl: String? = null,
)

@Immutable
@Serializable
data class VideoChapter(
    val title: String,
    val startTimeMs: Long,
)

@Immutable
@Serializable
data class PlaybackTrackingUrls(
    val playbackUrl: String? = null,
    val watchtimeUrl: String? = null,
)

@Immutable
@Serializable
data class PlaybackInfo(
    val videoId: String,
    val title: String,
    val artistName: String,
    val streamUrl: String?,
    val mimeType: String? = null,
    val bitrate: Int = 0,
    val durationSeconds: Int = 0,
    val thumbnailUrl: String? = null,
    val likeStatus: String? = null,
    val isVideoStream: Boolean = false,
    val shortDescription: String? = null,
    val chapters: List<VideoChapter> = emptyList(),
    val streamUserAgent: String? = null,
    val requiresAuthHeaders: Boolean = false,
    val resumePositionMs: Long = 0L,
    val playbackTrackingUrl: String? = null,
    val watchtimeTrackingUrl: String? = null,
    val expiresAtMs: Long = 0L,
)

@Immutable
@Serializable
data class YouTubeHistoryItem(
    val videoId: String,
    val title: String,
    val artistName: String,
    val duration: String,
    val durationSeconds: Int,
    val durationMs: Long,
    val thumbnailUrl: String? = null,
    val percentDurationWatched: Int = 0,
    val watchedPositionMs: Long = 0L,
)

@Immutable
data class YouTubeHistoryPage(
    val items: List<YouTubeHistoryItem> = emptyList(),
    val nextContinuation: String? = null,
)

@Immutable
@Serializable
data class RemoteBrowseItem(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String? = null,
    val kind: String = "ALBUM",
)

@Immutable
data class SearchResponse(
    val tracks: List<RemoteTrack> = emptyList(),
    val browseItems: List<RemoteBrowseItem> = emptyList(),
    val nextContinuation: String? = null,
)

@Immutable
data class LyricsResult(
    val lyrics: String?,
    val source: String? = null,
)

@Immutable
sealed interface PlaylistMoveOp {
    @Immutable
    data class MoveBefore(val setVideoId: String, val successorSetVideoId: String) : PlaylistMoveOp

    @Immutable
    data class MoveToEnd(val setVideoId: String) : PlaylistMoveOp
}

enum class PlaylistPrivacy(val apiValue: String, val label: String) {
    PRIVATE("PRIVATE", "Riêng tư"),
    UNLISTED("UNLISTED", "Không công khai"),
}

enum class SearchFilter(val params: String, val label: String) {
    ALL("", "Tất cả"),
    SONGS("EgWKAQIIAWoKEAMQBBAJEAoQBQ==", "Bài hát"),
    VIDEOS("EgWKAQIQAWoKEAMQBBAJEAoQBQ==", "Video YouTube"),
    PLAYLIST("EgeKAQQoAEAB", "Playlist"),
}

@Immutable
data class RemoveTrackItem(
    val videoId: String,
    val setVideoId: String,
)

@Immutable
data class HomeFeedPage(
    val tracks: List<RemoteTrack> = emptyList(),
    val continuationToken: String? = null,
    val browseIdUsed: String = "FEwhat_to_watch",
)

object InnerTubeJson {
    fun buildContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "WEB_REMIX")
            put("clientVersion", "1.20241127.01.00")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    fun buildWebContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "WEB")
            put("clientVersion", "2.20250212.01.00")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    fun buildAndroidMusicContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "ANDROID_MUSIC")
            put("clientVersion", "8.05.51")
            put("androidSdkVersion", 34)
            put("osName", "Android")
            put("osVersion", "14")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    fun buildAndroidContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "ANDROID")
            put("clientVersion", "20.10.38")
            put("androidSdkVersion", 34)
            put("osName", "Android")
            put("osVersion", "14")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    fun buildIosContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "IOS")
            put("clientVersion", "20.10.4")
            put("deviceMake", "Apple")
            put("deviceModel", "iPhone16,2")
            put("osName", "iPhone")
            put("osVersion", "18.3.2.22D82")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    fun buildAndroidVrContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "ANDROID_VR")
            put("clientVersion", "1.60.19")
            put("deviceMake", "Oculus")
            put("deviceModel", "Quest 3")
            put("androidSdkVersion", 32)
            put("osName", "Android")
            put("osVersion", "12L")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    fun buildTvEmbeddedContext(
        hl: String = "en",
        gl: String = "US",
        visitorData: String? = null,
    ): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
            put("clientVersion", "2.0")
            put("hl", hl)
            put("gl", gl)
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
        putJsonObject("thirdParty") {
            put("embedUrl", "https://www.youtube.com/")
        }
    }

    fun parseDurationSeconds(duration: String): Int {
        val parts = duration.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }
}

/**
 * Recursive JSON tree helpers for traversing InnerTube renderer payloads.
 */
internal fun JsonElement?.objOrNull(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arrOrNull(): JsonArray? = this as? JsonArray
internal fun JsonElement?.strOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.findAllByKey(targetKey: String): List<JsonElement> {
    val out = mutableListOf<JsonElement>()
    fun walk(node: JsonElement) {
        when (node) {
            is JsonObject -> {
                for ((k, v) in node) {
                    if (k == targetKey) out += v
                    walk(v)
                }
            }
            is JsonArray -> node.forEach(::walk)
            else -> Unit
        }
    }
    walk(this)
    return out
}

internal fun JsonObject.extractRunsText(): String? {
    val runs = this["runs"].arrOrNull() ?: return null
    val joined = runs.mapNotNull { it.objOrNull()?.get("text").strOrNull() }.joinToString("")
    return joined.ifBlank { null }
}
