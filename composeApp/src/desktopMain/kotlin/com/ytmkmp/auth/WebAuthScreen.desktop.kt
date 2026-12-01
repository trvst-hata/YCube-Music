package com.ytmkmp.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import javafx.application.Platform
import javafx.concurrent.Worker
import javafx.scene.Scene
import javafx.scene.web.WebView
import javafx.stage.Stage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import java.util.Base64
import javax.swing.SwingUtilities

private const val DESKTOP_WEBVIEW_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private val FALLBACK_FONT_CSS_DATA_URI: String by lazy {
    val css = """
        * {
            font-family: "Inter", "Noto Sans", "DejaVu Sans", "Liberation Sans", sans-serif !important;
            -webkit-font-smoothing: antialiased !important;
        }
        input, textarea, select, button {
            color: #202124 !important;
        }
        button[type="button"], div[role="button"] span {
            text-shadow: none !important;
        }
    """.trimIndent()
    "data:text/css;base64,${Base64.getEncoder().encodeToString(css.toByteArray(Charsets.UTF_8))}"
}

private enum class DesktopAuthMode {
    BROWSER_SYNC,
    MANUAL_COOKIE,
    EMBEDDED_WEBVIEW,
}

@Composable
actual fun WebAuthDialog(
    onAuthSuccess: (AuthSession) -> Unit,
    onDismiss: () -> Unit,
) {
    // Pure-Compose dialog: never embed heavyweight JFXPanel/SwingPanel inside Compose Dialog
    // (on Linux Wayland/XWayland, JFXPanel inside Dialog freezes input & renders solid white).
    var mode by remember { mutableStateOf(DesktopAuthMode.BROWSER_SYNC) }
    var webViewStatus by remember { mutableStateOf<String?>(null) }
    var syncStatus by remember { mutableStateOf<String?>(null) }
    var syncingBrowser by remember { mutableStateOf(false) }
    var webViewOpen by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf(AuthSession.LOGIN_URL) }
    var captured by remember { mutableStateOf(false) }
    var fxStage by remember { mutableStateOf<Stage?>(null) }
    val scope = rememberCoroutineScope()

    val cookieManager = remember {
        val existing = CookieHandler.getDefault() as? CookieManager
        existing ?: CookieManager(null, CookiePolicy.ACCEPT_ALL).also {
            CookieHandler.setDefault(it)
        }
    }

    fun tryCaptureFromStore(): Boolean {
        if (captured) return true
        val extracted = extractCookiesFromStore(cookieManager)
        if (extracted.hasRequiredCookies) {
            captured = true
            fxStage?.let { st -> Platform.runLater { runCatching { st.close() } } }
            onAuthSuccess(extracted)
            return true
        }
        return false
    }

    fun openExternalWebViewWindow() {
        webViewStatus = "Đang mở cửa sổ WebView riêng..."
        scope.launch(Dispatchers.IO) {
            val initResult = runCatching {
                runCatching { Platform.startup {} }
                Platform.setImplicitExit(false)
                Platform.runLater {
                    runCatching {
                        fxStage?.close()
                        val webView = WebView()
                        val engine = webView.engine
                        engine.userAgent = DESKTOP_WEBVIEW_UA
                        engine.userStyleSheetLocation = FALLBACK_FONT_CSS_DATA_URI

                        engine.loadWorker.stateProperty().addListener { _, _, state ->
                            if (state == Worker.State.SUCCEEDED) {
                                val loc = engine.location
                                if (loc != null && loc.startsWith(AuthSession.YTM_ORIGIN)) {
                                    SwingUtilities.invokeLater { tryCaptureFromStore() }
                                }
                            }
                        }

                        engine.locationProperty().addListener { _, _, newUrl ->
                            if (newUrl == null) return@addListener
                            SwingUtilities.invokeLater {
                                currentUrl = newUrl
                                if (newUrl.startsWith(AuthSession.YTM_ORIGIN)) {
                                    tryCaptureFromStore()
                                }
                            }
                        }

                        val stage = Stage().apply {
                            title = "Đăng nhập Google / YouTube Music"
                            width = 900.0
                            height = 660.0
                            scene = Scene(webView)
                            setOnCloseRequest {
                                SwingUtilities.invokeLater {
                                    webViewOpen = false
                                    fxStage = null
                                }
                            }
                        }
                        fxStage = stage
                        engine.load(AuthSession.LOGIN_URL)
                        stage.show()
                        SwingUtilities.invokeLater {
                            webViewOpen = true
                            webViewStatus = "Đã mở cửa sổ WebView riêng. Sau khi đăng nhập xong ở cửa sổ đó, app sẽ tự bắt cookie (hoặc bấm 'Trích xuất Cookie')."
                        }
                    }.onFailure { err ->
                        SwingUtilities.invokeLater {
                            webViewOpen = false
                            webViewStatus = "WebView lỗi (${err.message}). Hãy dùng 'Trình duyệt hệ thống' hoặc 'Dán Cookie dự phòng'."
                        }
                    }
                }
            }
            initResult.onFailure { err ->
                withContext(Dispatchers.Main) {
                    webViewOpen = false
                    webViewStatus = "Không thể khởi tạo JavaFX WebView trên máy này (${err.message}). Hãy dùng 'Trình duyệt hệ thống' hoặc 'Dán Cookie dự phòng'."
                    mode = DesktopAuthMode.MANUAL_COOKIE
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            fxStage?.let { st ->
                runCatching { Platform.runLater { runCatching { st.close() } } }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 820.dp)
                .heightIn(min = 380.dp, max = 600.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Bar with 3 responsive Compose tabs
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "Đăng nhập YouTube Music",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { mode = DesktopAuthMode.BROWSER_SYNC },
                    ) {
                        Text(
                            "Trình duyệt hệ thống",
                            color = if (mode == DesktopAuthMode.BROWSER_SYNC) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { mode = DesktopAuthMode.MANUAL_COOKIE },
                    ) {
                        Text(
                            "Dán Cookie dự phòng",
                            color = if (mode == DesktopAuthMode.MANUAL_COOKIE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { mode = DesktopAuthMode.EMBEDDED_WEBVIEW },
                    ) {
                        Text(
                            "WebView nhúng",
                            color = if (mode == DesktopAuthMode.EMBEDDED_WEBVIEW) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onDismiss) {
                        Text("Đóng")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                when (mode) {
                    DesktopAuthMode.BROWSER_SYNC -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 2.dp,
                                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.padding(20.dp),
                                ) {
                                    Text(
                                        text = "Đồng bộ trực tiếp từ Trình duyệt hệ thống",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        text = "Tự động đọc cookie đăng nhập YouTube Music từ Brave / Chrome / Chromium / Firefox / Edge đang cài trên máy. Nếu chưa đăng nhập, bấm Mở YouTube Music trước rồi quay lại bấm Đồng bộ.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )

                                    if (syncingBrowser) {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Button(
                                            enabled = !syncingBrowser,
                                            onClick = {
                                                scope.launch {
                                                    syncingBrowser = true
                                                    syncStatus = null
                                                    val res = withContext(Dispatchers.IO) {
                                                        DefaultBrowserCookieSync.extractFromInstalledBrowsers()
                                                    }
                                                    syncingBrowser = false
                                                    if (res.session != null) {
                                                        onAuthSuccess(res.session)
                                                    } else {
                                                        syncStatus = res.message
                                                    }
                                                }
                                            },
                                        ) {
                                            Text(if (syncingBrowser) "Đang quét..." else "Đồng bộ Cookie ngay")
                                        }

                                        OutlinedButton(
                                            onClick = {
                                                DefaultBrowserCookieSync.openUrlInDefaultBrowser(AuthSession.YTM_ORIGIN)
                                                syncStatus = "Đã mở music.youtube.com trên trình duyệt mặc định. Hãy đăng nhập xong rồi bấm 'Đồng bộ Cookie ngay'."
                                            },
                                        ) {
                                            Text("Mở YouTube Music")
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TextButton(onClick = { mode = DesktopAuthMode.MANUAL_COOKIE }) {
                                            Text("Hoặc Dán Cookie dự phòng thủ công")
                                        }
                                    }

                                    if (syncStatus != null) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = syncStatus!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    DesktopAuthMode.MANUAL_COOKIE -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                        ) {
                            FallbackCookieInputCard(
                                statusHint = webViewStatus,
                                onAuthSuccess = onAuthSuccess,
                                onBackToWebView = { mode = DesktopAuthMode.BROWSER_SYNC },
                                onDismiss = onDismiss,
                            )
                        }
                    }

                    DesktopAuthMode.EMBEDDED_WEBVIEW -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 2.dp,
                                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.padding(20.dp),
                                ) {
                                    Text(
                                        text = "Đăng nhập qua WebView (Cửa sổ riêng)",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        text = "Mở cửa sổ trình duyệt JavaFX tách riêng khỏi hộp thoại Compose (tránh lỗi kẹt/trắng màn hình trên Linux Wayland). Nếu Google chặn trình duyệt nhúng hoặc không hiển thị, hãy chuyển sang tab 'Trình duyệt hệ thống' hoặc 'Dán Cookie dự phòng'.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "URL: $currentUrl",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )

                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { openExternalWebViewWindow() }) {
                                            Text(if (webViewOpen) "Mở lại cửa sổ WebView" else "Mở cửa sổ WebView")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                if (!tryCaptureFromStore()) {
                                                    webViewStatus = "Chưa thấy đủ cookie SAPISID + SID trong WebView. Hãy hoàn tất đăng nhập hoặc dùng 'Trình duyệt hệ thống' / 'Dán Cookie dự phòng'."
                                                }
                                            },
                                        ) {
                                            Text("Trích xuất Cookie")
                                        }
                                    }

                                    if (webViewStatus != null) {
                                        Text(
                                            text = webViewStatus!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun extractCookiesFromStore(manager: CookieManager): AuthSession {
    val result = linkedMapOf<String, String>()
    val domains = listOf(
        URI("https://accounts.google.com"),
        URI("https://youtube.com"),
        URI("https://music.youtube.com"),
    )
    for (uri in domains) {
        for (cookie in manager.cookieStore.get(uri)) {
            if (!cookie.hasExpired() && cookie.value.isNotBlank()) {
                result[cookie.name] = cookie.value
            }
        }
    }
    for (cookie in manager.cookieStore.cookies) {
        val domain = cookie.domain?.lowercase().orEmpty()
        if ((domain.contains("youtube.com") || domain.contains("google.com")) &&
            !cookie.hasExpired() &&
            cookie.value.isNotBlank()
        ) {
            result.putIfAbsent(cookie.name, cookie.value)
        }
    }
    return AuthSession(
        cookies = result,
        updatedAtMillis = currentUnixMillis(),
    )
}
