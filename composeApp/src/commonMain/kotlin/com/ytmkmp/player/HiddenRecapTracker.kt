package com.ytmkmp.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ytmkmp.auth.AuthSession
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform bridge used by [HiddenRecapTrackerController] to drive the muted hidden WebView
 * (Android) or lightweight no-op stub (Desktop).
 */
interface HiddenRecapWebBridge {
    fun syncCookies(session: AuthSession)
    fun loadUrl(url: String)
    fun evaluateJavascript(script: String)
}

/**
 * Pure Kotlin state machine coordinating the hidden authenticated YouTube Music WebView so
 * Google/YouTube receives genuine browser playback + watchtime telemetry for YouTube Recap
 * while ExoPlayer/vlcj plays the primary audio stream.
 */
class HiddenRecapTrackerController(
    private val bridge: HiddenRecapWebBridge,
) {
    private var activeSession: AuthSession? = null

    var activeVideoId: String? = null
        private set

    var currentUrl: String = ABOUT_BLANK
        private set

    var isPlaying: Boolean = false
        private set

    var lastSyncedPositionMs: Long = 0L
        private set

    var pageLoaded: Boolean = false
        private set

    var usingWwwFallback: Boolean = false
        private set

    private var lastSyncClockMs: Long = 0L

    val hasAuthCookie: Boolean
        get() = activeSession?.hasRequiredCookies == true

    fun updateSession(session: AuthSession?) {
        val valid = session?.takeIf { it.hasRequiredCookies }
        activeSession = valid
        if (valid == null) {
            release()
        } else {
            bridge.syncCookies(valid)
        }
    }

    fun onTrackPlaying(
        videoId: String,
        positionMs: Long,
        isDemoTrack: Boolean = false,
        nowMs: Long = 0L,
    ): Boolean {
        val session = activeSession?.takeIf { it.hasRequiredCookies } ?: return false
        if (videoId.isBlank() || isDemoTrack) return false

        val safePosMs = positionMs.coerceAtLeast(0L)
        if (activeVideoId != videoId || currentUrl == ABOUT_BLANK) {
            bridge.syncCookies(session)
            activeVideoId = videoId
            usingWwwFallback = false
            currentUrl = "$WATCH_URL_PREFIX$videoId"
            isPlaying = true
            lastSyncedPositionMs = safePosMs
            lastSyncClockMs = nowMs
            pageLoaded = false
            bridge.loadUrl(currentUrl)
        } else {
            isPlaying = true
            lastSyncedPositionMs = safePosMs
            if (nowMs > 0L) lastSyncClockMs = nowMs
            if (pageLoaded) {
                bridge.evaluateJavascript(
                    buildSyncScript(positionMs = safePosMs, shouldPlay = true, forceSeek = false),
                )
            }
        }
        return true
    }

    fun onPageFinished(loadedUrl: String?) {
        if (!hasAuthCookie || activeVideoId == null) return
        if (loadedUrl.isNullOrBlank() || loadedUrl == ABOUT_BLANK) return
        pageLoaded = true
        bridge.evaluateJavascript(
            buildInitMuteAndLowQualityScript(
                initialPositionMs = lastSyncedPositionMs,
                shouldPlay = isPlaying,
            ),
        )
    }

    fun onSeekTo(positionMs: Long) {
        if (!hasAuthCookie || activeVideoId == null) return
        val safePosMs = positionMs.coerceAtLeast(0L)
        lastSyncedPositionMs = safePosMs
        if (pageLoaded) {
            bridge.evaluateJavascript(
                buildSyncScript(positionMs = safePosMs, shouldPlay = isPlaying, forceSeek = true),
            )
        }
    }

    fun onPeriodicPositionUpdate(positionMs: Long, isPlayingNow: Boolean, nowMs: Long) {
        if (!hasAuthCookie || activeVideoId == null) return
        val safePosMs = positionMs.coerceAtLeast(0L)
        val stateChanged = isPlayingNow != isPlaying
        val intervalElapsed = (nowMs - lastSyncClockMs) >= PERIODIC_SYNC_INTERVAL_MS
        if (!stateChanged && !intervalElapsed) return

        isPlaying = isPlayingNow
        lastSyncedPositionMs = safePosMs
        lastSyncClockMs = nowMs
        if (pageLoaded) {
            bridge.evaluateJavascript(
                buildSyncScript(positionMs = safePosMs, shouldPlay = isPlayingNow, forceSeek = false),
            )
        }
    }

    fun onPaused(positionMs: Long) {
        if (!hasAuthCookie || activeVideoId == null) return
        val safePosMs = positionMs.coerceAtLeast(0L)
        isPlaying = false
        lastSyncedPositionMs = safePosMs
        if (pageLoaded) {
            bridge.evaluateJavascript(
                buildSyncScript(positionMs = safePosMs, shouldPlay = false, forceSeek = false),
            )
        }
    }

    fun triggerWwwFallback(): Boolean {
        val session = activeSession?.takeIf { it.hasRequiredCookies } ?: return false
        val vid = activeVideoId ?: return false
        if (usingWwwFallback) return false
        usingWwwFallback = true
        pageLoaded = false
        currentUrl = "$WWW_WATCH_URL_PREFIX$vid"
        bridge.syncCookies(session)
        bridge.loadUrl(currentUrl)
        return true
    }

    fun release() {
        onStoppedOrCleared()
    }

    fun onStoppedOrCleared() {
        activeVideoId = null
        usingWwwFallback = false
        isPlaying = false
        pageLoaded = false
        lastSyncedPositionMs = 0L
        lastSyncClockMs = 0L
        if (currentUrl != ABOUT_BLANK) {
            currentUrl = ABOUT_BLANK
            bridge.loadUrl(ABOUT_BLANK)
        }
    }

    companion object {
        const val ABOUT_BLANK = "about:blank"
        const val WATCH_URL_PREFIX = "https://music.youtube.com/watch?v="
        const val WWW_WATCH_URL_PREFIX = "https://www.youtube.com/watch?v="
        const val PERIODIC_SYNC_INTERVAL_MS = 10_000L
        const val SEEK_DRIFT_TOLERANCE_SEC = 2.5
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun buildInitMuteAndLowQualityScript(
            initialPositionMs: Long,
            shouldPlay: Boolean,
        ): String {
            val targetSec = (initialPositionMs.coerceAtLeast(0L) / 1000.0)
            val playExpr = if (shouldPlay) {
                """
                if (player && typeof player.playVideo === 'function') player.playVideo();
                if (v.paused) {
                  v.play && v.play().catch(function(){});
                  var lgPlay = document.querySelector('.ytp-large-play-button');
                  if (lgPlay && typeof lgPlay.click === 'function') lgPlay.click();
                  var ytmPlay = document.querySelector('ytmusic-player-bar #play-pause-button');
                  if (ytmPlay && typeof ytmPlay.click === 'function') {
                    var lbl = (ytmPlay.getAttribute('aria-label') || ytmPlay.getAttribute('title') || '').toLowerCase();
                    if (lbl.indexOf('pause') === -1 && lbl.indexOf('tạm dừng') === -1) ytmPlay.click();
                  }
                }
                """.trimIndent()
            } else {
                """
                if (player && typeof player.pauseVideo === 'function') player.pauseVideo();
                v.pause && v.pause();
                """.trimIndent()
            }
            return """
                (function() {
                  function applyGuard() {
                    try {
                      var skipSelectors = [
                        '.ytp-ad-skip-button',
                        '.ytp-skip-ad-button',
                        '.ytp-ad-skip-button-modern',
                        'ytmusic-you-there-renderer button',
                        'yt-confirm-dialog-renderer #confirm-button',
                        'tp-yt-paper-dialog button[aria-label]'
                      ];
                      for (var s = 0; s < skipSelectors.length; s++) {
                        var btn = document.querySelector(skipSelectors[s]);
                        if (btn && typeof btn.click === 'function') { btn.click(); }
                      }
                      var player = document.getElementById('movie_player');
                      if (player) {
                        if (typeof player.mute === 'function') player.mute();
                        if (typeof player.setVolume === 'function') player.setVolume(0);
                        if (typeof player.setPlaybackQualityRange === 'function') player.setPlaybackQualityRange('tiny', 'tiny');
                        if (typeof player.setPlaybackQuality === 'function') player.setPlaybackQuality('tiny');
                      }
                      var videos = document.querySelectorAll('video, audio');
                      for (var i = 0; i < videos.length; i++) {
                        var v = videos[i];
                        v.muted = true;
                        v.volume = 0;
                        v.playsInline = true;
                      }
                    } catch (e) {}
                  }
                  applyGuard();
                  try {
                    var player = document.getElementById('movie_player');
                    var mainVid = document.querySelector('video');
                    if (mainVid) {
                      if ($targetSec > $SEEK_DRIFT_TOLERANCE_SEC && Math.abs((mainVid.currentTime || 0) - $targetSec) > $SEEK_DRIFT_TOLERANCE_SEC) {
                        mainVid.currentTime = $targetSec;
                      }
                      var v = mainVid;
                      $playExpr
                    } else if (${if (shouldPlay) "true" else "false"}) {
                      if (player && typeof player.playVideo === 'function') player.playVideo();
                    }
                  } catch (e) {}
                  if (!window.__ycubeMuteGuard) {
                    window.__ycubeMuteGuard = setInterval(applyGuard, 1500);
                  }
                })();
            """.trimIndent()
        }

        fun buildSyncScript(
            positionMs: Long,
            shouldPlay: Boolean,
            forceSeek: Boolean,
        ): String {
            val targetSec = (positionMs.coerceAtLeast(0L) / 1000.0)
            val seekExpr = if (forceSeek) {
                "if (Math.abs((v.currentTime || 0) - $targetSec) > 0.25) { v.currentTime = $targetSec; }"
            } else {
                "if (Math.abs((v.currentTime || 0) - $targetSec) > $SEEK_DRIFT_TOLERANCE_SEC) { v.currentTime = $targetSec; }"
            }
            val playExpr = if (shouldPlay) {
                """
                if (player && typeof player.playVideo === 'function' && v.paused) player.playVideo();
                if (v.paused) { v.play && v.play().catch(function(){}); }
                """.trimIndent()
            } else {
                """
                if (player && typeof player.pauseVideo === 'function') player.pauseVideo();
                v.pause && v.pause();
                """.trimIndent()
            }
            return """
                (function() {
                  try {
                    var player = document.getElementById('movie_player');
                    if (player && typeof player.mute === 'function') player.mute();
                    var v = document.querySelector('video');
                    if (v) {
                      v.muted = true;
                      v.volume = 0;
                      $seekExpr
                      $playExpr
                    }
                  } catch (e) {}
                })();
            """.trimIndent()
        }

        fun buildPlaybackProbeScript(): String = """
            (function() {
              try {
                var v = document.querySelector('video');
                var p = document.getElementById('movie_player');
                var state = (p && typeof p.getPlayerState === 'function') ? p.getPlayerState() : -99;
                return JSON.stringify({
                  hasVideo: !!v,
                  paused: v ? !!v.paused : true,
                  muted: v ? !!v.muted : false,
                  currentTime: v ? Number((v.currentTime || 0).toFixed(2)) : -1,
                  duration: v ? Number((v.duration || 0).toFixed(2)) : -1,
                  readyState: v ? (v.readyState || 0) : 0,
                  playerState: state,
                  href: (location && location.href) ? location.href : ''
                });
              } catch (e) {
                return JSON.stringify({ error: String(e) });
              }
            })();
        """.trimIndent()
    }
}

@Composable
expect fun HiddenRecapTrackerHost(
    session: AuthSession?,
    playerState: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    modifier: Modifier = Modifier,
)
