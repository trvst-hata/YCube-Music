package com.ytmkmp.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.db.PlaybackHistory

enum class HistoryFilterTab(val label: String) {
    LOCAL("Lịch sử trên máy"),
    YOUTUBE("Lịch sử YouTube"),
}

fun filterPlaybackHistory(
    items: List<PlaybackHistory>,
    tab: HistoryFilterTab,
): List<PlaybackHistory> = when (tab) {
    HistoryFilterTab.LOCAL -> items
    HistoryFilterTab.YOUTUBE -> items.filter { it.isWatchedOnYouTube != 0L }
}

@Composable
fun YouTubeWatchedBadge(
    percentWatched: Int = 0,
    modifier: Modifier = Modifier,
) {
    val label = if (percentWatched > 0) "Đã xem trên YT · $percentWatched%" else "Đã xem trên YT"
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        shape = MaterialTheme.shapes.extraSmall,
        modifier = modifier.border(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
            MaterialTheme.shapes.extraSmall,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    historyItems: List<PlaybackHistory>,
    authenticated: Boolean,
    syncingYouTubeHistory: Boolean,
    onSyncYouTubeHistory: () -> Unit,
    onPlayHistoryItem: (PlaybackHistory, resumeFromSaved: Boolean) -> Unit,
    onDeleteHistoryItem: (String) -> Unit,
    onClearAllHistory: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf(HistoryFilterTab.LOCAL) }
    val ytCount = remember(historyItems) { historyItems.count { it.isWatchedOnYouTube != 0L } }
    val visibleItems = remember(historyItems, selectedTab) {
        filterPlaybackHistory(historyItems, selectedTab)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Lịch sử phát (${visibleItems.size})", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "Gộp tiến độ trên máy & YouTube · Không mất mốc cục bộ",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (authenticated) {
                            OutlinedButton(
                                onClick = onSyncYouTubeHistory,
                                enabled = !syncingYouTubeHistory,
                            ) {
                                if (syncingYouTubeHistory) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.CloudSync,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (syncingYouTubeHistory) "Đang đồng bộ..." else "Đồng bộ YT", maxLines = 1)
                            }
                        }
                        if (historyItems.isNotEmpty()) {
                            OutlinedButton(onClick = onClearAllHistory) {
                                Icon(
                                    Icons.Default.DeleteSweep,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                                Text("Xóa tất cả", maxLines = 1)
                            }
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = selectedTab == HistoryFilterTab.LOCAL,
                        onClick = { selectedTab = HistoryFilterTab.LOCAL },
                        label = { Text("${HistoryFilterTab.LOCAL.label} (${historyItems.size})") },
                    )
                    FilterChip(
                        selected = selectedTab == HistoryFilterTab.YOUTUBE,
                        onClick = { selectedTab = HistoryFilterTab.YOUTUBE },
                        label = { Text("${HistoryFilterTab.YOUTUBE.label} ($ytCount)") },
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        if (visibleItems.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        Icons.Default.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val emptyMsg = when {
                        selectedTab == HistoryFilterTab.YOUTUBE && !authenticated ->
                            "Hãy đăng nhập Google / YouTube Music trong Cài đặt để đồng bộ lịch sử đã xem trên YouTube."
                        selectedTab == HistoryFilterTab.YOUTUBE ->
                            "Chưa có dữ liệu từ Lịch sử YouTube. Bấm 'Đồng bộ YT' để tải danh sách đã xem."
                        else ->
                            "Chưa có lịch sử phát nào. Hãy phát một bài hát hoặc playlist để hệ thống tự ghi nhận."
                    }
                    Text(
                        text = emptyMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (selectedTab == HistoryFilterTab.YOUTUBE && authenticated) {
                        OutlinedButton(onClick = onSyncYouTubeHistory, enabled = !syncingYouTubeHistory) {
                            Text("Đồng bộ Lịch sử YouTube ngay")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(visibleItems, key = { it.videoId }, contentType = { "playback_history_row" }) { item ->
                    val ratio = when {
                        item.durationMs > 0L && item.positionMs > 0L ->
                            (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
                        item.youtubePercentWatched > 0L ->
                            (item.youtubePercentWatched.toFloat() / 100f).coerceIn(0f, 1f)
                        else -> 0f
                    }
                    val canResume = item.positionMs > 5_000L &&
                        (item.durationMs <= 0L || item.positionMs < (item.durationMs * 0.95).toLong())
                    val posLabel = formatMmSs((item.positionMs / 1000L).toInt())
                    val durLabel = if (item.durationMs > 0L) formatMmSs((item.durationMs / 1000L).toInt()) else "--:--"

                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), MaterialTheme.shapes.small)
                            .clickable { onPlayHistoryItem(item, canResume) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(10.dp),
                        ) {
                            RemoteThumbnail(
                                url = item.thumbnailUrl,
                                contentDescription = item.title,
                                size = 48.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = item.artist,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${item.playCount} lượt",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = if (canResume) "Tiếp $posLabel / $durLabel" else "$posLabel / $durLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (canResume) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (item.isWatchedOnYouTube != 0L) {
                                        YouTubeWatchedBadge(percentWatched = item.youtubePercentWatched.toInt())
                                    }
                                }
                                if (ratio > 0f) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { ratio },
                                        modifier = Modifier.fillMaxWidth().height(2.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onPlayHistoryItem(item, canResume) },
                                modifier = Modifier.width(38.dp),
                            ) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = "Phát lại",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            IconButton(
                                onClick = { onDeleteHistoryItem(item.videoId) },
                                modifier = Modifier.width(38.dp),
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "Xóa khỏi lịch sử",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
