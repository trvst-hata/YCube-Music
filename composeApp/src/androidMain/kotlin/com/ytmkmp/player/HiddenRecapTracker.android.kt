package com.ytmkmp.player

import android.annotation.SuppressLint
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

private const val RECAP_LOG_TAG = "HiddenRecapTracker"

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
actual fun HiddenRecapTrackerHost(
    session: AuthSession?,
    playerState: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    modifier: Modifier,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val controller = remember {
        HiddenRecapTrackerController(
            bridge = object : HiddenRecapWebBridge {
                override fun syncCookies(session: AuthSession) {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    webViewRef?.let { cm.setAcceptThirdPartyCookies(it, true) }
                    for ((k, v) in session.cookies) {
                        val safeVal = v.replace(";", "")
                        cm.setCookie("https://music.youtube.com", "$k=$safeVal; Path=/; Secure")
                        cm.setCookie("https://www.youtube.com", "$k=$safeVal; Path=/; Secure")
                    }
                    cm.flush()
                }

                override fun loadUrl(url: String) {
                    val wv = webViewRef ?: return
                    wv.post {
                        Log.d(RECAP_LOG_TAG, "loadUrl=$url")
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
        val track = playerState.currentTrack
        if (track == null || session == null || !session.hasRequiredCookies || track.isDemoTrack) {
            controller.release()
            return@LaunchedEffect
        }
        val posMs = progressFlow.value.positionMs
        if (playerState.isPlaying) {
            controller.onTrackPlaying(
                videoId = track.videoId,
                positionMs = posMs,
                isDemoTrack = track.isDemoTrack,
                nowMs = currentUnixMillis(),
            )
        } else {
            controller.onPaused(posMs)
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

    DisposableEffect(Unit) {
        onDispose {
            controller.release()
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.loadUrl(HiddenRecapTrackerController.ABOUT_BLANK)
                wv.destroy()
            }
            webViewRef = null
        }
    }

    if (session != null && session.hasRequiredCookies) {
        AndroidView(
            modifier = modifier
                .size(1.dp)
                .alpha(0f),
            factory = { ctx ->
                WebView(ctx).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                    setOnTouchListener { _, _ -> false }

                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)

                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.userAgentString = HiddenRecapTrackerController.BROWSER_USER_AGENT
                    settings.loadsImagesAutomatically = false
                    settings.blockNetworkImage = true

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = false

                        override fun onPageFinished(view: WebView?, url: String?) {
                            Log.d(RECAP_LOG_TAG, "onPageFinished url=$url")
                            controller.onPageFinished(url)
                        }
                    }
                    webViewRef = this
                }
            },
        )
    }
}
