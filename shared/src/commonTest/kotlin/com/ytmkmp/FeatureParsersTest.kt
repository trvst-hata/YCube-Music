package com.ytmkmp

import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.player.shouldAutoResumeProgress
import com.ytmkmp.ui.normalizeThumbnailUrl
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeatureParsersTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun extractsPlaylistIdFromVariousUrlsAndRawIds() {
        assertEquals(
            "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
            InnerTubeClient.extractPlaylistIdFromUrl("https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"),
        )
        assertEquals(
            "PL12345_abc",
            InnerTubeClient.extractPlaylistIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL12345_abc&index=3"),
        )
        assertEquals(
            "OLAK5uy_xyz987",
            InnerTubeClient.extractPlaylistIdFromUrl("VLOLAK5uy_xyz987"),
        )
        assertEquals(
            "PLRawId",
            InnerTubeClient.extractPlaylistIdFromUrl("PLRawId"),
        )
        assertNull(InnerTubeClient.extractPlaylistIdFromUrl("https://youtube.com/watch?v=onlyvideo"))
    }

    @Test
    fun parsesChaptersFromMacroMarkersAndDescriptionFallback() {
        val nextPayload = json.parseToJsonElement(
            """
            {
              "macroMarkersListRenderer": {
                "contents": [
                  {
                    "macroMarkersListItemRenderer": {
                      "title": { "simpleText": "Intro" },
                      "onTap": { "watchEndpoint": { "startTimeSeconds": 0 } }
                    }
                  },
                  {
                    "macroMarkersListItemRenderer": {
                      "title": { "runs": [{ "text": "Chorus Drop" }] },
                      "onTap": { "watchEndpoint": { "startTimeSeconds": 85 } }
                    }
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val markers = InnerTubeClient.parseChaptersFromNextPayload(nextPayload)
        assertEquals(2, markers.size)
        assertEquals("Intro", markers[0].title)
        assertEquals(0L, markers[0].startTimeMs)
        assertEquals("Chorus Drop", markers[1].title)
        assertEquals(85_000L, markers[1].startTimeMs)

        val desc = """
            Tracklist:
            0:00 - Opening Theme
            03:45 — Midnight Groove
            1:02:10: Finale Encore
        """.trimIndent()
        val fromDesc = InnerTubeClient.parseChaptersFromDescription(desc)
        assertEquals(3, fromDesc.size)
        assertEquals("Opening Theme", fromDesc[0].title)
        assertEquals(0L, fromDesc[0].startTimeMs)
        assertEquals("Midnight Groove", fromDesc[1].title)
        assertEquals(225_000L, fromDesc[1].startTimeMs)
        assertEquals("Finale Encore", fromDesc[2].title)
        assertEquals(3_730_000L, fromDesc[2].startTimeMs)
    }

    @Test
    fun selectsMuxedVideoFormatPrioritizingItag22Then18() {
        val formatsWith22 = json.parseToJsonElement(
            """
            [
              { "itag": 18, "mimeType": "video/mp4; codecs=\"avc1\"", "bitrate": 500000, "url": "https://v18" },
              { "itag": 22, "mimeType": "video/mp4; codecs=\"avc1\"", "bitrate": 1500000, "url": "https://v22" }
            ]
            """.trimIndent(),
        ).jsonArray.map { it.jsonObject }

        val chosen22 = InnerTubeClient.selectMuxedVideoFormat(formatsWith22)
        assertNotNull(chosen22)
        assertEquals("https://v22", chosen22["url"]?.jsonPrimitive?.content)

        val formatsOnly18 = json.parseToJsonElement(
            """
            [
              { "itag": 18, "mimeType": "video/mp4; codecs=\"avc1\"", "bitrate": 500000, "url": "https://v18" }
            ]
            """.trimIndent(),
        ).jsonArray.map { it.jsonObject }

        val chosen18 = InnerTubeClient.selectMuxedVideoFormat(formatsOnly18)
        assertNotNull(chosen18)
        assertEquals("https://v18", chosen18["url"]?.jsonPrimitive?.content)
    }

    @Test
    fun autoResumeProgressRuleMatchesBounds() {
        assertFalse(shouldAutoResumeProgress(positionMs = 4_500L, durationMs = 200_000L))
        assertTrue(shouldAutoResumeProgress(positionMs = 30_000L, durationMs = 200_000L))
        assertTrue(shouldAutoResumeProgress(positionMs = 195_000L, durationMs = 200_000L)) // 5s left -> still resume
        assertFalse(shouldAutoResumeProgress(positionMs = 198_500L, durationMs = 200_000L)) // <= 2s from end -> completed
    }

    @Test
    fun parsesWwwVideoAndPlaylistSearchPayloadsWithFourTabs() {
        assertEquals(
            listOf("Tất cả", "Bài hát", "Video YouTube", "Playlist"),
            SearchFilter.entries.map { it.label },
        )

        val videoObj = json.parseToJsonElement(
            """
            {
              "videoId": "pod_123",
              "title": { "runs": [{ "text": "Late Night Podcast Ep 1" }] },
              "ownerText": { "runs": [{ "text": "Chill Channel" }] },
              "lengthText": { "simpleText": "45:10" },
              "thumbnail": { "thumbnails": [{ "url": "//i.ytimg.com/vi/pod_123/hqdefault.jpg" }] }
            }
            """.trimIndent(),
        ).jsonObject
        val track = InnerTubeClient.parseWwwVideoRenderer(videoObj)
        assertNotNull(track)
        assertEquals("pod_123", track.videoId)
        assertEquals("Late Night Podcast Ep 1", track.title)
        assertEquals("Chill Channel", track.artistName)
        assertEquals(2710, track.durationSeconds)
        assertEquals("https://i.ytimg.com/vi/pod_123/hqdefault.jpg", track.thumbnailUrl)

        val lockupObj = json.parseToJsonElement(
            """
            {
              "contentId": "PLabc_999",
              "contentType": "LOCKUP_CONTENT_TYPE_PLAYLIST",
              "metadata": {
                "lockupMetadataViewModel": {
                  "title": { "content": "Best Acoustic Mix" },
                  "metadata": {
                    "contentMetadataViewModel": {
                      "metadataRows": [
                        { "metadataParts": [{ "text": { "content": "Curator" } }] },
                        { "metadataParts": [{ "text": { "content": "120 videos" } }] }
                      ]
                    }
                  }
                }
              },
              "contentImage": { "url": "https://i.ytimg.com/pl.jpg" }
            }
            """.trimIndent(),
        ).jsonObject
        val pl = InnerTubeClient.parseWwwLockupPlaylist(lockupObj)
        assertNotNull(pl)
        assertEquals("VLPLabc_999", pl.browseId)
        assertEquals("Best Acoustic Mix", pl.title)
        assertEquals("Curator · 120 videos", pl.subtitle)
        assertEquals("PLAYLIST", pl.kind)

        val legacyPlObj = json.parseToJsonElement(
            """
            {
              "playlistId": "PLlegacy_1",
              "title": { "simpleText": "Classic Rock Hits" },
              "shortBylineText": { "runs": [{ "text": "Rock FM" }] },
              "videoCount": "250"
            }
            """.trimIndent(),
        ).jsonObject
        val legacyPl = InnerTubeClient.parseWwwPlaylistRenderer(legacyPlObj)
        assertNotNull(legacyPl)
        assertEquals("VLPLlegacy_1", legacyPl.browseId)
        assertEquals("Classic Rock Hits", legacyPl.title)
        assertTrue(legacyPl.subtitle.contains("250 videos"))
    }

    @Test
    fun detectsPlaylistUrlVsKeywordAndUsesPlaylistSearchParams() {
        assertEquals("EgeKAQQoAEAB", SearchFilter.PLAYLIST.params)

        // Keywords must NOT be mistaken for playlist IDs
        assertNull(InnerTubeClient.detectPlaylistIdStrict("lofi"))
        assertNull(InnerTubeClient.detectPlaylistIdStrict("nhac tre chill"))
        assertNull(InnerTubeClient.detectPlaylistIdStrict("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))

        // Playlist URLs and explicit IDs MUST be detected
        assertEquals(
            "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
            InnerTubeClient.detectPlaylistIdStrict("https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"),
        )
        assertEquals(
            "PL1234567890abcd",
            InnerTubeClient.detectPlaylistIdStrict("VLPL1234567890abcd"),
        )
        assertEquals(
            "OLAK5uy_k9x8y7z654321",
            InnerTubeClient.detectPlaylistIdStrict("OLAK5uy_k9x8y7z654321"),
        )
        assertEquals("LM", InnerTubeClient.detectPlaylistIdStrict("LM"))
    }

    @Test
    fun parsesYoutubeAutocompleteJsonpPayload() {
        val raw = """window.google.ac.h(["lofi",[["lofi chill",0,[512]],["lofi study beats",0,[512]],["lofi chill",0,[512]]]])"""
        val suggestions = InnerTubeClient.parseYoutubeSuggestPayload(raw)
        assertEquals(listOf("lofi chill", "lofi study beats"), suggestions)
        assertTrue(InnerTubeClient.parseYoutubeSuggestPayload("invalid").isEmpty())
    }

    @Test
    fun reranksExactAndVietnameseNormalizedMatchesFirst() {
        val list = listOf(
            RemoteTrack("v1", null, "Top 100 Nhac Tre Remix", "Various", "5:00", 300),
            RemoteTrack("v2", null, "Cắt Đôi Nỗi Sầu (Lofi)", "Tăng Duy Tân", "3:20", 200),
            RemoteTrack("v3", null, "Cắt Đôi Nỗi Sầu", "Tăng Duy Tân", "3:10", 190),
        )
        val reranked = InnerTubeClient.rerankSearchTracks("cat doi noi sau", list)
        assertEquals(listOf("v3", "v2", "v1"), reranked.map { it.videoId })
    }

    @Test
    fun distinguishesUserCreatedAndSavedLibraryPlaylists() {
        val createdJson = json.parseToJsonElement(
            """
            {
              "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL_OWN_1" } },
              "title": { "runs": [{ "text": "My Coding Mix" }] },
              "subtitle": { "runs": [{ "text": "24 songs" }] },
              "menu": {
                "menuRenderer": {
                  "items": [
                    { "menuNavigationItemRenderer": { "navigationEndpoint": { "playlistEditEndpoint": { "playlistId": "PL_OWN_1" } } } }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject
        val created = InnerTubeClient.parseLibraryPlaylistTwoRow(createdJson)
        assertNotNull(created)
        assertEquals("PL_OWN_1", created.id)
        assertTrue(created.isEditable)

        val savedJson = json.parseToJsonElement(
            """
            {
              "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPL_SAVED_9" } },
              "title": { "runs": [{ "text": "Lofi Girl Chill" }] },
              "subtitle": {
                "runs": [
                  { "text": "Playlist" },
                  { "text": " • " },
                  { "text": "Lofi Girl", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCSJ4gkVC6NrvII8umztf0Ow" } } },
                  { "text": " • 200 songs" }
                ]
              },
              "menu": {
                "menuRenderer": {
                  "items": [
                    { "toggleMenuServiceItemRenderer": { "defaultIcon": { "iconType": "LIBRARY_SAVED" } } }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject
        val saved = InnerTubeClient.parseLibraryPlaylistTwoRow(savedJson)
        assertNotNull(saved)
        assertEquals("PL_SAVED_9", saved.id)
        assertFalse(saved.isEditable)

        val savedListRowJson = json.parseToJsonElement(
            """
            {
              "navigationEndpoint": { "browseEndpoint": { "browseId": "VLOLAK5uy_album_1" } },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Saved Album Playlist" }] } } },
                { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Channel X · 18 songs" }] } } }
              ]
            }
            """.trimIndent(),
        ).jsonObject
        val savedRow = InnerTubeClient.parseLibraryPlaylistListItem(savedListRowJson)
        assertNotNull(savedRow)
        assertFalse(savedRow.isEditable)
    }

    @Test
    fun normalizesGoogleAndYoutubeThumbnailSizesForListsAndPlayer() {
        assertEquals(
            "https://lh3.googleusercontent.com/abc123=w120-h120-l90-rj",
            normalizeThumbnailUrl("//lh3.googleusercontent.com/abc123=w1200-h1200-l90-rj", targetPx = 120),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/abc123=w544-h544-l90-rj",
            normalizeThumbnailUrl("https://lh3.googleusercontent.com/abc123=w120-h120", targetPx = 544),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg",
            normalizeThumbnailUrl("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", targetPx = 120),
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            normalizeThumbnailUrl("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", targetPx = 544),
        )
    }

    @Test
    fun extractPlaylistPageScopeNodesPrioritizesSpecificContainersInOrder() {
        val page0Root = json.parseToJsonElement(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "secondaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicPlaylistShelfRenderer": {
                            "playlistId": "PL_MAIN",
                            "contents": [{ "id": "track_1" }, { "id": "track_2" }]
                          }
                        },
                        {
                          "musicShelfRenderer": {
                            "title": { "runs": [{ "text": "Recommended songs" }] },
                            "contents": [{ "id": "rec_1" }]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val page0Scopes = InnerTubeClient.extractPlaylistPageScopeNodes(page0Root, page = 0)
        assertEquals(1, page0Scopes.size)
        assertEquals("PL_MAIN", page0Scopes.first()["playlistId"]?.jsonPrimitive?.content)

        val page1Continuation = json.parseToJsonElement(
            """
            {
              "continuationContents": {
                "musicPlaylistShelfContinuation": {
                  "marker": "primary_continuation",
                  "contents": [{ "id": "track_101" }]
                }
              },
              "onResponseReceivedActions": [
                {
                  "appendContinuationItemsAction": {
                    "marker": "fallback_action"
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val page1Scopes = InnerTubeClient.extractPlaylistPageScopeNodes(page1Continuation, page = 1)
        assertEquals(1, page1Scopes.size)
        assertEquals("primary_continuation", page1Scopes.first()["marker"]?.jsonPrimitive?.content)

        val fallbackActionOnly = json.parseToJsonElement(
            """
            {
              "onResponseReceivedActions": [
                {
                  "appendContinuationItemsAction": {
                    "marker": "fallback_action",
                    "continuationItems": [{ "id": "track_201" }]
                  }
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject

        val fallbackScopes = InnerTubeClient.extractPlaylistPageScopeNodes(fallbackActionOnly, page = 2)
        assertEquals(1, fallbackScopes.size)
        assertEquals("fallback_action", fallbackScopes.first()["marker"]?.jsonPrimitive?.content)
    }

    @Test
    fun parsesYouTubeHistoryPageWithPercentDurationWatchedAndLockupFallback() {
        val historyPayload = json.parseToJsonElement(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "videoRenderer": {
                                        "videoId": "vid_hist_1",
                                        "title": { "runs": [{ "text": "Truyện Đêm Khuya Tập 1" }] },
                                        "ownerText": { "runs": [{ "text": "Kênh Truyện Hay" }] },
                                        "lengthText": { "simpleText": "10:00" },
                                        "thumbnail": { "thumbnails": [{ "url": "//i.ytimg.com/vi/vid_hist_1/hqdefault.jpg" }] },
                                        "thumbnailOverlays": [
                                          { "thumbnailOverlayResumePlaybackRenderer": { "percentDurationWatched": 64 } }
                                        ]
                                      }
                                    },
                                    {
                                      "lockupViewModel": {
                                        "contentId": "vid_hist_2",
                                        "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                        "metadata": {
                                          "lockupMetadataViewModel": {
                                            "title": { "content": "Podcast Sáng Chủ Nhật" },
                                            "metadata": {
                                              "contentMetadataViewModel": {
                                                "metadataRows": [
                                                  { "metadataParts": [{ "text": { "content": "Podcaster A" } }] }
                                                ]
                                              }
                                            }
                                          }
                                        },
                                        "contentImage": {
                                          "thumbnailViewModel": {
                                            "image": { "sources": [{ "url": "https://i.ytimg.com/vi/vid_hist_2/hqdefault.jpg" }] },
                                            "overlays": [
                                              {
                                                "thumbnailOverlayBadgeViewModel": {
                                                  "thumbnailBadges": [
                                                    { "thumbnailBadgeViewModel": { "text": "4:00" } }
                                                  ]
                                                }
                                              },
                                              {
                                                "thumbnailBottomOverlayViewModel": {
                                                  "progressBar": {
                                                    "thumbnailOverlayProgressBarViewModel": { "startPercent": 35 }
                                                  }
                                                }
                                              }
                                            ]
                                          }
                                        }
                                      }
                                    },
                                    {
                                      "continuationItemRenderer": {
                                        "continuationEndpoint": {
                                          "continuationCommand": { "token": "FEHISTORY_CONT_2" }
                                        }
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val page = InnerTubeClient.parseYouTubeHistoryPage(historyPayload)
        assertEquals("FEHISTORY_CONT_2", page.nextContinuation)
        assertEquals(2, page.items.size)

        val first = page.items[0]
        assertEquals("vid_hist_1", first.videoId)
        assertEquals("Truyện Đêm Khuya Tập 1", first.title)
        assertEquals(600_000L, first.durationMs)
        assertEquals(64, first.percentDurationWatched)
        assertEquals(384_000L, first.watchedPositionMs)

        val second = page.items[1]
        assertEquals("vid_hist_2", second.videoId)
        assertEquals("Podcast Sáng Chủ Nhật", second.title)
        assertEquals(240_000L, second.durationMs)
        assertEquals(35, second.percentDurationWatched)
        assertEquals(84_000L, second.watchedPositionMs)
    }

    @Test
    fun extractsPlaybackStartSecondsFromPlayerConfig() {
        val numericStart = json.parseToJsonElement(
            """
            {
              "playerConfig": {
                "playbackStartConfig": {
                  "startSeconds": 142.5
                }
              }
            }
            """.trimIndent(),
        ).jsonObject
        assertEquals(142_500L, InnerTubeClient.extractPlaybackStartMs(numericStart))

        val stringStart = json.parseToJsonElement(
            """
            {
              "playerConfig": {
                "playbackStartConfig": {
                  "startSeconds": "95"
                }
              }
            }
            """.trimIndent(),
        ).jsonObject
        assertEquals(95_000L, InnerTubeClient.extractPlaybackStartMs(stringStart))

        val zeroStart = json.parseToJsonElement(
            """
            {
              "playerConfig": {
                "playbackStartConfig": {
                  "startSeconds": 0
                }
              }
            }
            """.trimIndent(),
        ).jsonObject
        assertEquals(0L, InnerTubeClient.extractPlaybackStartMs(zeroStart))
    }

    @Test
    fun parsesHomeFeedWithoutFakeThreeThirtyAndExtractsChannelViewsAndContinuation() {
        val homePayload = json.parseToJsonElement(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "richGridRenderer": {
                            "contents": [
                              {
                                "richItemRenderer": {
                                  "content": {
                                    "videoRenderer": {
                                      "videoId": "home_v1",
                                      "title": { "runs": [{ "text": "Podcast Kinh Tế Tập 12" }] },
                                      "ownerText": { "runs": [{ "text": "Spiderum" }] },
                                      "shortViewCountText": { "simpleText": "140K views" },
                                      "lengthText": { "simpleText": "28:15" }
                                    }
                                  }
                                }
                              },
                              {
                                "richItemRenderer": {
                                  "content": {
                                    "lockupViewModel": {
                                      "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                      "contentId": "home_v2",
                                      "metadata": {
                                        "lockupMetadataViewModel": {
                                          "title": { "content": "Mix Lofi Không Lời" },
                                          "metadata": {
                                            "contentMetadataViewModel": {
                                              "metadataRows": [
                                                { "metadataParts": [{ "text": { "content": "Lofi Radio" } }, { "text": { "content": "50K views" } }] }
                                              ]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }
                                }
                              },
                              {
                                "continuationItemRenderer": {
                                  "continuationEndpoint": {
                                    "continuationCommand": { "token": "HOME_PAGE_2_CONT" }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val page = InnerTubeClient.parseHomeFeedPage(homePayload, "FEwhat_to_watch")
        assertEquals("HOME_PAGE_2_CONT", page.continuationToken)
        assertEquals(2, page.tracks.size)

        val first = page.tracks[0]
        assertEquals("home_v1", first.videoId)
        assertEquals("Spiderum • 140K views", first.artistName)
        assertEquals("28:15", first.duration)
        assertEquals(28 * 60 + 15, first.durationSeconds)

        // Absent duration MUST remain empty / 0, NEVER hardcoded "3:30" or 210
        val second = page.tracks[1]
        assertEquals("home_v2", second.videoId)
        assertEquals("Lofi Radio • 50K views", second.artistName)
        assertEquals("", second.duration)
        assertEquals(0, second.durationSeconds)
        assertFalse(page.tracks.any { it.duration == "3:30" || it.durationSeconds == 210 })
    }

    @Test
    fun parsesUpNextPanelTracksExcludingSeed() {
        val nextPayload = json.parseToJsonElement(
            """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [
                        {
                          "tabRenderer": {
                            "content": {
                              "musicQueueRenderer": {
                                "content": {
                                  "playlistPanelRenderer": {
                                    "contents": [
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "seed_vid",
                                          "title": { "runs": [{ "text": "Current Seed" }] },
                                          "longBylineText": { "runs": [{ "text": "Hoàng Dũng" }] },
                                          "lengthText": { "runs": [{ "text": "4:12" }] }
                                        }
                                      },
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "upnext_1",
                                          "title": { "runs": [{ "text": "Nàng Thơ" }] },
                                          "longBylineText": { "runs": [{ "text": "Hoàng Dũng" }] },
                                          "lengthText": { "runs": [{ "text": "4:14" }] }
                                        }
                                      },
                                      {
                                        "playlistPanelVideoRenderer": {
                                          "videoId": "upnext_2",
                                          "title": { "runs": [{ "text": "Đoạn Kết Mới" }] },
                                          "shortBylineText": { "runs": [{ "text": "Hoàng Dũng" }] },
                                          "lengthText": { "runs": [{ "text": "4:50" }] }
                                        }
                                      }
                                    ]
                                  }
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val upNext = InnerTubeClient.parseUpNextTracksFromRoot(nextPayload, seedVideoId = "seed_vid")
        assertEquals(listOf("upnext_1", "upnext_2"), upNext.map { it.videoId })
        assertEquals("4:14", upNext[0].duration)
        assertEquals(254, upNext[0].durationSeconds)
    }
}
