package com.ytmkmp.player

import androidx.compose.runtime.Immutable
import kotlin.concurrent.Volatile

enum class PlaybackQuality(
    val key: String,
    val label: String,
    val ytQualityValue: String,
) {
    AUTO("auto", "Tự động", "default"),
    P1080("1080p", "1080p", "hd1080"),
    P720("720p", "720p", "hd720"),
    P480("480p", "480p", "large"),
    P360("360p", "360p", "medium");

    companion object {
        fun fromKey(raw: String?): PlaybackQuality {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.key == clean } ?: AUTO
        }
    }
}

@Immutable
data class VideoSlotBounds(
    val leftPx: Int,
    val topPx: Int,
    val widthPx: Int,
    val heightPx: Int,
)

/**
 * Guards async WebView / YCubeBridge callbacks with a monotonic generation ID
 * so stale metadata/progress/ended events from previous tracks are safely dropped.
 */
class GenerationGuard(initialGeneration: Long = 0L) {
    @Volatile
    private var generation: Long = initialGeneration

    @Volatile
    private var endedGeneration: Long = -1L

    fun nextGeneration(): Long {
        val next = generation + 1L
        generation = next
        return next
    }

    fun current(): Long = generation

    fun isCurrent(gen: Long): Boolean = gen > 0L && gen == generation

    fun markEndedIfCurrent(gen: Long): Boolean {
        if (!isCurrent(gen) || endedGeneration == gen) return false
        endedGeneration = gen
        return true
    }
}

/**
 * 2-tier Pure Tuber policy constants & JS payloads for the single full-size attached BackgroundWebView.
 */
object BackgroundWebViewSpec {
    const val MIN_WIDTH_DP = 360
    const val MIN_HEIGHT_DP = 202
    const val ALPHA = 1.0f
    const val AUDIO_MODE_Z_INDEX = -1f
    const val VIDEO_MODE_Z_INDEX = 10f
    const val PIP_MODE_Z_INDEX = 20f

    const val CHROME_MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    val DOCUMENT_START_ORIGINS = setOf(
        "https://music.youtube.com",
        "https://www.youtube.com",
        "https://m.youtube.com",
    )

    val COOKIE_SYNC_DOMAINS = listOf(
        "https://music.youtube.com",
        "https://www.youtube.com",
        "https://accounts.google.com",
    )

    val CRITICAL_AUTH_COOKIE_KEYS = setOf(
        "SAPISID",
        "SID",
        "HSID",
        "SSID",
        "APISID",
        "__Secure-1PSID",
        "__Secure-3PSID",
        "__Secure-3PAPISID",
        "LOGIN_INFO",
    )

    fun buildWatchUrl(videoId: String, videoMode: Boolean): String {
        val cleanId = videoId.trim()
        return if (videoMode) {
            "https://www.youtube.com/watch?v=$cleanId"
        } else {
            "https://music.youtube.com/watch?v=$cleanId"
        }
    }

    fun buildMobileFallbackWatchUrl(videoId: String): String =
        "https://m.youtube.com/watch?v=${videoId.trim()}"

    /**
     * Injected at DOCUMENT_START (before any YouTube script executes) to lock Page Visibility API
     * and swallow background/hidden listeners so watchtime & JS loops never pause when off-screen.
     */
    fun buildDocumentStartVisibilitySpoofScript(): String = """
        (function() {
          if (window.__ycubeDocStartApplied) return;
          window.__ycubeDocStartApplied = true;
          try {
            var defineConstProp = function(obj, prop, value) {
              if (!obj) return;
              try {
                Object.defineProperty(obj, prop, {
                  configurable: true,
                  enumerable: true,
                  get: function() { return value; }
                });
              } catch (e) {}
            };
            defineConstProp(document, 'hidden', false);
            defineConstProp(document, 'webkitHidden', false);
            defineConstProp(document, 'visibilityState', 'visible');
            defineConstProp(document, 'webkitVisibilityState', 'visible');
            if (typeof Document !== 'undefined' && Document.prototype) {
              defineConstProp(Document.prototype, 'hidden', false);
              defineConstProp(Document.prototype, 'webkitHidden', false);
              defineConstProp(Document.prototype, 'visibilityState', 'visible');
              defineConstProp(Document.prototype, 'webkitVisibilityState', 'visible');
            }
            document.hasFocus = function() { return true; };

            var blockedEvents = {
              'visibilitychange': true,
              'webkitvisibilitychange': true,
              'pagehide': true,
              'freeze': true
            };
            var blockHandler = function(ev) {
              if (ev && blockedEvents[ev.type]) {
                ev.stopImmediatePropagation();
                ev.preventDefault();
              }
            };
            var origDocAdd = Document.prototype.addEventListener;
            var origWinAdd = Window.prototype.addEventListener;
            origDocAdd.call(document, 'visibilitychange', blockHandler, true);
            origDocAdd.call(document, 'webkitvisibilitychange', blockHandler, true);
            origWinAdd.call(window, 'pagehide', blockHandler, true);
            origDocAdd.call(document, 'freeze', blockHandler, true);

            Document.prototype.addEventListener = function(type, listener, options) {
              if (blockedEvents[type]) return;
              return origDocAdd.call(this, type, listener, options);
            };
            Window.prototype.addEventListener = function(type, listener, options) {
              if (blockedEvents[type]) return;
              return origWinAdd.call(this, type, listener, options);
            };
          } catch (e) {}
        })();
    """.trimIndent()

    /**
     * Tier-2 DOM runtime: MutationObserver + 250ms watcher handling instant ad skip,
     * anti-idle prompts, Web Audio API GainNode pre-gain, playback quality, video overlay CSS,
     * and 2-way `window.YCubeBridge` telemetry back to Kotlin.
     */
    fun buildTier2PlayerRuntimeScript(
        generationId: Long,
        initialGain: Float,
        playbackSpeed: Float,
        quality: PlaybackQuality,
        videoOverlayActive: Boolean,
        desiredPlaying: Boolean = true,
    ): String {
        val safeGain = initialGain.coerceIn(0f, 1f)
        val safeSpeed = playbackSpeed.coerceIn(0.5f, 2.0f)
        val overlayFlag = if (videoOverlayActive) "true" else "false"
        val playingFlag = if (desiredPlaying) "true" else "false"
        return """
            (function() {
              window.__ycubeGen = $generationId;
              window.__ycubeGain = $safeGain;
              window.__ycubeSpeed = $safeSpeed;
              window.__ycubeQuality = '${quality.ytQualityValue}';
              window.__ycubeVideoOverlay = $overlayFlag;
              window.__ycubeDesiredPlaying = $playingFlag;
              window.__ycubeMetaGen = -1;
              window.__ycubeEndedGen = -1;
              window.__ycubeErrorGen = -1;
              window.__ycubeLastProgressAt = 0;

              function getPlayer() {
                return document.getElementById('movie_player') || document.querySelector('.html5-video-player');
              }

              function ensureVideoAudioGraph(v) {
                if (!v) return null;
                if (v.__ycubeAudioGraph) return v.__ycubeAudioGraph;
                try {
                  var AudioCtx = window.AudioContext || window.webkitAudioContext;
                  if (!AudioCtx) return null;
                  var ctx = window.__ycubeSharedAudioCtx || new AudioCtx();
                  window.__ycubeSharedAudioCtx = ctx;
                  var src = ctx.createMediaElementSource(v);
                  var gainNode = ctx.createGain();
                  gainNode.gain.value = Number(window.__ycubeGain != null ? window.__ycubeGain : 1.0);
                  src.connect(gainNode);
                  gainNode.connect(ctx.destination);
                  v.__ycubeAudioGraph = { ctx: ctx, src: src, gainNode: gainNode };
                  return v.__ycubeAudioGraph;
                } catch (e) {
                  v.__ycubeAudioGraphFailed = true;
                  return null;
                }
              }

              function applyGainToVideo(v, gainVal) {
                var g = Math.max(0, Math.min(1, Number(gainVal)));
                window.__ycubeGain = g;
                if (!v) return;
                var graph = (!v.__ycubeAudioGraphFailed) ? ensureVideoAudioGraph(v) : null;
                if (graph && graph.gainNode) {
                  if (graph.ctx && graph.ctx.state === 'suspended') {
                    graph.ctx.resume().catch(function(){});
                  }
                  graph.gainNode.gain.value = g;
                  v.volume = 1.0;
                } else {
                  v.volume = g;
                }
              }

              window.__ycubeSetVideoOverlay = function(active) {
                window.__ycubeVideoOverlay = !!active;
                var id = '__ycube_video_overlay_css';
                var existing = document.getElementById(id);
                if (!active) {
                  if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                  return;
                }
                if (!existing) {
                  existing = document.createElement('style');
                  existing.id = id;
                  existing.textContent = [
                    'html, body { overflow: hidden !important; background: #000 !important; margin: 0 !important; padding: 0 !important; }',
                    'ytmusic-app-layout > *:not(ytmusic-player-page), ytmusic-nav-bar, ytmusic-pivot-bar-renderer, ytmusic-player-bar { display: none !important; }',
                    'ytd-masthead, ytm-mobile-topbar-renderer, #secondary, #below, #comments, #related, ytm-item-section-renderer, ytm-single-column-watch-next-results-renderer > *:not(.player-container) { display: none !important; }',
                    '#movie_player, .html5-video-player { position: fixed !important; inset: 0 !important; left: 0 !important; top: 0 !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; z-index: 2147483647 !important; background: #000 !important; }',
                    '#movie_player video, .html5-video-player video { width: 100% !important; height: 100% !important; object-fit: contain !important; left: 0 !important; top: 0 !important; }'
                  ].join('\n');
                  (document.head || document.documentElement).appendChild(existing);
                }
              };

              window.__ycubeSetGain = function(gainVal) {
                var v = document.querySelector('video');
                applyGainToVideo(v, gainVal);
              };

              window.__ycubeSetSpeed = function(spd) {
                var s = Math.max(0.5, Math.min(2.0, Number(spd || 1.0)));
                window.__ycubeSpeed = s;
                var v = document.querySelector('video');
                if (v && !isAdShowing(getPlayer())) {
                  v.playbackRate = s;
                }
              };

              window.__ycubeSetQuality = function(q) {
                window.__ycubeQuality = q || 'default';
                var p = getPlayer();
                if (p) {
                  if (typeof p.setPlaybackQualityRange === 'function') p.setPlaybackQualityRange(window.__ycubeQuality, window.__ycubeQuality);
                  if (typeof p.setPlaybackQuality === 'function') p.setPlaybackQuality(window.__ycubeQuality);
                }
              };

              window.__ycubePlay = function() {
                window.__ycubeDesiredPlaying = true;
                var v = document.querySelector('video');
                var p = getPlayer();
                if (v) {
                  var graph = (!v.__ycubeAudioGraphFailed) ? ensureVideoAudioGraph(v) : null;
                  if (graph && graph.ctx && graph.ctx.state === 'suspended') {
                    graph.ctx.resume().catch(function(){});
                  }
                  if (p && typeof p.playVideo === 'function') p.playVideo();
                  v.play && v.play().catch(function(){});
                } else if (p && typeof p.playVideo === 'function') {
                  p.playVideo();
                }
                emitState();
              };

              window.__ycubePause = function() {
                window.__ycubeDesiredPlaying = false;
                var p = getPlayer();
                if (p && typeof p.pauseVideo === 'function') p.pauseVideo();
                var v = document.querySelector('video');
                if (v && v.pause) v.pause();
                emitState();
              };

              window.__ycubeSeekMs = function(ms) {
                var sec = Math.max(0, Number(ms || 0) / 1000.0);
                var v = document.querySelector('video');
                if (v && isFinite(sec)) {
                  if (isFinite(v.duration) && v.duration > 1.0 && sec > v.duration - 0.5) {
                    sec = Math.max(0, v.duration - 0.5);
                  }
                  v.currentTime = sec;
                }
                var p = getPlayer();
                if (p && typeof p.seekTo === 'function') {
                  try { p.seekTo(sec, true); } catch (e) {}
                }
                emitProgressNow(true);
              };

              function isAdShowing(p) {
                return !!(
                  document.querySelector('.ad-showing, .ad-interrupting') ||
                  (p && p.classList && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting')))
                );
              }

              function handleAdsAndPrompts(p, v) {
                var promptSelectors = [
                  'ytmusic-you-there-renderer button',
                  'yt-confirm-dialog-renderer #confirm-button',
                  'tp-yt-paper-dialog #confirm-button',
                  '.ytp-ad-overlay-close-button'
                ];
                for (var i = 0; i < promptSelectors.length; i++) {
                  var btn = document.querySelector(promptSelectors[i]);
                  if (btn && typeof btn.click === 'function') btn.click();
                }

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

                if (v && isAdShowing(p)) {
                  v.muted = true;
                  v.playbackRate = 16.0;
                  if (isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.3) {
                    v.currentTime = v.duration;
                  }
                  if (v.paused && v.play) v.play().catch(function(){});
                  return true;
                }
                return false;
              }

              function emitState() {
                var v = document.querySelector('video');
                if (!v || !window.YCubeBridge) return;
                var p = getPlayer();
                if (isAdShowing(p)) return;
                var playing = !v.paused && !v.ended && v.readyState >= 2;
                var buffering = !v.paused && !v.ended && v.readyState < 3;
                try {
                  window.YCubeBridge.onPlaybackStateChanged(Number(window.__ycubeGen || 0), !!playing, !!buffering);
                } catch (e) {}
              }

              function emitProgressNow(force) {
                var v = document.querySelector('video');
                if (!v || !window.YCubeBridge) return;
                var p = getPlayer();
                if (isAdShowing(p)) return;
                var now = Date.now();
                if (!force && (now - window.__ycubeLastProgressAt) < 420) return;
                window.__ycubeLastProgressAt = now;
                var durSec = (v.duration && isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
                var curSec = (v.currentTime && isFinite(v.currentTime) && v.currentTime >= 0) ? v.currentTime : 0;
                var bufSec = 0;
                try {
                  if (v.buffered && v.buffered.length > 0) {
                    bufSec = v.buffered.end(v.buffered.length - 1);
                  }
                } catch (e) {}
                var gen = Number(window.__ycubeGen || 0);
                if (durSec > 0 && window.__ycubeMetaGen !== gen) {
                  window.__ycubeMetaGen = gen;
                  try { window.YCubeBridge.onMetadataReady(gen, Math.round(durSec * 1000)); } catch (e) {}
                }
                try {
                  window.YCubeBridge.onProgress(gen, Math.round(curSec * 1000), Math.round(durSec * 1000), Math.round(bufSec * 1000));
                } catch (e) {}
              }

              function bindVideoEvents(v) {
                if (!v || v.__ycubeBoundGen === window.__ycubeGen) return;
                v.__ycubeBoundGen = window.__ycubeGen;
                v.playsInline = true;
                v.setAttribute('playsinline', '');
                v.setAttribute('webkit-playsinline', '');
                applyGainToVideo(v, window.__ycubeGain);

                var events = ['play', 'playing', 'pause', 'waiting', 'stalled'];
                for (var idx = 0; idx < events.length; idx++) {
                  v.addEventListener(events[idx], function() { emitState(); }, { passive: true });
                }
                v.addEventListener('loadedmetadata', function() { emitProgressNow(true); }, { passive: true });
                v.addEventListener('durationchange', function() { emitProgressNow(true); }, { passive: true });
                v.addEventListener('timeupdate', function() { emitProgressNow(false); }, { passive: true });
                v.addEventListener('ended', function() {
                  var p = getPlayer();
                  if (isAdShowing(p)) return;
                  var gen = Number(window.__ycubeGen || 0);
                  if (window.__ycubeEndedGen === gen) return;
                  window.__ycubeEndedGen = gen;
                  if (window.YCubeBridge) {
                    try { window.YCubeBridge.onTrackEnded(gen); } catch (e) {}
                  }
                }, { passive: true });
                v.addEventListener('error', function() {
                  var p = getPlayer();
                  if (isAdShowing(p)) return;
                  var gen = Number(window.__ycubeGen || 0);
                  if (window.__ycubeErrorGen === gen) return;
                  window.__ycubeErrorGen = gen;
                  if (window.YCubeBridge) {
                    try { window.YCubeBridge.onPlayerError(gen, 'HTML5 video element error'); } catch (e) {}
                  }
                }, { passive: true });
              }

              window.__ycubeTick = function() {
                try {
                  var p = getPlayer();
                  var v = document.querySelector('video');
                  if (v) {
                    bindVideoEvents(v);
                  }
                  var adActive = handleAdsAndPrompts(p, v);
                  if (adActive) return;

                  if (v) {
                    if (v.muted) v.muted = false;
                    var spd = Number(window.__ycubeSpeed || 1.0);
                    if (Math.abs(v.playbackRate - spd) > 0.05) v.playbackRate = spd;
                    applyGainToVideo(v, window.__ycubeGain);

                    if (window.__ycubeDesiredPlaying && v.paused && !v.ended) {
                      if (p && typeof p.playVideo === 'function') p.playVideo();
                      v.play && v.play().catch(function(){});
                      var lgPlay = document.querySelector('.ytp-large-play-button');
                      if (lgPlay && typeof lgPlay.click === 'function') lgPlay.click();
                      var ytmBtn = document.querySelector('ytmusic-player-bar #play-pause-button');
                      if (ytmBtn && typeof ytmBtn.click === 'function') {
                        var lbl = (ytmBtn.getAttribute('aria-label') || ytmBtn.getAttribute('title') || '').toLowerCase();
                        if (lbl.indexOf('pause') === -1 && lbl.indexOf('tạm dừng') === -1) ytmBtn.click();
                      }
                    } else if (!window.__ycubeDesiredPlaying && !v.paused) {
                      if (p && typeof p.pauseVideo === 'function') p.pauseVideo();
                      v.pause && v.pause();
                    }
                    emitProgressNow(false);
                    emitState();
                  }

                  var errNode = document.querySelector('yt-player-error-message-renderer, .ytp-error');
                  if (errNode && (!v || !v.src)) {
                    var gen = Number(window.__ycubeGen || 0);
                    if (window.__ycubeErrorGen !== gen) {
                      window.__ycubeErrorGen = gen;
                      if (window.YCubeBridge) {
                        try { window.YCubeBridge.onPlayerError(gen, (errNode.innerText || 'YouTube player unavailable').slice(0, 120)); } catch (e) {}
                      }
                    }
                  }
                } catch (e) {}
              };

              window.__ycubeSetVideoOverlay($overlayFlag);
              window.__ycubeSetQuality(window.__ycubeQuality);

              if (!window.__ycubeDomObserver && typeof MutationObserver !== 'undefined') {
                window.__ycubeDomObserver = new MutationObserver(function() {
                  var p = getPlayer();
                  var v = document.querySelector('video');
                  handleAdsAndPrompts(p, v);
                });
                if (document.documentElement) {
                  window.__ycubeDomObserver.observe(document.documentElement, { childList: true, subtree: true, attributes: true });
                }
              }

              if (window.__ycubeTickTimer) clearInterval(window.__ycubeTickTimer);
              window.__ycubeTick();
              window.__ycubeTickTimer = setInterval(window.__ycubeTick, 250);
            })();
        """.trimIndent()
    }
}

/**
 * Pure Kotlin 2-tier Pure Tuber AdBlock Policy (Tier 1: Network Interception).
 * Always whitelists YouTube watchtime / playback / qoe / player / next / browse telemetry
 * so Watch History and Recap update at 100% accuracy.
 */
object WebViewAdBlockPolicy {
    enum class InterceptDecision {
        ALLOW,
        BLOCK_AD,
    }

    private val AD_HOST_MARKERS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "static.doubleclick.net",
        "pubads.g.doubleclick.net",
    )

    fun evaluate(url: String?): InterceptDecision {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return InterceptDecision.ALLOW
        val lower = clean.lowercase()

        // Mandatory WHITELIST first: watchtime, playback, qoe, InnerTube APIs
        if (lower.contains("/api/stats/watchtime") ||
            lower.contains("/api/stats/playback") ||
            lower.contains("/api/stats/qoe") ||
            lower.contains("/youtubei/v1/player") ||
            lower.contains("/youtubei/v1/next") ||
            lower.contains("/youtubei/v1/browse")
        ) {
            return InterceptDecision.ALLOW
        }

        // googlevideo.com/videoplayback is ALLOWED unless carrying explicit ad markers
        if (lower.contains("googlevideo.com/videoplayback")) {
            val isAdStream = lower.contains("ctier=l") ||
                lower.contains("&oad=") ||
                lower.contains("?oad=") ||
                lower.contains("adformat=")
            return if (isAdStream) InterceptDecision.BLOCK_AD else InterceptDecision.ALLOW
        }

        // Mandatory BLACKLIST: ad servers & ad tracking paths
        val host = extractLowerHost(lower)
        if (AD_HOST_MARKERS.any { marker -> host == marker || host.endsWith(".$marker") || lower.contains(marker) }) {
            return InterceptDecision.BLOCK_AD
        }
        if (lower.contains("/pagead/") || lower.contains("/get_midroll_info")) {
            return InterceptDecision.BLOCK_AD
        }
        if (lower.contains("/ptracking") && lower.contains("adformat=")) {
            return InterceptDecision.BLOCK_AD
        }

        return InterceptDecision.ALLOW
    }

    private fun extractLowerHost(lowerUrl: String): String {
        val afterScheme = lowerUrl.substringAfter("://", lowerUrl)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.substringBefore(':').substringAfterLast('@')
    }
}
