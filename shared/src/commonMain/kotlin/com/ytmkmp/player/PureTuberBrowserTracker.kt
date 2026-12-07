package com.ytmkmp.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ytmkmp.auth.AuthSession
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform bridge for the Pure Tuber-style full-size background browser tracker.
 * Loads real YouTube Music / mobile YouTube pages behind the solid app canvas so Chromium
 * never throttles timers or `<video>` playback while audio stays muted and touches are blocked.
 */
interface PureTuberBrowserBridge {
    fun syncCookies(session: AuthSession)
    fun loadUrl(url: String)
    fun evaluateJavascript(script: String)
}

/**
 * Pure Kotlin state machine coordinating background browser lifecycle, 1000ms mute/ad-skip/seek
 * loop synchronization, mobile fallback (`m.youtube.com`), and RAM-freeing `about:blank` unload.
 */
class PureTuberBrowserController(
    private val bridge: PureTuberBrowserBridge,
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

    var usingMobileFallback: Boolean = false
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
        durationSeconds: Int = 0,
    ): Boolean {
        val session = activeSession?.takeIf { it.hasRequiredCookies } ?: return false
        if (videoId.isBlank() || isDemoTrack) return false

        val safePosMs = positionMs.coerceAtLeast(0L)
        if (activeVideoId != videoId || currentUrl == ABOUT_BLANK) {
            bridge.syncCookies(session)
            activeVideoId = videoId
            val preferMobileYouTube = durationSeconds >= LONG_VIDEO_THRESHOLD_SECONDS
            usingMobileFallback = preferMobileYouTube
            currentUrl = if (preferMobileYouTube) {
                "$MOBILE_FALLBACK_WATCH_URL_PREFIX$videoId"
            } else {
                "$MUSIC_WATCH_URL_PREFIX$videoId"
            }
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
                    buildTargetStateUpdateScript(positionMs = safePosMs, shouldPlay = true, forceSeek = false),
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
            buildPureTuberLoopScript(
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
                buildTargetStateUpdateScript(positionMs = safePosMs, shouldPlay = isPlaying, forceSeek = true),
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
                buildTargetStateUpdateScript(positionMs = safePosMs, shouldPlay = isPlayingNow, forceSeek = false),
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
                buildTargetStateUpdateScript(positionMs = safePosMs, shouldPlay = false, forceSeek = false),
            )
        }
    }

    fun triggerMobileFallback(): Boolean {
        val session = activeSession?.takeIf { it.hasRequiredCookies } ?: return false
        val vid = activeVideoId ?: return false
        if (usingMobileFallback) return false
        usingMobileFallback = true
        pageLoaded = false
        currentUrl = "$MOBILE_FALLBACK_WATCH_URL_PREFIX$vid"
        bridge.syncCookies(session)
        bridge.loadUrl(currentUrl)
        return true
    }

    fun release() {
        onStoppedOrCleared()
    }

    fun onStoppedOrCleared() {
        activeVideoId = null
        usingMobileFallback = false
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
        const val MUSIC_WATCH_URL_PREFIX = "https://music.youtube.com/watch?v="
        const val MOBILE_FALLBACK_WATCH_URL_PREFIX = "https://m.youtube.com/watch?v="
        const val LONG_VIDEO_THRESHOLD_SECONDS = 600
        const val MOBILE_CHROME_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val DRIFT_TOLERANCE_SEC = 3.0
        const val LOOP_INTERVAL_MS = 1_000L
        const val PERIODIC_SYNC_INTERVAL_MS = 5_000L

        fun sanitizeUserAgent(rawUa: String?): String {
            val cleaned = rawUa
                ?.replace("; wv)", ")")
                ?.replace("; wv ", " ")
                ?.trim()
                .orEmpty()
            return cleaned.ifEmpty { MOBILE_CHROME_USER_AGENT }
        }

        fun buildPureTuberLoopScript(
            initialPositionMs: Long,
            shouldPlay: Boolean,
        ): String {
            val targetSec = (initialPositionMs.coerceAtLeast(0L) / 1000.0)
            val playingFlag = if (shouldPlay) "true" else "false"
            return """
                (function() {
                  window.__ycubeTargetPlaying = $playingFlag;
                  window.__ycubeTargetSec = $targetSec;
                  window.__ycubeForceSeek = $targetSec > 1.0;

                  window.__ycubePureTuberTick = function() {
                    try {
                      var dismissSelectors = [
                        'ytmusic-you-there-renderer button',
                        'yt-confirm-dialog-renderer #confirm-button',
                        '.ytp-ad-overlay-close-button',
                        'tp-yt-paper-dialog button[aria-label]'
                      ];
                      for (var d = 0; d < dismissSelectors.length; d++) {
                        var db = document.querySelector(dismissSelectors[d]);
                        if (db && typeof db.click === 'function') db.click();
                      }

                      var player = document.getElementById('movie_player');
                      if (player) {
                        if (typeof player.mute === 'function') player.mute();
                        if (typeof player.setVolume === 'function') player.setVolume(0);
                        if (typeof player.setPlaybackQualityRange === 'function') player.setPlaybackQualityRange('tiny', 'tiny');
                        if (typeof player.setPlaybackQuality === 'function') player.setPlaybackQuality('tiny');
                      }

                      var mediaEls = document.querySelectorAll('video, audio');
                      for (var m = 0; m < mediaEls.length; m++) {
                        mediaEls[m].muted = true;
                        mediaEls[m].volume = 0;
                        mediaEls[m].playsInline = true;
                      }

                      var v = document.querySelector('video');
                      if (!v) {
                        if (window.__ycubeTargetPlaying && player && typeof player.playVideo === 'function') {
                          player.playVideo();
                        }
                        return;
                      }

                      var adShowing = !!(
                        document.querySelector('.ad-showing, .ad-interrupting') ||
                        (player && player.classList && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting')))
                      );
                      var skipSelectors = [
                        '.ytp-ad-skip-button',
                        '.ytp-skip-ad-button',
                        '.ytp-ad-skip-button-modern',
                        '.ytp-ad-skip-button-container button'
                      ];
                      for (var s = 0; s < skipSelectors.length; s++) {
                        var sb = document.querySelector(skipSelectors[s]);
                        if (sb && typeof sb.click === 'function') sb.click();
                      }
                      if (adShowing) {
                        if (isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.5) {
                          v.currentTime = v.duration;
                        }
                        v.playbackRate = 16;
                        if (v.paused && v.play) v.play().catch(function(){});
                        return;
                      }
                      if (v.playbackRate !== 1.0) {
                        v.playbackRate = 1.0;
                      }

                      if (window.__ycubeTargetPlaying) {
                        if (v.paused) {
                          if (player && typeof player.playVideo === 'function') player.playVideo();
                          v.play && v.play().catch(function(){});
                          var lgPlay = document.querySelector('.ytp-large-play-button');
                          if (lgPlay && typeof lgPlay.click === 'function') lgPlay.click();
                          var ariaPlay = document.querySelector('button[aria-label="Play"]');
                          if (ariaPlay && typeof ariaPlay.click === 'function') ariaPlay.click();
                          var ytmBtn = document.querySelector('ytmusic-player-bar #play-pause-button');
                          if (ytmBtn && typeof ytmBtn.click === 'function') {
                            var lbl = (ytmBtn.getAttribute('aria-label') || ytmBtn.getAttribute('title') || '').toLowerCase();
                            if (lbl.indexOf('pause') === -1 && lbl.indexOf('tạm dừng') === -1) ytmBtn.click();
                          }
                        }
                        var target = Number(window.__ycubeTargetSec || 0);
                        var cur = Number(v.currentTime || 0);
                        var dur = Number(v.duration || 0);
                        if (isFinite(dur) && dur > 1.0 && target > dur - 0.5) {
                          target = Math.max(0, dur - 0.5);
                        }
                        if (window.__ycubeForceSeek) {
                          if (Math.abs(cur - target) > 0.5) v.currentTime = target;
                          window.__ycubeForceSeek = false;
                        } else if (Math.abs(cur - target) > $DRIFT_TOLERANCE_SEC) {
                          v.currentTime = target;
                        }
                        window.__ycubeTargetSec = target + 1.0;
                      } else {
                        if (player && typeof player.pauseVideo === 'function') player.pauseVideo();
                        v.pause && v.pause();
                      }
                    } catch (e) {}
                  };

                  if (window.__ycubePureTuberTimer) {
                    clearInterval(window.__ycubePureTuberTimer);
                  }
                  window.__ycubePureTuberTick();
                  window.__ycubePureTuberTimer = setInterval(window.__ycubePureTuberTick, $LOOP_INTERVAL_MS);
                })();
            """.trimIndent()
        }

        fun buildTargetStateUpdateScript(
            positionMs: Long,
            shouldPlay: Boolean,
            forceSeek: Boolean,
        ): String {
            val targetSec = (positionMs.coerceAtLeast(0L) / 1000.0)
            val playingFlag = if (shouldPlay) "true" else "false"
            val forceFlag = if (forceSeek) "true" else "false"
            return """
                (function() {
                  window.__ycubeTargetPlaying = $playingFlag;
                  window.__ycubeTargetSec = $targetSec;
                  if ($forceFlag) {
                    window.__ycubeForceSeek = true;
                  }
                  if (typeof window.__ycubePureTuberTick === 'function') {
                    window.__ycubePureTuberTick();
                  } else {
                    try {
                      var v = document.querySelector('video');
                      if (v) {
                        v.muted = true;
                        v.volume = 0;
                        if ($playingFlag) v.play && v.play().catch(function(){});
                        else v.pause && v.pause();
                      }
                    } catch (e) {}
                  }
                })();
            """.trimIndent()
        }

        fun buildPlaybackProbeScript(): String = """
            (function() {
              try {
                var v = document.querySelector('video');
                var p = document.getElementById('movie_player');
                var state = (p && typeof p.getPlayerState === 'function') ? p.getPlayerState() : -99;
                var adShowing = !!(
                  document.querySelector('.ad-showing, .ad-interrupting') ||
                  (p && p.classList && p.classList.contains('ad-showing'))
                );
                var errNode = document.querySelector('yt-player-error-message-renderer, .ytp-error');
                var bodyTxt = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 600) : '';
                var unavailable = (!v || !v.src) && (
                  !!errNode ||
                  bodyTxt.indexOf('Video unavailable') !== -1 ||
                  bodyTxt.indexOf('Song is not available') !== -1 ||
                  bodyTxt.indexOf('This video is unavailable') !== -1
                );
                return JSON.stringify({
                  hasVideo: !!v,
                  paused: v ? !!v.paused : true,
                  muted: v ? !!v.muted : false,
                  currentTime: v ? Number((v.currentTime || 0).toFixed(2)) : -1,
                  duration: v ? Number((v.duration || 0).toFixed(2)) : -1,
                  readyState: v ? (v.readyState || 0) : 0,
                  playerState: state,
                  adShowing: adShowing,
                  unavailable: unavailable,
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
expect fun PureTuberBrowserTrackerHost(
    session: AuthSession?,
    playerState: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    modifier: Modifier = Modifier,
    onBrowserPlaybackConfirmed: ((String) -> Unit)? = null,
)
