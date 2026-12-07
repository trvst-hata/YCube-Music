package com.ytmkmp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.VideoChapter
import com.ytmkmp.player.PRE_GAIN_MAX
import com.ytmkmp.player.PRE_GAIN_MIN
import com.ytmkmp.player.PRE_GAIN_PRESETS
import com.ytmkmp.player.PlaybackProgressState
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlatformVideoSurface
import com.ytmkmp.player.PlayerUiState
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.RepeatMode
import com.ytmkmp.player.SUPPORTED_PLAYBACK_SPEEDS
import com.ytmkmp.player.SleepTimerMode
import com.ytmkmp.player.SleepTimerState
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class NowPlayingTab(val label: String) {
    PLAYER("Đang phát"),
    QUEUE("Hàng đợi"),
    CHAPTERS("Chapters"),
    LYRICS("Lời bài hát"),
}

@Composable
fun NowPlayingScreen(
    isWideScreen: Boolean,
    audioEngine: PlatformAudioEngine,
    state: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    sleepTimerFlow: StateFlow<SleepTimerState>,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekSeconds: (Int) -> Unit,
    onSeekMs: (Long) -> Unit,
    onSeekByMs: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onPreGainChange: (Float) -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onAdvanceCycle: (String) -> Unit,
    onToggleSmartShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleVideoMode: () -> Unit,
    onToggleLike: () -> Unit,
    onSaveResumePoint: (QueueTrack, String) -> Unit,
    onOpenSleepTimer: () -> Unit,
    onExtendSleepTimerFiveMin: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    onSelectQueueIndex: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveQueueItem: (Int) -> Unit,
    onLoadLyrics: (Boolean) -> Unit,
) {
    val track = state.currentTrack ?: return
    var activeTab by remember { mutableStateOf(NowPlayingTab.PLAYER) }
    var rightSideTab by remember { mutableStateOf(NowPlayingTab.QUEUE) }

    LaunchedEffect(activeTab, rightSideTab, track.videoId) {
        val viewingLyrics = (!isWideScreen && activeTab == NowPlayingTab.LYRICS) ||
            (isWideScreen && rightSideTab == NowPlayingTab.LYRICS)
        if (viewingLyrics) {
            onLoadLyrics(false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LumenColors.Canvas),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Header Bar with Song / Video Toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Thu gọn")
                }

                // Song / Video Segmented Toggle (flat 6.dp corners)
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = LumenColors.SurfaceElevated,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(3.dp),
                    ) {
                        val audioActive = !state.videoMode
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (audioActive) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { if (state.videoMode) onToggleVideoMode() },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = if (audioActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Bài hát",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (audioActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        val videoEnabled = !track.isDemoTrack
                        val videoActive = state.videoMode && videoEnabled
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (videoActive) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = videoEnabled) { if (!state.videoMode) onToggleVideoMode() },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    Icons.Default.Movie,
                                    contentDescription = null,
                                    tint = if (videoActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Video",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (videoActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SleepTimerCompactBadge(
                        sleepTimerFlow = sleepTimerFlow,
                        onClick = onOpenSleepTimer,
                    )
                    if (track.localTrackId >= 0) {
                        SaveResumePointButton(
                            track = track,
                            progressFlow = progressFlow,
                            onSaveResumePoint = onSaveResumePoint,
                        )
                    }
                }
            }

            if (!state.statusNote.isNullOrBlank() && (!state.statusNote.startsWith("Đang lấy luồng") || state.isLoadingStream)) {
                Text(
                    text = state.statusNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }

            if (!isWideScreen) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp, start = 8.dp, end = 8.dp),
                ) {
                    NowPlayingTab.entries.forEach { tab ->
                        val label = when (tab) {
                            NowPlayingTab.QUEUE -> "Hàng đợi (${state.queue.size})"
                            NowPlayingTab.CHAPTERS -> "Chapters (${state.chapters.size})"
                            else -> tab.label
                        }
                        FlatNowPlayingTab(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            label = label,
                        )
                    }
                }
            }

            if (isWideScreen) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    PlayerControlsPanel(
                        track = track,
                        audioEngine = audioEngine,
                        state = state,
                        progressFlow = progressFlow,
                        sleepTimerFlow = sleepTimerFlow,
                        artworkSize = 270.dp,
                        onBitmapLoaded = { _ -> },
                        onTogglePlayPause = onTogglePlayPause,
                        onPrevious = onPrevious,
                        onNext = onNext,
                        onSeekSeconds = onSeekSeconds,
                        onSeekByMs = onSeekByMs,
                        onVolumeChange = onVolumeChange,
                        onPreGainChange = onPreGainChange,
                        onPlaybackSpeedChange = onPlaybackSpeedChange,
                        onAdvanceCycle = onAdvanceCycle,
                        onToggleSmartShuffle = onToggleSmartShuffle,
                        onCycleRepeat = onCycleRepeat,
                        onToggleLike = onToggleLike,
                        onOpenSleepTimer = onOpenSleepTimer,
                        onExtendSleepTimerFiveMin = onExtendSleepTimerFiveMin,
                        onCancelSleepTimer = onCancelSleepTimer,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )

                    Surface(
                        color = LumenColors.Surface,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .border(0.5.dp, LumenColors.Border, RoundedCornerShape(8.dp)),
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                            ) {
                                FlatNowPlayingTab(
                                    selected = rightSideTab == NowPlayingTab.QUEUE,
                                    onClick = { rightSideTab = NowPlayingTab.QUEUE },
                                    label = "Hàng đợi (${state.queue.size})",
                                )
                                FlatNowPlayingTab(
                                    selected = rightSideTab == NowPlayingTab.CHAPTERS,
                                    onClick = { rightSideTab = NowPlayingTab.CHAPTERS },
                                    label = "Chapters (${state.chapters.size})",
                                )
                                FlatNowPlayingTab(
                                    selected = rightSideTab == NowPlayingTab.LYRICS,
                                    onClick = { rightSideTab = NowPlayingTab.LYRICS },
                                    label = "Lời bài hát",
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                            when (rightSideTab) {
                                NowPlayingTab.CHAPTERS -> ChaptersPanel(
                                    chapters = state.chapters,
                                    progressFlow = progressFlow,
                                    onSeekChapter = { onSeekMs(it.startTimeMs) },
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                )
                                NowPlayingTab.LYRICS -> LyricsPanel(
                                    state = state,
                                    onReload = { onLoadLyrics(true) },
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                )
                                else -> QueuePanel(
                                    queue = state.queue,
                                    currentIndex = state.currentIndex,
                                    onSelectIndex = onSelectQueueIndex,
                                    onMoveItem = onMoveQueueItem,
                                    onRemoveItem = onRemoveQueueItem,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
                    when (activeTab) {
                        NowPlayingTab.PLAYER -> PlayerControlsPanel(
                            track = track,
                            audioEngine = audioEngine,
                            state = state,
                            progressFlow = progressFlow,
                            sleepTimerFlow = sleepTimerFlow,
                            artworkSize = 240.dp,
                            onBitmapLoaded = { _ -> },
                            onTogglePlayPause = onTogglePlayPause,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            onSeekSeconds = onSeekSeconds,
                            onSeekByMs = onSeekByMs,
                            onVolumeChange = onVolumeChange,
                            onPreGainChange = onPreGainChange,
                            onPlaybackSpeedChange = onPlaybackSpeedChange,
                            onAdvanceCycle = onAdvanceCycle,
                            onToggleSmartShuffle = onToggleSmartShuffle,
                            onCycleRepeat = onCycleRepeat,
                            onToggleLike = onToggleLike,
                            onOpenSleepTimer = onOpenSleepTimer,
                            onExtendSleepTimerFiveMin = onExtendSleepTimerFiveMin,
                            onCancelSleepTimer = onCancelSleepTimer,
                            modifier = Modifier.fillMaxSize(),
                        )
                        NowPlayingTab.QUEUE -> QueuePanel(
                            queue = state.queue,
                            currentIndex = state.currentIndex,
                            onSelectIndex = onSelectQueueIndex,
                            onMoveItem = onMoveQueueItem,
                            onRemoveItem = onRemoveQueueItem,
                            modifier = Modifier.fillMaxSize(),
                        )
                        NowPlayingTab.CHAPTERS -> ChaptersPanel(
                            chapters = state.chapters,
                            progressFlow = progressFlow,
                            onSeekChapter = { onSeekMs(it.startTimeMs) },
                            modifier = Modifier.fillMaxSize(),
                        )
                        NowPlayingTab.LYRICS -> LyricsPanel(
                            state = state,
                            onReload = { onLoadLyrics(true) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SaveResumePointButton(
    track: QueueTrack,
    progressFlow: StateFlow<PlaybackProgressState>,
    onSaveResumePoint: (QueueTrack, String) -> Unit,
) {
    val progress by progressFlow.collectAsState()
    TextButton(
        onClick = { onSaveResumePoint(track, formatMmSs(progress.positionSeconds)) },
    ) {
        Icon(
            Icons.Default.BookmarkAdd,
            contentDescription = "Lưu điểm dừng",
            modifier = Modifier.padding(end = 4.dp),
        )
        Text(formatMmSs(progress.positionSeconds), fontFamily = FontFamily.Monospace)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Suppress("UNUSED_PARAMETER")
@Composable
private fun PlayerControlsPanel(
    track: QueueTrack,
    audioEngine: PlatformAudioEngine,
    state: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    sleepTimerFlow: StateFlow<SleepTimerState>,
    artworkSize: androidx.compose.ui.unit.Dp,
    onBitmapLoaded: (androidx.compose.ui.graphics.ImageBitmap?) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekSeconds: (Int) -> Unit,
    onSeekByMs: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onPreGainChange: (Float) -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onAdvanceCycle: (String) -> Unit,
    onToggleSmartShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onExtendSleepTimerFiveMin: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLiked = track.videoId in state.likedVideoIds

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = 12.dp),
    ) {
        if (state.videoMode && !track.isDemoTrack) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(LumenColors.Canvas)
                    .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
            ) {
                PlatformVideoSurface(
                    engine = audioEngine,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            RemoteThumbnail(
                url = track.resolvedThumbnailUrl,
                contentDescription = track.title,
                size = artworkSize,
                shape = RoundedCornerShape(8.dp),
                fallbackUrl = if (!track.isDemoTrack) "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg" else null,
                onBitmapLoaded = onBitmapLoaded,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(horizontal = 8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artistName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleLike) {
                Icon(
                    imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Thích bài hát",
                    tint = if (isLiked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Seekbar (isolated leaf composable — prevents PlayerControlsPanel/parent recomposition)
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            SeekBarSection(
                progressFlow = progressFlow,
                fallbackDurationSec = track.durationSeconds,
                onSeekSeconds = onSeekSeconds,
            )
        }

        // Quick Seek Controls (-10s / +10s / +30s) & Flat Repeat Mode Toggle
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            val flatQuickButtonColors = ButtonDefaults.outlinedButtonColors(
                containerColor = LumenColors.SurfaceElevated,
                contentColor = LumenColors.TextPrimary,
            )
            OutlinedButton(
                onClick = { onSeekByMs(-10_000L) },
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(0.5.dp, LumenColors.Border),
                colors = flatQuickButtonColors,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(Icons.Default.Replay10, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("-10s", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { onSeekByMs(10_000L) },
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(0.5.dp, LumenColors.Border),
                colors = flatQuickButtonColors,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(Icons.Default.Forward10, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("+10s", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { onSeekByMs(30_000L) },
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(0.5.dp, LumenColors.Border),
                colors = flatQuickButtonColors,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(Icons.Default.Forward30, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("+30s", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
            }
            val repeatActive = state.repeatMode != RepeatMode.OFF
            OutlinedButton(
                onClick = onCycleRepeat,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(0.5.dp, if (repeatActive) LumenColors.Primary else LumenColors.Border),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (repeatActive) LumenColors.PrimarySoft else LumenColors.SurfaceElevated,
                    contentColor = if (repeatActive) LumenColors.Primary else LumenColors.TextMuted,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(
                    imageVector = if (state.repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(state.repeatMode.shortLabel, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Main Playback Controls
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IconButton(onClick = onToggleSmartShuffle) {
                Icon(
                    Icons.Default.Shuffle,
                    contentDescription = "Trộn bài theo luật",
                    tint = if (state.smartShuffleEnabled) LumenColors.Primary else LumenColors.TextMuted,
                )
            }
            IconButton(onClick = onPrevious, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "Lùi bài", modifier = Modifier.size(32.dp))
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = LumenColors.Primary,
                contentColor = LumenColors.OnPrimary,
                modifier = Modifier
                    .size(58.dp)
                    .clickable { onTogglePlayPause() },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (state.isLoadingStream || state.isBuffering) {
                        CircularProgressIndicator(
                            color = LumenColors.OnPrimary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (state.isPlaying) "Tạm dừng" else "Phát",
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
            }

            IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.SkipNext, contentDescription = "Qua bài", modifier = Modifier.size(32.dp))
            }
            IconButton(onClick = onCycleRepeat) {
                val repeatIcon = if (state.repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat
                Icon(
                    repeatIcon,
                    contentDescription = state.repeatMode.label,
                    tint = if (state.repeatMode != RepeatMode.OFF) LumenColors.Primary else LumenColors.TextMuted,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Unified Flat Pre-gain / Playback Gain Block (0% - 100%)
        val blockShape = RoundedCornerShape(6.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .clip(blockShape)
                .background(LumenColors.Surface)
                .border(0.5.dp, LumenColors.Border, blockShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = LumenColors.Primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Pre-gain / Âm lượng phát",
                        style = MaterialTheme.typography.labelMedium,
                        color = LumenColors.TextPrimary,
                    )
                }
                Text(
                    text = "${(state.preGainVolume * 100).roundToInt()}%",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = LumenColors.Primary,
                )
            }
            Slider(
                value = state.preGainVolume.coerceIn(PRE_GAIN_MIN, PRE_GAIN_MAX),
                onValueChange = onPreGainChange,
                valueRange = PRE_GAIN_MIN..PRE_GAIN_MAX,
                colors = SliderDefaults.colors(
                    thumbColor = LumenColors.Primary,
                    activeTrackColor = LumenColors.Primary,
                    inactiveTrackColor = LumenColors.Border,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val presetShape = RoundedCornerShape(6.dp)
                PRE_GAIN_PRESETS.forEach { preset ->
                    val selected = abs(state.preGainVolume - preset) < 0.015f
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                            .clip(presetShape)
                            .background(if (selected) LumenColors.PrimarySoft else LumenColors.SurfaceElevated)
                            .border(
                                width = if (selected) 1.dp else 0.5.dp,
                                color = if (selected) LumenColors.Primary else LumenColors.Border,
                                shape = presetShape,
                            )
                            .clickable { onPreGainChange(preset) },
                    ) {
                        Text(
                            text = "${(preset * 100).roundToInt()}%",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) LumenColors.Primary else LumenColors.TextMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Playback Speed & Active Playlist Cycle Row
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            var showSpeedMenu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(
                    onClick = { showSpeedMenu = true },
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "${formatSpeed(state.playbackSpeed)}x",
                        fontFamily = FontFamily.Monospace,
                        color = if (state.playbackSpeed != 1.0f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
                DropdownMenu(
                    expanded = showSpeedMenu,
                    onDismissRequest = { showSpeedMenu = false },
                ) {
                    SUPPORTED_PLAYBACK_SPEEDS.forEach { spd ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "${formatSpeed(spd)}x",
                                    fontFamily = FontFamily.Monospace,
                                    color = if (spd == state.playbackSpeed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = {
                                showSpeedMenu = false
                                onPlaybackSpeedChange(spd)
                            },
                        )
                    }
                }
            }

            val pid = state.activePlaylistId
            if (!pid.isNullOrBlank()) {
                Text(
                    text = "Cycle #${state.activeCycle} (${state.activeCompletedCycles} vòng)",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { onAdvanceCycle(pid) },
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Qua cycle mới", maxLines = 1)
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FlatNowPlayingTab(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(32.dp)
            .clip(shape)
            .background(if (selected) LumenColors.PrimarySoft else LumenColors.SurfaceElevated)
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) LumenColors.Primary else LumenColors.Border,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) LumenColors.Primary else LumenColors.TextMuted,
            maxLines = 1,
        )
    }
}

@Composable
private fun SeekBarSection(
    progressFlow: StateFlow<PlaybackProgressState>,
    fallbackDurationSec: Int,
    onSeekSeconds: (Int) -> Unit,
) {
    val progress by progressFlow.collectAsState()
    val maxSec = progress.durationSeconds.takeIf { it > 0 } ?: fallbackDurationSec.coerceAtLeast(1)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val displaySeconds = if (dragging) dragValue.toInt() else progress.positionSeconds.coerceIn(0, maxSec)

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = displaySeconds.toFloat(),
            onValueChange = {
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                onSeekSeconds(dragValue.toInt())
                dragging = false
            },
            valueRange = 0f..maxSec.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = LumenColors.Primary,
                activeTrackColor = LumenColors.Primary,
                inactiveTrackColor = LumenColors.Border,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = formatMmSs(displaySeconds),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatMmSs(maxSec),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ChaptersPanel(
    chapters: List<VideoChapter>,
    progressFlow: StateFlow<PlaybackProgressState>,
    onSeekChapter: (VideoChapter) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (chapters.isEmpty()) {
        Box(contentAlignment = Alignment.Center, modifier = modifier.padding(16.dp)) {
            Text(
                text = "Video / bài hát này chưa có mốc thời gian (Chapters).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val progress by progressFlow.collectAsState()
    val activeIdx = chapters.indexOfLast { it.startTimeMs <= progress.positionMs }

    LazyColumn(
        contentPadding = PaddingValues(8.dp),
        modifier = modifier,
    ) {
        itemsIndexed(
            items = chapters,
            key = { idx, c -> "${c.startTimeMs}_$idx" },
            contentType = { _, _ -> "chapter_item" },
        ) { idx, chapter ->
            val isActive = idx == activeIdx
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isActive) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        } else {
                            Color.Transparent
                        },
                    )
                    .clickable { onSeekChapter(chapter) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = formatMmSs((chapter.startTimeMs / 1000L).toInt()),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = chapter.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isActive) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "Đang phát",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun QueuePanel(
    queue: List<QueueTrack>,
    currentIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (queue.isEmpty()) {
        Box(contentAlignment = Alignment.Center, modifier = modifier) {
            Text(
                text = "Hàng đợi đang trống.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(8.dp),
        modifier = modifier,
    ) {
        itemsIndexed(
            items = queue,
            key = { _, t -> t.queueKey },
            contentType = { _, _ -> "queue_item" },
        ) { idx, item ->
            val isCurrent = idx == currentIndex
            var dragAccumulator by remember(item.queueKey) { mutableFloatStateOf(0f) }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
                    .background(
                        if (isCurrent) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                        } else {
                            Color.Transparent
                        },
                    )
                    .clickable { onSelectIndex(idx) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DragHandle,
                    contentDescription = "Kéo đổi vị trí",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .pointerInput(idx, queue.size) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragAccumulator = 0f },
                                onDrag = { _, dragAmount ->
                                    dragAccumulator += dragAmount.y
                                    val threshold = 48f
                                    if (dragAccumulator > threshold && idx + 1 < queue.size) {
                                        onMoveItem(idx, idx + 1)
                                        dragAccumulator = 0f
                                    } else if (dragAccumulator < -threshold && idx > 0) {
                                        onMoveItem(idx, idx - 1)
                                        dragAccumulator = 0f
                                    }
                                },
                            )
                        },
                )
                RemoteThumbnail(
                    url = item.resolvedThumbnailUrl,
                    contentDescription = item.title,
                    size = 38.dp,
                    fallbackUrl = if (!item.isDemoTrack) "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg" else null,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${item.artistName} · ${item.duration}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { onMoveItem(idx, idx - 1) },
                    enabled = idx > 0,
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Lên", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { onMoveItem(idx, idx + 1) },
                    enabled = idx < queue.lastIndex,
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Xuống", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { onRemoveItem(idx) }) {
                    Icon(Icons.Default.Close, contentDescription = "Xóa khỏi hàng đợi", modifier = Modifier.size(18.dp))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun LyricsPanel(
    state: PlayerUiState,
    onReload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(16.dp),
    ) {
        if (state.loadingLyrics) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Đang tải lời bài hát từ InnerTube...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!state.lyricsText.isNullOrBlank()) {
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = state.lyricsText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (!state.lyricsSource.isNullOrBlank()) {
                        Text(
                            text = state.lyricsSource,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                Text(
                    text = state.lyricsSource ?: "Chưa có lời bài hát cho bài này.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onReload,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                    Text("Tải lại")
                }
            }
        }
    }
}

private fun formatSpeed(speed: Float): String {
    val rounded = ((speed * 100f).toInt() / 100f)
    return if (rounded % 1.0f == 0f) {
        "${rounded.toInt()}.0"
    } else {
        rounded.toString().trimEnd('0').trimEnd('.')
    }
}
