package com.ytmkmp.player

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixMillis
import com.ytmkmp.auth.mergeSessionWithLiveCookies
import com.ytmkmp.auth.readLivePlatformYouTubeCookies
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.abs

private const val PURE_TUBER_LOG_TAG = "PureTuberBrowserTracker"

/**
 * Full-size foreground-active WebView that ignores all touch/focus input so it sits cleanly
 * underneath the opaque app background (`zIndex(-1f)`) without triggering Chromium occlusion throttling.
 */
private class NonInteractiveBackgroundWebView(context: Context) : WebView(context) {
    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean = false
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
actual fun PureTuberBrowserTrackerHost(
    session: AuthSession?,
    playerState: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    modifier: Modifier,
    onBrowserPlaybackConfirmed: ((String) -> Unit)?,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val controller = remember {
        PureTuberBrowserController(
            bridge = object : PureTuberBrowserBridge {
                override fun syncCookies(session: AuthSession) {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    webViewRef?.let { cm.setAcceptThirdPartyCookies(it, true) }
                    val freshSession = mergeSessionWithLiveCookies(session, readLivePlatformYouTubeCookies())
                    for ((k, v) in freshSession.cookies) {
                        val key = k.trim()
                        if (key.isEmpty() || key.startsWith("__Host-", ignoreCase = true)) continue
                        val safeVal = v.replace(";", "").trim()
                        if (safeVal.isEmpty()) continue
                        cm.setCookie(
                            "https://youtube.com",
                            "$key=$safeVal; Domain=.youtube.com; Path=/; Secure",
                        )
                    }
                    cm.flush()
                }

                override fun loadUrl(url: String) {
                    val wv = webViewRef ?: return
                    wv.post {
                        Log.d(PURE_TUBER_LOG_TAG, "loadUrl=$url")
                        wv.loadUrl(url)
                    }
                }

                override fun evaluateJavascript(script: String) {
                    val wv = webViewRef ?: return
                    wv.post {
                        wv.evaluateJavascript(script, null)
                    }
                }
            },
        )
    }

    LaunchedEffect(session) {
        controller.updateSession(session)
    }

    LaunchedEffect(playerState.currentTrack?.videoId, playerState.isPlaying, session, webViewRef) {
        if (webViewRef == null) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        val track = playerState.currentTrack
        if (track == null || session == null || !session.hasRequiredCookies || track.isDemoTrack) {
            controller.release()
            wv.post {
                wv.onPause()
                wv.pauseTimers()
            }
            return@LaunchedEffect
        }
        val posMs = progressFlow.value.positionMs
        if (playerState.isPlaying) {
            wv.post {
                wv.onResume()
                wv.resumeTimers()
            }
            controller.onTrackPlaying(
                videoId = track.videoId,
                positionMs = posMs,
                isDemoTrack = track.isDemoTrack,
                nowMs = currentUnixMillis(),
                durationSeconds = track.durationSeconds,
            )
        } else {
            controller.onPaused(posMs)
            wv.post {
                wv.onPause()
                wv.pauseTimers()
            }
            delay(30_000L)
            if (!controller.isPlaying) {
                controller.release()
            }
        }
    }

    LaunchedEffect(playerState.currentTrack?.videoId, playerState.isPlaying, session, webViewRef) {
        if (webViewRef == null) return@LaunchedEffect
        val track = playerState.currentTrack ?: return@LaunchedEffect
        if (session == null || !session.hasRequiredCookies || track.isDemoTrack) return@LaunchedEffect
        var lastObservedPosMs = progressFlow.value.positionMs
        progressFlow.collect { prog ->
            val posMs = prog.positionMs
            val jumpMs = abs(posMs - lastObservedPosMs)
            if (jumpMs > 4_000L) {
                controller.onSeekTo(posMs)
            } else {
                controller.onPeriodicPositionUpdate(
                    positionMs = posMs,
                    isPlayingNow = playerState.isPlaying,
                    nowMs = currentUnixMillis(),
                )
            }
            lastObservedPosMs = posMs
        }
    }

    LaunchedEffect(playerState.currentTrack?.videoId, playerState.isPlaying, session, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        val track = playerState.currentTrack ?: return@LaunchedEffect
        if (!playerState.isPlaying || session == null || !session.hasRequiredCookies || track.isDemoTrack) {
            return@LaunchedEffect
        }
        var probeCount = 0
        var confirmedVideoId: String? = null
        while (true) {
            delay(5_000L)
            probeCount++
            wv.post {
                wv.evaluateJavascript(PureTuberBrowserController.buildPlaybackProbeScript()) { raw ->
                    if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
                    val jsonStr = runCatching {
                        if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2) {
                            JSONTokener(raw).nextValue() as? String ?: raw
                        } else {
                            raw
                        }
                    }.getOrDefault(raw)
                    Log.d(PURE_TUBER_LOG_TAG, "VIDEO_STATE probe=$probeCount $jsonStr")
                    val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return@evaluateJavascript
                    val hasVideo = obj.optBoolean("hasVideo", false)
                    val paused = obj.optBoolean("paused", true)
                    val unavailable = obj.optBoolean("unavailable", false)
                    val currentTime = obj.optDouble("currentTime", -1.0)
                    if (hasVideo && !paused && currentTime >= 3.0 && confirmedVideoId != track.videoId) {
                        confirmedVideoId = track.videoId
                        onBrowserPlaybackConfirmed?.invoke(track.videoId)
                    }
                    val shouldFallback = controller.pageLoaded &&
                        controller.isPlaying &&
                        !controller.usingMobileFallback &&
                        (unavailable || (probeCount >= 2 && (!hasVideo || (paused && currentTime <= 0.5) || currentTime < 0.0)))
                    if (shouldFallback) {
                        Log.w(
                            PURE_TUBER_LOG_TAG,
                            "Switching to mobile YouTube fallback (m.youtube.com), unavailable=$unavailable",
                        )
                        controller.triggerMobileFallback()
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            controller.release()
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.loadUrl(PureTuberBrowserController.ABOUT_BLANK)
                wv.destroy()
            }
            webViewRef = null
        }
    }

    if (session != null && session.hasRequiredCookies) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { ctx ->
                NonInteractiveBackgroundWebView(ctx).apply {
                    isClickable = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)

                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.loadsImagesAutomatically = true
                    settings.blockNetworkImage = false
                    settings.userAgentString = PureTuberBrowserController.sanitizeUserAgent(
                        PureTuberBrowserController.MOBILE_CHROME_USER_AGENT,
                    )

                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            if (consoleMessage != null) {
                                Log.d(
                                    PURE_TUBER_LOG_TAG,
                                    "CONSOLE [${consoleMessage.messageLevel()}] ${consoleMessage.message()}",
                                )
                            }
                            return super.onConsoleMessage(consoleMessage)
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = false

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString()
                            if (reqUrl != null) {
                                if (request.isForMainFrame) {
                                    Log.d(PURE_TUBER_LOG_TAG, "NAV url=${reqUrl.take(180)}")
                                }
                                if (
                                    reqUrl.contains("/api/stats/playback") ||
                                    reqUrl.contains("/api/stats/watchtime") ||
                                    reqUrl.contains("youtubei/v1/player") ||
                                    reqUrl.contains("youtubei/v1/next")
                                ) {
                                    Log.d(PURE_TUBER_LOG_TAG, "STATS_PING url=${reqUrl.take(180)}")
                                }
                            }
                            return null
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            Log.d(PURE_TUBER_LOG_TAG, "onPageFinished url=$url")
                            controller.onPageFinished(url)
                        }
                    }
                    webViewRef = this
                }
            },
        )
    }
}
