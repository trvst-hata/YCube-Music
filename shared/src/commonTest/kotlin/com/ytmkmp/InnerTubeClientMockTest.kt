package com.ytmkmp

import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.InnerTubeException
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.StreamCipherResolver
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.ui.normalizeThumbnailUrl
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InnerTubeClientMockTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun testSession(sapisid: String = "mock_sap_123"): AuthSession = AuthSession(
        cookies = mapOf(
            "__Secure-3PAPISID" to sapisid,
            "__Secure-3PSID" to "mock_psid_456",
            "SID" to "mock_sid_789",
        ),
        authUser = "0",
    )

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun parseRequestJson(body: OutgoingContent) =
        json.parseToJsonElement(
            (body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString() ?: "{}",
        ).jsonObject

    @Test
    fun fetchYouTubeWatchHistoryPaginatesFEhistoryAndMergesDuplicateHigherPercentWatched() = runTest {
        // Arrange
        val requestedUrls = mutableListOf<String>()
        val engine = MockEngine { request ->
            val url = request.url.toString()
            requestedUrls += url
            val reqJson = parseRequestJson(request.body)
            val browseId = reqJson["browseId"]?.jsonPrimitive?.content
            val cont = reqJson["continuation"]?.jsonPrimitive?.content
            val payload = when {
                url.contains("www.youtube.com/youtubei/v1/browse") && browseId == "FEhistory" && cont == null -> """
                    {
                      "contents": {
                        "twoColumnBrowseResultsRenderer": {
                          "tabs": [{
                            "tabRenderer": {
                              "content": {
                                "sectionListRenderer": {
                                  "contents": [{
                                    "itemSectionRenderer": {
                                      "contents": [
                                        {
                                          "videoRenderer": {
                                            "videoId": "vid_1",
                                            "title": {"runs": [{"text": "Tiên Nghịch Tập 1"}]},
                                            "ownerText": {"runs": [{"text": "Anime Channel"}]},
                                            "lengthText": {"simpleText": "20:00"},
                                            "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 25}}]
                                          }
                                        },
                                        {
                                          "continuationItemRenderer": {
                                            "continuationEndpoint": {"continuationCommand": {"token": "hist_page_2"}}
                                          }
                                        }
                                      ]
                                    }
                                  }]
                                }
                              }
                            }
                          }]
                        }
                      }
                    }
                """.trimIndent()
                url.contains("www.youtube.com/youtubei/v1/browse") && cont == "hist_page_2" -> """
                    {
                      "onResponseReceivedActions": [{
                        "appendContinuationItemsAction": {
                          "continuationItems": [
                            {
                              "videoRenderer": {
                                "videoId": "vid_1",
                                "title": {"runs": [{"text": "Tiên Nghịch Tập 1"}]},
                                "ownerText": {"runs": [{"text": "Anime Channel"}]},
                                "lengthText": {"simpleText": "20:00"},
                                "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 75}}]
                              }
                            },
                            {
                              "lockupViewModel": {
                                "contentId": "vid_2",
                                "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                "metadata": {
                                  "lockupMetadataViewModel": {
                                    "title": {"content": "Lofi Deep Focus"},
                                    "metadata": {
                                      "contentMetadataViewModel": {
                                        "metadataRows": [{
                                          "metadataParts": [{"text": {"content": "Lofi Girl"}}]
                                        }]
                                      }
                                    }
                                  }
                                },
                                "thumbnailOverlays": [{"thumbnailOverlayProgressBarViewModel": {"startPercent": 50}}],
                                "contentImage": {
                                  "thumbnailViewModel": {
                                    "overlays": [{
                                      "thumbnailOverlayBadgeViewModel": {
                                        "thumbnailBadges": [{
                                          "thumbnailBadgeViewModel": {"text": "10:00"}
                                        }]
                                      }
                                    }]
                                  }
                                }
                              }
                            }
                          ]
                        }
                      }]
                    }
                """.trimIndent()
                else -> "{}"
            }
            respond(content = payload, status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act
        val items = client.fetchYouTubeWatchHistory(testSession())

        // Assert
        assertEquals(listOf("vid_1", "vid_2"), items.map { it.videoId })
        assertEquals(75, items.first { it.videoId == "vid_1" }.percentDurationWatched)
        assertEquals(900_000L, items.first { it.videoId == "vid_1" }.watchedPositionMs)
        assertEquals(50, items.first { it.videoId == "vid_2" }.percentDurationWatched)
        assertEquals(300_000L, items.first { it.videoId == "vid_2" }.watchedPositionMs)
        assertTrue(requestedUrls.any { it.contains("music.youtube.com/youtubei/v1/browse") })
    }

    @Test
    fun fetchYouTubeWatchHistoryFallsBackToFEmusicHistoryAndRejectsMissingAuth() = runTest {
        // Arrange
        val visitedEndpoints = mutableListOf<String>()
        val engine = MockEngine { request ->
            val reqJson = parseRequestJson(request.body)
            val browseId = reqJson["browseId"]?.jsonPrimitive?.content.orEmpty()
            visitedEndpoints += "${request.url.host}:$browseId"
            val payload = if (browseId == "FEmusic_history") {
                """
                {
                  "contents": {
                    "musicShelfRenderer": {
                      "contents": [{
                        "musicResponsiveListItemRenderer": {
                          "playlistItemData": {"videoId": "ytm_vid_1"},
                          "flexColumns": [
                            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Midnight City"}]}}},
                            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [
                              {"text": "M83", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC123"}}},
                              {"text": " • "},
                              {"text": "4:00"}
                            ]}}}
                          ]
                        }
                      }]
                    }
                  }
                }
                """.trimIndent()
            } else {
                """{"contents": {}}"""
            }
            respond(content = payload, status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))
        val unauthSession = AuthSession(cookies = emptyMap())

        // Act
        val items = client.fetchYouTubeWatchHistory(testSession())

        // Assert
        assertEquals(listOf("ytm_vid_1"), items.map { it.videoId })
        assertTrue(visitedEndpoints.contains("music.youtube.com:FEmusic_history"))
        assertFailsWith<InnerTubeException> {
            client.fetchYouTubeWatchHistory(unauthSession)
        }
    }

    @Test
    fun fetchPlaylistForImportPaginatesAllPagesInExactOrderWithoutTruncation() = runTest {
        // Arrange
        val pageOneTracks = (0 until 60).joinToString(",") { idx ->
            """
            {
              "musicResponsiveListItemRenderer": {
                "playlistItemData": {"videoId": "vid_$idx", "playlistSetVideoId": "set_$idx"},
                "flexColumns": [
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Track $idx"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist ${idx % 5}", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC_${idx % 5}"}}}]}}}
                ],
                "fixedColumns": [
                  {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "3:00"}]}}}
                ]
              }
            }
            """.trimIndent()
        }
        val pageTwoTracks = (60 until 120).joinToString(",") { idx ->
            """
            {
              "musicResponsiveListItemRenderer": {
                "playlistItemData": {"videoId": "vid_$idx", "playlistSetVideoId": "set_$idx"},
                "flexColumns": [
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Track $idx"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist ${idx % 5}", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC_${idx % 5}"}}}]}}}
                ],
                "fixedColumns": [
                  {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "3:00"}]}}}
                ]
              }
            }
            """.trimIndent()
        }
        val engine = MockEngine { request ->
            val reqJson = parseRequestJson(request.body)
            val cont = reqJson["continuation"]?.jsonPrimitive?.content
            val payload = if (cont == null) {
                """
                {
                  "header": {"musicResponsiveHeaderRenderer": {"title": {"runs": [{"text": "Full 120 Track Mix"}]}}},
                  "contents": {
                    "twoColumnBrowseResultsRenderer": {
                      "secondaryContents": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicPlaylistShelfRenderer": {
                              "contents": [$pageOneTracks],
                              "continuations": [{"nextContinuationData": {"continuation": "pl_cont_2"}}]
                            }
                          }]
                        }
                      }
                    }
                  }
                }
                """.trimIndent()
            } else {
                """
                {
                  "continuationContents": {
                    "musicPlaylistShelfContinuation": {
                      "contents": [$pageTwoTracks]
                    }
                  }
                }
                """.trimIndent()
            }
            respond(content = payload, status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act
        val (title, tracks) = client.fetchPlaylistForImport(
            session = null,
            urlOrId = "https://www.youtube.com/watch?v=vid_0&list=PL_FULL_MIX_120",
        )

        // Assert
        assertEquals("Full 120 Track Mix", title)
        assertEquals(120, tracks.size)
        assertEquals((0 until 120).map { "vid_$it" }, tracks.map { it.videoId })
        assertFailsWith<InnerTubeException> {
            client.fetchPlaylistForImport(session = null, urlOrId = "not a valid url or id")
        }
    }

    @Test
    fun fetchLibraryPlaylistsDistinguishesUserCreatedVsSavedPlaylists() = runTest {
        // Arrange
        val engine = MockEngine { request ->
            val reqJson = parseRequestJson(request.body)
            val browseId = reqJson["browseId"]?.jsonPrimitive?.content
            val payload = if (browseId == "FEmusic_liked_playlists") {
                """
                {
                  "contents": {
                    "gridRenderer": {
                      "items": [
                        {
                          "musicTwoRowItemRenderer": {
                            "title": {"runs": [{"text": "My Editable Mix"}]},
                            "subtitle": {"runs": [{"text": "Playlist • 25 songs"}]},
                            "navigationEndpoint": {"browseEndpoint": {"browseId": "VLPL_MINE_001"}},
                            "menu": {"menuRenderer": {"items": [
                              {"menuServiceItemRenderer": {"serviceEndpoint": {"deletePlaylistEndpoint": {"playlistId": "PL_MINE_001"}}}}
                            ]}}
                          }
                        },
                        {
                          "musicTwoRowItemRenderer": {
                            "title": {"runs": [{"text": "Saved Curator List"}]},
                            "subtitle": {"runs": [
                              {"text": "External Creator", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC_EXT_99"}}},
                              {"text": " • 40 tracks"}
                            ]},
                            "navigationEndpoint": {"browseEndpoint": {"browseId": "VLPL_SAVED_002"}}
                          }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent()
            } else {
                "{}"
            }
            respond(content = payload, status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act
        val library = client.fetchLibraryPlaylists(testSession())

        // Assert
        assertEquals(2, library.size)
        val mine = library.first { it.id == "PL_MINE_001" }
        val saved = library.first { it.id == "PL_SAVED_002" }
        assertTrue(mine.isEditable)
        assertFalse(saved.isEditable)
        assertEquals(25, mine.trackCountHint)
        assertEquals(40, saved.trackCountHint)
    }

    @Test
    fun searchCatalogCoversAllFourTabsRerankingContinuationAndAutocomplete() = runTest {
        // Arrange
        val engine = MockEngine { request ->
            val url = request.url.toString()
            if (url.contains("suggestqueries.google.com/complete/search")) {
                return@MockEngine respond(
                    content = """["lac troi", ["lạc trôi sơn tùng", "lạc trôi remix", "lạc trôi karaoke"]]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
            }
            val reqJson = parseRequestJson(request.body)
            val params = reqJson["params"]?.jsonPrimitive?.content
            val cont = reqJson["continuation"]?.jsonPrimitive?.content
            val isWww = url.contains("www.youtube.com/youtubei/v1/search")
            val payload = when {
                cont == "search_next_page" -> """
                    {
                      "continuationContents": {
                        "musicShelfContinuation": {
                          "contents": [{
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": {"videoId": "cont_track_1"},
                              "flexColumns": [
                                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Continuation Song"}]}}},
                                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist Next"}]}}}
                              ]
                            }
                          }]
                        }
                      }
                    }
                """.trimIndent()
                params == SearchFilter.SONGS.params -> """
                    {
                      "contents": {
                        "musicShelfRenderer": {
                          "contents": [
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": {"videoId": "noise_song"},
                                "flexColumns": [
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Random Night Beats"}]}}},
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Various"}]}}}
                                ]
                              }
                            },
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": {"videoId": "lac_troi_song"},
                                "flexColumns": [
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Lạc Trôi"}]}}},
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Sơn Tùng M-TP", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC_MTP"}}}]}}}
                                ]
                              }
                            }
                          ],
                          "continuations": [{"nextContinuationData": {"continuation": "search_next_page"}}]
                        }
                      }
                    }
                """.trimIndent()
                params == SearchFilter.VIDEOS.params -> """
                    {
                      "contents": {
                        "musicShelfRenderer": {
                          "contents": [{
                            "musicResponsiveListItemRenderer": {
                              "playlistItemData": {"videoId": "ytm_vid_1"},
                              "flexColumns": [
                                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Lạc Trôi Official MV"}]}}},
                                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "M-TP"}]}}}
                              ]
                            }
                          }]
                        }
                      }
                    }
                """.trimIndent()
                isWww && params == "EgIQAQ==" -> """
                    {
                      "contents": {
                        "videoRenderer": {
                          "videoId": "www_vid_2",
                          "title": {"simpleText": "Lạc Trôi Live Stage"},
                          "ownerText": {"runs": [{"text": "M-TP Live"}]},
                          "lengthText": {"simpleText": "4:20"}
                        }
                      }
                    }
                """.trimIndent()
                params == SearchFilter.PLAYLIST.params -> """
                    {
                      "contents": {
                        "musicResponsiveListItemRenderer": {
                          "navigationEndpoint": {"browseEndpoint": {"browseId": "VLPL_SONGS"}},
                          "flexColumns": [
                            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Tuyển Tập Sơn Tùng"}]}}},
                            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "YTM Mix"}]}}}
                          ]
                        }
                      }
                    }
                """.trimIndent()
                isWww && params == "EgIQAw==" -> """
                    {
                      "contents": {
                        "lockupViewModel": {
                          "contentId": "PL_WWW_LOCKUP",
                          "contentType": "LOCKUP_CONTENT_TYPE_PLAYLIST",
                          "metadata": {
                            "lockupMetadataViewModel": {
                              "title": {"content": "Acoustic Chill"},
                              "metadata": {"contentMetadataViewModel": {"metadataRows": [{"metadataParts": [{"text": {"content": "Chill Hub"}}]}]}}
                            }
                          }
                        },
                        "playlistRenderer": {
                          "playlistId": "PL_WWW_LEGACY",
                          "title": {"simpleText": "Son Tung M-TP Hits"},
                          "shortBylineText": {"runs": [{"text": "VPop Archive"}]},
                          "videoCount": "30"
                        }
                      }
                    }
                """.trimIndent()
                else -> """
                    {
                      "contents": {
                        "musicResponsiveListItemRenderer": {
                          "playlistItemData": {"videoId": "all_song_1"},
                          "flexColumns": [
                            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Lạc Trôi"}]}}},
                            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Sơn Tùng"}]}}}
                          ]
                        }
                      }
                    }
                """.trimIndent()
            }
            respond(content = payload, status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act
        val suggestions = client.fetchAutocompleteSuggestions("lac troi")
        val blankSuggestions = client.fetchAutocompleteSuggestions("   ")
        val songsRes = client.searchCatalog(null, "son tung lac troi", SearchFilter.SONGS)
        val contRes = client.searchCatalog(null, "son tung lac troi", SearchFilter.SONGS, songsRes.nextContinuation)
        val videosRes = client.searchCatalog(null, "lac troi", SearchFilter.VIDEOS)
        val playlistsRes = client.searchCatalog(null, "son tung", SearchFilter.PLAYLIST)
        val allRes = client.searchCatalog(null, "lac troi", SearchFilter.ALL)

        // Assert
        assertEquals(listOf("lạc trôi sơn tùng", "lạc trôi remix", "lạc trôi karaoke"), suggestions)
        assertTrue(blankSuggestions.isEmpty())
        assertEquals("lac_troi_song", songsRes.tracks.first().videoId)
        assertEquals("search_next_page", songsRes.nextContinuation)
        assertEquals(listOf("cont_track_1"), contRes.tracks.map { it.videoId })
        assertTrue(videosRes.tracks.map { it.videoId }.containsAll(listOf("ytm_vid_1", "www_vid_2")))
        assertTrue(playlistsRes.browseItems.map { it.browseId }.containsAll(listOf("VLPL_SONGS", "VLPL_WWW_LOCKUP", "VLPL_WWW_LEGACY")))
        assertEquals(listOf("all_song_1"), allRes.tracks.map { it.videoId })
    }

    @Test
    fun networkErrors403And500AndMalformedJsonHandleGracefullyWithoutCrash() = runTest {
        // Arrange
        var statusToReturn = HttpStatusCode.Forbidden
        var bodyToReturn = """{"error": {"message": "Request blocked 403"}}"""
        val engine = MockEngine { _ ->
            respond(content = bodyToReturn, status = statusToReturn, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act & Assert HTTP 403
        val err403 = assertFailsWith<InnerTubeException> {
            client.searchCatalog(null, "test", SearchFilter.SONGS)
        }
        assertTrue(err403.message.orEmpty().contains("403"))

        // Act & Assert HTTP 500 empty body
        statusToReturn = HttpStatusCode.InternalServerError
        bodyToReturn = ""
        val err500 = assertFailsWith<InnerTubeException> {
            client.searchCatalog(null, "test", SearchFilter.SONGS)
        }
        assertTrue(err500.message.orEmpty().contains("500"))

        // Act & Assert malformed JSON / missing fields safely degrade
        statusToReturn = HttpStatusCode.OK
        bodyToReturn = """{"unexpected": {}}"""
        val emptySearch = client.searchCatalog(null, "test", SearchFilter.ALL)
        assertTrue(emptySearch.tracks.isEmpty())
        assertTrue(emptySearch.browseItems.isEmpty())
    }

    @Test
    fun fetchPlaybackStreamPrioritizesIosAndAndroidMusicThenWebRemixAndParsesVideoItagAndChapters() = runBlocking {
        // Arrange
        val attemptedClientNames = mutableListOf<String>()
        val lock = Mutex()
        val engine = MockEngine { request ->
            val url = request.url.toString()
            if (request.method.value == "GET" && url.contains("cdn.example.com")) {
                return@MockEngine respond(content = "AUDIO", status = HttpStatusCode.PartialContent)
            }
            val reqJson = parseRequestJson(request.body)
            if (url.contains("/youtubei/v1/next")) {
                return@MockEngine respond(
                    content = """
                    {
                      "macroMarkersListRenderer": {
                        "contents": [
                          {
                            "macroMarkersListItemRenderer": {
                              "title": {"runs": [{"text": "Intro"}]},
                              "onTap": {"watchEndpoint": {"startTimeSeconds": 0}}
                            }
                          },
                          {
                            "macroMarkersListItemRenderer": {
                              "title": {"simpleText": "Chorus"},
                              "timeDescription": {"simpleText": "01:30"}
                            }
                          }
                        ]
                      }
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
            }
            val clientName = reqJson["context"]?.jsonObject
                ?.get("client")?.jsonObject
                ?.get("clientName")?.jsonPrimitive?.content.orEmpty()
            val vid = reqJson["videoId"]?.jsonPrimitive?.content.orEmpty()
            if (url.contains("/youtubei/v1/player") && vid.isNotBlank()) {
                lock.withLock {
                    attemptedClientNames += "$vid:$clientName"
                }
            }

            val payload = when {
                vid == "fallback_vid" && clientName == "IOS" ->
                    return@MockEngine respond(
                        content = """{"error":{"message":"IOS unavailable"}}""",
                        status = HttpStatusCode.Forbidden,
                        headers = jsonHeaders(),
                    )
                vid == "fallback_vid" && clientName == "ANDROID_MUSIC" -> {
                    delay(30L)
                    """
                    {
                      "videoDetails": {
                        "videoId": "fallback_vid",
                        "title": "Fallback Audio",
                        "author": "YTM Artist",
                        "lengthSeconds": "240",
                        "shortDescription": "00:00 Start\n02:15 Bridge"
                      },
                      "playerConfig": {"playbackStartConfig": {"startSeconds": "42"}},
                      "streamingData": {
                        "adaptiveFormats": [
                          {"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "url": "https://cdn.example.com/audio_140.m4a"},
                          {"itag": 251, "mimeType": "audio/webm", "bitrate": 160000, "url": "https://cdn.example.com/audio_251.webm"}
                        ]
                      }
                    }
                    """.trimIndent()
                }
                vid == "video_muxed" -> """
                    {
                      "videoDetails": {"videoId": "video_muxed", "title": "HD Video", "author": "Channel", "lengthSeconds": "300"},
                      "streamingData": {
                        "formats": [
                          {"itag": 18, "mimeType": "video/mp4", "bitrate": 500000, "url": "https://cdn.example.com/360p_18.mp4"},
                          {"itag": 22, "mimeType": "video/mp4", "bitrate": 1500000, "url": "https://cdn.example.com/720p_22.mp4"}
                        ]
                      }
                    }
                """.trimIndent()
                else -> "{}"
            }
            respond(content = payload, status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act
        val audioInfo = client.fetchPlaybackStream(
            session = testSession(),
            videoId = "fallback_vid",
            preferMp4Audio = true,
            videoMode = false,
        )
        val videoInfo = client.fetchPlaybackStream(
            session = null,
            videoId = "video_muxed",
            preferMp4Audio = true,
            videoMode = true,
        )
        val structuredChapters = client.fetchChapters(null, "fallback_vid")
        val regexChapters = InnerTubeClient.parseChaptersFromDescription("00:00 Start\n01:30 Verse\n1:02:05 Finale")

        // Assert
        assertTrue(attemptedClientNames.contains("fallback_vid:IOS"))
        assertTrue(attemptedClientNames.contains("fallback_vid:ANDROID_MUSIC"))
        assertEquals("https://cdn.example.com/audio_140.m4a", audioInfo.streamUrl)
        assertEquals(42_000L, audioInfo.resumePositionMs)
        assertEquals("https://cdn.example.com/720p_22.mp4", videoInfo.streamUrl)
        assertEquals(listOf("Intro", "Chorus"), structuredChapters.map { it.title })
        assertEquals(listOf(0L, 90_000L), structuredChapters.map { it.startTimeMs })
        assertEquals(listOf(0L, 90_000L, 3_725_000L), regexChapters.map { it.startTimeMs })
    }

    @Test
    fun normalizeThumbnailUrlAndDetectPlaylistIdStrictHandleAllVariants() {
        // Arrange
        val gUcUrl = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj"
        val ytImgUrl = "//i.ytimg.com/vi/xyz/mqdefault.jpg?sqp=1"

        // Act
        val normGuc = normalizeThumbnailUrl(gUcUrl, targetPx = 720)
        val normYtImg = normalizeThumbnailUrl(ytImgUrl, targetPx = 480)
        val normBlank = normalizeThumbnailUrl("   ")
        val normNull = normalizeThumbnailUrl(null)

        // Assert
        assertEquals("https://lh3.googleusercontent.com/abc=w720-h720-l90-rj", normGuc)
        assertEquals("https://i.ytimg.com/vi/xyz/hqdefault.jpg?sqp=1", normYtImg)
        assertNull(normBlank)
        assertNull(normNull)
        assertEquals("PL1234567890", InnerTubeClient.detectPlaylistIdStrict("https://music.youtube.com/playlist?list=VLPL1234567890"))
        assertNull(InnerTubeClient.detectPlaylistIdStrict("lofi chill beats"))
        assertNotNull(InnerTubeClient.detectPlaylistIdStrict("OLAK5uy_abcdefgh"))
    }

    @Test
    fun playbackTrackingExtractsUrlsGeneratesCpnSendsAuthenticatedPingsAndSkipsUnauthenticated() = runBlocking {
        // Arrange
        data class RecordedPing(
            val url: String,
            val cookie: String?,
            val auth: String?,
            val origin: String?,
            val referer: String?,
        )
        val trackingRequests = mutableListOf<RecordedPing>()
        val lock = Mutex()
        var pingStatusToReturn = HttpStatusCode.NoContent
        val engine = MockEngine { request ->
            val url = request.url.toString()
            if (url.contains("/api/stats/")) {
                lock.withLock {
                    trackingRequests += RecordedPing(
                        url = url,
                        cookie = request.headers[HttpHeaders.Cookie],
                        auth = request.headers[HttpHeaders.Authorization],
                        origin = request.headers[HttpHeaders.Origin],
                        referer = request.headers[HttpHeaders.Referrer],
                    )
                }
                return@MockEngine respond(content = "", status = pingStatusToReturn)
            }
            if (request.method.value == "GET" && url.contains("cdn.example.com")) {
                return@MockEngine respond(content = "AUDIO", status = HttpStatusCode.PartialContent)
            }
            if (url.contains("/youtubei/v1/player")) {
                val reqJson = parseRequestJson(request.body)
                val clientName = reqJson["context"]?.jsonObject?.get("client")?.jsonObject?.get("clientName")?.jsonPrimitive?.content.orEmpty()
                val baseTrackingSuffix = if (clientName == "WEB") "&source=web_auth" else "&source=anon_fast"
                return@MockEngine respond(
                    content = """
                    {
                      "videoDetails": {"videoId": "trk_1", "title": "Tracked Song", "author": "Artist", "lengthSeconds": "240"},
                      "playbackTracking": {
                        "videostatsPlaybackUrl": {"baseUrl": "https://s.youtube.com/api/stats/playback?docid=trk_1$baseTrackingSuffix"},
                        "videostatsWatchtimeUrl": {"baseUrl": "https://s.youtube.com/api/stats/watchtime?docid=trk_1$baseTrackingSuffix"}
                      },
                      "streamingData": {
                        "adaptiveFormats": [
                          {"itag": 140, "mimeType": "audio/mp4", "bitrate": 128000, "url": "https://cdn.example.com/trk_1.m4a"}
                        ]
                      }
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
            }
            respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))
        val session = testSession()

        // Act 1: Extract tracking URLs via player + generate 16-char CPN + send authenticated start & watchtime pings
        val info = client.fetchPlaybackStream(session = session, videoId = "trk_1")
        val cpn = InnerTubeClient.generateCpn()
        val startOk = client.reportPlaybackStart(session, info.playbackTrackingUrl, cpn, cmtSeconds = 3)
        val watchOk = client.reportWatchtime(session, info.watchtimeTrackingUrl, cpn, startSeconds = 3, endSeconds = 33, state = "playing", lactMs = 30_000L)

        // Act 2: Unauthenticated / missing SAPISID safely skips HTTP ping; HTTP 500 degrades cleanly without crash
        val unauthStartOk = client.reportPlaybackStart(null, info.playbackTrackingUrl, cpn, cmtSeconds = 3)
        val unauthWatchOk = client.reportWatchtime(AuthSession(cookies = emptyMap()), info.watchtimeTrackingUrl, cpn, startSeconds = 0, endSeconds = 30)
        pingStatusToReturn = HttpStatusCode.InternalServerError
        val errWatchOk = client.reportWatchtime(session, info.watchtimeTrackingUrl, cpn, startSeconds = 33, endSeconds = 63)

        // Assert: Authenticated WEB tracking URLs replace anonymous fast-branch URLs
        assertEquals("https://s.youtube.com/api/stats/playback?docid=trk_1&source=web_auth", info.playbackTrackingUrl)
        assertEquals("https://s.youtube.com/api/stats/watchtime?docid=trk_1&source=web_auth", info.watchtimeTrackingUrl)
        assertTrue(cpn.matches(Regex("^[A-Za-z0-9_-]{16}$")), "CPN must be 16 chars in [A-Za-z0-9_-]: $cpn")
        assertTrue(startOk)
        assertTrue(watchOk)
        assertFalse(unauthStartOk)
        assertFalse(unauthWatchOk)
        assertFalse(errWatchOk)
        assertEquals(3, trackingRequests.size)

        val startPing = trackingRequests[0]
        assertTrue(startPing.url.startsWith("https://www.youtube.com/api/stats/playback?"))
        assertTrue(startPing.url.contains("cpn=$cpn"))
        assertTrue(startPing.url.contains("cmt=3"))
        assertTrue(startPing.cookie.orEmpty().contains("__Secure-3PAPISID="))
        assertTrue(startPing.auth.orEmpty().startsWith("SAPISIDHASH "))
        assertEquals("https://www.youtube.com", startPing.origin)
        assertEquals("https://www.youtube.com/", startPing.referer)

        val watchPing = trackingRequests[1]
        assertTrue(watchPing.url.startsWith("https://www.youtube.com/api/stats/watchtime?"))
        assertTrue(watchPing.url.contains("cpn=$cpn"))
        assertTrue(watchPing.url.contains("st=3"))
        assertTrue(watchPing.url.contains("et=33"))
        assertTrue(watchPing.url.contains("state=playing"))
        assertTrue(watchPing.url.contains("lact=30000"))
        assertEquals("https://www.youtube.com", watchPing.origin)
        assertEquals("https://www.youtube.com/", watchPing.referer)
        assertTrue(watchPing.auth.orEmpty().startsWith("SAPISIDHASH "))
    }

    @Test
    fun parallelClientRacingPicksFastestWinnerAndCancelsSlowClients() = runBlocking {
        // Arrange: IOS sleeps beyond timeout while TVHTML5_SIMPLY_EMBEDDED_PLAYER wins immediately
        val engine = MockEngine { request ->
            val url = request.url.toString()
            if (request.method.value == "GET" && url.contains("cdn.example.com")) {
                return@MockEngine respond(content = "AUDIO", status = HttpStatusCode.PartialContent)
            }
            if (url.contains("/youtubei/v1/player")) {
                val reqJson = parseRequestJson(request.body)
                val clientName = reqJson["context"]?.jsonObject
                    ?.get("client")?.jsonObject
                    ?.get("clientName")?.jsonPrimitive?.content.orEmpty()
                when (clientName) {
                    "IOS" -> {
                        delay(2_500L)
                        respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders())
                    }
                    "ANDROID_VR" -> respond(
                        content = """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders(),
                    )
                    "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> respond(
                        content = """
                        {
                          "playabilityStatus": {"status": "OK"},
                          "videoDetails": {"videoId": "race_vid", "title": "Fast Track", "author": "Artist", "lengthSeconds": "180"},
                          "streamingData": {
                            "adaptiveFormats": [
                              {"itag": 140, "mimeType": "audio/mp4", "bitrate": 128000, "url": "https://cdn.example.com/tv_fast.m4a?expire=1900000000"}
                            ]
                          }
                        }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders(),
                    )
                    else -> respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders())
                }
            } else {
                respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders())
            }
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act
        val info = client.fetchPlaybackStream(
            session = null,
            videoId = "race_vid",
            preferMp4Audio = true,
            raceTimeoutMs = 400L,
        )

        // Assert: Fast winner returned immediately with matching TV embedded User-Agent & parsed expire
        assertEquals("https://cdn.example.com/tv_fast.m4a?expire=1900000000", info.streamUrl)
        assertEquals(InnerTubeClient.TV_EMBEDDED_USER_AGENT, info.streamUserAgent)
        assertEquals(1_900_000_000_000L, info.expiresAtMs)
    }

    @Test
    fun inFlightStreamDeduplicationSharesSingleFetchAcrossConcurrentCalls() = runBlocking {
        // Arrange
        var iosPlayerCalls = 0
        val engine = MockEngine { request ->
            val url = request.url.toString()
            if (request.method.value == "GET" && url.contains("cdn.example.com")) {
                return@MockEngine respond(content = "AUDIO", status = HttpStatusCode.PartialContent)
            }
            if (url.contains("/youtubei/v1/player")) {
                val reqJson = parseRequestJson(request.body)
                val clientName = reqJson["context"]?.jsonObject
                    ?.get("client")?.jsonObject
                    ?.get("clientName")?.jsonPrimitive?.content.orEmpty()
                if (clientName == "IOS") {
                    delay(80L)
                    iosPlayerCalls++
                    return@MockEngine respond(
                        content = """
                        {
                          "playabilityStatus": {"status": "OK"},
                          "videoDetails": {"videoId": "dedup_vid", "title": "Dedup Song", "author": "Artist", "lengthSeconds": "200"},
                          "streamingData": {
                            "adaptiveFormats": [
                              {"itag": 140, "mimeType": "audio/mp4", "bitrate": 128000, "url": "https://cdn.example.com/dedup.m4a"}
                            ]
                          }
                        }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders(),
                    )
                }
                delay(300L)
                return@MockEngine respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders())
            }
            respond(content = "{}", status = HttpStatusCode.OK, headers = jsonHeaders())
        }
        val client = InnerTubeClient(HttpClient(engine))

        // Act: Fire 3 concurrent requests for identical videoId while first is in-flight
        val results = listOf(
            async { client.fetchPlaybackStream(session = null, videoId = "dedup_vid", preferMp4Audio = true) },
            async { client.fetchPlaybackStream(session = null, videoId = "dedup_vid", preferMp4Audio = true) },
            async { client.fetchPlaybackStream(session = null, videoId = "dedup_vid", preferMp4Audio = true) },
        ).awaitAll()

        // Assert: Only 1 underlying player fetch wave ran and all 3 callers got the exact shared stream
        assertEquals(1, iosPlayerCalls)
        assertEquals(3, results.size)
        assertTrue(results.all { it.streamUrl == "https://cdn.example.com/dedup.m4a" })
    }

    @Test
    fun streamUrlExpiryAndFormatSelectorRespectMarginAndItagPriorities() {
        // Arrange
        val expUrl = "https://cdn.example.com/audioplayback?expire=1700000100&itag=140"
        val adaptive = listOf(
            buildJsonObject { put("itag", 251); put("mimeType", "audio/webm"); put("bitrate", 160_000) },
            buildJsonObject { put("itag", 140); put("mimeType", "audio/mp4"); put("bitrate", 128_000) },
            buildJsonObject { put("itag", 139); put("mimeType", "audio/mp4"); put("bitrate", 48_000) },
        )
        val muxed = listOf(
            buildJsonObject { put("itag", 18); put("mimeType", "video/mp4"); put("bitrate", 500_000) },
            buildJsonObject { put("itag", 22); put("mimeType", "video/mp4"); put("bitrate", 1_500_000) },
        )

        // Act
        val expiresAtMs = StreamCipherResolver.extractExpiresAtMs(expUrl, fallbackNowMs = 1_000L)
        val freshBeforeMargin = StreamCipherResolver.isStreamUrlExpired(expiresAtMs, nowMs = expiresAtMs - 90_000L)
        val expiredInsideMargin = StreamCipherResolver.isStreamUrlExpired(expiresAtMs, nowMs = expiresAtMs - 30_000L)
        val mp4Preferred = InnerTubeClient.selectAudioStreamCandidates(adaptive, muxed, preferMp4Audio = true)
        val opusPreferred = InnerTubeClient.selectAudioStreamCandidates(adaptive, muxed, preferMp4Audio = false)
        val muxedOnlyFallback = InnerTubeClient.selectAudioStreamCandidates(emptyList(), muxed, preferMp4Audio = true)

        // Assert
        assertEquals(1_700_000_100_000L, expiresAtMs)
        assertFalse(freshBeforeMargin)
        assertTrue(expiredInsideMargin)
        assertEquals(140, mp4Preferred.first()["itag"]?.jsonPrimitive?.intOrNull)
        assertEquals(251, opusPreferred.first()["itag"]?.jsonPrimitive?.intOrNull)
        assertEquals(18, muxedOnlyFallback.first()["itag"]?.jsonPrimitive?.intOrNull)
    }

    @Test
    fun parseYouTubeHistoryPageExtractsOnlyPrimaryHistoryAndIgnoresSidebarRecommendations() {
        val raw = """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "itemSectionRenderer": {
                              "contents": [
                                {
                                  "videoRenderer": {
                                    "videoId": "hist_primary_1",
                                    "title": {"runs": [{"text": "Watched Primary Video"}]},
                                    "ownerText": {"runs": [{"text": "Real Channel"}]},
                                    "lengthText": {"simpleText": "04:10"}
                                  }
                                },
                                {
                                  "playlistVideoRenderer": {
                                    "videoId": "pl_leaked_99",
                                    "title": {"runs": [{"text": "Unwatched Playlist Leak"}]},
                                    "shortBylineText": {"runs": [{"text": "Leak"}]},
                                    "lengthText": {"simpleText": "03:00"}
                                  }
                                }
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }],
                  "secondaryContents": {
                    "secondarySearchContainerRenderer": {
                      "contents": [{
                        "videoRenderer": {
                          "videoId": "sidebar_rec_1",
                          "title": {"runs": [{"text": "Recommended Unwatched Sidebar"}]},
                          "ownerText": {"runs": [{"text": "Rec Channel"}]},
                          "lengthText": {"simpleText": "05:00"}
                        }
                      }]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val page = InnerTubeClient.parseYouTubeHistoryPage(json.parseToJsonElement(raw).jsonObject)
        assertEquals(listOf("hist_primary_1"), page.items.map { it.videoId })
        assertEquals("https://i.ytimg.com/vi/hist_primary_1/hqdefault.jpg", page.items.single().thumbnailUrl)
    }
}
