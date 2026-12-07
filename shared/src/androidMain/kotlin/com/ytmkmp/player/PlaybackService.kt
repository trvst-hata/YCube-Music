package com.ytmkmp.player

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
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
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ytmkmp.ui.ImageMemoryCache
import okhttp3.OkHttpClient
import java.io.File

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var pausedKeepAliveUntilElapsedMs: Long = 0L

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                exoPlayer?.let { player ->
                    player.playWhenReady = false
                    player.pause()
                }
            }
        }
    }
    private var noisyReceiverRegistered: Boolean = false

    private val releaseLocksAfterPauseRunnable = Runnable {
        if (exoPlayer?.isPlaying != true) {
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
        runCatching {
            wakeLock?.let { if (!it.isHeld) it.acquire(LOCK_TIMEOUT_MS) }
        }
        runCatching {
            wifiLock?.let { if (!it.isHeld) it.acquire() }
        }
    }

    private fun releasePlaybackLocks() {
        mainHandler.removeCallbacks(releaseLocksAfterPauseRunnable)
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        runCatching {
            wifiLock?.let { if (it.isHeld) it.release() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val cache = getOrCreateCache(applicationContext)
        val okHttp = OkHttpClient.Builder()
            .followRedirects(true)
            .addInterceptor { chain ->
                val headers = activeRequestHeaders
                val reqBuilder = chain.request().newBuilder()
                val customUa = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                reqBuilder.header(
                    "User-Agent",
                    customUa ?: "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                )
                headers.forEach { (k, v) ->
                    if (!k.equals("User-Agent", ignoreCase = true)) {
                        reqBuilder.header(k, v)
                    }
                }
                chain.proceed(reqBuilder.build())
            }
            .build()

        val upstreamFactory = OkHttpDataSource.Factory(okHttp)

        val cacheDataSourceFactory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                2_500,  // minBufferMs
                15_000, // maxBufferMs
                500,    // bufferForPlaybackMs (fast start)
                1_000,  // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheDataSourceFactory))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setHandleAudioBecomingNoisy(true)
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    lastPausedElapsedMs = 0L
                    pausedKeepAliveUntilElapsedMs = 0L
                    mainHandler.removeCallbacks(releaseLocksAfterPauseRunnable)
                    ensurePlaybackLocks()
                } else if (player.mediaItemCount > 0) {
                    if (lastPausedElapsedMs <= 0L) {
                        lastPausedElapsedMs = SystemClock.elapsedRealtime()
                    }
                    pausedKeepAliveUntilElapsedMs = SystemClock.elapsedRealtime() + PAUSE_KEEP_ALIVE_MS
                    mainHandler.removeCallbacks(releaseLocksAfterPauseRunnable)
                    mainHandler.postDelayed(releaseLocksAfterPauseRunnable, PAUSE_KEEP_ALIVE_MS)
                    val posMs = player.currentPosition.coerceAtLeast(0L)
                    val durMs = player.duration.takeIf { it > 0L } ?: 0L
                    runCatching { onSyncPersistState?.invoke(posMs, durMs, "SERVICE_PAUSED") }
                } else {
                    pausedKeepAliveUntilElapsedMs = 0L
                    releasePlaybackLocks()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    val posMs = player.currentPosition.coerceAtLeast(0L)
                    val durMs = player.duration.takeIf { it > 0L } ?: 0L
                    if (sleepAfterCurrentTrack) {
                        sleepAfterCurrentTrack = false
                        player.playWhenReady = false
                        player.pause()
                    }
                    runCatching { onSyncPersistState?.invoke(posMs, durMs, "SERVICE_ENDED") }
                    runCatching { onTrackEndedAction?.invoke() }
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val posMs = player.currentPosition.coerceAtLeast(0L)
                val durMs = player.duration.takeIf { it > 0L } ?: 0L
                runCatching { onSyncPersistState?.invoke(posMs, durMs, "SERVICE_PLAYER_ERROR") }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK && player.mediaItemCount > 0) {
                    runCatching {
                        onSeekNotificationAction?.invoke(newPosition.positionMs.coerceAtLeast(0L))
                    }
                }
            }
        })

        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_PLAY_PAUSE)
                    .add(Player.COMMAND_PREPARE)
                    .add(Player.COMMAND_STOP)
                    .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_BACK)
                    .add(Player.COMMAND_SEEK_FORWARD)
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_PREPARE,
                    Player.COMMAND_STOP,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_BACK,
                    Player.COMMAND_SEEK_FORWARD,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
            }

            private fun needsStreamRefreshBeforePlay(): Boolean {
                if (player.currentMediaItem == null ||
                    player.playbackState == Player.STATE_IDLE ||
                    player.playerError != null
                ) {
                    return true
                }
                val pausedAt = lastPausedElapsedMs
                if (pausedAt > 0L && (SystemClock.elapsedRealtime() - pausedAt) >= LONG_PAUSE_REFRESH_MS) {
                    return true
                }
                val expSec = activeStreamExpiresAtSeconds
                val nowSec = System.currentTimeMillis() / 1000L
                if (expSec > 0L && nowSec + 300L >= expSec) {
                    return true
                }
                return false
            }

            override fun play() {
                if (needsStreamRefreshBeforePlay()) {
                    lastPausedElapsedMs = 0L
                    activeStreamExpiresAtSeconds = 0L
                    onPlayWhenIdleAction?.invoke() ?: run {
                        if (player.playbackState == Player.STATE_IDLE) super.prepare()
                        super.play()
                    }
                } else {
                    lastPausedElapsedMs = 0L
                    super.play()
                }
            }

            override fun prepare() {
                if (player.currentMediaItem == null) {
                    onPlayWhenIdleAction?.invoke() ?: super.prepare()
                } else {
                    super.prepare()
                }
            }

            override fun seekBack() {
                val target = (currentPosition - 10_000L).coerceAtLeast(0L)
                seekTo(target)
                onSeekNotificationAction?.invoke(target)
            }

            override fun seekForward() {
                val dur = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                val target = (currentPosition + 10_000L).coerceAtMost(dur)
                seekTo(target)
                onSeekNotificationAction?.invoke(target)
            }

            override fun seekToNext() {
                onNextAction?.invoke() ?: super.seekToNext()
            }

            override fun seekToNextMediaItem() {
                onNextAction?.invoke() ?: super.seekToNextMediaItem()
            }

            override fun seekToPrevious() {
                onPreviousAction?.invoke() ?: super.seekToPrevious()
            }

            override fun seekToPreviousMediaItem() {
                onPreviousAction?.invoke() ?: super.seekToPreviousMediaItem()
            }

            override fun hasNextMediaItem(): Boolean = player.mediaItemCount > 0 || onNextAction != null

            override fun hasPreviousMediaItem(): Boolean = player.mediaItemCount > 0 || onPreviousAction != null

            override fun getNextMediaItemIndex(): Int = if (player.mediaItemCount > 0) 0 else C.INDEX_UNSET

            override fun getPreviousMediaItemIndex(): Int = if (player.mediaItemCount > 0) 0 else C.INDEX_UNSET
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

        exoPlayer = player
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
        if (player.mediaItemCount == 0) {
            mainHandler.post {
                if (exoPlayer?.mediaItemCount == 0) {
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
        val withinPausedKeepAlive = session.player.mediaItemCount > 0 &&
            pausedKeepAliveUntilElapsedMs > SystemClock.elapsedRealtime()
        super.onUpdateNotification(session, startInForegroundRequired || withinPausedKeepAlive)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val posMs = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val durMs = exoPlayer?.duration?.takeIf { it > 0L } ?: 0L
        runCatching { onSyncPersistState?.invoke(posMs, durMs, "TASK_REMOVED") }
        val player = mediaSession?.player
        val keepRunning = player != null &&
            player.mediaItemCount > 0 &&
            (player.isPlaying || player.playWhenReady || pausedKeepAliveUntilElapsedMs > SystemClock.elapsedRealtime())
        if (!keepRunning) {
            stopSelf()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val posMs = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val durMs = exoPlayer?.duration?.takeIf { it > 0L } ?: 0L
        runCatching { onSyncPersistState?.invoke(posMs, durMs, "TRIM_MEMORY_$level") }
        ImageMemoryCache.clearRamOnly()
    }

    override fun onDestroy() {
        val posMs = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val durMs = exoPlayer?.duration?.takeIf { it > 0L } ?: 0L
        runCatching { onSyncPersistState?.invoke(posMs, durMs, "APP_DESTROY") }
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
        exoPlayer = null
        super.onDestroy()
    }

    companion object {
        private const val SLEEP_ALARM_REQUEST_CODE = 4091
        private const val LONG_PAUSE_REFRESH_MS = 5L * 60_000L
        private const val PAUSE_KEEP_ALIVE_MS = 10L * 60_000L
        private const val LOCK_TIMEOUT_MS = 6L * 60L * 60_000L

        @Volatile
        private var activeInstance: PlaybackService? = null

        internal fun currentActiveSnapshot(): EngineLiveSnapshot? {
            val player = activeInstance?.exoPlayer ?: return null
            val mediaId = player.currentMediaItem?.mediaId ?: return null
            val state = player.playbackState
            val durMs = player.duration.takeIf { it > 0L } ?: 0L
            if (mediaId.isBlank() || durMs <= 0L || state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
                return null
            }
            val playingNow = player.isPlaying
            val meta = player.mediaMetadata
            return EngineLiveSnapshot(
                mediaId = mediaId,
                isPlaying = playingNow,
                isBuffering = state == Player.STATE_BUFFERING && !playingNow,
                isReady = state == Player.STATE_READY || playingNow,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                durationMs = durMs,
                title = meta.title?.toString(),
                artistName = meta.artist?.toString(),
                thumbnailUrl = meta.artworkUri?.toString(),
            )
        }

        @Volatile
        var lastPausedElapsedMs: Long = 0L

        @Volatile
        var activeStreamExpiresAtSeconds: Long = 0L

        @Volatile
        var activeRequestHeaders: Map<String, String> = emptyMap()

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
            activeInstance?.exoPlayer?.let { player ->
                player.playWhenReady = false
                player.pause()
            }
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

        @Volatile
        private var sharedCache: SimpleCache? = null

        fun cacheDirectory(context: Context): File =
            File(context.cacheDir, "media3_audio_cache")

        fun getOrCreateCache(context: Context): SimpleCache {
            sharedCache?.let { return it }
            synchronized(this) {
                sharedCache?.let { return it }
                val dir = cacheDirectory(context).apply { mkdirs() }
                val created = SimpleCache(
                    dir,
                    LeastRecentlyUsedCacheEvictor(150L * 1024L * 1024L),
                    StandaloneDatabaseProvider(context),
                )
                sharedCache = created
                return created
            }
        }

        fun clearMediaCache(context: Context): Long {
            val dir = cacheDirectory(context)
            val before = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            synchronized(this) {
                sharedCache?.let { cache ->
                    cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }
                } ?: run {
                    dir.listFiles()?.forEach { it.deleteRecursively() }
                }
            }
            return before
        }
    }
}
