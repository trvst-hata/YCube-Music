package com.ytmkmp

import com.ytmkmp.auth.AuthSession
import com.ytmkmp.player.HiddenRecapTrackerController
import com.ytmkmp.player.HiddenRecapWebBridge
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HiddenRecapTrackerTest {

    private class FakeWebBridge : HiddenRecapWebBridge {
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
            "__Secure-3PAPISID" to "sap_test_123",
            "SID" to "sid_test_456",
            "__Secure-3PSID" to "psid_test_789",
        ),
    )

    @Test
    fun unauthenticatedSessionNeverLoadsWatchUrlOrInjectsJs() {
        // Arrange
        val bridge = FakeWebBridge()
        val tracker = HiddenRecapTrackerController(bridge)
        tracker.updateSession(null)

        // Act
        val started = tracker.onTrackPlaying("fJ9rUzIMcZQ", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L)
        tracker.onSeekTo(30_000L)
        tracker.onPeriodicPositionUpdate(positionMs = 45_000L, isPlayingNow = true, nowMs = 20_000L)
        tracker.updateSession(AuthSession(cookies = emptyMap()))

        // Assert
        assertFalse(started)
        assertFalse(tracker.hasAuthCookie)
        assertTrue(bridge.syncedSessions.isEmpty())
        assertTrue(bridge.loadedUrls.isEmpty())
        assertTrue(bridge.evaluatedScripts.isEmpty())
    }

    @Test
    fun authenticatedPlaybackLoadsMusicWatchUrlMutesAndLowersQualityOnPageFinished() {
        // Arrange
        val bridge = FakeWebBridge()
        val tracker = HiddenRecapTrackerController(bridge)
        val session = validAuthSession()
        tracker.updateSession(session)

        // Act
        val started = tracker.onTrackPlaying("abc12345678", positionMs = 5_000L, isDemoTrack = false, nowMs = 1_000L)
        tracker.onPageFinished("https://music.youtube.com/watch?v=abc12345678")

        // Assert
        assertTrue(started)
        assertTrue(tracker.hasAuthCookie)
        assertTrue(tracker.pageLoaded)
        assertEquals("abc12345678", tracker.activeVideoId)
        assertEquals(listOf("https://music.youtube.com/watch?v=abc12345678"), bridge.loadedUrls)
        assertTrue(bridge.syncedSessions.isNotEmpty())
        assertEquals(1, bridge.evaluatedScripts.size)
        val initJs = bridge.evaluatedScripts.single()
        assertTrue(initJs.contains("v.muted = true"))
        assertTrue(initJs.contains("v.volume = 0"))
        assertTrue(initJs.contains("setPlaybackQualityRange('tiny', 'tiny')"))
    }

    @Test
    fun seekAndPeriodic10sSyncUpdateVideoCurrentTimeAndPauseState() {
        // Arrange
        val bridge = FakeWebBridge()
        val tracker = HiddenRecapTrackerController(bridge)
        tracker.updateSession(validAuthSession())
        tracker.onTrackPlaying("track_999999", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L)
        tracker.onPageFinished("https://music.youtube.com/watch?v=track_999999")
        bridge.evaluatedScripts.clear()

        // Act 1: Seek jumps immediately
        tracker.onSeekTo(45_000L)
        // Act 2: Update at +5s (<10s) is throttled when state unchanged
        tracker.onPeriodicPositionUpdate(50_000L, isPlayingNow = true, nowMs = 6_000L)
        // Act 3: Update at +10s syncs
        tracker.onPeriodicPositionUpdate(55_000L, isPlayingNow = true, nowMs = 11_000L)
        // Act 4: Pause injects pause()
        tracker.onPaused(56_000L)

        // Assert
        assertEquals(3, bridge.evaluatedScripts.size)
        assertTrue(bridge.evaluatedScripts[0].contains("45.0"))
        assertTrue(bridge.evaluatedScripts[0].contains("v.play"))
        assertTrue(bridge.evaluatedScripts[1].contains("55.0"))
        assertTrue(bridge.evaluatedScripts[2].contains("v.pause"))
        assertFalse(tracker.isPlaying)
        assertEquals(56_000L, tracker.lastSyncedPositionMs)
    }

    @Test
    fun releaseAndLogoutLoadAboutBlankToFreeRamAndBattery() {
        // Arrange
        val bridge = FakeWebBridge()
        val tracker = HiddenRecapTrackerController(bridge)
        tracker.updateSession(validAuthSession())
        tracker.onTrackPlaying("vid_rel_001", positionMs = 10_000L, isDemoTrack = false, nowMs = 1_000L)

        // Act 1: Explicit release loads about:blank
        tracker.release()

        // Assert 1
        assertEquals(listOf("https://music.youtube.com/watch?v=vid_rel_001", "about:blank"), bridge.loadedUrls)
        assertNull(tracker.activeVideoId)
        assertEquals("about:blank", tracker.currentUrl)
        assertFalse(tracker.isPlaying)

        // Act 2: Play again then clear session (logout) -> must unload to about:blank
        tracker.onTrackPlaying("vid_rel_002", positionMs = 0L, isDemoTrack = false, nowMs = 5_000L)
        tracker.updateSession(null)

        // Assert 2
        assertEquals("about:blank", bridge.loadedUrls.last())
        assertNull(tracker.activeVideoId)
        assertFalse(tracker.hasAuthCookie)
    }

    @Test
    fun demoTracksAreIgnoredByHiddenRecapTracker() {
        // Arrange
        val bridge = FakeWebBridge()
        val tracker = HiddenRecapTrackerController(bridge)
        tracker.updateSession(validAuthSession())

        // Act
        val started = tracker.onTrackPlaying("d1", positionMs = 0L, isDemoTrack = true, nowMs = 1_000L)

        // Assert
        assertFalse(started)
        assertTrue(bridge.loadedUrls.isEmpty())
        assertTrue(bridge.evaluatedScripts.isEmpty())
    }

    @Test
    fun wwwFallbackSwitchesToYoutubeWatchUrlOnlyOnceAndResetsOnNewTrack() {
        val bridge = FakeWebBridge()
        val tracker = HiddenRecapTrackerController(bridge)
        tracker.updateSession(validAuthSession())

        tracker.onTrackPlaying("vid_fb_001", positionMs = 0L, isDemoTrack = false, nowMs = 1_000L)
        tracker.onPageFinished("https://music.youtube.com/watch?v=vid_fb_001")
        assertFalse(tracker.usingWwwFallback)
        assertEquals("https://music.youtube.com/watch?v=vid_fb_001", tracker.currentUrl)

        val switched = tracker.triggerWwwFallback()
        assertTrue(switched)
        assertTrue(tracker.usingWwwFallback)
        assertFalse(tracker.pageLoaded)
        assertEquals("https://www.youtube.com/watch?v=vid_fb_001", tracker.currentUrl)
        assertEquals("https://www.youtube.com/watch?v=vid_fb_001", bridge.loadedUrls.last())

        val secondAttempt = tracker.triggerWwwFallback()
        assertFalse(secondAttempt)

        tracker.onTrackPlaying("vid_fb_002", positionMs = 0L, isDemoTrack = false, nowMs = 20_000L)
        assertFalse(tracker.usingWwwFallback)
        assertEquals("https://music.youtube.com/watch?v=vid_fb_002", tracker.currentUrl)
    }
}
