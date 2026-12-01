package com.ytmkmp.ui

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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.player.PlaybackProgressState
import com.ytmkmp.player.PlayerUiState
import com.ytmkmp.player.SleepTimerState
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

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            if (track != null) {
                MiniPlayerProgressBar(progressFlow = progressFlow, fallbackDurationSec = track.durationSeconds)
            } else {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }

            if (track == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Chọn một bài hát để phát nhạc trực tiếp",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        .wrapContentHeight()
                        .clickable { onExpand() }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    RemoteThumbnail(
                        url = track.resolvedThumbnailUrl,
                        contentDescription = track.title,
                        size = 42.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = track.artistName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            MiniPlayerTimeLabel(progressFlow = progressFlow, fallbackDurationSec = track.durationSeconds)
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))
                    SleepTimerCompactBadge(
                        sleepTimerFlow = sleepTimerFlow,
                        onClick = onOpenSleepTimer,
                    )

                    Box(contentAlignment = Alignment.Center) {
                        if (state.isBuffering) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(24.dp),
                            )
                        } else {
                            IconButton(onClick = onTogglePlayPause) {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (state.isPlaying) "Tạm dừng" else "Phát",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    IconButton(onClick = onNext) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Bài tiếp")
                    }
                    IconButton(onClick = onExpand) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Mở trình phát")
                    }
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
    LinearProgressIndicator(
        progress = { ratio },
        modifier = Modifier.fillMaxWidth().height(2.dp),
    )
}

@Composable
private fun MiniPlayerTimeLabel(
    progressFlow: StateFlow<PlaybackProgressState>,
    fallbackDurationSec: Int,
) {
    val progress by progressFlow.collectAsState()
    val maxSec = progress.durationSeconds.takeIf { it > 0 } ?: fallbackDurationSec.coerceAtLeast(1)
    Text(
        text = "${formatMmSs(progress.positionSeconds)}/${formatMmSs(maxSec)}",
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.primary,
    )
}

fun formatMmSs(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val mins = safe / 60
    val secs = safe % 60
    return "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
}
