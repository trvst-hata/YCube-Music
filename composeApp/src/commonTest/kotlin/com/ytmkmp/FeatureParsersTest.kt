package com.ytmkmp

import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.player.shouldAutoResumeProgress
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
        assertFalse(shouldAutoResumeProgress(positionMs = 195_000L, durationMs = 200_000L))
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
}
