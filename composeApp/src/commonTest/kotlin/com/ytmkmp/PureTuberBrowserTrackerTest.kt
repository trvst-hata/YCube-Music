package com.ytmkmp

import com.ytmkmp.auth.AuthSession
import com.ytmkmp.player.PureTuberBrowserBridge
import com.ytmkmp.player.PureTuberBrowserController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PureTuberBrowserTrackerTest {

    private class FakeBrowserBridge : PureTuberBrowserBridge {
        val syncedSessions = mutableListOf<AuthSession>()
        val loadedUrls = mutableListOf<String>()
        val evaluatedScripts = mutableListOf<String>()

        override fun syncCookies(session: AuthSession) {
            syncedSessions += session
        }

        override fun loadUrl(url: String) {
            loadedUrls += url
        }

        override fun evaluateJavascript(script: String) {
            evaluatedScripts += script
        }
    }

    private fun validAuthSession(): AuthSession = AuthSession(
        cookies = mapOf(
            "SAPISID" to "test_sapisid_value",
            "SID" to "test_sid_value",
        ),
        updatedAtMillis = 1_000L,
    )

    @Test
    fun sanitizeUserAgentStripsWebViewTokenAndFallbackHasNoWv() {
        val raw = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        val cleaned = PureTuberBrowserController.sanitizeUserAgent(raw)
        assertFalse(cleaned.contains("; wv"))
        assertFalse(PureTuberBrowserController.MOBILE_CHROME_USER_AGENT.contains("; wv"))
    }

    @Test
    fun unauthenticatedOrDemoTracksDoNotOpenBackgroundBrowser() {
        val bridge = FakeBrowserBridge()
        val controller = PureTuberBrowserController(bridge)

        val unauthStarted = controller.onTrackPlaying("abc12345678", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L)
        assertFalse(unauthStarted)
        assertFalse(controller.hasAuthCookie)
        assertTrue(bridge.loadedUrls.isEmpty())

        controller.updateSession(validAuthSession())
        val demoStarted = controller.onTrackPlaying("d1", positionMs = 0L, isDemoTrack = true, nowMs = 2_000L)
        assertFalse(demoStarted)
        assertTrue(bridge.loadedUrls.isEmpty())
    }

    @Test
    fun authenticatedTrackLoadsWatchUrlAndInjects1000msMuteAdSkipLoop() {
        val bridge = FakeBrowserBridge()
        val controller = PureTuberBrowserController(bridge)
        controller.updateSession(validAuthSession())

        val started = controller.onTrackPlaying("abc12345678", positionMs = 5_000L, isDemoTrack = false, nowMs = 1_000L)
        controller.onPageFinished("https://music.youtube.com/watch?v=abc12345678")

        assertTrue(started)
        assertTrue(controller.hasAuthCookie)
        assertTrue(controller.pageLoaded)
        assertEquals("abc12345678", controller.activeVideoId)
        assertEquals(listOf("https://music.youtube.com/watch?v=abc12345678"), bridge.loadedUrls)
        assertTrue(bridge.syncedSessions.isNotEmpty())
        assertEquals(1, bridge.evaluatedScripts.size)
        val loopJs = bridge.evaluatedScripts.single()
        assertTrue(loopJs.contains("setInterval"))
        assertTrue(loopJs.contains("1000"))
        assertTrue(loopJs.contains("muted = true"))
        assertTrue(loopJs.contains("volume = 0"))
        assertTrue(loopJs.contains("ad-showing"))
        assertTrue(loopJs.contains(".ytp-ad-skip-button"))
        assertTrue(loopJs.contains("3.0"))
        assertTrue(loopJs.contains("v.play"))
        assertTrue(loopJs.contains("v.pause"))
    }

    @Test
    fun seekPeriodicSyncAndPauseUpdateLoopState() {
        val bridge = FakeBrowserBridge()
        val controller = PureTuberBrowserController(bridge)
        controller.updateSession(validAuthSession())
        controller.onTrackPlaying("track_999999", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L)
        controller.onPageFinished("https://music.youtube.com/watch?v=track_999999")
        bridge.evaluatedScripts.clear()

        controller.onSeekTo(45_000L)
        // Update at +2s (<5s) throttled when playing state unchanged
        controller.onPeriodicPositionUpdate(47_000L, isPlayingNow = true, nowMs = 3_000L)
        // Update at +5s triggers sync
        controller.onPeriodicPositionUpdate(50_000L, isPlayingNow = true, nowMs = 6_000L)
        controller.onPaused(52_000L)

        assertEquals(3, bridge.evaluatedScripts.size)
        assertTrue(bridge.evaluatedScripts[0].contains("45.0"))
        assertTrue(bridge.evaluatedScripts[0].contains("__ycubeForceSeek = true"))
        assertTrue(bridge.evaluatedScripts[1].contains("50.0"))
        assertTrue(bridge.evaluatedScripts[2].contains("__ycubeTargetPlaying = false"))
        assertFalse(controller.isPlaying)
        assertEquals(52_000L, controller.lastSyncedPositionMs)
    }

    @Test
    fun mobileFallbackSwitchesToMYouTubeOnceAndResetsOnNewTrack() {
        val bridge = FakeBrowserBridge()
        val controller = PureTuberBrowserController(bridge)
        controller.updateSession(validAuthSession())

        controller.onTrackPlaying("vid_fb_001", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L)
        controller.onPageFinished("https://music.youtube.com/watch?v=vid_fb_001")
        assertFalse(controller.usingMobileFallback)
        assertEquals("https://music.youtube.com/watch?v=vid_fb_001", controller.currentUrl)

        val switched = controller.triggerMobileFallback()
        assertTrue(switched)
        assertTrue(controller.usingMobileFallback)
        assertFalse(controller.pageLoaded)
        assertEquals("https://m.youtube.com/watch?v=vid_fb_001", controller.currentUrl)
        assertEquals("https://m.youtube.com/watch?v=vid_fb_001", bridge.loadedUrls.last())

        val secondAttempt = controller.triggerMobileFallback()
        assertFalse(secondAttempt)

        controller.onTrackPlaying("vid_fb_002", positionMs = 0L, isDemoTrack = false, nowMs = 20_000L)
        assertFalse(controller.usingMobileFallback)
        assertEquals("https://music.youtube.com/watch?v=vid_fb_002", controller.currentUrl)
    }

    @Test
    fun releaseAndLogoutLoadAboutBlank() {
        val bridge = FakeBrowserBridge()
        val controller = PureTuberBrowserController(bridge)
        controller.updateSession(validAuthSession())
        controller.onTrackPlaying("vid_rel_001", positionMs = 10_000L, isDemoTrack = false, nowMs = 1_000L)

        controller.release()
        assertEquals(listOf("https://music.youtube.com/watch?v=vid_rel_001", "about:blank"), bridge.loadedUrls)
        assertNull(controller.activeVideoId)
        assertEquals("about:blank", controller.currentUrl)
        assertFalse(controller.isPlaying)

        controller.onTrackPlaying("vid_rel_002", positionMs = 0L, isDemoTrack = false, nowMs = 5_000L)
        controller.updateSession(null)
        assertEquals("about:blank", bridge.loadedUrls.last())
        assertNull(controller.activeVideoId)
        assertFalse(controller.hasAuthCookie)
    }

    @Test
    fun longVideosRouteDirectlyToMobileYoutubeWhileSongsStartOnMusicYoutube() {
        val bridge = FakeBrowserBridge()
        val controller = PureTuberBrowserController(bridge)
        controller.updateSession(validAuthSession())

        controller.onTrackPlaying("song_short_1", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L, durationSeconds = 210)
        assertEquals("https://music.youtube.com/watch?v=song_short_1", controller.currentUrl)
        assertFalse(controller.usingMobileFallback)

        controller.onTrackPlaying("podcast_long_1", positionMs = 0L, isDemoTrack = false, nowMs = 2_000L, durationSeconds = 1800)
        assertEquals("https://m.youtube.com/watch?v=podcast_long_1", controller.currentUrl)
        assertTrue(controller.usingMobileFallback)
    }
}
