package com.ytmkmp.player

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.mergeSessionWithLiveCookies
import com.ytmkmp.auth.readLivePlatformYouTubeCookies
import kotlin.concurrent.Volatile

private const val BG_WEBVIEW_TAG = "BackgroundWebView"

/**
 * Full-size (>= 360x202dp) persistent WebView attached directly to MainActivity's View tree.
 * Overrides window visibility callbacks while playing so Chromium never freezes MSE/Watchtime
 * timers when backgrounded or behind the solid Compose canvas.
 */
@SuppressLint("SetJavaScriptEnabled")
class BackgroundWebView(context: Context) : WebView(context) {
    @Volatile
    var isActivelyPlaying: Boolean = false

    @Volatile
    var allowTouchInteraction: Boolean = false

    @Volatile
    private var documentStartRegistered: Boolean = false

    init {
        configureMediaSettings()
        registerDocumentStartSpoofIfSupported()
    }

    private fun configureMediaSettings() {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(this, true)

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadsImagesAutomatically = true
            blockNetworkImage = false
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = BackgroundWebViewSpec.CHROME_MOBILE_USER_AGENT
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun registerDocumentStartSpoofIfSupported() {
        if (documentStartRegistered) return
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    BackgroundWebViewSpec.buildDocumentStartVisibilitySpoofScript(),
                    BackgroundWebViewSpec.DOCUMENT_START_ORIGINS,
                )
                documentStartRegistered = true
                Log.d(BG_WEBVIEW_TAG, "Registered DOCUMENT_START visibility spoof script")
            }
        }.onFailure { err ->
            Log.w(BG_WEBVIEW_TAG, "DOCUMENT_START script unavailable: ${err.message}")
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (isActivelyPlaying && visibility != View.VISIBLE) {
            super.onWindowVisibilityChanged(View.VISIBLE)
        } else {
            super.onWindowVisibilityChanged(visibility)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        return if (allowTouchInteraction) super.dispatchTouchEvent(ev) else false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean {
        return if (allowTouchInteraction) super.onTouchEvent(event) else false
    }

    fun syncAuthCookies(session: AuthSession?) {
        val liveCookies = readLivePlatformYouTubeCookies()
        val effective = when {
            session != null -> mergeSessionWithLiveCookies(session, liveCookies)
            liveCookies.isNotEmpty() -> AuthSession(cookies = liveCookies, authUser = "0")
            else -> null
        } ?: return

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(this, true)

        for ((rawKey, rawVal) in effective.cookies) {
            val key = rawKey.trim()
            val safeVal = rawVal.replace(";", "").trim()
            if (key.isEmpty() || safeVal.isEmpty()) continue
            val isHostPrefixed = key.startsWith("__Host-", ignoreCase = true)

            for (domainUrl in BackgroundWebViewSpec.COOKIE_SYNC_DOMAINS) {
                val cookieString = when {
                    isHostPrefixed -> "$key=$safeVal; Path=/; Secure"
                    domainUrl.contains("accounts.google.com") ->
                        "$key=$safeVal; Domain=.google.com; Path=/; Secure"
                    else ->
                        "$key=$safeVal; Domain=.youtube.com; Path=/; Secure"
                }
                cm.setCookie(domainUrl, cookieString)
            }
        }
        cm.flush()
    }
}
