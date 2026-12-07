@file:OptIn(ExperimentalFoundationStyleApi::class)

package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ytmkmp.player.PlaybackProgressState
import com.ytmkmp.player.PlayerUiState
import com.ytmkmp.player.SleepTimerState
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSpinner
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import kotlinx.coroutines.flow.StateFlow

@Composable
fun MiniPlayerBar(
    state: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    sleepTimerFlow: StateFlow<SleepTimerState>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = state.currentTrack

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(LumenColors.SurfaceElevated),
    ) {
        if (track != null) {
            MiniPlayerProgressBar(progressFlow = progressFlow, fallbackDurationSec = track.durationSeconds)
        } else {
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))
        }

        if (track == null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(horizontal = 16.dp),
            ) {
                ShadcnText(
                    text = "Chọn bài hát để phát",
                    style = ShadcnTextStyle.BodySmall,
                    muted = true,
                    color = LumenColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SleepTimerCompactBadge(
                    sleepTimerFlow = sleepTimerFlow,
                    onClick = onOpenSleepTimer,
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .clickable { onExpand() }
                    .padding(horizontal = 12.dp),
            ) {
                RemoteThumbnail(
                    url = track.resolvedThumbnailUrl,
                    contentDescription = track.title,
                    size = 44.dp,
                    shape = RoundedCornerShape(6.dp),
                    fallbackUrl = if (!track.isDemoTrack) "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg" else null,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    ShadcnText(
                        text = track.title,
                        style = ShadcnTextStyle.TitleSmall,
                        color = LumenColors.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MiniPlayerSubtitle(
                        artistName = track.artistName,
                        progressFlow = progressFlow,
                        fallbackDurationSec = track.durationSeconds,
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(40.dp),
                ) {
                    if (state.isBuffering || state.isLoadingStream) {
                        ShadcnSpinner(modifier = Modifier.size(20.dp))
                    } else {
                        ShadcnButton(
                            onClick = onTogglePlayPause,
                            variant = ButtonVariant.Ghost,
                            size = ButtonSize.Icon,
                            style = YtmShadcnStyles.ghostIconButton,
                        ) {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (state.isPlaying) "Tạm dừng" else "Phát",
                                tint = LumenColors.Primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
                ShadcnButton(
                    onClick = onNext,
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(
                        Icons.Default.SkipNext,
                        contentDescription = "Bài tiếp",
                        tint = LumenColors.TextPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerProgressBar(
    progressFlow: StateFlow<PlaybackProgressState>,
    fallbackDurationSec: Int,
) {
    val progress by progressFlow.collectAsState()
    val maxSec = progress.durationSeconds.takeIf { it > 0 } ?: fallbackDurationSec.coerceAtLeast(1)
    val ratio = (progress.positionSeconds.toFloat() / maxSec.toFloat()).coerceIn(0f, 1f)
    ShadcnProgress(
        value = ratio,
        modifier = Modifier.fillMaxWidth().height(2.dp),
    )
}

@Composable
private fun MiniPlayerSubtitle(
    artistName: String,
    progressFlow: StateFlow<PlaybackProgressState>,
    fallbackDurationSec: Int,
) {
    val progress by progressFlow.collectAsState()
    val maxSec = progress.durationSeconds.takeIf { it > 0 } ?: fallbackDurationSec.coerceAtLeast(1)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ShadcnText(
            text = artistName,
            style = ShadcnTextStyle.BodySmall,
            color = LumenColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = "• ${formatMmSs(progress.positionSeconds)}/${formatMmSs(maxSec)}",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = LumenColors.Primary,
            maxLines = 1,
        )
    }
}

fun formatMmSs(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val mins = safe / 60
    val secs = safe % 60
    return "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
}
