package com.ytmkmp

import com.ytmkmp.player.BackgroundWebViewSpec
import com.ytmkmp.player.GenerationGuard
import com.ytmkmp.player.PlaybackQuality
import com.ytmkmp.player.WebViewAdBlockPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebViewPlaybackCoreTest {
    @Test
    fun adBlockPolicyAlwaysAllowsRecapWatchtimePlaybackQoeAndInnerTubeApis() {
        val criticalTelemetryUrls = listOf(
            "https://music.youtube.com/api/stats/watchtime?ns=yt&el=detailpage&docid=abc123&cpn=xyz",
            "https://www.youtube.com/api/stats/playback?ns=yt&docid=abc123",
            "https://music.youtube.com/api/stats/qoe?event=streamingstats&docid=abc123",
            "https://music.youtube.com/youtubei/v1/player?alt=json",
            "https://www.youtube.com/youtubei/v1/next?alt=json",
            "https://music.youtube.com/youtubei/v1/browse?alt=json",
            "https://rr3---sn-4g5ednsd.googlevideo.com/videoplayback?expire=1799999999&itag=251&mime=audio%2Fwebm",
        )
        for (url in criticalTelemetryUrls) {
            assertEquals(
                WebViewAdBlockPolicy.InterceptDecision.ALLOW,
                WebViewAdBlockPolicy.evaluate(url),
                "Critical telemetry / media URL MUST NOT be blocked: $url",
            )
        }
    }

    @Test
    fun adBlockPolicyBlocksKnownAdDomainsAndMidrollAdStreams() {
        val blockedUrls = listOf(
            "https://googleads.g.doubleclick.net/pagead/viewthroughconversion/12345",
            "https://pubads.g.doubleclick.net/gampad/ads?sz=640x480",
            "https://static.doubleclick.net/instream/ad_status.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googleadservices.com/pagead/conversion.js",
            "https://adservice.google.com/adsid/integrator.js",
            "https://www.youtube.com/pagead/lvz?ev=1",
            "https://www.youtube.com/get_midroll_info?ei=abc",
            "https://www.youtube.com/ptracking?video_id=abc&adformat=15_2_1",
            "https://rr1---sn-4g5e.googlevideo.com/videoplayback?itag=18&ctier=L&source=youtube",
            "https://rr1---sn-4g5e.googlevideo.com/videoplayback?itag=18&oad=1",
        )
        for (url in blockedUrls) {
            assertEquals(
                WebViewAdBlockPolicy.InterceptDecision.BLOCK_AD,
                WebViewAdBlockPolicy.evaluate(url),
                "Ad URL MUST be blocked with HTTP 204: $url",
            )
        }
    }

    @Test
    fun backgroundWebViewSpecEnforcesFullSizeDimensionsDocumentStartSpoofAndRuntimeBridge() {
        assertTrue(BackgroundWebViewSpec.MIN_WIDTH_DP >= 360)
        assertTrue(BackgroundWebViewSpec.MIN_HEIGHT_DP >= 202)
        assertEquals(1.0f, BackgroundWebViewSpec.ALPHA)
        assertTrue(BackgroundWebViewSpec.AUDIO_MODE_Z_INDEX < 0f)
        assertTrue(BackgroundWebViewSpec.VIDEO_MODE_Z_INDEX > 0f)
        assertTrue(BackgroundWebViewSpec.DOCUMENT_START_ORIGINS.contains("https://music.youtube.com"))
        assertTrue(BackgroundWebViewSpec.DOCUMENT_START_ORIGINS.contains("https://www.youtube.com"))
        assertTrue(BackgroundWebViewSpec.COOKIE_SYNC_DOMAINS.contains("https://accounts.google.com"))

        assertEquals(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            BackgroundWebViewSpec.buildWatchUrl("dQw4w9WgXcQ", videoMode = false),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            BackgroundWebViewSpec.buildWatchUrl("dQw4w9WgXcQ", videoMode = true),
        )

        val docStartJs = BackgroundWebViewSpec.buildDocumentStartVisibilitySpoofScript()
        assertTrue(docStartJs.contains("visibilityState"))
        assertTrue(docStartJs.contains("'hidden'") || docStartJs.contains("\"hidden\""))
        assertTrue(docStartJs.contains("visibilitychange"))
        assertTrue(docStartJs.contains("pagehide"))
        assertTrue(docStartJs.contains("freeze"))
        assertTrue(docStartJs.contains("stopImmediatePropagation"))

        val runtimeJs = BackgroundWebViewSpec.buildTier2PlayerRuntimeScript(
            generationId = 42L,
            initialGain = 0.60f,
            playbackSpeed = 1.25f,
            quality = PlaybackQuality.P720,
            videoOverlayActive = true,
        )
        assertTrue(runtimeJs.contains("window.__ycubeGen = 42"))
        assertTrue(runtimeJs.contains("AudioContext"))
        assertTrue(runtimeJs.contains("createGain"))
        assertTrue(runtimeJs.contains("ad-showing"))
        assertTrue(runtimeJs.contains("playbackRate = 16.0"))
        assertTrue(runtimeJs.contains("ytmusic-you-there-renderer"))
        assertTrue(runtimeJs.contains("setPlaybackQualityRange"))
        assertTrue(runtimeJs.contains("YCubeBridge.onMetadataReady"))
        assertTrue(runtimeJs.contains("YCubeBridge.onProgress"))
        assertTrue(runtimeJs.contains("YCubeBridge.onPlaybackStateChanged"))
        assertTrue(runtimeJs.contains("YCubeBridge.onTrackEnded"))
        assertTrue(runtimeJs.contains("YCubeBridge.onPlayerError"))
    }

    @Test
    fun generationGuardDropsStaleCallbacksAndDeduplicatesTrackEnded() {
        val guard = GenerationGuard()
        val g1 = guard.nextGeneration()
        assertTrue(guard.isCurrent(g1))

        val g2 = guard.nextGeneration()
        assertFalse(guard.isCurrent(g1), "Rapid skip must invalidate previous generation")
        assertTrue(guard.isCurrent(g2))
        assertFalse(guard.markEndedIfCurrent(g1))

        assertTrue(guard.markEndedIfCurrent(g2))
        assertFalse(guard.markEndedIfCurrent(g2), "Duplicate onTrackEnded in same generation must be ignored")
    }

    @Test
    fun playbackQualityMapsAllFivePresetsCleanly() {
        assertEquals(PlaybackQuality.AUTO, PlaybackQuality.fromKey(null))
        assertEquals(PlaybackQuality.AUTO, PlaybackQuality.fromKey("unknown"))
        for (q in PlaybackQuality.entries) {
            assertEquals(q, PlaybackQuality.fromKey(q.key))
        }
        assertEquals("hd1080", PlaybackQuality.P1080.ytQualityValue)
        assertEquals("hd720", PlaybackQuality.P720.ytQualityValue)
        assertEquals("large", PlaybackQuality.P480.ytQualityValue)
        assertEquals("medium", PlaybackQuality.P360.ytQualityValue)
    }
}
