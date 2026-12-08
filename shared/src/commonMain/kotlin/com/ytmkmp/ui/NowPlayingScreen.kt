@file:OptIn(ExperimentalFoundationStyleApi::class, ExperimentalLayoutApi::class)

package com.ytmkmp.ui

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
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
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
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ytmkmp.api.VideoChapter
import com.ytmkmp.player.PRE_GAIN_MAX
import com.ytmkmp.player.PRE_GAIN_MIN
import com.ytmkmp.player.PRE_GAIN_PRESETS
import com.ytmkmp.player.PlaybackProgressState
import com.ytmkmp.player.PlaybackQuality
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlatformVideoSurface
import com.ytmkmp.player.PlayerUiState
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.RepeatMode
import com.ytmkmp.player.SUPPORTED_PLAYBACK_SPEEDS
import com.ytmkmp.player.SleepTimerState
import com.ytmkmp.player.VideoSlotBounds
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmpty
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyContent
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyDescription
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyHeader
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyTitle
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSlider
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSpinner
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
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
    onPlaybackQualityChange: (PlaybackQuality) -> Unit = {},
    onEnterPip: (() -> Unit)? = null,
    onVideoSlotBoundsChanged: ((VideoSlotBounds?) -> Unit)? = null,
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
            // Top Header Bar with flat Song / Video Toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                ShadcnButton(
                    onClick = onCollapse,
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = "Thu gọn",
                        tint = LumenColors.TextPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(LumenColors.SurfaceElevated)
                        .border(0.5.dp, LumenColors.Border, RoundedCornerShape(6.dp))
                        .padding(3.dp),
                ) {
                    val audioActive = !state.videoMode
                    ShadcnButton(
                        onClick = { if (state.videoMode) onToggleVideoMode() },
                        variant = if (audioActive) ButtonVariant.Default else ButtonVariant.Ghost,
                        size = ButtonSize.Xs,
                        style = if (audioActive) YtmShadcnStyles.primaryButton else YtmShadcnStyles.ghostIconButton,
                    ) {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = if (audioActive) LumenColors.OnPrimary else LumenColors.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                        ShadcnText(
                            text = "Bài hát",
                            style = ShadcnTextStyle.LabelMedium,
                            color = if (audioActive) LumenColors.OnPrimary else LumenColors.TextMuted,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    val videoEnabled = !track.isDemoTrack
                    val videoActive = state.videoMode && videoEnabled
                    ShadcnButton(
                        onClick = { if (!state.videoMode) onToggleVideoMode() },
                        enabled = videoEnabled,
                        variant = if (videoActive) ButtonVariant.Default else ButtonVariant.Ghost,
                        size = ButtonSize.Xs,
                        style = if (videoActive) YtmShadcnStyles.primaryButton else YtmShadcnStyles.ghostIconButton,
                    ) {
                        Icon(
                            Icons.Default.Movie,
                            contentDescription = null,
                            tint = if (videoActive) LumenColors.OnPrimary else LumenColors.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                        ShadcnText(
                            text = "Video",
                            style = ShadcnTextStyle.LabelMedium,
                            color = if (videoActive) LumenColors.OnPrimary else LumenColors.TextMuted,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (state.videoMode && !track.isDemoTrack && onEnterPip != null) {
                        ShadcnButton(
                            onClick = onEnterPip,
                            variant = ButtonVariant.Ghost,
                            size = ButtonSize.Icon,
                            style = YtmShadcnStyles.ghostIconButton,
                        ) {
                            Icon(
                                Icons.Default.PictureInPictureAlt,
                                contentDescription = "Hình trong hình (PiP)",
                                tint = LumenColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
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
                ShadcnText(
                    text = state.statusNote,
                    style = ShadcnTextStyle.LabelSmall,
                    color = LumenColors.TextMuted,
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
                        .padding(bottom = 8.dp, start = 12.dp, end = 12.dp),
                ) {
                    NowPlayingTab.entries.forEach { tab ->
                        val label = when (tab) {
                            NowPlayingTab.QUEUE -> "Hàng đợi (${state.queue.size})"
                            NowPlayingTab.CHAPTERS -> "Chapters (${state.chapters.size})"
                            else -> tab.label
                        }
                        val selected = activeTab == tab
                        YtmSelectChip(
                            label = label,
                            selected = selected,
                            onClick = { activeTab = tab },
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
                        artworkSize = 270.dp,
                        onTogglePlayPause = onTogglePlayPause,
                        onPrevious = onPrevious,
                        onNext = onNext,
                        onSeekSeconds = onSeekSeconds,
                        onSeekByMs = onSeekByMs,
                        onPreGainChange = onPreGainChange,
                        onPlaybackSpeedChange = onPlaybackSpeedChange,
                        onPlaybackQualityChange = onPlaybackQualityChange,
                        onVideoSlotBoundsChanged = onVideoSlotBoundsChanged,
                        onAdvanceCycle = onAdvanceCycle,
                        onToggleSmartShuffle = onToggleSmartShuffle,
                        onCycleRepeat = onCycleRepeat,
                        onToggleLike = onToggleLike,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(8.dp))
                            .background(LumenColors.Surface)
                            .border(0.5.dp, LumenColors.Border, RoundedCornerShape(8.dp)),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                        ) {
                            YtmSelectChip(
                                label = "Hàng đợi (${state.queue.size})",
                                selected = rightSideTab == NowPlayingTab.QUEUE,
                                onClick = { rightSideTab = NowPlayingTab.QUEUE },
                            )
                            YtmSelectChip(
                                label = "Chapters (${state.chapters.size})",
                                selected = rightSideTab == NowPlayingTab.CHAPTERS,
                                onClick = { rightSideTab = NowPlayingTab.CHAPTERS },
                            )
                            YtmSelectChip(
                                label = "Lời bài hát",
                                selected = rightSideTab == NowPlayingTab.LYRICS,
                                onClick = { rightSideTab = NowPlayingTab.LYRICS },
                            )
                        }
                        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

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
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
                    when (activeTab) {
                        NowPlayingTab.PLAYER -> PlayerControlsPanel(
                            track = track,
                            audioEngine = audioEngine,
                            state = state,
                            progressFlow = progressFlow,
                            artworkSize = 240.dp,
                            onTogglePlayPause = onTogglePlayPause,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            onSeekSeconds = onSeekSeconds,
                            onSeekByMs = onSeekByMs,
                            onPreGainChange = onPreGainChange,
                            onPlaybackSpeedChange = onPlaybackSpeedChange,
                            onPlaybackQualityChange = onPlaybackQualityChange,
                            onVideoSlotBoundsChanged = onVideoSlotBoundsChanged,
                            onAdvanceCycle = onAdvanceCycle,
                            onToggleSmartShuffle = onToggleSmartShuffle,
                            onCycleRepeat = onCycleRepeat,
                            onToggleLike = onToggleLike,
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
    @Suppress("UNUSED_VARIABLE")
    val keepUnusedParamRefs = onVolumeChange.hashCode() + onExtendSleepTimerFiveMin.hashCode() + onCancelSleepTimer.hashCode()
}

@Composable
private fun SaveResumePointButton(
    track: QueueTrack,
    progressFlow: StateFlow<PlaybackProgressState>,
    onSaveResumePoint: (QueueTrack, String) -> Unit,
) {
    val progress by progressFlow.collectAsState()
    ShadcnButton(
        onClick = { onSaveResumePoint(track, formatMmSs(progress.positionSeconds)) },
        variant = ButtonVariant.Outline,
        size = ButtonSize.Xs,
        style = YtmShadcnStyles.secondaryButton,
    ) {
        Icon(
            Icons.Default.BookmarkAdd,
            contentDescription = "Lưu điểm dừng",
            tint = LumenColors.Primary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = formatMmSs(progress.positionSeconds),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = LumenColors.TextPrimary,
        )
    }
}

@Composable
private fun PlayerControlsPanel(
    track: QueueTrack,
    audioEngine: PlatformAudioEngine,
    state: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    artworkSize: Dp,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekSeconds: (Int) -> Unit,
    onSeekByMs: (Long) -> Unit,
    onPreGainChange: (Float) -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onPlaybackQualityChange: (PlaybackQuality) -> Unit,
    onVideoSlotBoundsChanged: ((VideoSlotBounds?) -> Unit)?,
    onAdvanceCycle: (String) -> Unit,
    onToggleSmartShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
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
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Transparent)
                    .border(0.5.dp, LumenColors.Border, RoundedCornerShape(6.dp)),
            ) {
                PlatformVideoSurface(
                    engine = audioEngine,
                    modifier = Modifier.fillMaxSize(),
                    onBoundsChanged = onVideoSlotBoundsChanged,
                )
            }
        } else {
            RemoteThumbnail(
                url = track.resolvedThumbnailUrl,
                contentDescription = track.title,
                size = artworkSize,
                shape = RoundedCornerShape(8.dp),
                fallbackUrl = if (!track.isDemoTrack) "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg" else null,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(horizontal = 8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                ShadcnText(
                    text = track.title,
                    style = ShadcnTextStyle.TitleLarge,
                    color = LumenColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                ShadcnText(
                    text = track.artistName,
                    style = ShadcnTextStyle.BodyMedium,
                    color = LumenColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ShadcnButton(
                onClick = onToggleLike,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
            ) {
                Icon(
                    imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Thích bài hát",
                    tint = if (isLiked) LumenColors.Danger else LumenColors.TextMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Seekbar (isolated leaf composable)
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            SeekBarSection(
                progressFlow = progressFlow,
                fallbackDurationSec = track.durationSeconds,
                onSeekSeconds = onSeekSeconds,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Flat Quick Seek Controls (-10s / +10s / +30s) & Repeat Mode Toggle
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            ShadcnButton(
                onClick = { onSeekByMs(-10_000L) },
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.secondaryButton,
            ) {
                Icon(Icons.Default.Replay10, contentDescription = null, tint = LumenColors.TextPrimary, modifier = Modifier.size(16.dp))
                Text("-10s", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = LumenColors.TextPrimary)
            }
            ShadcnButton(
                onClick = { onSeekByMs(10_000L) },
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.secondaryButton,
            ) {
                Icon(Icons.Default.Forward10, contentDescription = null, tint = LumenColors.TextPrimary, modifier = Modifier.size(16.dp))
                Text("+10s", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = LumenColors.TextPrimary)
            }
            ShadcnButton(
                onClick = { onSeekByMs(30_000L) },
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.secondaryButton,
            ) {
                Icon(Icons.Default.Forward30, contentDescription = null, tint = LumenColors.TextPrimary, modifier = Modifier.size(16.dp))
                Text("+30s", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = LumenColors.TextPrimary)
            }
            val repeatActive = state.repeatMode != RepeatMode.OFF
            val repeatContentCol = if (repeatActive) Color(0xFFFFFFFF) else Color(0xFFB0BAC5)
            ShadcnButton(
                onClick = onCycleRepeat,
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = if (repeatActive) YtmShadcnStyles.chipSelected else YtmShadcnStyles.secondaryButton,
            ) {
                Icon(
                    imageVector = if (state.repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    contentDescription = null,
                    tint = repeatContentCol,
                    modifier = Modifier.size(16.dp),
                )
                ShadcnText(
                    text = state.repeatMode.shortLabel,
                    style = ShadcnTextStyle.LabelMedium,
                    color = repeatContentCol,
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Main Playback Controls
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ShadcnButton(
                onClick = onToggleSmartShuffle,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
            ) {
                Icon(
                    Icons.Default.Shuffle,
                    contentDescription = "Trộn bài theo luật",
                    tint = if (state.smartShuffleEnabled) LumenColors.Primary else LumenColors.TextMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
            ShadcnButton(
                onClick = onPrevious,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "Lùi bài", tint = LumenColors.TextPrimary, modifier = Modifier.size(30.dp))
            }

            ShadcnButton(
                onClick = onTogglePlayPause,
                variant = ButtonVariant.Default,
                size = ButtonSize.Lg,
                style = YtmShadcnStyles.primaryPlayButton,
                modifier = Modifier.size(58.dp),
            ) {
                if (state.isLoadingStream || state.isBuffering) {
                    ShadcnSpinner(modifier = Modifier.size(24.dp))
                } else {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (state.isPlaying) "Tạm dừng" else "Phát",
                        tint = LumenColors.OnPrimary,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }

            ShadcnButton(
                onClick = onNext,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Default.SkipNext, contentDescription = "Qua bài", tint = LumenColors.TextPrimary, modifier = Modifier.size(30.dp))
            }
            ShadcnButton(
                onClick = onCycleRepeat,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
            ) {
                val repeatIcon = if (state.repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat
                Icon(
                    repeatIcon,
                    contentDescription = state.repeatMode.label,
                    tint = if (state.repeatMode != RepeatMode.OFF) LumenColors.Primary else LumenColors.TextMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Unified Flat Pre-gain / Playback Gain Block (0% - 100%)
        val blockShape = RoundedCornerShape(6.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(blockShape)
                .background(LumenColors.SurfaceElevated)
                .border(0.5.dp, LumenColors.Border, blockShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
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
                    ShadcnText(
                        text = "Pre-gain / Âm lượng phát",
                        style = ShadcnTextStyle.LabelMedium,
                        color = LumenColors.TextPrimary,
                    )
                }
                Text(
                    text = "${(state.preGainVolume * 100).roundToInt()}%",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = LumenColors.Primary,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            ShadcnSlider(
                value = state.preGainVolume.coerceIn(PRE_GAIN_MIN, PRE_GAIN_MAX),
                onValueChange = onPreGainChange,
                valueRange = PRE_GAIN_MIN..PRE_GAIN_MAX,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                PRE_GAIN_PRESETS.forEach { preset ->
                    val selected = abs(state.preGainVolume - preset) < 0.015f
                    ShadcnButton(
                        onClick = { onPreGainChange(preset) },
                        variant = ButtonVariant.Outline,
                        size = ButtonSize.Sm,
                        style = if (selected) YtmShadcnStyles.chipSelected else YtmShadcnStyles.chipUnselected,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "${(preset * 100).roundToInt()}%",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) Color(0xFFFFFFFF) else Color(0xFFB0BAC5),
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Playback Speed & Active Playlist Cycle Row
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            var showSpeedMenu by remember { mutableStateOf(false) }
            Box {
                ShadcnButton(
                    onClick = { showSpeedMenu = true },
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    Text(
                        text = "${formatSpeed(state.playbackSpeed)}x",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (state.playbackSpeed != 1.0f) LumenColors.Primary else LumenColors.TextPrimary,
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
                                    color = if (spd == state.playbackSpeed) LumenColors.Primary else LumenColors.TextPrimary,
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

            var showQualityMenu by remember { mutableStateOf(false) }
            Box {
                ShadcnButton(
                    onClick = { showQualityMenu = true },
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    Text(
                        text = state.playbackQuality.label,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (state.playbackQuality != PlaybackQuality.AUTO) LumenColors.Primary else LumenColors.TextPrimary,
                    )
                }
                DropdownMenu(
                    expanded = showQualityMenu,
                    onDismissRequest = { showQualityMenu = false },
                ) {
                    PlaybackQuality.entries.forEach { q ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = q.label,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (q == state.playbackQuality) LumenColors.Primary else LumenColors.TextPrimary,
                                )
                            },
                            onClick = {
                                showQualityMenu = false
                                onPlaybackQualityChange(q)
                            },
                        )
                    }
                }
            }

            val pid = state.activePlaylistId
            if (!pid.isNullOrBlank()) {
                Text(
                    text = "Cycle #${state.activeCycle} (${state.activeCompletedCycles} vòng)",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = LumenColors.Primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ShadcnButton(
                    onClick = { onAdvanceCycle(pid) },
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    ShadcnText("Qua cycle mới", style = ShadcnTextStyle.LabelMedium, color = LumenColors.TextPrimary, maxLines = 1)
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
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

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ShadcnSlider(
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
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = formatMmSs(displaySeconds),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = LumenColors.TextMuted,
            )
            Text(
                text = formatMmSs(maxSec),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = LumenColors.TextMuted,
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
            ShadcnEmpty {
                ShadcnEmptyHeader {
                    ShadcnEmptyTitle("Chưa có Chapters")
                    ShadcnEmptyDescription("Video / bài hát này chưa có mốc thời gian (Chapters).")
                }
            }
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
                    .background(if (isActive) LumenColors.PrimarySoft else Color.Transparent)
                    .clickable { onSeekChapter(chapter) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = formatMmSs((chapter.startTimeMs / 1000L).toInt()),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (isActive) LumenColors.Primary else LumenColors.TextMuted,
                )
                ShadcnText(
                    text = chapter.title,
                    style = ShadcnTextStyle.BodyMedium,
                    color = if (isActive) LumenColors.Primary else LumenColors.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isActive) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = "Đang phát",
                        tint = LumenColors.Primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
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
            ShadcnEmpty {
                ShadcnEmptyHeader {
                    ShadcnEmptyTitle("Hàng đợi trống")
                    ShadcnEmptyDescription("Chọn một bài hát hoặc trộn playlist để thêm vào hàng đợi.")
                }
            }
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
                    .background(if (isCurrent) LumenColors.PrimarySoft else Color.Transparent)
                    .clickable { onSelectIndex(idx) }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DragHandle,
                    contentDescription = "Kéo đổi vị trí",
                    tint = LumenColors.TextMuted,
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
                    ShadcnText(
                        text = item.title,
                        style = ShadcnTextStyle.BodyMedium,
                        color = if (isCurrent) LumenColors.Primary else LumenColors.TextPrimary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ShadcnText(
                        text = "${item.artistName} · ${item.duration}",
                        style = ShadcnTextStyle.BodySmall,
                        color = LumenColors.TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ShadcnButton(
                    onClick = { onMoveItem(idx, idx - 1) },
                    enabled = idx > 0,
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Lên", tint = LumenColors.TextMuted, modifier = Modifier.size(18.dp))
                }
                ShadcnButton(
                    onClick = { onMoveItem(idx, idx + 1) },
                    enabled = idx < queue.lastIndex,
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Xuống", tint = LumenColors.TextMuted, modifier = Modifier.size(18.dp))
                }
                ShadcnButton(
                    onClick = { onRemoveItem(idx) },
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Xóa khỏi hàng đợi", tint = LumenColors.TextMuted, modifier = Modifier.size(18.dp))
                }
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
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
            ShadcnProgress(value = 0.5f, modifier = Modifier.fillMaxWidth().height(2.dp))
            Spacer(modifier = Modifier.height(12.dp))
            ShadcnText(
                text = "Đang tải lời bài hát từ InnerTube...",
                style = ShadcnTextStyle.BodySmall,
                color = LumenColors.TextMuted,
            )
        } else if (!state.lyricsText.isNullOrBlank()) {
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShadcnText(
                        text = state.lyricsText,
                        style = ShadcnTextStyle.BodyLarge,
                        color = LumenColors.TextPrimary,
                    )
                    if (!state.lyricsSource.isNullOrBlank()) {
                        ShadcnText(
                            text = state.lyricsSource,
                            style = ShadcnTextStyle.LabelSmall,
                            color = LumenColors.TextMuted,
                        )
                    }
                }
            }
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                ShadcnEmpty {
                    ShadcnEmptyHeader {
                        ShadcnEmptyTitle("Chưa có lời bài hát")
                        ShadcnEmptyDescription(state.lyricsSource ?: "Chưa có lời bài hát cho bài này.")
                    }
                    ShadcnEmptyContent {
                        ShadcnButton(
                            onClick = onReload,
                            variant = ButtonVariant.Outline,
                            size = ButtonSize.Sm,
                            style = YtmShadcnStyles.secondaryButton,
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = LumenColors.TextPrimary, modifier = Modifier.size(16.dp))
                            ShadcnText("Tải lại", color = LumenColors.TextPrimary)
                        }
                    }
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
