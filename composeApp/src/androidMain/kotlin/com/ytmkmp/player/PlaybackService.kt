package com.ytmkmp.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ytmkmp.MainActivity
import okhttp3.OkHttpClient
import java.io.File

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null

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

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheDataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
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
        }

        val sessionIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        exoPlayer = player
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionIntent)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        exoPlayer = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var activeRequestHeaders: Map<String, String> = emptyMap()

        @Volatile
        var onNextAction: (() -> Unit)? = null

        @Volatile
        var onPreviousAction: (() -> Unit)? = null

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
