package com.ytmkmp

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Rational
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
    private var isInPipMode by mutableStateOf(false)
    private var lastKnownPlayingForPip: Boolean = false
    private var pipReceiverRegistered: Boolean = false

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_PIP_PREV -> controllerRef?.previous()
                ACTION_PIP_PLAY_PAUSE -> controllerRef?.togglePlayPause()
                ACTION_PIP_NEXT -> controllerRef?.next()
            }
            updatePipParamsIfActive()
        }
    }

    private fun buildPipParams(isPlaying: Boolean): PictureInPictureParams {
        val prevIntent = PendingIntent.getBroadcast(
            this,
            101,
            Intent(ACTION_PIP_PREV).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val playPauseIntent = PendingIntent.getBroadcast(
            this,
            102,
            Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val nextIntent = PendingIntent.getBroadcast(
            this,
            103,
            Intent(ACTION_PIP_NEXT).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val actions = listOf(
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                "Lùi bài",
                "Lùi bài",
                prevIntent,
            ),
            RemoteAction(
                Icon.createWithResource(
                    this,
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                ),
                if (isPlaying) "Tạm dừng" else "Phát",
                if (isPlaying) "Tạm dừng" else "Phát",
                playPauseIntent,
            ),
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_next),
                "Qua bài",
                "Qua bài",
                nextIntent,
            ),
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(actions)
            .build()
    }

    private fun updatePipParamsIfActive() {
        val playing = controllerRef?.state?.value?.isPlaying == true
        lastKnownPlayingForPip = playing
        if (isInPipMode) {
            runCatching { setPictureInPictureParams(buildPipParams(playing)) }
        }
    }

    private fun enterVideoPictureInPicture() {
        val playing = controllerRef?.state?.value?.isPlaying == true
        lastKnownPlayingForPip = playing
        runCatching {
            enterPictureInPictureMode(buildPipParams(playing))
        }
    }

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

        val pipFilter = IntentFilter().apply {
            addAction(ACTION_PIP_PREV)
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_NEXT)
        }
        runCatching {
            ContextCompat.registerReceiver(this, pipActionReceiver, pipFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            pipReceiverRegistered = true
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
                isInPipMode = isInPipMode,
                onEnterPip = ::enterVideoPictureInPicture,
                onPlayerStateChanged = { st ->
                    if (isInPipMode && st.isPlaying != lastKnownPlayingForPip) {
                        updatePipParamsIfActive()
                    }
                },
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

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
        updatePipParamsIfActive()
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
        isInPipMode = isInPictureInPictureMode
        audioEngineRef?.refreshPlaybackState()
        controllerRef?.reconcileWithEngineState()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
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
        if (pipReceiverRegistered) {
            runCatching { unregisterReceiver(pipActionReceiver) }
            pipReceiverRegistered = false
        }
        if (!isChangingConfigurations) {
            controllerRef?.flushSnapshotSync(reason = "ACTIVITY_DESTROY")
        }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_PIP_PREV = "com.ytmkmp.PIP_PREV"
        private const val ACTION_PIP_PLAY_PAUSE = "com.ytmkmp.PIP_PLAY_PAUSE"
        private const val ACTION_PIP_NEXT = "com.ytmkmp.PIP_NEXT"
    }
}
