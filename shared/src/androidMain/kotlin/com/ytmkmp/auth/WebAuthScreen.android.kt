package com.ytmkmp.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val MOBILE_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun WebAuthDialog(
    onAuthSuccess: (AuthSession) -> Unit,
    onDismiss: () -> Unit,
) {
    var showFallback by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf(AuthSession.LOGIN_URL) }
    var isLoading by remember { mutableStateOf(true) }
    var captured by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize(),
        ) {
            if (showFallback) {
                Column(
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    FallbackCookieInputCard(
                        onAuthSuccess = onAuthSuccess,
                        onBackToWebView = { showFallback = false },
                        onDismiss = onDismiss,
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Đăng nhập Google / YouTube Music",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = currentUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        TextButton(onClick = { showFallback = true }) {
                            Text("Dán Cookie dự phòng")
                        }
                        OutlinedButton(onClick = onDismiss) {
                            Text("Hủy")
                        }
                    }

                    if (isLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                onResume()
                                resumeTimers()
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.userAgentString = MOBILE_USER_AGENT
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true

                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean = false

                                    override fun onPageStarted(
                                        view: WebView?,
                                        url: String?,
                                        favicon: Bitmap?,
                                    ) {
                                        isLoading = true
                                        if (url != null) currentUrl = url
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        isLoading = false
                                        if (url == null || captured) return
                                        currentUrl = url

                                        if (url.startsWith(AuthSession.YTM_ORIGIN)) {
                                            cm.flush()
                                            val rawGoogle = cm.getCookie("https://accounts.google.com").orEmpty()
                                            val rawYt = cm.getCookie("https://youtube.com").orEmpty()
                                            val rawYtm = cm.getCookie(AuthSession.YTM_ORIGIN).orEmpty()
                                            val merged = linkedMapOf<String, String>().apply {
                                                putAll(parseCookiePairs(rawGoogle))
                                                putAll(parseCookiePairs(rawYt))
                                                putAll(parseCookiePairs(rawYtm))
                                            }
                                            val session = AuthSession(
                                                cookies = merged,
                                                updatedAtMillis = currentUnixMillis(),
                                            )
                                            if (session.hasRequiredCookies) {
                                                captured = true
                                                onAuthSuccess(session)
                                            }
                                        }
                                    }
                                }
                                loadUrl(AuthSession.LOGIN_URL)
                            }
                        },
                    )
                }
            }
        }
    }
}
