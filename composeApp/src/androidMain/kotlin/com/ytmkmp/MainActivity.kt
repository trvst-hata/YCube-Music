package com.ytmkmp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.ytmkmp.auth.AuthStorage
import com.ytmkmp.auth.parseCookieInput
import com.ytmkmp.data.DatabaseDriverFactory
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController
import com.ytmkmp.player.PlaybackService
import com.ytmkmp.ui.ImageMemoryCache
import com.ytmkmp.ui.initPlatformSettingsContext

class MainActivity : ComponentActivity() {
    private var controllerRef: PlaybackController? = null
    private var audioEngineRef: PlatformAudioEngine? = null
    private var authStorageRef: AuthStorage? = null
    private var sessionReloadSignal by mutableIntStateOf(0)
    private var openAuthSignal by mutableIntStateOf(0)
    private var autoPlayVideoId by mutableStateOf<String?>(null)
    private var playSignal by mutableIntStateOf(0)
    private var stopSignal by mutableIntStateOf(0)
    private var verifyHistoryVideoId by mutableStateOf<String?>(null)
    private var verifyHistorySignal by mutableIntStateOf(0)

    private fun handleControlExtras(intent: Intent?) {
        if (intent == null) return
        val isDebuggable =
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            intent.getStringExtra("com.ytmkmp.IMPORT_COOKIE_FILE")?.trim()?.takeIf { it.isNotEmpty() }?.let { fileName ->
                val safeName = java.io.File(fileName).name
                val file = java.io.File(filesDir, safeName)
                if (file.exists()) {
                    val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                    file.delete()
                    val parsed = raw?.let { parseCookieInput(it) }
                    if (parsed != null && parsed.hasRequiredCookies) {
                        val cm = android.webkit.CookieManager.getInstance()
                        cm.removeAllCookies(null)
                        cm.flush()
                        authStorageRef?.saveSession(parsed)
                        sessionReloadSignal++
                        Log.i("RecapVerify", "IMPORT_COOKIE_FILE ok count=${parsed.cookies.size} hasReq=${parsed.hasRequiredCookies}")
                    } else {
                        Log.w("RecapVerify", "IMPORT_COOKIE_FILE failed parsed=${parsed != null}")
                    }
                } else {
                    Log.w("RecapVerify", "IMPORT_COOKIE_FILE missing file=$safeName")
                }
            }
        }
        if (intent.getBooleanExtra("com.ytmkmp.OPEN_AUTH", false)) {
            openAuthSignal++
        }
        intent.getStringExtra("com.ytmkmp.TEST_PLAY_VIDEO_ID")?.takeIf { it.isNotBlank() }?.let { vid ->
            autoPlayVideoId = vid
            playSignal++
        }
        if (isDebuggable && intent.getBooleanExtra("com.ytmkmp.TEST_STOP", false)) {
            stopSignal++
        }
        intent.getStringExtra("com.ytmkmp.VERIFY_HISTORY_VIDEO_ID")?.takeIf { it.isNotBlank() }?.let { vid ->
            verifyHistoryVideoId = vid
            verifyHistorySignal++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        initPlatformSettingsContext(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }

        val authStorage = AuthStorage(applicationContext)
        authStorageRef = authStorage
        Log.i("RecapVerify", "SESSION_CHECK hasAuth=${authStorage.loadSession()?.hasRequiredCookies == true}")
        handleControlExtras(intent)

        val driverFactory = DatabaseDriverFactory(applicationContext)
        val audioEngine = PlatformAudioEngine(applicationContext)
        audioEngineRef = audioEngine

        setContent {
            YtmKmpApp(
                authStorage = authStorage,
                driverFactory = driverFactory,
                audioEngine = audioEngine,
                onControllerReady = { controller ->
                    controllerRef = controller
                    PlaybackService.onSyncPersistState = { posMs, durMs, reason ->
                        controller.flushSnapshotSync(
                            overridePositionMs = posMs.takeIf { it > 0L },
                            overrideDurationMs = durMs.takeIf { it > 0L },
                            reason = reason,
                        )
                    }
                    PlaybackService.onSeekNotificationAction = { targetMs ->
                        controller.updatePositionFromExternalSeek(targetMs)
                    }
                },
                sessionReloadSignal = sessionReloadSignal,
                openAuthSignal = openAuthSignal,
                autoPlayVideoId = autoPlayVideoId,
                playSignal = playSignal,
                stopSignal = stopSignal,
                verifyHistoryVideoId = verifyHistoryVideoId,
                verifyHistorySignal = verifyHistorySignal,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleControlExtras(intent)
        audioEngineRef?.refreshPlaybackState()
        controllerRef?.reconcileWithEngineState()
    }

    override fun onStart() {
        super.onStart()
        audioEngineRef?.refreshPlaybackState()
        controllerRef?.reconcileWithEngineState()
    }

    override fun onResume() {
        super.onResume()
        audioEngineRef?.refreshPlaybackState()
        controllerRef?.reconcileWithEngineState()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            controllerRef?.flushSnapshotSync(reason = "APP_BACKGROUND")
            controllerRef?.ensureAudioOnlyOnBackground()
            ImageMemoryCache.clearRamOnly()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        controllerRef?.flushSnapshotSync(reason = "ACTIVITY_TRIM_$level")
        ImageMemoryCache.clearRamOnly()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            controllerRef?.flushSnapshotSync(reason = "ACTIVITY_DESTROY")
        }
        super.onDestroy()
    }
}
