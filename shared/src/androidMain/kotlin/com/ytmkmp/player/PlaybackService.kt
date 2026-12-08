package com.ytmkmp.player

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ytmkmp.ui.ImageMemoryCache
import java.io.File
import kotlin.concurrent.Volatile

data class WebViewMirrorPlaybackState(
    val mediaId: String,
    val title: String,
    val artistName: String,
    val artworkUri: Uri? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
)

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var mirrorPlayer: WebViewMirrorPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var pausedKeepAliveUntilElapsedMs: Long = 0L

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onWebViewPauseAction?.invoke()
            }
        }
    }
    private var noisyReceiverRegistered: Boolean = false

    private val releaseLocksAfterPauseRunnable = Runnable {
        if (currentMirrorState?.isPlaying != true) {
            pausedKeepAliveUntilElapsedMs = 0L
            releasePlaybackLocks()
        }
    }

    private fun ensurePlaybackLocks() {
        val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (wakeLock == null && pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YCubeMusic::PlaybackWakeLock").apply {
                setReferenceCounted(false)
            }
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiLock == null && wm != null) {
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "YCubeMusic::PlaybackWifiLock").apply {
                setReferenceCounted(false)
            }
        }
        runCatching { wakeLock?.let { if (!it.isHeld) it.acquire(LOCK_TIMEOUT_MS) } }
        runCatching { wifiLock?.let { if (!it.isHeld) it.acquire() } }
    }

    private fun releasePlaybackLocks() {
        mainHandler.removeCallbacks(releaseLocksAfterPauseRunnable)
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
    }

    private inner class WebViewMirrorPlayer(looper: Looper) : SimpleBasePlayer(looper) {
        private val baseCommands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            )
            .build()

        private val mediaAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        fun notifyMirrorChanged() {
            invalidateState()
        }

        override fun getState(): State {
            val st = currentMirrorState
            if (st == null || st.mediaId.isBlank()) {
                return State.Builder()
                    .setAvailableCommands(baseCommands)
                    .setAudioAttributes(mediaAttributes)
                    .setPlaybackState(Player.STATE_IDLE)
                    .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                    .setSeekBackIncrementMs(10_000L)
                    .setSeekForwardIncrementMs(10_000L)
                    .setPlaylist(emptyList())
                    .build()
            }

            val metadata = MediaMetadata.Builder()
                .setTitle(st.title)
                .setArtist(st.artistName)
                .apply {
                    st.artworkUri?.let { setArtworkUri(it) }
                }
                .build()

            val mediaItem = MediaItem.Builder()
                .setMediaId(st.mediaId)
                .setMediaMetadata(metadata)
                .build()

            val durMs = st.durationMs.coerceAtLeast(1_000L)
            val safePosMs = st.positionMs.coerceIn(0L, durMs)
            val itemData = MediaItemData.Builder(st.mediaId)
                .setMediaItem(mediaItem)
                .setMediaMetadata(metadata)
                .setDurationUs(durMs * 1000L)
                .setIsSeekable(true)
                .build()

            val playbackState = if (st.isBuffering && !st.isPlaying) {
                Player.STATE_BUFFERING
            } else {
                Player.STATE_READY
            }

            val posSupplier = if (st.isPlaying) {
                PositionSupplier.getExtrapolating(safePosMs, st.playbackSpeed.coerceIn(0.5f, 2.0f))
            } else {
                PositionSupplier.getConstant(safePosMs)
            }

            return State.Builder()
                .setAvailableCommands(baseCommands)
                .setAudioAttributes(mediaAttributes)
                .setPlaybackState(playbackState)
                .setPlayWhenReady(st.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setIsLoading(st.isBuffering && !st.isPlaying)
                .setPlaybackParameters(PlaybackParameters(st.playbackSpeed.coerceIn(0.5f, 2.0f)))
                .setSeekBackIncrementMs(10_000L)
                .setSeekForwardIncrementMs(10_000L)
                .setPlaylist(listOf(itemData))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(posSupplier)
                .build()
        }

        override fun handlePrepare(): ListenableFuture<*> {
            if (currentMirrorState == null) {
                onPlayWhenIdleAction?.invoke()
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (playWhenReady) {
                if (currentMirrorState == null) {
                    onPlayWhenIdleAction?.invoke()
                } else {
                    lastPausedElapsedMs = 0L
                    onWebViewPlayAction?.invoke() ?: onPlayWhenIdleAction?.invoke()
                }
            } else {
                lastPausedElapsedMs = SystemClock.elapsedRealtime()
                onWebViewPauseAction?.invoke()
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            onWebViewPauseAction?.invoke()
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: Int,
        ): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> onNextAction?.invoke()
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> onPreviousAction?.invoke()
                else -> {
                    val target = positionMs.coerceAtLeast(0L)
                    currentMirrorState = currentMirrorState?.copy(positionMs = target)
                    invalidateState()
                    onSeekNotificationAction?.invoke(target)
                }
            }
            return Futures.immediateVoidFuture()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = WebViewMirrorPlayer(Looper.getMainLooper())
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun seekToNext() {
                onNextAction?.invoke()
            }

            override fun seekToNextMediaItem() {
                onNextAction?.invoke()
            }

            override fun seekToPrevious() {
                onPreviousAction?.invoke()
            }

            override fun seekToPreviousMediaItem() {
                onPreviousAction?.invoke()
            }

            override fun seekBack() {
                val target = (currentPosition - 10_000L).coerceAtLeast(0L)
                onSeekNotificationAction?.invoke(target)
            }

            override fun seekForward() {
                val dur = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                val target = (currentPosition + 10_000L).coerceAtMost(dur)
                onSeekNotificationAction?.invoke(target)
            }

            override fun hasNextMediaItem(): Boolean = currentMirrorState != null || onNextAction != null

            override fun hasPreviousMediaItem(): Boolean = currentMirrorState != null || onPreviousAction != null
        }

        val sessionIntent = PendingIntent.getActivity(
            this,
            0,
            Intent().apply {
                setClassName(packageName, "com.ytmkmp.MainActivity")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mirrorPlayer = player
        activeInstance = this
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionIntent)
            .build()

        runCatching {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }

        if (sleepTimerEndElapsedMs > 0L) {
            scheduleHandlerCheck(applicationContext)
        }
        if (currentMirrorState == null) {
            mainHandler.post {
                if (currentMirrorState == null) {
                    runCatching { onServiceRestoreQueueAction?.invoke() }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val withinPausedKeepAlive = currentMirrorState != null &&
            pausedKeepAliveUntilElapsedMs > SystemClock.elapsedRealtime()
        super.onUpdateNotification(session, startInForegroundRequired || withinPausedKeepAlive)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val st = currentMirrorState
        runCatching { onSyncPersistState?.invoke(st?.positionMs ?: 0L, st?.durationMs ?: 0L, "TASK_REMOVED") }
        val keepRunning = st != null &&
            (st.isPlaying || pausedKeepAliveUntilElapsedMs > SystemClock.elapsedRealtime())
        if (!keepRunning) {
            stopSelf()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val st = currentMirrorState
        runCatching { onSyncPersistState?.invoke(st?.positionMs ?: 0L, st?.durationMs ?: 0L, "TRIM_MEMORY_$level") }
        ImageMemoryCache.clearRamOnly()
    }

    override fun onDestroy() {
        val st = currentMirrorState
        runCatching { onSyncPersistState?.invoke(st?.positionMs ?: 0L, st?.durationMs ?: 0L, "APP_DESTROY") }
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        releasePlaybackLocks()
        if (activeInstance === this) {
            activeInstance = null
        }
        mainHandler.removeCallbacks(sleepCheckRunnable)
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        mirrorPlayer = null
        super.onDestroy()
    }

    private fun onMirrorStateApplied(state: WebViewMirrorPlaybackState?) {
        if (state == null) {
            pausedKeepAliveUntilElapsedMs = 0L
            releasePlaybackLocks()
        } else if (state.isPlaying) {
            lastPausedElapsedMs = 0L
            pausedKeepAliveUntilElapsedMs = 0L
            mainHandler.removeCallbacks(releaseLocksAfterPauseRunnable)
            ensurePlaybackLocks()
        } else {
            if (lastPausedElapsedMs <= 0L) {
                lastPausedElapsedMs = SystemClock.elapsedRealtime()
            }
            pausedKeepAliveUntilElapsedMs = SystemClock.elapsedRealtime() + PAUSE_KEEP_ALIVE_MS
            mainHandler.removeCallbacks(releaseLocksAfterPauseRunnable)
            mainHandler.postDelayed(releaseLocksAfterPauseRunnable, PAUSE_KEEP_ALIVE_MS)
        }
        mirrorPlayer?.notifyMirrorChanged()
    }

    companion object {
        private const val SLEEP_ALARM_REQUEST_CODE = 4091
        private const val PAUSE_KEEP_ALIVE_MS = 10L * 60_000L
        private const val LOCK_TIMEOUT_MS = 6L * 60L * 60_000L

        @Volatile
        private var activeInstance: PlaybackService? = null

        @Volatile
        private var currentMirrorState: WebViewMirrorPlaybackState? = null

        internal fun ensureStartedForWebView(context: Context) {
            if (activeInstance != null) return
            val appCtx = context.applicationContext
            appContextRef = appCtx
            runCatching {
                appCtx.startService(Intent(appCtx, PlaybackService::class.java))
            }
        }

        internal fun updateWebViewMirrorState(state: WebViewMirrorPlaybackState) {
            currentMirrorState = state
            if (Looper.myLooper() == Looper.getMainLooper()) {
                activeInstance?.onMirrorStateApplied(state)
            } else {
                mainHandler.post { activeInstance?.onMirrorStateApplied(state) }
            }
        }

        internal fun clearWebViewMirrorState() {
            currentMirrorState = null
            if (Looper.myLooper() == Looper.getMainLooper()) {
                activeInstance?.onMirrorStateApplied(null)
            } else {
                mainHandler.post { activeInstance?.onMirrorStateApplied(null) }
            }
        }

        internal fun currentActiveSnapshot(): EngineLiveSnapshot? {
            val st = currentMirrorState ?: return null
            if (st.mediaId.isBlank()) return null
            return EngineLiveSnapshot(
                mediaId = st.mediaId,
                isPlaying = st.isPlaying,
                isBuffering = st.isBuffering,
                isReady = !st.isBuffering || st.isPlaying,
                positionMs = st.positionMs,
                durationMs = st.durationMs,
                title = st.title,
                artistName = st.artistName,
                thumbnailUrl = st.artworkUri?.toString(),
            )
        }

        @Volatile
        var lastPausedElapsedMs: Long = 0L

        @Volatile
        var activeStreamExpiresAtSeconds: Long = 0L

        @Volatile
        var activeRequestHeaders: Map<String, String> = emptyMap()

        @Volatile
        var onWebViewPlayAction: (() -> Unit)? = null

        @Volatile
        var onWebViewPauseAction: (() -> Unit)? = null

        @Volatile
        var onNextAction: (() -> Unit)? = null

        @Volatile
        var onPreviousAction: (() -> Unit)? = null

        @Volatile
        var onTrackEndedAction: (() -> Unit)? = null

        @Volatile
        var onServiceRestoreQueueAction: (() -> Unit)? = null

        @Volatile
        var onSleepTimerExpired: (() -> Unit)? = null

        @Volatile
        var onPlayWhenIdleAction: (() -> Unit)? = null

        @Volatile
        var onSeekNotificationAction: ((positionMs: Long) -> Unit)? = null

        @Volatile
        var onSyncPersistState: ((positionMs: Long, durationMs: Long, reason: String) -> Unit)? = null

        @Volatile
        var sleepAfterCurrentTrack: Boolean = false

        @Volatile
        var sleepTimerEndElapsedMs: Long = 0L

        @Volatile
        private var appContextRef: Context? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        private val sleepCheckRunnable = object : Runnable {
            override fun run() {
                val endAt = sleepTimerEndElapsedMs
                if (endAt <= 0L) return
                val remaining = endAt - SystemClock.elapsedRealtime()
                if (remaining <= 0L) {
                    val ctx = activeInstance?.applicationContext ?: appContextRef
                    if (ctx != null) {
                        triggerSleepPauseNow(ctx)
                    } else {
                        pauseActivePlayerDirect()
                    }
                } else {
                    mainHandler.postDelayed(this, minOf(1000L, remaining))
                }
            }
        }

        private fun scheduleHandlerCheck(context: Context) {
            appContextRef = context.applicationContext
            mainHandler.removeCallbacks(sleepCheckRunnable)
            val remaining = (sleepTimerEndElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            mainHandler.postDelayed(sleepCheckRunnable, minOf(1000L, remaining))
        }

        fun scheduleSleepTimer(context: Context, durationMs: Long) {
            val appCtx = context.applicationContext
            cancelSleepTimer(appCtx)
            val safeMs = durationMs.coerceAtLeast(1_000L)
            val triggerAt = SystemClock.elapsedRealtime() + safeMs
            sleepTimerEndElapsedMs = triggerAt
            appContextRef = appCtx

            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val pendingIntent = buildSleepAlarmPendingIntent(appCtx, PendingIntent.FLAG_UPDATE_CURRENT)
            if (alarmManager != null && pendingIntent != null) {
                runCatching {
                    val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
                    if (canExact) {
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                    } else {
                        alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                    }
                }.onFailure {
                    runCatching {
                        alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
                    }
                }
            }
            scheduleHandlerCheck(appCtx)
        }

        fun setSleepAfterCurrentTrack(context: Context, enabled: Boolean) {
            val appCtx = context.applicationContext
            if (enabled) {
                cancelSleepTimer(appCtx)
                sleepAfterCurrentTrack = true
            } else {
                sleepAfterCurrentTrack = false
            }
        }

        fun cancelSleepTimer(context: Context) {
            val appCtx = context.applicationContext
            sleepTimerEndElapsedMs = 0L
            sleepAfterCurrentTrack = false
            mainHandler.removeCallbacks(sleepCheckRunnable)
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val existing = buildSleepAlarmPendingIntent(appCtx, PendingIntent.FLAG_NO_CREATE)
            if (alarmManager != null && existing != null) {
                alarmManager.cancel(existing)
                existing.cancel()
            }
        }

        fun triggerSleepPauseNow(context: Context) {
            val appCtx = context.applicationContext
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cancelSleepTimer(appCtx)
                pauseActivePlayerDirect()
                onSleepTimerExpired?.invoke()
            } else {
                mainHandler.post {
                    cancelSleepTimer(appCtx)
                    pauseActivePlayerDirect()
                    onSleepTimerExpired?.invoke()
                }
            }
        }

        private fun pauseActivePlayerDirect() {
            onWebViewPauseAction?.invoke()
            currentMirrorState = currentMirrorState?.copy(isPlaying = false, isBuffering = false)
            activeInstance?.onMirrorStateApplied(currentMirrorState)
        }

        private fun buildSleepAlarmPendingIntent(context: Context, flags: Int): PendingIntent? {
            val intent = Intent(context, SleepTimerReceiver::class.java)
            return PendingIntent.getBroadcast(
                context,
                SLEEP_ALARM_REQUEST_CODE,
                intent,
                flags or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun cacheDirectory(context: Context): File =
            File(context.cacheDir, "media3_audio_cache")

        fun clearMediaCache(context: Context): Long {
            val dir = cacheDirectory(context)
            val before = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            dir.listFiles()?.forEach { it.deleteRecursively() }
            return before
        }
    }
}
