package com.ytmkmp.api

import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixMillis
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

expect fun createPlatformHttpClient(): HttpClient

class InnerTubeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class InnerTubeClient(
    private val httpClient: HttpClient = createPlatformHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val inFlightStreamMutex = Mutex()
    private val inFlightStreams = mutableMapOf<String, CompletableDeferred<PlaybackInfo>>()

    internal data class ContinuationRef(
        val token: String,
        val isCommand: Boolean,
    )

    private suspend fun postEndpoint(
        session: AuthSession,
        endpoint: String,
        body: JsonObject,
        continuation: ContinuationRef? = null,
    ): JsonObject {
        if (session.buildAuthorizationHeader() == null) {
            throw InnerTubeException("Chưa có SAPISID cookie hợp lệ để tạo SAPISIDHASH.")
        }
        return postEndpointOptionalAuth(
            session = session,
            endpoint = endpoint,
            body = body,
            continuation = continuation,
            context = InnerTubeJson.buildContext(),
            userAgent = DEFAULT_USER_AGENT,
        )
    }

    private suspend fun postEndpointOptionalAuth(
        session: AuthSession?,
        endpoint: String,
        body: JsonObject,
        continuation: ContinuationRef? = null,
        context: JsonObject = InnerTubeJson.buildContext(),
        userAgent: String = DEFAULT_USER_AGENT,
        baseApi: String = BASE_API,
        visitorData: String? = null,
        attachOriginHeader: Boolean = true,
    ): JsonObject {
        val requestOrigin = if (baseApi.startsWith(WWW_BASE_API)) "https://www.youtube.com" else AuthSession.YTM_ORIGIN
        val authHeader = session?.buildAuthorizationHeader(origin = requestOrigin)

        val payload = buildJsonObject {
            for ((k, v) in body) put(k, v)
            if (continuation != null && !body.containsKey("continuation")) {
                put("continuation", continuation.token)
            }
            put("context", context)
        }

        val response = httpClient.post("$baseApi/$endpoint") {
            parameter("alt", "json")
            contentType(ContentType.Application.Json)
            if (session != null && authHeader != null) {
                header(HttpHeaders.Cookie, session.toCookieHeader())
                header(HttpHeaders.Authorization, authHeader)
                header("X-Goog-AuthUser", session.authUser.ifBlank { "0" })
            }
            if (!visitorData.isNullOrBlank()) {
                header("X-Goog-Visitor-Id", visitorData)
            }
            if (attachOriginHeader) {
                header(HttpHeaders.Origin, requestOrigin)
                header("X-Origin", requestOrigin)
            }
            header(HttpHeaders.UserAgent, userAgent)
            setBody(payload.toString())
        }

        val raw = response.bodyAsText().trimStart('\uFEFF', ' ', '\n', '\r').removePrefix(")]}'").trimStart()
        if (raw.isBlank()) {
            throw InnerTubeException("YouTube Music trả về phản hồi rỗng (HTTP ${response.status.value}).")
        }
        val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse { err ->
            val hint = if (raw.trimStart().startsWith("<")) {
                "Nhận được trang HTML (có thể cookie đã hết hạn hoặc bị redirect đăng nhập)."
            } else {
                "Không thể phân tích JSON từ InnerTube (${response.status.value})."
            }
            throw InnerTubeException(hint, err)
        }
        if (response.status.value >= 400) {
            val errMsg = parsed["error"]?.objOrNull()?.get("message").strOrNull()
                ?: "HTTP ${response.status.value}"
            throw InnerTubeException("InnerTube API lỗi: $errMsg")
        }
        StreamCipherResolver.updateVisitorDataIfPresent(
            parsed["responseContext"]?.objOrNull()?.get("visitorData").strOrNull(),
        )
        return parsed
    }

    private suspend fun postBrowseWithRetry(
        session: AuthSession?,
        body: JsonObject,
        continuation: ContinuationRef? = null,
        context: JsonObject = InnerTubeJson.buildContext(),
        baseApi: String = BASE_API,
    ): JsonObject {
        var lastError: Throwable? = null
        repeat(3) { attempt ->
            try {
                return postEndpointOptionalAuth(
                    session = session,
                    endpoint = "browse",
                    body = body,
                    continuation = continuation,
                    context = context,
                    baseApi = baseApi,
                )
            } catch (t: Throwable) {
                lastError = t
                if (attempt < 2) kotlinx.coroutines.delay(250L * (attempt + 1))
            }
        }
        throw lastError ?: InnerTubeException("Không tải được dữ liệu browse.")
    }

    suspend fun fetchLibraryPlaylists(session: AuthSession): List<RemotePlaylist> {
        if (session.buildAuthorizationHeader() == null) {
            throw InnerTubeException("Chưa có SAPISID cookie hợp lệ để tạo SAPISIDHASH.")
        }
        val results = mutableListOf<RemotePlaylist>()
        val seenIds = mutableSetOf<String>()

        suspend fun collectFromBrowseId(
            initialBrowseId: String,
            useWwwWeb: Boolean = false,
        ) {
            val seenTokens = mutableSetOf<String>()
            var continuation: ContinuationRef? = null
            var page = 0
            val ctx = if (useWwwWeb) InnerTubeJson.buildWebContext() else InnerTubeJson.buildContext()
            val apiBase = if (useWwwWeb) WWW_BASE_API else BASE_API
            do {
                val body = if (continuation == null) {
                    buildJsonObject { put("browseId", initialBrowseId) }
                } else {
                    buildJsonObject {}
                }
                val root = postBrowseWithRetry(session, body, continuation, context = ctx, baseApi = apiBase)

                for (renderer in root.findAllByKey("musicTwoRowItemRenderer")) {
                    val pl = renderer.objOrNull()?.let { parseLibraryPlaylistTwoRow(it) } ?: continue
                    if (seenIds.add(pl.id)) {
                        results += pl
                    }
                }
                for (renderer in root.findAllByKey("musicResponsiveListItemRenderer")) {
                    val pl = renderer.objOrNull()?.let { parseLibraryPlaylistListItem(it) } ?: continue
                    if (seenIds.add(pl.id)) {
                        results += pl
                    }
                }
                for (renderer in root.findAllByKey("gridPlaylistRenderer")) {
                    val pl = renderer.objOrNull()?.let { parseWwwGridPlaylistRenderer(it) } ?: continue
                    if (seenIds.add(pl.id)) {
                        results += pl
                    }
                }
                for (renderer in root.findAllByKey("playlistRenderer")) {
                    val pl = renderer.objOrNull()?.let { parseWwwPlaylistRendererAsRemotePlaylist(it) } ?: continue
                    if (seenIds.add(pl.id)) {
                        results += pl
                    }
                }
                for (renderer in root.findAllByKey("lockupViewModel")) {
                    val pl = renderer.objOrNull()?.let { parseWwwLockupAsRemotePlaylist(it) } ?: continue
                    if (seenIds.add(pl.id)) {
                        results += pl
                    }
                }

                val next = extractNextContinuation(root)
                continuation = if (next != null && seenTokens.add(next.token)) next else null
                page++
            } while (continuation != null && page < 5000)
        }

        collectFromBrowseId("FEmusic_liked_playlists", useWwwWeb = false)
        runCatching { collectFromBrowseId("FEplaylist_aggregation", useWwwWeb = true) }
        runCatching { collectFromBrowseId("FEmusic_library_landing", useWwwWeb = false) }

        return results
    }

    suspend fun fetchPlaylistTracks(
        session: AuthSession,
        playlistId: String,
    ): Pair<String, List<RemoteTrack>> = fetchPlaylistTracksOptionalAuth(session, playlistId)

    suspend fun fetchPlaylistTracksOptionalAuth(
        session: AuthSession?,
        playlistId: String,
    ): Pair<String, List<RemoteTrack>> {
        val cleanId = playlistId.trim()
        val browseId = if (cleanId.startsWith("VL") || cleanId == "LM") cleanId else "VL$cleanId"
        val tracks = mutableListOf<RemoteTrack>()
        val seenTrackKeys = mutableSetOf<String>()
        val seenTokens = mutableSetOf<String>()
        var playlistTitle = cleanId.removePrefix("VL")
        var continuation: ContinuationRef? = null
        var page = 0

        do {
            val body = if (continuation == null) {
                buildJsonObject { put("browseId", browseId) }
            } else {
                buildJsonObject {}
            }
            val root = postBrowseWithRetry(session, body, continuation)

            if (page == 0) {
                val headerTitle = root.findAllByKey("musicResponsiveHeaderRenderer")
                    .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.extractRunsText()
                    ?: root.findAllByKey("musicDetailHeaderRenderer")
                        .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.extractRunsText()
                    ?: root.findAllByKey("musicImmersiveHeaderRenderer")
                        .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.extractRunsText()
                if (!headerTitle.isNullOrBlank()) {
                    playlistTitle = headerTitle
                }
            }

            val scopeNodes = extractPlaylistPageScopeNodes(root, page)

            for (scopeNode in scopeNodes) {
                for (renderer in scopeNode.findAllByKey("musicResponsiveListItemRenderer")) {
                    val obj = renderer.objOrNull() ?: continue
                    val track = parseListItemTrack(obj) ?: continue
                    val dedupKey = track.setVideoId?.let { "set:$it" } ?: "vid:${track.videoId}:${tracks.size}"
                    if (seenTrackKeys.add(dedupKey)) {
                        tracks += track
                    }
                }
            }

            val next = scopeNodes.firstNotNullOfOrNull { extractNextContinuation(it) }
                ?: extractContinuationCommandOnly(root)
                ?: if (page > 0) extractNextContinuation(root) else null
            continuation = if (next != null && seenTokens.add(next.token)) next else null
            page++
        } while (continuation != null && page < 5000)

        if (tracks.isEmpty()) {
            runCatching {
                val wwwTokens = mutableSetOf<String>()
                var wwwCont: ContinuationRef? = null
                var wwwPage = 0
                do {
                    val body = if (wwwCont == null) {
                        buildJsonObject { put("browseId", browseId) }
                    } else {
                        buildJsonObject {}
                    }
                    val root = postBrowseWithRetry(
                        session = session,
                        body = body,
                        continuation = wwwCont,
                        context = InnerTubeJson.buildWebContext(),
                        baseApi = WWW_BASE_API,
                    )
                    if (wwwPage == 0) {
                        val headerTitle = root.findAllByKey("playlistHeaderRenderer")
                            .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.let { t ->
                                t["simpleText"].strOrNull() ?: t.extractRunsText()
                            }
                        if (!headerTitle.isNullOrBlank()) {
                            playlistTitle = headerTitle
                        }
                    }
                    for (renderer in root.findAllByKey("playlistVideoRenderer")) {
                        val obj = renderer.objOrNull() ?: continue
                        val track = parseWwwPlaylistVideoRenderer(obj) ?: continue
                        val dedupKey = track.setVideoId?.let { "set:$it" } ?: "vid:${track.videoId}:${tracks.size}"
                        if (seenTrackKeys.add(dedupKey)) {
                            tracks += track
                        }
                    }
                    val next = extractNextContinuation(root)
                    wwwCont = if (next != null && wwwTokens.add(next.token)) next else null
                    wwwPage++
                } while (wwwCont != null && wwwPage < 5000)
            }
        }

        return playlistTitle to tracks
    }

    suspend fun fetchPlaylistForImport(
        session: AuthSession?,
        urlOrId: String,
    ): Pair<String, List<RemoteTrack>> {
        val playlistId = extractPlaylistIdFromUrl(urlOrId)
            ?: throw InnerTubeException("Không nhận diện được playlistId từ đường dẫn đã nhập.")
        return fetchPlaylistTracksOptionalAuth(session, playlistId)
    }

    suspend fun searchSongs(
        session: AuthSession,
        query: String,
        filter: SearchFilter = SearchFilter.SONGS,
    ): List<RemoteTrack> = searchCatalog(session, query, filter).tracks

    suspend fun createPlaylist(
        session: AuthSession,
        title: String,
        description: String = "",
        privacy: PlaylistPrivacy = PlaylistPrivacy.PRIVATE,
        videoIds: List<String> = emptyList(),
    ): String {
        val initialBatch = videoIds.take(50)
        val remainingBatch = videoIds.drop(50)
        val body = buildJsonObject {
            put("title", title)
            put("description", description)
            put("privacyStatus", privacy.apiValue)
            if (initialBatch.isNotEmpty()) {
                putJsonArray("videoIds") {
                    initialBatch.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                }
            }
        }
        val root = postEndpoint(session, "playlist/create", body)
        val playlistId = root["playlistId"].strOrNull()
            ?: throw InnerTubeException("Không nhận được playlistId khi tạo playlist mới.")
        if (remainingBatch.isNotEmpty()) {
            addTracksToPlaylist(session, playlistId, remainingBatch)
        }
        return playlistId
    }

    suspend fun addTracksToPlaylist(
        session: AuthSession,
        targetPlaylistId: String,
        videoIds: List<String>,
        batchSize: Int = 50,
    ) {
        if (videoIds.isEmpty()) return
        val cleanPid = targetPlaylistId.removePrefix("VL")
        for (chunk in videoIds.chunked(batchSize)) {
            val body = buildJsonObject {
                put("playlistId", cleanPid)
                put("actions", buildJsonArray {
                    for (vid in chunk) {
                        addJsonObject {
                            put("action", "ACTION_ADD_VIDEO")
                            put("addedVideoId", vid)
                        }
                    }
                })
            }
            postEndpoint(session, "browse/edit_playlist", body)
        }
    }

    suspend fun removeTracksFromPlaylist(
        session: AuthSession,
        playlistId: String,
        items: List<RemoveTrackItem>,
        batchSize: Int = 50,
    ): Int {
        if (items.isEmpty()) return 0
        val cleanPid = playlistId.removePrefix("VL")
        for (chunk in items.chunked(batchSize)) {
            val body = buildJsonObject {
                put("playlistId", cleanPid)
                put("actions", buildJsonArray {
                    for (item in chunk) {
                        addJsonObject {
                            put("action", "ACTION_REMOVE_VIDEO")
                            put("setVideoId", item.setVideoId)
                            put("removedVideoId", item.videoId)
                        }
                    }
                })
            }
            postEndpoint(session, "browse/edit_playlist", body)
        }
        return items.size
    }

    suspend fun deletePlaylist(
        session: AuthSession,
        playlistId: String,
    ) {
        val cleanPid = playlistId.removePrefix("VL")
        val body = buildJsonObject {
            put("playlistId", cleanPid)
        }
        postEndpoint(session, "playlist/delete", body)
    }

    suspend fun reorderPlaylistBatch(
        session: AuthSession,
        playlistId: String,
        moves: List<PlaylistMoveOp>,
        batchSize: Int = 50,
    ): Int {
        if (moves.isEmpty()) return 0
        val cleanPid = playlistId.removePrefix("VL")

        for (chunk in moves.chunked(batchSize)) {
            val body = buildJsonObject {
                put("playlistId", cleanPid)
                put("actions", buildJsonArray {
                    for (op in chunk) {
                        addJsonObject {
                            put("action", "ACTION_MOVE_VIDEO_BEFORE")
                            when (op) {
                                is PlaylistMoveOp.MoveBefore -> {
                                    put("setVideoId", op.setVideoId)
                                    put("movedSetVideoIdSuccessor", op.successorSetVideoId)
                                }
                                is PlaylistMoveOp.MoveToEnd -> {
                                    put("setVideoId", op.setVideoId)
                                }
                            }
                        }
                    }
                })
            }
            postEndpoint(session, "browse/edit_playlist", body)
        }
        return moves.size
    }

    private data class PlayerAttempt(
        val baseApi: String,
        val context: JsonObject,
        val userAgent: String,
        val session: AuthSession?,
        val visitorData: String?,
        val attachOriginHeader: Boolean,
        val signatureTimestamp: Int? = null,
    )

    private suspend fun isStreamPlayable(
        url: String,
        userAgent: String,
        session: AuthSession?,
    ): Boolean {
        return runCatching {
            val openOk = httpClient.prepareGet(url) {
                header(HttpHeaders.UserAgent, userAgent)
                header(HttpHeaders.Range, "bytes=0-")
                session?.let { s ->
                    header(HttpHeaders.Cookie, s.toCookieHeader())
                    header(HttpHeaders.Origin, AuthSession.YTM_ORIGIN)
                }
            }.execute { resp ->
                resp.status.value in 200..299 || resp.status.value == 416
            }
            openOk
        }.getOrDefault(false)
    }

    private data class AttemptOutcome(
        val info: PlaybackInfo?,
        val sawBotOr403: Boolean,
        val attempt: PlayerAttempt,
    )

    private suspend fun executePlayerAttempt(
        attempt: PlayerAttempt,
        videoId: String,
        preferMp4Audio: Boolean,
        videoMode: Boolean,
    ): AttemptOutcome {
        val reqBody = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            attempt.signatureTimestamp?.let { s ->
                put("playbackContext", buildJsonObject {
                    put("contentPlaybackContext", buildJsonObject {
                        put("signatureTimestamp", s)
                        put("html5Preference", "HTML5_PREF_WANTS")
                    })
                })
            }
        }
        var sawBotOr403 = false
        val root = try {
            postEndpointOptionalAuth(
                session = attempt.session,
                endpoint = "player",
                body = reqBody,
                context = attempt.context,
                userAgent = attempt.userAgent,
                baseApi = attempt.baseApi,
                visitorData = attempt.visitorData,
                attachOriginHeader = attempt.attachOriginHeader,
            )
        } catch (t: Throwable) {
            val msg = t.message.orEmpty()
            if (msg.contains("403") || msg.contains("BOT", ignoreCase = true) || msg.contains("Sign in", ignoreCase = true)) {
                sawBotOr403 = true
            }
            return AttemptOutcome(info = null, sawBotOr403 = sawBotOr403, attempt = attempt)
        }

        val playabilityStatus = root["playabilityStatus"].objOrNull()?.get("status").strOrNull()
        if (!playabilityStatus.isNullOrBlank() && playabilityStatus != "OK") {
            if (playabilityStatus == "LOGIN_REQUIRED" || playabilityStatus == "ERROR") {
                sawBotOr403 = true
            }
            return AttemptOutcome(info = null, sawBotOr403 = sawBotOr403, attempt = attempt)
        }

        val details = root["videoDetails"].objOrNull()
        val title = details?.get("title").strOrNull() ?: videoId
        val author = details?.get("author").strOrNull() ?: "Unknown Artist"
        val lengthSec = details?.get("lengthSeconds").strOrNull()?.toIntOrNull() ?: 0
        val shortDesc = details?.get("shortDescription").strOrNull()
        val descChapters = shortDesc?.let(::parseChaptersFromDescription).orEmpty()
        val thumb = details?.get("thumbnail").objOrNull()
            ?.findAllByKey("url")?.lastOrNull().strOrNull()
            ?.let { if (it.startsWith("//")) "https:$it" else it }

        val streamingData = root["streamingData"].objOrNull()
        val adaptive = streamingData?.get("adaptiveFormats").arrOrNull()
            ?.mapNotNull { it.objOrNull() }
            .orEmpty()
        val muxedFormats = streamingData?.get("formats").arrOrNull()
            ?.mapNotNull { it.objOrNull() }
            .orEmpty()

        val candidates: List<JsonObject> = if (videoMode) {
            listOfNotNull(selectMuxedVideoFormat(muxedFormats))
        } else {
            selectAudioStreamCandidates(adaptive, muxedFormats, preferMp4Audio)
        }

        for (chosen in candidates) {
            val directUrl = chosen["url"].strOrNull()
            val cipher = chosen["signatureCipher"].strOrNull() ?: chosen["cipher"].strOrNull()
            val resolvedUrl = StreamCipherResolver.resolveStreamUrl(httpClient, directUrl, cipher)
                ?: continue
            if (!isStreamPlayable(resolvedUrl, attempt.userAgent, attempt.session)) {
                sawBotOr403 = true
                continue
            }
            val startPositionMs = extractPlaybackStartMs(root)
            val trackingUrls = extractPlaybackTrackingUrls(root)
            val expiresAtMs = StreamCipherResolver.extractExpiresAtMs(resolvedUrl, currentUnixMillis())
            return AttemptOutcome(
                info = PlaybackInfo(
                    videoId = videoId,
                    title = title,
                    artistName = author,
                    streamUrl = resolvedUrl,
                    mimeType = chosen["mimeType"].strOrNull(),
                    bitrate = chosen["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                    durationSeconds = lengthSec,
                    thumbnailUrl = thumb,
                    isVideoStream = videoMode,
                    shortDescription = shortDesc,
                    chapters = descChapters,
                    streamUserAgent = attempt.userAgent,
                    requiresAuthHeaders = attempt.session != null,
                    resumePositionMs = startPositionMs,
                    playbackTrackingUrl = trackingUrls.playbackUrl,
                    watchtimeTrackingUrl = trackingUrls.watchtimeUrl,
                    expiresAtMs = expiresAtMs,
                ),
                sawBotOr403 = sawBotOr403,
                attempt = attempt,
            )
        }

        return AttemptOutcome(
            info = PlaybackInfo(
                videoId = videoId,
                title = title,
                artistName = author,
                streamUrl = null,
                durationSeconds = lengthSec,
                thumbnailUrl = thumb,
                shortDescription = shortDesc,
                chapters = descChapters,
            ),
            sawBotOr403 = sawBotOr403,
            attempt = attempt,
        )
    }

    private suspend fun raceFastPlayerAttempts(
        attempts: List<PlayerAttempt>,
        videoId: String,
        preferMp4Audio: Boolean,
        videoMode: Boolean,
        perBranchTimeoutMs: Long = CLIENT_RACE_TIMEOUT_MS,
    ): AttemptOutcome? = coroutineScope {
        if (attempts.isEmpty()) return@coroutineScope null
        val outcomes = Channel<AttemptOutcome>(capacity = attempts.size)
        val jobs = attempts.map { attempt ->
            launch {
                val out = withTimeoutOrNull(perBranchTimeoutMs) {
                    executePlayerAttempt(attempt, videoId, preferMp4Audio, videoMode)
                } ?: AttemptOutcome(info = null, sawBotOr403 = false, attempt = attempt)
                outcomes.trySend(out)
            }
        }
        var lastMeta: AttemptOutcome? = null
        var anyBotOr403 = false
        try {
            repeat(attempts.size) {
                val out = outcomes.receive()
                if (out.sawBotOr403) anyBotOr403 = true
                if (out.info != null && !out.info.streamUrl.isNullOrBlank()) {
                    jobs.forEach { it.cancel() }
                    return@coroutineScope out.copy(sawBotOr403 = anyBotOr403)
                }
                if (out.info != null && lastMeta == null) {
                    lastMeta = out
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
            outcomes.close()
        }
        lastMeta?.copy(sawBotOr403 = anyBotOr403)
            ?: AttemptOutcome(info = null, sawBotOr403 = anyBotOr403, attempt = attempts.first())
    }

    suspend fun fetchPlaybackStream(
        session: AuthSession?,
        videoId: String,
        preferMp4Audio: Boolean = false,
        videoMode: Boolean = false,
        raceTimeoutMs: Long = CLIENT_RACE_TIMEOUT_MS,
    ): PlaybackInfo {
        val dedupKey = "$videoId:$videoMode:$preferMp4Audio:${session?.sapisid.orEmpty().take(8)}"
        var existingDeferred: CompletableDeferred<PlaybackInfo>? = null
        var ownedDeferred: CompletableDeferred<PlaybackInfo>? = null
        inFlightStreamMutex.withLock {
            val current = inFlightStreams[dedupKey]
            if (current != null && current.isActive) {
                existingDeferred = current
            } else {
                val created = CompletableDeferred<PlaybackInfo>()
                inFlightStreams[dedupKey] = created
                ownedDeferred = created
            }
        }
        existingDeferred?.let { return it.await() }

        val mine = ownedDeferred!!
        return try {
            val result = fetchPlaybackStreamInternal(session, videoId, preferMp4Audio, videoMode, raceTimeoutMs)
            mine.complete(result)
            result
        } catch (t: Throwable) {
            mine.completeExceptionally(t)
            throw t
        } finally {
            inFlightStreamMutex.withLock {
                if (inFlightStreams[dedupKey] === mine) {
                    inFlightStreams.remove(dedupKey)
                }
            }
        }
    }

    private suspend fun fetchPlaybackStreamInternal(
        session: AuthSession?,
        videoId: String,
        preferMp4Audio: Boolean,
        videoMode: Boolean,
        raceTimeoutMs: Long,
    ): PlaybackInfo {
        var visitorData = StreamCipherResolver.getOrFetchVisitorData(httpClient)
        var sts = StreamCipherResolver.getCachedSignatureTimestamp()
        val hasValidSession = session != null && session.buildAuthorizationHeader() != null

        val fastAttempts = buildList {
            if (videoMode) {
                add(
                    PlayerAttempt(
                        baseApi = WWW_BASE_API,
                        context = InnerTubeJson.buildAndroidContext(visitorData = visitorData),
                        userAgent = ANDROID_USER_AGENT,
                        session = null,
                        visitorData = visitorData,
                        attachOriginHeader = false,
                    ),
                )
                add(
                    PlayerAttempt(
                        baseApi = WWW_BASE_API,
                        context = InnerTubeJson.buildAndroidVrContext(visitorData = visitorData),
                        userAgent = ANDROID_VR_USER_AGENT,
                        session = null,
                        visitorData = visitorData,
                        attachOriginHeader = false,
                    ),
                )
                add(
                    PlayerAttempt(
                        baseApi = WWW_BASE_API,
                        context = InnerTubeJson.buildTvEmbeddedContext(visitorData = visitorData),
                        userAgent = TV_EMBEDDED_USER_AGENT,
                        session = null,
                        visitorData = visitorData,
                        attachOriginHeader = false,
                    ),
                )
            } else {
                // Parallel Client Racing (Fastest-Wins): IOS + ANDROID_VR + ANDROID_MUSIC (authed) + TVHTML5_SIMPLY_EMBEDDED_PLAYER
                add(
                    PlayerAttempt(
                        baseApi = WWW_BASE_API,
                        context = InnerTubeJson.buildIosContext(visitorData = visitorData),
                        userAgent = IOS_USER_AGENT,
                        session = null,
                        visitorData = visitorData,
                        attachOriginHeader = false,
                    ),
                )
                add(
                    PlayerAttempt(
                        baseApi = WWW_BASE_API,
                        context = InnerTubeJson.buildAndroidVrContext(visitorData = visitorData),
                        userAgent = ANDROID_VR_USER_AGENT,
                        session = null,
                        visitorData = visitorData,
                        attachOriginHeader = false,
                    ),
                )
                if (hasValidSession) {
                    add(
                        PlayerAttempt(
                            baseApi = BASE_API,
                            context = InnerTubeJson.buildAndroidMusicContext(visitorData = visitorData),
                            userAgent = ANDROID_MUSIC_USER_AGENT,
                            session = session,
                            visitorData = visitorData,
                            attachOriginHeader = true,
                        ),
                    )
                }
                add(
                    PlayerAttempt(
                        baseApi = WWW_BASE_API,
                        context = InnerTubeJson.buildTvEmbeddedContext(visitorData = visitorData),
                        userAgent = TV_EMBEDDED_USER_AGENT,
                        session = null,
                        visitorData = visitorData,
                        attachOriginHeader = false,
                    ),
                )
            }
        }

        val fastOutcome = raceFastPlayerAttempts(
            attempts = fastAttempts,
            videoId = videoId,
            preferMp4Audio = preferMp4Audio,
            videoMode = videoMode,
            perBranchTimeoutMs = raceTimeoutMs,
        )
        val fastWinner = fastOutcome?.info?.takeIf { !it.streamUrl.isNullOrBlank() }
        if (fastWinner != null) {
            val missingTracking = fastWinner.playbackTrackingUrl.isNullOrBlank() ||
                fastWinner.watchtimeTrackingUrl.isNullOrBlank()
            if ((fastOutcome.attempt.session == null || fastWinner.resumePositionMs <= 0L || missingTracking) &&
                hasValidSession
            ) {
                val (authResumeMs, authTracking) = fetchAuthenticatedPlayerMetadata(session!!, videoId, visitorData)
                return fastWinner.copy(
                    resumePositionMs = if (fastWinner.resumePositionMs <= 0L && authResumeMs > 0L) {
                        authResumeMs
                    } else {
                        fastWinner.resumePositionMs
                    },
                    playbackTrackingUrl = authTracking.playbackUrl ?: fastWinner.playbackTrackingUrl,
                    watchtimeTrackingUrl = authTracking.watchtimeUrl ?: fastWinner.watchtimeTrackingUrl,
                )
            }
            return fastWinner
        }

        // Fallback tier: refresh visitorData/sts if 403/BOT_CHECK occurred, then try ANDROID / WEB_REMIX / WEB
        if (fastOutcome?.sawBotOr403 == true || sts == null) {
            visitorData = StreamCipherResolver.refreshVisitorData(httpClient) ?: visitorData
            sts = StreamCipherResolver.getCachedSignatureTimestamp()
        }

        val fallbackAttempts = buildList {
            add(
                PlayerAttempt(
                    baseApi = WWW_BASE_API,
                    context = InnerTubeJson.buildAndroidContext(visitorData = visitorData),
                    userAgent = ANDROID_USER_AGENT,
                    session = null,
                    visitorData = visitorData,
                    attachOriginHeader = false,
                ),
            )
            if (hasValidSession) {
                add(
                    PlayerAttempt(
                        baseApi = BASE_API,
                        context = InnerTubeJson.buildContext(visitorData = visitorData),
                        userAgent = DEFAULT_USER_AGENT,
                        session = session,
                        visitorData = visitorData,
                        attachOriginHeader = true,
                        signatureTimestamp = sts,
                    ),
                )
            }
            add(
                PlayerAttempt(
                    baseApi = WWW_BASE_API,
                    context = InnerTubeJson.buildWebContext(visitorData = visitorData),
                    userAgent = DEFAULT_USER_AGENT,
                    session = if (hasValidSession) session else null,
                    visitorData = visitorData,
                    attachOriginHeader = hasValidSession,
                    signatureTimestamp = sts,
                ),
            )
        }

        var lastInfo: PlaybackInfo? = fastOutcome?.info
        for (attempt in fallbackAttempts) {
            val out = executePlayerAttempt(attempt, videoId, preferMp4Audio, videoMode)
            val candidate = out.info
            if (candidate != null && !candidate.streamUrl.isNullOrBlank()) {
                return candidate
            }
            if (candidate != null) {
                lastInfo = candidate
            }
        }

        return lastInfo ?: PlaybackInfo(
            videoId = videoId,
            title = videoId,
            artistName = "Unknown Artist",
            streamUrl = null,
            durationSeconds = 0,
        )
    }

    private suspend fun fetchAuthenticatedPlayerMetadata(
        session: AuthSession,
        videoId: String,
        visitorData: String?,
    ): Pair<Long, PlaybackTrackingUrls> {
        val reqBody = buildJsonObject {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        val webRoot = runCatching {
            postEndpointOptionalAuth(
                session = session,
                endpoint = "player",
                body = reqBody,
                context = InnerTubeJson.buildWebContext(visitorData = visitorData),
                userAgent = DEFAULT_USER_AGENT,
                baseApi = WWW_BASE_API,
                visitorData = visitorData,
                attachOriginHeader = true,
            )
        }.getOrNull()
        val webPos = webRoot?.let(::extractPlaybackStartMs) ?: 0L
        val webTracking = webRoot?.let(::extractPlaybackTrackingUrls) ?: PlaybackTrackingUrls()
        if (webPos > 0L && !webTracking.playbackUrl.isNullOrBlank() && !webTracking.watchtimeUrl.isNullOrBlank()) {
            return webPos to webTracking
        }

        val ytmRoot = runCatching {
            postEndpointOptionalAuth(
                session = session,
                endpoint = "player",
                body = reqBody,
                context = InnerTubeJson.buildContext(visitorData = visitorData),
                userAgent = DEFAULT_USER_AGENT,
                baseApi = BASE_API,
                visitorData = visitorData,
                attachOriginHeader = true,
            )
        }.getOrNull()
        val ytmPos = ytmRoot?.let(::extractPlaybackStartMs) ?: 0L
        val ytmTracking = ytmRoot?.let(::extractPlaybackTrackingUrls) ?: PlaybackTrackingUrls()
        return maxOf(webPos, ytmPos) to PlaybackTrackingUrls(
            playbackUrl = webTracking.playbackUrl ?: ytmTracking.playbackUrl,
            watchtimeUrl = webTracking.watchtimeUrl ?: ytmTracking.watchtimeUrl,
        )
    }

    /**
     * Fires an asynchronous YouTube `videostatsPlaybackUrl` ping when authenticated playback starts.
     * Swallows all network failures so playback is never disrupted.
     */
    suspend fun reportPlaybackStart(
        session: AuthSession?,
        playbackUrl: String?,
        cpn: String,
        cmtSeconds: Int = 0,
        userAgent: String = DEFAULT_USER_AGENT,
    ): Boolean {
        if (session == null || playbackUrl.isNullOrBlank() || cpn.isBlank()) return false
        if (session.buildAuthorizationHeader() == null) return false
        val finalUrl = buildTrackingPingUrl(
            rawBaseUrl = playbackUrl,
            cpn = cpn,
            cmtSeconds = cmtSeconds,
            state = "playing",
        ) ?: return false
        return sendTrackingPing(session, finalUrl, userAgent)
    }

    /**
     * Fires an asynchronous YouTube `videostatsWatchtimeUrl` ping covering `[startSeconds, endSeconds]`.
     * Swallows all network failures so playback is never disrupted.
     */
    suspend fun reportWatchtime(
        session: AuthSession?,
        watchtimeUrl: String?,
        cpn: String,
        startSeconds: Int,
        endSeconds: Int,
        state: String = "playing",
        lactMs: Long? = null,
        userAgent: String = DEFAULT_USER_AGENT,
    ): Boolean {
        if (session == null || watchtimeUrl.isNullOrBlank() || cpn.isBlank()) return false
        if (session.buildAuthorizationHeader() == null) return false
        val safeStart = startSeconds.coerceAtLeast(0)
        val safeEnd = maxOf(safeStart, endSeconds)
        val finalUrl = buildTrackingPingUrl(
            rawBaseUrl = watchtimeUrl,
            cpn = cpn,
            cmtSeconds = safeEnd,
            startSeconds = safeStart,
            endSeconds = safeEnd,
            state = state,
            lactMs = lactMs,
        ) ?: return false
        return sendTrackingPing(session, finalUrl, userAgent)
    }

    private suspend fun sendTrackingPing(
        session: AuthSession,
        finalUrl: String,
        userAgent: String,
    ): Boolean {
        val origin = if (finalUrl.contains("music.youtube.com")) AuthSession.YTM_ORIGIN else "https://www.youtube.com"
        val authHeader = session.buildAuthorizationHeader(origin = origin) ?: return false
        return runCatching {
            val response = httpClient.get(finalUrl) {
                header(HttpHeaders.Cookie, session.toCookieHeader())
                header(HttpHeaders.Authorization, authHeader)
                header("X-Goog-AuthUser", session.authUser)
                header(HttpHeaders.Origin, origin)
                header("X-Origin", origin)
                header(HttpHeaders.Referrer, "$origin/")
                header(HttpHeaders.UserAgent, userAgent.ifBlank { DEFAULT_USER_AGENT })
            }
            response.status.value in 200..399
        }.getOrDefault(false)
    }

    private suspend fun postHistoryBrowsePage(
        session: AuthSession,
        browseId: String,
        baseApi: String,
        continuation: ContinuationRef?,
        context: JsonObject,
    ): JsonObject {
        val body = if (continuation == null) {
            buildJsonObject { put("browseId", browseId) }
        } else {
            buildJsonObject {}
        }
        return postEndpointOptionalAuth(
            session = session,
            endpoint = "browse",
            body = body,
            continuation = continuation,
            context = context,
            userAgent = DEFAULT_USER_AGENT,
            baseApi = baseApi,
            attachOriginHeader = true,
        )
    }

    /**
     * Fetches the authenticated user's full watch history via `youtubei/v1/browse`,
     * recursively traversing continuation tokens across both WEB (`FEhistory`)
     * and WEB_REMIX (`FEmusic_history`).
     */
    suspend fun fetchYouTubeWatchHistory(
        session: AuthSession,
        maxPages: Int = 100,
    ): List<YouTubeHistoryItem> = fetchYouTubeWatchHistoryWithFetcher(
        session = session,
        maxPages = maxPages,
        includeWebHistory = true,
        includeMusicHistory = true,
    ) { browseId, baseApi, continuation, context ->
        postHistoryBrowsePage(session, browseId, baseApi, continuation, context)
    }

    /**
     * Fetches only YouTube Web watch history (`FEhistory`) so callers can parallelize with [fetchYouTubeMusicHistory].
     */
    suspend fun fetchYouTubeWebHistoryOnly(
        session: AuthSession,
        maxPages: Int = 100,
    ): List<YouTubeHistoryItem> = fetchYouTubeWatchHistoryWithFetcher(
        session = session,
        maxPages = maxPages,
        includeWebHistory = true,
        includeMusicHistory = false,
    ) { browseId, baseApi, continuation, context ->
        postHistoryBrowsePage(session, browseId, baseApi, continuation, context)
    }

    /**
     * Fetches the user's YouTube Music listening history (`FEmusic_history`).
     */
    suspend fun fetchYouTubeMusicHistory(
        session: AuthSession,
        maxPages: Int = 5,
    ): List<YouTubeHistoryItem> = fetchYouTubeWatchHistoryWithFetcher(
        session = session,
        maxPages = maxPages,
        includeWebHistory = false,
        includeMusicHistory = true,
    ) { browseId, baseApi, continuation, context ->
        postHistoryBrowsePage(session, browseId, baseApi, continuation, context)
    }

    internal suspend fun fetchYouTubeWatchHistoryWithFetcher(
        session: AuthSession,
        maxPages: Int = 100,
        includeWebHistory: Boolean = true,
        includeMusicHistory: Boolean = true,
        pageFetcher: suspend (
            browseId: String,
            baseApi: String,
            continuation: ContinuationRef?,
            context: JsonObject,
        ) -> JsonObject,
    ): List<YouTubeHistoryItem> {
        if (session.buildAuthorizationHeader() == null) {
            throw InnerTubeException("Chưa có SAPISID cookie hợp lệ để đồng bộ Lịch sử YouTube.")
        }
        val merged = linkedMapOf<String, YouTubeHistoryItem>()

        suspend fun collectFromEndpoint(
            browseId: String,
            baseApi: String,
            contextBuilder: () -> JsonObject,
        ): Int {
            val seenTokens = mutableSetOf<String>()
            var continuation: ContinuationRef? = null
            var page = 0
            var collectedCount = 0
            var consecutiveEmptyPages = 0

            do {
                val root = pageFetcher(browseId, baseApi, continuation, contextBuilder())
                val parsedPage = parseYouTubeHistoryPage(root)
                collectedCount += parsedPage.items.size
                if (parsedPage.items.isEmpty()) {
                    consecutiveEmptyPages++
                } else {
                    consecutiveEmptyPages = 0
                }
                for (item in parsedPage.items) {
                    val prev = merged[item.videoId]
                    if (prev == null || item.percentDurationWatched > prev.percentDurationWatched ||
                        (prev.durationMs <= 0L && item.durationMs > 0L)
                    ) {
                        val effectiveDurMs = if (item.durationMs > 0L) item.durationMs else (prev?.durationMs ?: 0L)
                        val effectivePct = maxOf(item.percentDurationWatched, prev?.percentDurationWatched ?: 0)
                        merged[item.videoId] = item.copy(
                            duration = if (item.duration != "--:--" && item.duration.isNotBlank()) item.duration else (prev?.duration ?: item.duration),
                            durationSeconds = if (item.durationSeconds > 0) item.durationSeconds else (prev?.durationSeconds ?: 0),
                            durationMs = effectiveDurMs,
                            percentDurationWatched = effectivePct,
                            watchedPositionMs = maxOf(
                                item.watchedPositionMs,
                                prev?.watchedPositionMs ?: 0L,
                                computeWatchedPositionMs(effectivePct, effectiveDurMs),
                            ),
                        )
                    }
                }
                val nextToken = parsedPage.nextContinuation
                continuation = if (!nextToken.isNullOrBlank() && seenTokens.add(nextToken) && consecutiveEmptyPages < 2) {
                    ContinuationRef(token = nextToken, isCommand = true)
                } else {
                    null
                }
                page++
            } while (continuation != null && page < maxPages)
            return collectedCount
        }

        var primaryError: Throwable? = null
        if (includeWebHistory) {
            runCatching {
                collectFromEndpoint("FEhistory", WWW_BASE_API) { InnerTubeJson.buildWebContext() }
            }.onFailure { primaryError = it }
        }

        if (includeMusicHistory) {
            runCatching {
                collectFromEndpoint("FEmusic_history", BASE_API) { InnerTubeJson.buildContext() }
            }.onFailure { err ->
                if (primaryError == null) primaryError = err
            }
        }

        if (merged.isEmpty() && primaryError != null) {
            throw primaryError!!
        }
        return merged.values.toList()
    }

    suspend fun fetchChapters(
        session: AuthSession?,
        videoId: String,
        fallbackDescription: String? = null,
    ): List<VideoChapter> {
        val nextChapters = runCatching {
            val nextBody = buildJsonObject { put("videoId", videoId) }
            val nextRoot = postEndpointOptionalAuth(session, "next", nextBody)
            parseChaptersFromNextPayload(nextRoot)
        }.getOrDefault(emptyList())

        if (nextChapters.isNotEmpty()) return nextChapters
        if (!fallbackDescription.isNullOrBlank()) {
            return parseChaptersFromDescription(fallbackDescription)
        }
        return emptyList()
    }

    suspend fun fetchAutocompleteSuggestions(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        val raw = httpClient.get("https://suggestqueries.google.com/complete/search") {
            parameter("client", "youtube")
            parameter("ds", "yt")
            parameter("hl", "vi")
            parameter("q", trimmed)
            header(HttpHeaders.UserAgent, DEFAULT_USER_AGENT)
        }.bodyAsText()
        return parseYoutubeSuggestPayload(raw)
    }

    suspend fun searchCatalog(
        session: AuthSession?,
        query: String,
        filter: SearchFilter = SearchFilter.SONGS,
        continuationToken: String? = null,
    ): SearchResponse {
        val trimmed = query.trim()
        if (trimmed.isBlank() && continuationToken.isNullOrBlank()) return SearchResponse()

        if (!continuationToken.isNullOrBlank()) {
            val root = postEndpointOptionalAuth(
                session = session,
                endpoint = "search",
                body = buildJsonObject {},
                continuation = ContinuationRef(token = continuationToken, isCommand = true),
            )
            val tracks = if (filter != SearchFilter.PLAYLIST) {
                root.findAllByKey("musicResponsiveListItemRenderer")
                    .mapNotNull { it.objOrNull()?.let(::parseListItemTrack) }
                    .distinctBy { it.videoId }
            } else {
                emptyList()
            }
            val playlists = if (filter == SearchFilter.ALL || filter == SearchFilter.PLAYLIST) {
                root.findAllByKey("musicResponsiveListItemRenderer")
                    .mapNotNull { el ->
                        val obj = el.objOrNull() ?: return@mapNotNull null
                        val bid = obj.findAllByKey("browseEndpoint").firstOrNull()
                            ?.objOrNull()?.get("browseId").strOrNull().orEmpty()
                        if (filter == SearchFilter.PLAYLIST || bid.startsWith("VL") || bid.startsWith("PL") || bid.startsWith("OLAK")) {
                            parseBrowseItem(obj, "PLAYLIST")
                        } else {
                            null
                        }
                    }
                    .distinctBy { it.browseId.removePrefix("VL") }
            } else {
                emptyList()
            }
            val next = extractNextContinuation(root)?.token
            return SearchResponse(tracks = tracks, browseItems = playlists, nextContinuation = next)
        }

        return when (filter) {
            SearchFilter.ALL -> {
                val root = postEndpointOptionalAuth(
                    session = session,
                    endpoint = "search",
                    body = buildJsonObject { put("query", trimmed) },
                )
                val tracks = rerankSearchTracks(
                    trimmed,
                    root.findAllByKey("musicResponsiveListItemRenderer")
                        .mapNotNull { it.objOrNull()?.let(::parseListItemTrack) }
                        .distinctBy { it.videoId },
                )
                val playlists = rerankBrowseItems(
                    trimmed,
                    root.findAllByKey("musicResponsiveListItemRenderer")
                        .mapNotNull { el ->
                            val obj = el.objOrNull() ?: return@mapNotNull null
                            val bid = obj.findAllByKey("browseEndpoint").firstOrNull()
                                ?.objOrNull()?.get("browseId").strOrNull().orEmpty()
                            if (bid.startsWith("VL") || bid.startsWith("PL") || bid.startsWith("OLAK")) {
                                parseBrowseItem(obj, "PLAYLIST")
                            } else {
                                null
                            }
                        }
                        .distinctBy { it.browseId.removePrefix("VL") },
                )
                SearchResponse(
                    tracks = tracks,
                    browseItems = playlists,
                    nextContinuation = extractNextContinuation(root)?.token,
                )
            }
            SearchFilter.SONGS -> {
                val root = postEndpointOptionalAuth(
                    session = session,
                    endpoint = "search",
                    body = buildJsonObject {
                        put("query", trimmed)
                        put("params", filter.params)
                    },
                )
                val tracks = rerankSearchTracks(
                    trimmed,
                    root.findAllByKey("musicResponsiveListItemRenderer")
                        .mapNotNull { it.objOrNull()?.let(::parseListItemTrack) }
                        .distinctBy { it.videoId },
                )
                SearchResponse(
                    tracks = tracks,
                    nextContinuation = extractNextContinuation(root)?.token,
                )
            }
            SearchFilter.VIDEOS -> {
                var ytmNext: String? = null
                val ytmTracks = runCatching {
                    val root = postEndpointOptionalAuth(
                        session = session,
                        endpoint = "search",
                        body = buildJsonObject {
                            put("query", trimmed)
                            put("params", filter.params)
                        },
                    )
                    ytmNext = extractNextContinuation(root)?.token
                    root.findAllByKey("musicResponsiveListItemRenderer")
                        .mapNotNull { it.objOrNull()?.let(::parseListItemTrack) }
                }.getOrDefault(emptyList())

                val wwwTracks = runCatching {
                    val root = postEndpointOptionalAuth(
                        session = null,
                        endpoint = "search",
                        body = buildJsonObject {
                            put("query", trimmed)
                            put("params", "EgIQAQ==")
                        },
                        context = InnerTubeJson.buildWebContext(),
                        userAgent = DEFAULT_USER_AGENT,
                        baseApi = WWW_BASE_API,
                    )
                    root.findAllByKey("videoRenderer")
                        .mapNotNull { it.objOrNull()?.let(::parseWwwVideoRenderer) }
                }.getOrDefault(emptyList())

                val merged = rerankSearchTracks(trimmed, (wwwTracks + ytmTracks).distinctBy { it.videoId })
                SearchResponse(tracks = merged, nextContinuation = ytmNext)
            }
            SearchFilter.PLAYLIST -> {
                var ytmNext: String? = null
                val ytmPlaylists = runCatching {
                    val root = postEndpointOptionalAuth(
                        session = session,
                        endpoint = "search",
                        body = buildJsonObject {
                            put("query", trimmed)
                            put("params", filter.params)
                        },
                    )
                    ytmNext = extractNextContinuation(root)?.token
                    root.findAllByKey("musicResponsiveListItemRenderer")
                        .mapNotNull { it.objOrNull()?.let { obj -> parseBrowseItem(obj, "PLAYLIST") } }
                }.getOrDefault(emptyList())

                val wwwPlaylists = runCatching {
                    val root = postEndpointOptionalAuth(
                        session = null,
                        endpoint = "search",
                        body = buildJsonObject {
                            put("query", trimmed)
                            put("params", "EgIQAw==")
                        },
                        context = InnerTubeJson.buildWebContext(),
                        userAgent = DEFAULT_USER_AGENT,
                        baseApi = WWW_BASE_API,
                    )
                    val lockups = root.findAllByKey("lockupViewModel")
                        .mapNotNull { it.objOrNull()?.let(::parseWwwLockupPlaylist) }
                    val legacy = root.findAllByKey("playlistRenderer")
                        .mapNotNull { it.objOrNull()?.let(::parseWwwPlaylistRenderer) }
                    lockups + legacy
                }.getOrDefault(emptyList())

                val merged = rerankBrowseItems(
                    trimmed,
                    (ytmPlaylists + wwwPlaylists).distinctBy { it.browseId.removePrefix("VL") },
                )
                SearchResponse(browseItems = merged, nextContinuation = ytmNext)
            }
        }
    }

    suspend fun fetchBrowseTracks(
        session: AuthSession?,
        browseId: String,
    ): Pair<String, List<RemoteTrack>> {
        val tracks = mutableListOf<RemoteTrack>()
        val seenIds = mutableSetOf<String>()
        val seenTokens = mutableSetOf<String>()
        var headerTitle = browseId
        var continuation: ContinuationRef? = null
        var page = 0

        do {
            val body = if (continuation == null) {
                buildJsonObject { put("browseId", browseId) }
            } else {
                buildJsonObject {}
            }
            val root = postBrowseWithRetry(session, body, continuation)
            if (page == 0) {
                headerTitle = root.findAllByKey("musicResponsiveHeaderRenderer")
                    .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.extractRunsText()
                    ?: root.findAllByKey("musicDetailHeaderRenderer")
                        .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.extractRunsText()
                    ?: root.findAllByKey("musicImmersiveHeaderRenderer")
                        .firstOrNull()?.objOrNull()?.get("title").objOrNull()?.extractRunsText()
                    ?: browseId
            }
            val scopeNodes: List<JsonObject> = if (page == 0) {
                val primary = root.findAllByKey("musicPlaylistShelfRenderer").mapNotNull { it.objOrNull() }
                    .ifEmpty { root.findAllByKey("musicShelfRenderer").mapNotNull { it.objOrNull() } }
                primary.ifEmpty { listOf(root) }
            } else {
                val contNodes = buildList {
                    addAll(root.findAllByKey("musicPlaylistShelfContinuation").mapNotNull { it.objOrNull() })
                    addAll(root.findAllByKey("musicShelfContinuation").mapNotNull { it.objOrNull() })
                    addAll(root.findAllByKey("appendContinuationItemsAction").mapNotNull { it.objOrNull() })
                    addAll(root.findAllByKey("reloadContinuationItemsCommand").mapNotNull { it.objOrNull() })
                }
                contNodes.ifEmpty { listOf(root) }
            }
            for (scopeNode in scopeNodes) {
                for (renderer in scopeNode.findAllByKey("musicResponsiveListItemRenderer")) {
                    val track = renderer.objOrNull()?.let(::parseListItemTrack) ?: continue
                    if (seenIds.add(track.videoId)) {
                        tracks += track
                    }
                }
            }
            val next = scopeNodes.firstNotNullOfOrNull { extractNextContinuation(it) }
                ?: extractContinuationCommandOnly(root)
                ?: if (page > 0) extractNextContinuation(root) else null
            continuation = if (next != null && seenTokens.add(next.token)) next else null
            page++
        } while (continuation != null && page < 5000)

        return headerTitle to tracks
    }

    suspend fun fetchHomeRecommendations(session: AuthSession?): List<RemoteTrack> {
        return fetchHomeFeedPage(session = session).tracks.take(20)
    }

    suspend fun fetchHomeFeedPage(
        session: AuthSession?,
        continuationToken: String? = null,
        preferBrowseId: String = "FEwhat_to_watch",
    ): HomeFeedPage {
        val cont = continuationToken?.trim()?.takeIf { it.isNotEmpty() }
        if (cont != null) {
            val useWww = preferBrowseId == "FEwhat_to_watch"
            val root = postEndpointOptionalAuth(
                session = session,
                endpoint = "browse",
                body = buildJsonObject { put("continuation", cont) },
                continuation = ContinuationRef(cont, isCommand = true),
                context = if (useWww) InnerTubeJson.buildWebContext() else InnerTubeJson.buildContext(),
                baseApi = if (useWww) WWW_BASE_API else BASE_API,
            )
            return parseHomeFeedPage(root, browseIdUsed = preferBrowseId)
        }

        val tryOrder = if (preferBrowseId == "FEmusic_home") {
            listOf("FEmusic_home" to false, "FEwhat_to_watch" to true)
        } else {
            listOf("FEwhat_to_watch" to true, "FEmusic_home" to false)
        }
        var lastError: Throwable? = null
        for ((browseId, useWww) in tryOrder) {
            try {
                val root = postEndpointOptionalAuth(
                    session = session,
                    endpoint = "browse",
                    body = buildJsonObject { put("browseId", browseId) },
                    context = if (useWww) InnerTubeJson.buildWebContext() else InnerTubeJson.buildContext(),
                    baseApi = if (useWww) WWW_BASE_API else BASE_API,
                )
                val parsed = parseHomeFeedPage(root, browseIdUsed = browseId)
                if (parsed.tracks.isNotEmpty()) {
                    return parsed
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
            }
        }
        if (lastError != null) throw lastError
        return HomeFeedPage(browseIdUsed = preferBrowseId)
    }

    suspend fun fetchUpNextTracks(
        session: AuthSession?,
        videoId: String,
        playlistId: String? = null,
        limit: Int = 20,
    ): List<RemoteTrack> {
        val cleanId = videoId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val resolvedPlaylistId = playlistId?.trim()?.takeIf { it.isNotEmpty() } ?: "RDAMVM$cleanId"
        val body = buildJsonObject {
            put("videoId", cleanId)
            put("playlistId", resolvedPlaylistId)
            put("isAudioOnly", false)
        }
        val ytmRoot = try {
            postEndpointOptionalAuth(
                session = session,
                endpoint = "next",
                body = body,
                context = InnerTubeJson.buildContext(),
                baseApi = BASE_API,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val ytmTracks = ytmRoot?.let { parseUpNextTracksFromRoot(it, cleanId, limit) }.orEmpty()
        if (ytmTracks.isNotEmpty()) return ytmTracks

        val wwwRoot = postEndpointOptionalAuth(
            session = session,
            endpoint = "next",
            body = buildJsonObject { put("videoId", cleanId) },
            context = InnerTubeJson.buildWebContext(),
            baseApi = WWW_BASE_API,
        )
        return parseUpNextTracksFromRoot(wwwRoot, cleanId, limit)
    }

    suspend fun fetchLyrics(session: AuthSession?, videoId: String): LyricsResult {
        val nextBody = buildJsonObject { put("videoId", videoId) }
        val nextRoot = postEndpointOptionalAuth(session, "next", nextBody)
        val lyricsBrowseId = nextRoot.findAllByKey("tabRenderer")
            .mapNotNull { it.objOrNull() }
            .firstOrNull { tab ->
                val title = tab["title"].strOrNull().orEmpty()
                val bid = tab["endpoint"].objOrNull()?.get("browseEndpoint").objOrNull()?.get("browseId").strOrNull().orEmpty()
                title.equals("Lyrics", ignoreCase = true) || bid.startsWith("MPLYt")
            }
            ?.get("endpoint").objOrNull()
            ?.get("browseEndpoint").objOrNull()
            ?.get("browseId").strOrNull()
            ?: return LyricsResult(lyrics = null)

        val browseRoot = postEndpointOptionalAuth(
            session = session,
            endpoint = "browse",
            body = buildJsonObject { put("browseId", lyricsBrowseId) },
        )
        val shelf = browseRoot.findAllByKey("musicDescriptionShelfRenderer")
            .firstOrNull()?.objOrNull()
        val descriptionText = shelf?.get("description").objOrNull()?.extractRunsText()
        val footerText = shelf?.get("footer").objOrNull()?.extractRunsText()
        if (!descriptionText.isNullOrBlank()) {
            return LyricsResult(lyrics = descriptionText, source = footerText)
        }

        val timedLines = browseRoot.findAllByKey("timedLyricsData")
            .flatMap { it.arrOrNull().orEmpty() }
            .mapNotNull { it.objOrNull()?.get("lyricLine").strOrNull() }
            .joinToString("\n")
            .ifBlank { null }

        return LyricsResult(lyrics = timedLines, source = footerText)
    }

    suspend fun setLikeStatus(
        session: AuthSession,
        videoId: String,
        liked: Boolean,
    ) {
        val endpoint = if (liked) "like/like" else "like/removelike"
        val body = buildJsonObject {
            put("target", buildJsonObject {
                put("videoId", videoId)
            })
        }
        postEndpoint(session, endpoint, body)
    }

    private fun parseBrowseItem(obj: JsonObject, kindOverride: String): RemoteBrowseItem? {
        val navBrowseId = obj["navigationEndpoint"].objOrNull()
            ?.get("browseEndpoint").objOrNull()
            ?.get("browseId").strOrNull()
        val allBrowseIds = obj.findAllByKey("browseEndpoint")
            .mapNotNull { it.objOrNull()?.get("browseId").strOrNull() }
        val rawBrowseId = if (kindOverride == "PLAYLIST") {
            navBrowseId?.takeIf { it.startsWith("VL") || it.startsWith("PL") || it.startsWith("OLAK") }
                ?: allBrowseIds.firstOrNull { it.startsWith("VL") || it.startsWith("PL") || it.startsWith("OLAK") }
                ?: return null
        } else {
            navBrowseId ?: allBrowseIds.firstOrNull() ?: return null
        }
        val browseId = if (rawBrowseId.startsWith("PL")) "VL$rawBrowseId" else rawBrowseId
        val flexCols = obj["flexColumns"].arrOrNull().orEmpty()
        val title = flexCols.getOrNull(0)?.objOrNull()
            ?.get("musicResponsiveListItemFlexColumnRenderer").objOrNull()
            ?.get("text").objOrNull()?.extractRunsText() ?: return null
        val subtitle = flexCols.getOrNull(1)?.objOrNull()
            ?.get("musicResponsiveListItemFlexColumnRenderer").objOrNull()
            ?.get("text").objOrNull()?.extractRunsText().orEmpty()
        val thumb = obj["thumbnail"].objOrNull()
            ?.findAllByKey("url")?.lastOrNull().strOrNull()
            ?.let { if (it.startsWith("//")) "https:$it" else it }
        return RemoteBrowseItem(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumb,
            kind = kindOverride,
        )
    }

    internal companion object {
        const val BASE_API = "https://music.youtube.com/youtubei/v1"
        const val WWW_BASE_API = "https://www.youtube.com/youtubei/v1"
        private const val CPN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun generateCpn(random: kotlin.random.Random = kotlin.random.Random.Default): String =
            CharArray(16) { CPN_ALPHABET[random.nextInt(CPN_ALPHABET.length)] }.concatToString()

        internal fun extractPlaybackTrackingUrls(root: JsonObject): PlaybackTrackingUrls {
            val tracking = root["playbackTracking"].objOrNull() ?: return PlaybackTrackingUrls()
            val playbackUrl = tracking["videostatsPlaybackUrl"].objOrNull()?.get("baseUrl").strOrNull()
            val watchtimeUrl = tracking["videostatsWatchtimeUrl"].objOrNull()?.get("baseUrl").strOrNull()
            return PlaybackTrackingUrls(playbackUrl = playbackUrl, watchtimeUrl = watchtimeUrl)
        }

        internal fun buildTrackingPingUrl(
            rawBaseUrl: String,
            cpn: String,
            cmtSeconds: Int,
            startSeconds: Int? = null,
            endSeconds: Int? = null,
            state: String = "playing",
            lactMs: Long? = null,
        ): String? {
            val trimmed = rawBaseUrl.trim()
            if (trimmed.isEmpty()) return null
            val normalizedHostUrl = when {
                trimmed.startsWith("https://s.youtube.com/") ->
                    "https://www.youtube.com/" + trimmed.removePrefix("https://s.youtube.com/")
                trimmed.startsWith("http://s.youtube.com/") ->
                    "https://www.youtube.com/" + trimmed.removePrefix("http://s.youtube.com/")
                trimmed.startsWith("//s.youtube.com/") ->
                    "https://www.youtube.com/" + trimmed.removePrefix("//s.youtube.com/")
                trimmed.startsWith("//") -> "https:$trimmed"
                else -> trimmed
            }
            var result = normalizedHostUrl.substringBefore('#')
            result = StreamCipherResolver.appendOrReplaceQueryParam(result, "cpn", cpn)
            result = StreamCipherResolver.appendOrReplaceQueryParam(result, "ver", "2")
            result = StreamCipherResolver.appendOrReplaceQueryParam(result, "cmt", cmtSeconds.coerceAtLeast(0).toString())
            result = StreamCipherResolver.appendOrReplaceQueryParam(result, "state", state)
            if (startSeconds != null) {
                result = StreamCipherResolver.appendOrReplaceQueryParam(
                    result,
                    "st",
                    startSeconds.coerceAtLeast(0).toString(),
                )
            }
            if (endSeconds != null) {
                result = StreamCipherResolver.appendOrReplaceQueryParam(
                    result,
                    "et",
                    maxOf(startSeconds ?: 0, endSeconds).coerceAtLeast(0).toString(),
                )
            }
            if (lactMs != null && lactMs >= 0L) {
                result = StreamCipherResolver.appendOrReplaceQueryParam(result, "lact", lactMs.toString())
            }
            return result
        }

        private fun parseListItemTrack(obj: JsonObject): RemoteTrack? {
            val playlistItemData = obj["playlistItemData"].objOrNull()
            val videoId = playlistItemData?.get("videoId").strOrNull()
                ?: obj.findAllByKey("watchEndpoint").firstOrNull()
                    ?.objOrNull()?.get("videoId").strOrNull()
                ?: return null

            val setVideoId = playlistItemData?.get("playlistSetVideoId").strOrNull()
                ?: obj["menu"].objOrNull()?.findAllByKey("setVideoId")?.firstOrNull().strOrNull()
            val flexCols = obj["flexColumns"].arrOrNull().orEmpty()
            val title = flexCols.getOrNull(0)?.objOrNull()
                ?.get("musicResponsiveListItemFlexColumnRenderer").objOrNull()
                ?.get("text").objOrNull()?.extractRunsText() ?: "Unknown Track"

            val artistRuns = flexCols.getOrNull(1)?.objOrNull()
                ?.get("musicResponsiveListItemFlexColumnRenderer").objOrNull()
                ?.get("text").objOrNull()?.get("runs")?.jsonArray
            val artistNames = artistRuns?.mapNotNull { run ->
                val r = run.objOrNull() ?: return@mapNotNull null
                val text = r["text"].strOrNull()?.trim() ?: return@mapNotNull null
                if (text == "•" || text == "&" || text == ",") return@mapNotNull null
                if (r.containsKey("navigationEndpoint")) text else null
            }.orEmpty()
            val artistName = artistNames.joinToString(", ").ifBlank {
                artistRuns?.firstOrNull()?.objOrNull()?.get("text").strOrNull() ?: "Unknown Artist"
            }

            val fixedCols = obj["fixedColumns"].arrOrNull().orEmpty()
            val duration = fixedCols.getOrNull(0)?.objOrNull()
                ?.get("musicResponsiveListItemFixedColumnRenderer").objOrNull()
                ?.get("text").objOrNull()?.extractRunsText()
                ?: flexCols.getOrNull(1)?.objOrNull()
                    ?.findAllByKey("text")
                    ?.mapNotNull { it.strOrNull() }
                    ?.lastOrNull { it.contains(":") }
                ?: "--:--"

            val rawThumb = obj["thumbnail"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
            val thumb = rawThumb?.let { if (it.startsWith("//")) "https:$it" else it }

            return RemoteTrack(
                videoId = videoId,
                setVideoId = setVideoId,
                title = title,
                artistName = artistName,
                duration = duration,
                durationSeconds = InnerTubeJson.parseDurationSeconds(duration),
                thumbnailUrl = thumb,
            )
        }
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val ANDROID_MUSIC_USER_AGENT =
            "com.google.android.apps.youtube.music/8.05.51 (Linux; U; Android 14) gzip"
        const val ANDROID_USER_AGENT =
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"
        const val IOS_USER_AGENT =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        const val ANDROID_VR_USER_AGENT =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        const val TV_EMBEDDED_USER_AGENT =
            "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
        const val CLIENT_RACE_TIMEOUT_MS = 2_500L

        /**
         * Expanded audio-first format selector: prioritizes audio/mp4 (itag 140, 139) and
         * audio/webm (itag 251, 250, 249), falling back to highest-bitrate adaptive audio
         * and finally muxed (itag 18 / 22) if adaptive audio is unavailable.
         */
        internal fun selectAudioStreamCandidates(
            adaptive: List<JsonObject>,
            muxedFormats: List<JsonObject>,
            preferMp4Audio: Boolean,
        ): List<JsonObject> {
            val audioOnly = adaptive.filter {
                val mime = it["mimeType"].strOrNull().orEmpty()
                mime.startsWith("audio/") && !mime.contains("video")
            }
            val ordered = mutableListOf<JsonObject>()
            val preferredItags = if (preferMp4Audio) {
                listOf(140, 139, 251, 250, 249)
            } else {
                listOf(251, 140, 250, 139, 249)
            }
            for (itag in preferredItags) {
                audioOnly.firstOrNull { it["itag"]?.jsonPrimitive?.intOrNull == itag }?.let {
                    if (it !in ordered) ordered += it
                }
            }
            audioOnly
                .sortedByDescending { it["bitrate"]?.jsonPrimitive?.intOrNull ?: 0 }
                .forEach { if (it !in ordered) ordered += it }

            muxedFormats.firstOrNull { it["itag"]?.jsonPrimitive?.intOrNull == 18 }?.let { ordered += it }
            selectMuxedVideoFormat(muxedFormats)?.let { if (it !in ordered) ordered += it }
            return ordered
        }

        private val CHAPTER_LINE_REGEX = Regex("""(?:(\d{1,2}):)?(\d{1,2}):(\d{2})\s*[-–—:]?\s*(.+)""")
        private val SUGGEST_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun extractPlaylistPageScopeNodes(root: JsonObject, page: Int): List<JsonObject> {
            return if (page == 0) {
                root.findAllByKey("musicPlaylistShelfRenderer").mapNotNull { it.objOrNull() }
                    .ifEmpty { root.findAllByKey("musicShelfRenderer").mapNotNull { it.objOrNull() } }
                    .ifEmpty { listOf(root) }
            } else {
                root.findAllByKey("musicPlaylistShelfContinuation").mapNotNull { it.objOrNull() }
                    .ifEmpty { root.findAllByKey("musicShelfContinuation").mapNotNull { it.objOrNull() } }
                    .ifEmpty { root.findAllByKey("appendContinuationItemsAction").mapNotNull { it.objOrNull() } }
                    .ifEmpty { root.findAllByKey("reloadContinuationItemsCommand").mapNotNull { it.objOrNull() } }
                    .ifEmpty { listOf(root) }
            }
        }

        /**
         * Parses Google/YouTube JSONP suggest payload (`window.google.ac.h(["q", [["sug", 0, ...]]])`).
         */
        internal fun parseYoutubeSuggestPayload(raw: String): List<String> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            val arrayStart = trimmed.indexOf('[')
            val arrayEnd = trimmed.lastIndexOf(']')
            if (arrayStart < 0 || arrayEnd <= arrayStart) return emptyList()
            val jsonSlice = trimmed.substring(arrayStart, arrayEnd + 1)
            val rootArray = runCatching {
                SUGGEST_JSON.parseToJsonElement(jsonSlice).jsonArray
            }.getOrNull() ?: return emptyList()
            val entries = rootArray.getOrNull(1)?.arrOrNull() ?: return emptyList()
            return entries.mapNotNull { item ->
                when (item) {
                    is kotlinx.serialization.json.JsonArray -> item.firstOrNull()?.strOrNull()
                    else -> item.strOrNull()
                }?.trim()?.takeIf { it.isNotEmpty() }
            }.distinct().take(10)
        }

        internal fun normalizeSearchText(text: String): String {
            val lower = text.lowercase().trim()
            val sb = StringBuilder(lower.length)
            var lastSpace = true
            for (ch in lower) {
                val mapped = when (ch) {
                    'à', 'á', 'ạ', 'ả', 'ã', 'â', 'ầ', 'ấ', 'ậ', 'ẩ', 'ẫ', 'ă', 'ằ', 'ắ', 'ặ', 'ẳ', 'ẵ' -> 'a'
                    'è', 'é', 'ẹ', 'ẻ', 'ẽ', 'ê', 'ề', 'ế', 'ệ', 'ể', 'ễ' -> 'e'
                    'ì', 'í', 'ị', 'ỉ', 'ĩ' -> 'i'
                    'ò', 'ó', 'ọ', 'ỏ', 'õ', 'ô', 'ồ', 'ố', 'ộ', 'ổ', 'ỗ', 'ơ', 'ờ', 'ớ', 'ợ', 'ở', 'ỡ' -> 'o'
                    'ù', 'ú', 'ụ', 'ủ', 'ũ', 'ư', 'ừ', 'ứ', 'ự', 'ử', 'ữ' -> 'u'
                    'ỳ', 'ý', 'ỵ', 'ỷ', 'ỹ' -> 'y'
                    'đ' -> 'd'
                    else -> ch
                }
                if (mapped.isLetterOrDigit()) {
                    sb.append(mapped)
                    lastSpace = false
                } else if (!lastSpace) {
                    sb.append(' ')
                    lastSpace = true
                }
            }
            return sb.toString().trim()
        }

        private fun computeRelevanceScore(normalizedQuery: String, queryTokens: List<String>, title: String, secondary: String): Int {
            if (normalizedQuery.isEmpty()) return 0
            val nTitle = normalizeSearchText(title)
            val nSecondary = normalizeSearchText(secondary)
            var score = 0
            when {
                nTitle == normalizedQuery -> score += 1000
                nTitle.startsWith(normalizedQuery) -> score += 600
                nTitle.contains(normalizedQuery) -> score += 350
            }
            when {
                nSecondary == normalizedQuery -> score += 280
                nSecondary.startsWith(normalizedQuery) -> score += 180
                nSecondary.contains(normalizedQuery) -> score += 110
            }
            if (queryTokens.isNotEmpty()) {
                val combined = "$nTitle $nSecondary"
                val matched = queryTokens.count { combined.contains(it) }
                score += (matched * 160) / queryTokens.size
            }
            return score
        }

        internal fun rerankSearchTracks(query: String, tracks: List<RemoteTrack>): List<RemoteTrack> {
            val nQuery = normalizeSearchText(query)
            if (nQuery.isEmpty() || tracks.size <= 1) return tracks
            val tokens = nQuery.split(' ').filter { it.isNotEmpty() }
            return tracks.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<RemoteTrack>> {
                        computeRelevanceScore(nQuery, tokens, it.value.title, it.value.artistName)
                    }.thenBy { it.index },
                )
                .map { it.value }
        }

        internal fun rerankBrowseItems(query: String, items: List<RemoteBrowseItem>): List<RemoteBrowseItem> {
            val nQuery = normalizeSearchText(query)
            if (nQuery.isEmpty() || items.size <= 1) return items
            val tokens = nQuery.split(' ').filter { it.isNotEmpty() }
            return items.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<RemoteBrowseItem>> {
                        computeRelevanceScore(nQuery, tokens, it.value.title, it.value.subtitle)
                    }.thenBy { it.index },
                )
                .map { it.value }
        }

        private fun inferPlaylistEditable(playlistId: String, obj: JsonObject, subtitleObj: JsonObject?): Boolean {
            if (playlistId == "LM" || playlistId.startsWith("RD") || playlistId.startsWith("OLAK")) {
                return false
            }
            val menu = obj["menu"].objOrNull()
            if (menu != null) {
                if (menu.findAllByKey("playlistEditEndpoint").isNotEmpty() ||
                    menu.findAllByKey("deletePlaylistEndpoint").isNotEmpty()
                ) {
                    return true
                }
                val hasEditOrDeleteIcon = menu.findAllByKey("iconType").any { el ->
                    val icon = el.strOrNull().orEmpty()
                    icon == "EDIT" || icon == "DELETE" || icon == "EDIT_PLAYLIST" || icon == "PENCIL"
                }
                if (hasEditOrDeleteIcon) return true
                val hasUnsaveOrLibraryBookmark = menu.findAllByKey("iconType").any { el ->
                    val icon = el.strOrNull().orEmpty()
                    icon == "LIBRARY_SAVED" || icon == "BOOKMARK" || icon == "BOOKMARK_BORDER" || icon == "LIBRARY_REMOVE"
                }
                if (hasUnsaveOrLibraryBookmark) return false
            }
            val hasExternalOwnerBrowse = subtitleObj?.findAllByKey("browseEndpoint")
                ?.any { it.objOrNull()?.get("browseId").strOrNull()?.startsWith("UC") == true } == true
            if (hasExternalOwnerBrowse) return false
            return true
        }

        /**
         * Parses a library playlist card (`musicTwoRowItemRenderer`) from `FEmusic_liked_playlists` or `FEmusic_library_landing`.
         */
        internal fun parseLibraryPlaylistTwoRow(obj: JsonObject): RemotePlaylist? {
            val browseId = obj["navigationEndpoint"].objOrNull()
                ?.get("browseEndpoint").objOrNull()
                ?.get("browseId").strOrNull() ?: return null
            if (!browseId.startsWith("VL") && !browseId.startsWith("PL") && !browseId.startsWith("OLAK") && browseId != "LM") {
                return null
            }
            val playlistId = browseId.removePrefix("VL")
            val title = obj["title"].objOrNull()?.extractRunsText() ?: "Untitled Playlist"
            val subtitleObj = obj["subtitle"].objOrNull()
            val subtitle = subtitleObj?.extractRunsText().orEmpty()
            val countHint = Regex("""(\d+)\s+(?:song|track|video|bài)""", RegexOption.IGNORE_CASE)
                .find(subtitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val thumb = obj["thumbnailRenderer"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            return RemotePlaylist(
                id = playlistId,
                title = title,
                trackCountHint = countHint,
                thumbnailUrl = thumb,
                isEditable = inferPlaylistEditable(playlistId, obj, subtitleObj),
            )
        }

        /**
         * Parses a library playlist row (`musicResponsiveListItemRenderer`) from library endpoints.
         */
        internal fun parseLibraryPlaylistListItem(obj: JsonObject): RemotePlaylist? {
            val navBrowseId = obj["navigationEndpoint"].objOrNull()
                ?.get("browseEndpoint").objOrNull()
                ?.get("browseId").strOrNull()
                ?: obj.findAllByKey("browseEndpoint").firstOrNull()?.objOrNull()?.get("browseId").strOrNull()
                ?: return null
            if (!navBrowseId.startsWith("VL") && !navBrowseId.startsWith("PL") && !navBrowseId.startsWith("OLAK") && navBrowseId != "LM") {
                return null
            }
            val playlistId = navBrowseId.removePrefix("VL")
            val flexCols = obj["flexColumns"].arrOrNull().orEmpty()
            val title = flexCols.getOrNull(0)?.objOrNull()
                ?.get("musicResponsiveListItemFlexColumnRenderer").objOrNull()
                ?.get("text").objOrNull()?.extractRunsText() ?: return null
            val subtitleObj = flexCols.getOrNull(1)?.objOrNull()
                ?.get("musicResponsiveListItemFlexColumnRenderer").objOrNull()
                ?.get("text").objOrNull()
            val subtitle = subtitleObj?.extractRunsText().orEmpty()
            val countHint = Regex("""(\d+)\s+(?:song|track|video|bài)""", RegexOption.IGNORE_CASE)
                .find(subtitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val thumb = obj["thumbnail"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            return RemotePlaylist(
                id = playlistId,
                title = title,
                trackCountHint = countHint,
                thumbnailUrl = thumb,
                isEditable = inferPlaylistEditable(playlistId, obj, subtitleObj),
            )
        }

        /**
         * Strictly detects whether user input is a YouTube/YTM playlist URL (`?list=...`)
         * or an explicit raw playlist ID (`PL...`, `VL...`, `OLAK5uy_...`, `RD...`, `UU...`, `LM`),
         * without confusing normal single-word search keywords like `"lofi"` as playlist IDs.
         */
        fun detectPlaylistIdStrict(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val listParam = Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(trimmed)?.groupValues?.get(1)
            if (!listParam.isNullOrBlank()) {
                return listParam.removePrefix("VL")
            }
            if (!trimmed.contains(" ") && !trimmed.contains("/") && !trimmed.contains("?")) {
                val upper = trimmed.uppercase()
                val isKnownPrefix = upper == "LM" || (
                    trimmed.length >= 10 && (
                        upper.startsWith("PL") ||
                            upper.startsWith("VL") ||
                            upper.startsWith("OLAK5UY_") ||
                            upper.startsWith("RD") ||
                            upper.startsWith("UU") ||
                            upper.startsWith("LL") ||
                            upper.startsWith("FL")
                        )
                    )
                if (isKnownPrefix && trimmed.matches(Regex("[A-Za-z0-9_-]+"))) {
                    return trimmed.removePrefix("VL")
                }
            }
            return null
        }

        /**
         * Parses a regular YouTube `videoRenderer` from `www.youtube.com/youtubei/v1/search`.
         */
        internal fun parseWwwVideoRenderer(obj: JsonObject): RemoteTrack? {
            val videoId = obj["videoId"].strOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val title = obj["title"].objOrNull()?.let { t ->
                t["simpleText"].strOrNull() ?: t.extractRunsText()
            } ?: return null
            val channel = obj["ownerText"].objOrNull()?.extractRunsText()
                ?: obj["shortBylineText"].objOrNull()?.extractRunsText()
                ?: obj["longBylineText"].objOrNull()?.extractRunsText()
                ?: "YouTube"
            val duration = obj["lengthText"].objOrNull()?.let { l ->
                l["simpleText"].strOrNull() ?: l.extractRunsText()
            } ?: "LIVE"
            val thumb = obj["thumbnail"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            return RemoteTrack(
                videoId = videoId,
                setVideoId = null,
                title = title,
                artistName = channel,
                duration = duration,
                durationSeconds = InnerTubeJson.parseDurationSeconds(duration),
                thumbnailUrl = thumb,
            )
        }

        /**
         * Parses modern YouTube `lockupViewModel` playlist cards (`LOCKUP_CONTENT_TYPE_PLAYLIST`).
         */
        internal fun parseWwwLockupPlaylist(obj: JsonObject): RemoteBrowseItem? {
            val contentType = obj["contentType"].strOrNull().orEmpty()
            if (contentType.isNotBlank() && !contentType.contains("PLAYLIST", ignoreCase = true)) {
                return null
            }
            val contentId = obj["contentId"].strOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val browseId = if (contentId.startsWith("VL")) contentId else "VL$contentId"
            val lockupMeta = obj["metadata"].objOrNull()?.get("lockupMetadataViewModel")?.objOrNull() ?: return null
            val title = lockupMeta["title"].objOrNull()?.get("content").strOrNull() ?: return null
            val rows = lockupMeta["metadata"].objOrNull()
                ?.get("contentMetadataViewModel").objOrNull()
                ?.get("metadataRows").arrOrNull()
                .orEmpty()
            val subtitleParts = rows.flatMap { row ->
                row.objOrNull()?.get("metadataParts").arrOrNull().orEmpty()
                    .mapNotNull { it.objOrNull()?.get("text").objOrNull()?.get("content").strOrNull() }
            }
            val subtitle = subtitleParts.joinToString(" · ").ifBlank { "YouTube Playlist" }
            val thumb = obj["contentImage"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            return RemoteBrowseItem(
                browseId = browseId,
                title = title,
                subtitle = subtitle,
                thumbnailUrl = thumb,
                kind = "PLAYLIST",
            )
        }

        /**
         * Parses a YouTube Web `gridPlaylistRenderer` from `FEplaylist_aggregation`.
         */
        internal fun parseWwwGridPlaylistRenderer(obj: JsonObject): RemotePlaylist? {
            val pid = obj["playlistId"].strOrNull()?.takeIf { it.isNotBlank() }?.removePrefix("VL") ?: return null
            val title = obj["title"].objOrNull()?.let { t ->
                t["simpleText"].strOrNull() ?: t.extractRunsText()
            } ?: return null
            val countText = obj["videoCountText"].objOrNull()?.let { v ->
                v["simpleText"].strOrNull() ?: v.extractRunsText()
            } ?: obj["videoCountShortText"].objOrNull()?.let { v ->
                v["simpleText"].strOrNull() ?: v.extractRunsText()
            } ?: ""
            val countHint = Regex("""(\d+)""").find(countText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val thumb = obj["thumbnail"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            val ownerObj = obj["shortBylineText"].objOrNull() ?: obj["longBylineText"].objOrNull()
            return RemotePlaylist(
                id = pid,
                title = title,
                trackCountHint = countHint,
                thumbnailUrl = thumb,
                isEditable = inferPlaylistEditable(pid, obj, ownerObj),
            )
        }

        internal fun parseWwwPlaylistRendererAsRemotePlaylist(obj: JsonObject): RemotePlaylist? {
            val item = parseWwwPlaylistRenderer(obj) ?: return null
            val pid = item.browseId.removePrefix("VL")
            val countHint = Regex("""(\d+)""").find(item.subtitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val ownerObj = obj["shortBylineText"].objOrNull() ?: obj["longBylineText"].objOrNull()
            return RemotePlaylist(
                id = pid,
                title = item.title,
                trackCountHint = countHint,
                thumbnailUrl = item.thumbnailUrl,
                isEditable = inferPlaylistEditable(pid, obj, ownerObj),
            )
        }

        internal fun parseWwwLockupAsRemotePlaylist(obj: JsonObject): RemotePlaylist? {
            val item = parseWwwLockupPlaylist(obj) ?: return null
            val pid = item.browseId.removePrefix("VL")
            val countHint = Regex("""(\d+)\s+(?:video|song|track|bài)""", RegexOption.IGNORE_CASE)
                .find(item.subtitle)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return RemotePlaylist(
                id = pid,
                title = item.title,
                trackCountHint = countHint,
                thumbnailUrl = item.thumbnailUrl,
                isEditable = true,
            )
        }

        internal fun parseWwwPlaylistVideoRenderer(obj: JsonObject): RemoteTrack? {
            val videoId = obj["videoId"].strOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val setVideoId = obj["setVideoId"].strOrNull()?.takeIf { it.isNotBlank() }
            val title = obj["title"].objOrNull()?.let { t ->
                t["simpleText"].strOrNull() ?: t.extractRunsText()
            } ?: return null
            val artist = obj["shortBylineText"].objOrNull()?.extractRunsText()
                ?: obj["longBylineText"].objOrNull()?.extractRunsText()
                ?: "YouTube"
            val duration = obj["lengthText"].objOrNull()?.let { l ->
                l["simpleText"].strOrNull() ?: l.extractRunsText()
            } ?: obj["lengthSeconds"].strOrNull()?.toIntOrNull()?.let { sec ->
                "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
            } ?: "0:00"
            val durSec = obj["lengthSeconds"].strOrNull()?.toIntOrNull()
                ?: InnerTubeJson.parseDurationSeconds(duration)
            val thumb = obj["thumbnail"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            return RemoteTrack(
                videoId = videoId,
                setVideoId = setVideoId,
                title = title,
                artistName = artist,
                duration = duration,
                durationSeconds = durSec,
                thumbnailUrl = thumb,
            )
        }

        /**
         * Parses legacy `playlistRenderer` items from YouTube search.
         */
        internal fun parseWwwPlaylistRenderer(obj: JsonObject): RemoteBrowseItem? {
            val pid = obj["playlistId"].strOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val browseId = if (pid.startsWith("VL")) pid else "VL$pid"
            val title = obj["title"].objOrNull()?.let { t ->
                t["simpleText"].strOrNull() ?: t.extractRunsText()
            } ?: return null
            val owner = obj["shortBylineText"].objOrNull()?.extractRunsText()
                ?: obj["longBylineText"].objOrNull()?.extractRunsText()
                ?: "YouTube"
            val countText = obj["videoCountText"].objOrNull()?.extractRunsText()
                ?: obj["videoCount"].strOrNull()?.let { "$it videos" }
                ?: "Playlist"
            val thumb = obj["thumbnails"].arrOrNull()?.firstOrNull()?.objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            return RemoteBrowseItem(
                browseId = browseId,
                title = title,
                subtitle = "$owner · $countText",
                thumbnailUrl = thumb,
                kind = "PLAYLIST",
            )
        }

        /**
         * Extracts playlistId from YouTube / YouTube Music URLs (`?list=...`) or raw IDs (`PL...`, `VLPL...`).
         */
        internal fun extractPlaylistIdFromUrl(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null

            val listParam = Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(trimmed)?.groupValues?.get(1)
            if (!listParam.isNullOrBlank()) {
                return listParam.removePrefix("VL")
            }
            if (!trimmed.contains("/") && !trimmed.contains("?") && !trimmed.contains(" ")) {
                val cleaned = trimmed.removePrefix("VL")
                if (cleaned.length >= 2) return cleaned
            }
            return null
        }

        /**
         * Selects muxed video+audio stream from `streamingData.formats`:
         * prioritizes itag 22 (720p MP4), then itag 18 (360p MP4), then highest bitrate video/mp4 or video/.
         */
        internal fun selectMuxedVideoFormat(formats: List<JsonObject>): JsonObject? {
            if (formats.isEmpty()) return null
            val videoCandidates = formats.filter {
                val mime = it["mimeType"].strOrNull().orEmpty()
                mime.startsWith("video/")
            }.ifEmpty { formats }

            videoCandidates.firstOrNull { it["itag"]?.jsonPrimitive?.intOrNull == 22 }?.let { return it }
            videoCandidates.firstOrNull { it["itag"]?.jsonPrimitive?.intOrNull == 18 }?.let { return it }
            return videoCandidates
                .filter { it["mimeType"].strOrNull()?.contains("video/mp4") == true }
                .maxByOrNull { it["height"]?.jsonPrimitive?.intOrNull ?: it["bitrate"]?.jsonPrimitive?.intOrNull ?: 0 }
                ?: videoCandidates.maxByOrNull { it["bitrate"]?.jsonPrimitive?.intOrNull ?: 0 }
        }

        /**
         * Parses structured chapters from InnerTube `next` endpoint (`macroMarkersListRenderer`).
         */
        internal fun parseChaptersFromNextPayload(root: JsonObject): List<VideoChapter> {
            val markers = root.findAllByKey("macroMarkersListRenderer").firstOrNull()?.objOrNull()
                ?: return emptyList()
            val items = markers["contents"].arrOrNull().orEmpty()
            val chapters = mutableListOf<VideoChapter>()
            for (el in items) {
                val item = el.objOrNull()?.get("macroMarkersListItemRenderer")?.objOrNull() ?: continue
                val title = item["title"].objOrNull()?.extractRunsText()
                    ?: item["title"].objOrNull()?.get("simpleText").strOrNull()
                    ?: continue
                val startSec = item["onTap"].objOrNull()
                    ?.get("watchEndpoint").objOrNull()
                    ?.get("startTimeSeconds")?.jsonPrimitive?.intOrNull
                val startMs = if (startSec != null) {
                    startSec * 1000L
                } else {
                    val timeText = item["timeDescription"].objOrNull()?.extractRunsText()
                        ?: item["timeDescription"].objOrNull()?.get("simpleText").strOrNull()
                        ?: continue
                    InnerTubeJson.parseDurationSeconds(timeText) * 1000L
                }
                chapters += VideoChapter(title = title.trim(), startTimeMs = startMs.coerceAtLeast(0L))
            }
            return chapters.distinctBy { it.startTimeMs }.sortedBy { it.startTimeMs }
        }

        /**
         * Parses timestamp chapters from `videoDetails.shortDescription` using regex fallback.
         */
        internal fun parseChaptersFromDescription(description: String): List<VideoChapter> {
            if (description.isBlank()) return emptyList()
            val chapters = mutableListOf<VideoChapter>()
            for (line in description.lines()) {
                val match = CHAPTER_LINE_REGEX.find(line.trim()) ?: continue
                val hours = match.groupValues[1].toLongOrNull() ?: 0L
                val mins = match.groupValues[2].toLongOrNull() ?: continue
                val secs = match.groupValues[3].toLongOrNull() ?: continue
                if (mins >= 60 && hours == 0L) continue
                if (secs >= 60) continue
                val title = match.groupValues[4].trim().trimStart('-', '–', '—', ':', ' ').trim()
                if (title.isBlank()) continue
                val totalMs = ((hours * 3600L) + (mins * 60L) + secs) * 1000L
                chapters += VideoChapter(title = title, startTimeMs = totalMs)
            }
            return chapters.distinctBy { it.startTimeMs }.sortedBy { it.startTimeMs }
        }

        internal fun extractContinuationCommandOnly(node: JsonObject): ContinuationRef? {
            for (item in node.findAllByKey("continuationItemRenderer")) {
                val obj = item.objOrNull() ?: continue
                val directToken = obj["continuationEndpoint"].objOrNull()
                    ?.get("continuationCommand").objOrNull()
                    ?.get("token").strOrNull()
                if (!directToken.isNullOrBlank()) {
                    return ContinuationRef(token = directToken, isCommand = true)
                }
                val buttonToken = obj.findAllByKey("continuationCommand")
                    .firstOrNull()?.objOrNull()?.get("token").strOrNull()
                if (!buttonToken.isNullOrBlank()) {
                    return ContinuationRef(token = buttonToken, isCommand = true)
                }
            }
            return null
        }

        /**
         * Extracts the next-page continuation token, prioritizing modern `continuationItemRenderer`
         * (`continuationCommand.token`) before legacy `nextContinuationData`.
         */
        internal fun extractNextContinuation(node: JsonObject): ContinuationRef? {
            extractContinuationCommandOnly(node)?.let { return it }

            val legacy = node.findAllByKey("nextContinuationData")
                .firstOrNull()?.objOrNull()?.get("continuation").strOrNull()
            if (!legacy.isNullOrBlank()) {
                return ContinuationRef(token = legacy, isCommand = false)
            }

            val cmdToken = node.findAllByKey("continuationCommand")
                .firstOrNull()?.objOrNull()?.get("token").strOrNull()
            if (!cmdToken.isNullOrBlank()) {
                return ContinuationRef(token = cmdToken, isCommand = true)
            }
            return null
        }

        private val durationRegex = Regex("""^\d{1,2}(:\d{2}){1,2}$""")

        internal fun parseHomeFeedPage(
            root: JsonObject,
            browseIdUsed: String = "FEwhat_to_watch",
        ): HomeFeedPage {
            val out = mutableListOf<RemoteTrack>()
            val seen = mutableSetOf<String>()

            fun appendTrack(track: RemoteTrack?) {
                if (track == null || track.videoId.isBlank()) return
                if (!seen.add(track.videoId)) return
                val cleanDuration = if (track.duration == "--:--" || track.duration == "LIVE") {
                    if (track.duration == "LIVE") "LIVE" else ""
                } else {
                    track.duration
                }
                val cleanSeconds = if (cleanDuration.isBlank()) 0 else track.durationSeconds.coerceAtLeast(0)
                out += track.copy(
                    duration = cleanDuration,
                    durationSeconds = cleanSeconds,
                )
            }

            for (renderer in root.findAllByKey("videoRenderer") +
                root.findAllByKey("compactVideoRenderer") +
                root.findAllByKey("gridVideoRenderer")) {
                val obj = renderer.objOrNull() ?: continue
                appendTrack(parseHomeVideoRenderer(obj))
            }

            for (renderer in root.findAllByKey("lockupViewModel")) {
                val obj = renderer.objOrNull() ?: continue
                appendTrack(parseHomeLockupVideo(obj))
            }

            for (renderer in root.findAllByKey("musicResponsiveListItemRenderer")) {
                val obj = renderer.objOrNull() ?: continue
                appendTrack(parseListItemTrack(obj))
            }

            for (renderer in root.findAllByKey("musicTwoRowItemRenderer")) {
                val obj = renderer.objOrNull() ?: continue
                val vid = obj["navigationEndpoint"].objOrNull()
                    ?.get("watchEndpoint").objOrNull()?.get("videoId").strOrNull()
                    ?: continue
                val title = obj["title"].objOrNull()?.extractRunsText()?.takeIf { it.isNotBlank() } ?: continue
                val subtitle = obj["subtitle"].objOrNull()?.extractRunsText()?.trim().orEmpty()
                val badgeDuration = obj.findAllByKey("thumbnailOverlayBadgeViewModel")
                    .flatMap { it.objOrNull()?.get("thumbnailBadges").arrOrNull().orEmpty() }
                    .firstNotNullOfOrNull { badge ->
                        badge.objOrNull()?.get("thumbnailBadgeViewModel")?.objOrNull()?.get("text")
                            ?.strOrNull()?.trim()?.takeIf { durationRegex.matches(it) }
                    }
                    ?: obj["subtitle"].objOrNull()?.get("runs")?.arrOrNull().orEmpty()
                        .mapNotNull { it.objOrNull()?.get("text").strOrNull()?.trim() }
                        .lastOrNull { durationRegex.matches(it) }
                    ?: ""
                val durSec = if (badgeDuration.isNotBlank()) InnerTubeJson.parseDurationSeconds(badgeDuration) else 0
                val thumb = obj["thumbnailRenderer"].objOrNull()
                    ?.findAllByKey("url")?.lastOrNull().strOrNull()
                    ?.let { if (it.startsWith("//")) "https:$it" else it }
                appendTrack(
                    RemoteTrack(
                        videoId = vid,
                        title = title,
                        artistName = subtitle.ifBlank { "YouTube Music" },
                        duration = badgeDuration,
                        durationSeconds = durSec,
                        thumbnailUrl = thumb,
                    ),
                )
            }

            val continuationToken = extractNextContinuation(root)?.token
            return HomeFeedPage(
                tracks = out,
                continuationToken = continuationToken,
                browseIdUsed = browseIdUsed,
            )
        }

        private fun parseHomeVideoRenderer(obj: JsonObject): RemoteTrack? {
            val videoId = obj["videoId"].strOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val title = obj["title"].objOrNull()?.let { t ->
                t["simpleText"].strOrNull() ?: t.extractRunsText()
            }?.takeIf { it.isNotBlank() } ?: return null
            val channel = obj["ownerText"].objOrNull()?.extractRunsText()
                ?: obj["shortBylineText"].objOrNull()?.extractRunsText()
                ?: obj["longBylineText"].objOrNull()?.extractRunsText()
                ?: "YouTube"
            val views = obj["shortViewCountText"].objOrNull()?.let { v ->
                v["simpleText"].strOrNull() ?: v.extractRunsText()
            }?.takeIf { it.isNotBlank() }
                ?: obj["viewCountText"].objOrNull()?.let { v ->
                    v["simpleText"].strOrNull() ?: v.extractRunsText()
                }?.takeIf { it.isNotBlank() }
            val subtitle = listOfNotNull(channel.takeIf { it.isNotBlank() }, views).joinToString(" • ")
            val lengthText = obj["lengthText"].objOrNull()?.let { l ->
                l["simpleText"].strOrNull() ?: l.extractRunsText()
            }?.trim().orEmpty()
            val durSec = if (lengthText.isNotBlank()) InnerTubeJson.parseDurationSeconds(lengthText) else 0
            val thumb = obj["thumbnail"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
                ?.takeIf { it.isNotBlank() }
                ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            return RemoteTrack(
                videoId = videoId,
                title = title,
                artistName = subtitle.ifBlank { "YouTube" },
                duration = lengthText,
                durationSeconds = durSec,
                thumbnailUrl = thumb,
            )
        }

        private fun parseHomeLockupVideo(obj: JsonObject): RemoteTrack? {
            val contentType = obj["contentType"].strOrNull().orEmpty()
            if (contentType.isNotBlank() && contentType.contains("PLAYLIST", ignoreCase = true)) {
                return null
            }
            val videoId = obj["contentId"].strOrNull()?.takeIf { it.isNotBlank() }
                ?: obj.findAllByKey("watchEndpoint").firstOrNull()?.objOrNull()?.get("videoId").strOrNull()
                    ?.takeIf { it.isNotBlank() }
                ?: return null
            val lockupMeta = obj["metadata"].objOrNull()?.get("lockupMetadataViewModel")?.objOrNull() ?: return null
            val title = lockupMeta["title"].objOrNull()?.get("content").strOrNull()?.takeIf { it.isNotBlank() }
                ?: return null
            val rows = lockupMeta["metadata"].objOrNull()
                ?.get("contentMetadataViewModel").objOrNull()
                ?.get("metadataRows").arrOrNull()
                .orEmpty()
            val parts = rows.flatMap { row ->
                row.objOrNull()?.get("metadataParts").arrOrNull().orEmpty()
                    .mapNotNull { it.objOrNull()?.get("text").objOrNull()?.get("content").strOrNull()?.trim() }
                    .filter { it.isNotBlank() }
            }
            val subtitle = parts.take(2).joinToString(" • ").ifBlank { "YouTube" }
            val durationText = obj.findAllByKey("thumbnailOverlayBadgeViewModel")
                .flatMap { it.objOrNull()?.get("thumbnailBadges").arrOrNull().orEmpty() }
                .firstNotNullOfOrNull { badge ->
                    badge.objOrNull()?.get("thumbnailBadgeViewModel")?.objOrNull()?.get("text")
                        ?.strOrNull()?.trim()?.takeIf { durationRegex.matches(it) }
                }.orEmpty()
            val durSec = if (durationText.isNotBlank()) InnerTubeJson.parseDurationSeconds(durationText) else 0
            val thumb = obj["contentImage"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
                ?.takeIf { it.isNotBlank() }
                ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            return RemoteTrack(
                videoId = videoId,
                title = title,
                artistName = subtitle,
                duration = durationText,
                durationSeconds = durSec,
                thumbnailUrl = thumb,
            )
        }

        internal fun parseUpNextTracksFromRoot(
            root: JsonObject,
            seedVideoId: String,
            limit: Int = 20,
        ): List<RemoteTrack> {
            val out = mutableListOf<RemoteTrack>()
            val seen = hashSetOf(seedVideoId)
            for (panelNode in root.findAllByKey("playlistPanelVideoRenderer")) {
                val obj = panelNode.objOrNull() ?: continue
                val vid = obj["videoId"].strOrNull()?.takeIf { it.isNotBlank() }
                    ?: obj.findAllByKey("watchEndpoint").firstOrNull()?.objOrNull()?.get("videoId").strOrNull()
                    ?: continue
                if (!seen.add(vid)) continue
                val title = obj["title"].objOrNull()?.let { t ->
                    t["simpleText"].strOrNull() ?: t.extractRunsText()
                }?.takeIf { it.isNotBlank() } ?: continue
                val artist = obj["longBylineText"].objOrNull()?.extractRunsText()
                    ?: obj["shortBylineText"].objOrNull()?.extractRunsText()
                    ?: "YouTube Music"
                val lengthText = obj["lengthText"].objOrNull()?.let { l ->
                    l["simpleText"].strOrNull() ?: l.extractRunsText()
                }?.trim().orEmpty()
                val durSec = if (lengthText.isNotBlank()) InnerTubeJson.parseDurationSeconds(lengthText) else 0
                val thumb = obj["thumbnail"].objOrNull()
                    ?.findAllByKey("url")?.lastOrNull().strOrNull()
                    ?.let { if (it.startsWith("//")) "https:$it" else it }
                out += RemoteTrack(
                    videoId = vid,
                    title = title,
                    artistName = artist,
                    duration = lengthText,
                    durationSeconds = durSec,
                    thumbnailUrl = thumb,
                )
                if (out.size >= limit) return out
            }
            if (out.isEmpty()) {
                for (item in parseHomeFeedPage(root, browseIdUsed = "next").tracks) {
                    if (seen.add(item.videoId)) {
                        out += item
                        if (out.size >= limit) break
                    }
                }
            }
            return out
        }

        internal fun computeWatchedPositionMs(percentDurationWatched: Int?, durationMs: Long): Long {
            val pct = percentDurationWatched?.coerceIn(0, 100) ?: return 0L
            if (pct <= 0 || durationMs <= 0L) return 0L
            return ((pct / 100.0) * durationMs).toLong().coerceIn(0L, durationMs)
        }

        internal fun extractPlaybackStartMs(root: JsonObject): Long {
            val startConfig = root["playerConfig"].objOrNull()?.get("playbackStartConfig").objOrNull()
                ?: root.findAllByKey("playbackStartConfig").firstOrNull()?.objOrNull()
                ?: return 0L
            val sec = startConfig["startSeconds"]?.strOrNull()?.trim()?.toDoubleOrNull() ?: return 0L
            if (sec <= 0.0) return 0L
            return (sec * 1000.0).toLong().coerceAtLeast(0L)
        }

        internal fun extractPercentDurationWatched(obj: JsonObject): Int {
            val legacy = obj.findAllByKey("thumbnailOverlayResumePlaybackRenderer")
                .firstNotNullOfOrNull { el ->
                    el.objOrNull()?.get("percentDurationWatched")?.strOrNull()?.trim()?.toDoubleOrNull()
                }
            if (legacy != null) return legacy.toInt().coerceIn(0, 100)

            val modern = obj.findAllByKey("thumbnailOverlayProgressBarViewModel")
                .firstNotNullOfOrNull { el ->
                    el.objOrNull()?.get("startPercent")?.strOrNull()?.trim()?.toDoubleOrNull()
                }
            return modern?.toInt()?.coerceIn(0, 100) ?: 0
        }

        internal fun parseYouTubeHistoryVideoRenderer(obj: JsonObject): YouTubeHistoryItem? {
            val base = parseWwwVideoRenderer(obj) ?: return null
            val durMs = base.durationSeconds.coerceAtLeast(0) * 1000L
            val pct = extractPercentDurationWatched(obj)
            val watchedMs = computeWatchedPositionMs(pct, durMs)
            return YouTubeHistoryItem(
                videoId = base.videoId,
                title = base.title,
                artistName = base.artistName,
                duration = base.duration,
                durationSeconds = base.durationSeconds,
                durationMs = durMs,
                thumbnailUrl = base.thumbnailUrl?.takeIf { it.isNotBlank() }
                    ?: "https://i.ytimg.com/vi/${base.videoId}/hqdefault.jpg",
                percentDurationWatched = pct,
                watchedPositionMs = watchedMs,
            )
        }

        internal fun parseYouTubeHistoryLockup(obj: JsonObject): YouTubeHistoryItem? {
            val contentType = obj["contentType"].strOrNull().orEmpty()
            if (contentType.contains("PLAYLIST", ignoreCase = true) ||
                contentType.contains("CHANNEL", ignoreCase = true)
            ) {
                return null
            }
            val videoId = obj["contentId"].strOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val lockupMeta = obj["metadata"].objOrNull()?.get("lockupMetadataViewModel")?.objOrNull() ?: return null
            val title = lockupMeta["title"].objOrNull()?.get("content").strOrNull() ?: return null
            val channel = lockupMeta["metadata"].objOrNull()
                ?.get("contentMetadataViewModel").objOrNull()
                ?.get("metadataRows").arrOrNull()
                ?.firstOrNull()?.objOrNull()
                ?.get("metadataParts").arrOrNull()
                ?.firstOrNull()?.objOrNull()
                ?.get("text").objOrNull()?.get("content").strOrNull()
                ?: "YouTube"
            val durationText = obj.findAllByKey("thumbnailOverlayBadgeViewModel")
                .flatMap { it.objOrNull()?.get("thumbnailBadges").arrOrNull().orEmpty() }
                .firstNotNullOfOrNull { badge ->
                    val txt = badge.objOrNull()?.get("thumbnailBadgeViewModel")?.objOrNull()?.get("text").strOrNull()
                    txt?.takeIf { it.contains(":") }
                } ?: "--:--"
            val durSec = InnerTubeJson.parseDurationSeconds(durationText)
            val durMs = durSec.coerceAtLeast(0) * 1000L
            val pct = extractPercentDurationWatched(obj)
            val thumb = obj["contentImage"].objOrNull()
                ?.findAllByKey("url")?.lastOrNull().strOrNull()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
                ?.takeIf { it.isNotBlank() }
                ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            return YouTubeHistoryItem(
                videoId = videoId,
                title = title,
                artistName = channel,
                duration = durationText,
                durationSeconds = durSec,
                durationMs = durMs,
                thumbnailUrl = thumb,
                percentDurationWatched = pct,
                watchedPositionMs = computeWatchedPositionMs(pct, durMs),
            )
        }

        internal fun parseYouTubeHistoryPage(root: JsonObject): YouTubeHistoryPage {
            val byId = linkedMapOf<String, YouTubeHistoryItem>()

            fun recordItem(item: YouTubeHistoryItem) {
                if (!byId.containsKey(item.videoId)) {
                    byId[item.videoId] = item
                }
            }

            fun extractItemFromNode(node: JsonObject) {
                node["videoRenderer"]?.objOrNull()?.let { obj ->
                    parseYouTubeHistoryVideoRenderer(obj)?.let(::recordItem)
                    return
                }
                node["lockupViewModel"]?.objOrNull()?.let { obj ->
                    parseYouTubeHistoryLockup(obj)?.let(::recordItem)
                    return
                }
                node["musicResponsiveListItemRenderer"]?.objOrNull()?.let { obj ->
                    val base = parseListItemTrack(obj) ?: return
                    val durMs = base.durationSeconds.coerceAtLeast(0) * 1000L
                    val pct = extractPercentDurationWatched(obj)
                    recordItem(
                        YouTubeHistoryItem(
                            videoId = base.videoId,
                            title = base.title,
                            artistName = base.artistName,
                            duration = base.duration,
                            durationSeconds = base.durationSeconds,
                            durationMs = durMs,
                            thumbnailUrl = base.thumbnailUrl?.takeIf { it.isNotBlank() }
                                ?: "https://i.ytimg.com/vi/${base.videoId}/hqdefault.jpg",
                            percentDurationWatched = pct,
                            watchedPositionMs = computeWatchedPositionMs(pct, durMs),
                        ),
                    )
                    return
                }
                node["richItemRenderer"]?.objOrNull()?.get("content")?.objOrNull()?.let { inner ->
                    extractItemFromNode(inner)
                    return
                }
                for ((_, value) in node) {
                    when (value) {
                        is JsonObject -> extractItemFromNode(value)
                        is JsonArray -> value.forEach { child -> child.objOrNull()?.let(::extractItemFromNode) }
                        else -> Unit
                    }
                }
            }

            fun extractOrderedSectionList(sectionList: JsonObject) {
                sectionList["contents"]?.arrOrNull()?.forEach { sectionEl ->
                    val sectionObj = sectionEl.objOrNull() ?: return@forEach
                    val itemSection = sectionObj["itemSectionRenderer"]?.objOrNull()
                    if (itemSection != null) {
                        itemSection["contents"]?.arrOrNull()?.forEach { itemEl ->
                            itemEl.objOrNull()?.let(::extractItemFromNode)
                        }
                    } else {
                        extractItemFromNode(sectionObj)
                    }
                }
            }

            val contents = root["contents"]?.objOrNull()
            var handled = false
            contents?.get("twoColumnBrowseResultsRenderer")?.objOrNull()?.get("tabs")?.arrOrNull()
                ?.forEach { tab ->
                    tab.objOrNull()?.get("tabRenderer")?.objOrNull()?.get("content")?.objOrNull()
                        ?.get("sectionListRenderer")?.objOrNull()?.let { sectionList ->
                            handled = true
                            extractOrderedSectionList(sectionList)
                        }
                }
            contents?.get("singleColumnBrowseResultsRenderer")?.objOrNull()?.get("tabs")?.arrOrNull()
                ?.forEach { tab ->
                    tab.objOrNull()?.get("tabRenderer")?.objOrNull()?.get("content")?.objOrNull()
                        ?.get("sectionListRenderer")?.objOrNull()?.let { sectionList ->
                            handled = true
                            extractOrderedSectionList(sectionList)
                        }
                }
            root["onResponseReceivedActions"]?.arrOrNull()?.forEach { action ->
                action.objOrNull()?.get("appendContinuationItemsAction")?.objOrNull()?.let { contAction ->
                    handled = true
                    contAction["continuationItems"]?.arrOrNull()?.forEach { itemEl ->
                        val itemObj = itemEl.objOrNull() ?: return@forEach
                        val nestedItemSection = itemObj["itemSectionRenderer"]?.objOrNull()
                        if (nestedItemSection != null) {
                            nestedItemSection["contents"]?.arrOrNull()?.forEach { inner ->
                                inner.objOrNull()?.let(::extractItemFromNode)
                            }
                        } else {
                            extractItemFromNode(itemObj)
                        }
                    }
                }
            }
            root["continuationContents"]?.objOrNull()?.let { cont ->
                handled = true
                extractItemFromNode(cont)
            }
            if (!handled) {
                extractItemFromNode(contents ?: root)
            }

            return YouTubeHistoryPage(
                items = byId.values.toList(),
                nextContinuation = extractNextContinuation(root)?.token,
            )
        }
    }
}
