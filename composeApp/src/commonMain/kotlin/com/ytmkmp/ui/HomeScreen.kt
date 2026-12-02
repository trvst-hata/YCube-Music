package com.ytmkmp.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackHistory

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    authenticated: Boolean,
    loadingHome: Boolean,
    playlists: List<PlaylistStats>,
    recommendations: List<RemoteTrack>,
    recentHistory: List<PlaybackHistory>,
    onResumePlaylist: (PlaylistStats) -> Unit,
    onPlayRemoteTrack: (RemoteTrack) -> Unit,
    onEnqueueRemoteTrack: (RemoteTrack) -> Unit,
    onPlayHistoryItem: (PlaybackHistory) -> Unit,
    onRefreshRecommendations: () -> Unit,
    onOpenCreatePlaylist: () -> Unit,
    onOpenAuth: () -> Unit,
) {
    val resumePlaylists = playlists.filter { stats ->
        val r = stats.resumeState
        (r != null && r.positionMs > 5_000L && (r.durationMs <= 0L || r.positionMs < (r.durationMs * 0.95).toLong())) ||
            !stats.playlist.lastTrackId.isNullOrBlank()
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Trang chủ & Khám phá", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = if (authenticated) "Đã kết nối YouTube Music · Phát trực tiếp & Read-Only Sync" else "Chế độ Local Demo · Đăng nhập để phát & đồng bộ YouTube Music",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!authenticated) {
                        OutlinedButton(onClick = onOpenAuth) {
                            Text("Đăng nhập", maxLines = 1)
                        }
                    }
                    Button(onClick = onOpenCreatePlaylist) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Tạo Playlist", maxLines = 1)
                    }
                }
            }
        }

        // Per-Playlist Resume Points Section
        item {
            Text("Tiếp tục nghe theo từng Playlist", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            if (resumePlaylists.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small),
                ) {
                    Text(
                        text = "Chưa có playlist nghe dở. Khi bạn nghe nhạc, tiến độ và Cycle từng playlist sẽ tự động lưu mỗi 3 giây.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(resumePlaylists, key = { it.playlist.id }, contentType = { "resume_card" }) { stats ->
                        val r = stats.resumeState
                        val posMmSs = if (r != null) {
                            formatMmSs((r.positionMs / 1000L).toInt())
                        } else {
                            stats.playlist.lastTimestamp ?: "00:00"
                        }
                        val cycleNum = r?.currentCycle ?: stats.playlist.currentCycle
                        val completed = r?.completedCycles ?: stats.playlist.completedCycles
                        val progress = if (r != null && r.durationMs > 0L) {
                            (r.positionMs.toFloat() / r.durationMs.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .width(275.dp)
                                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), MaterialTheme.shapes.medium)
                                .clickable { onResumePlaylist(stats) },
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Bookmark,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stats.playlist.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        stats.resumeTrackTitle?.let { trackTitle ->
                                            Text(
                                                text = trackTitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = "@ $posMmSs · Cycle #$cycleNum (đã qua $completed)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Nghe tiếp")
                                }
                                if (progress > 0f) {
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Quick Recommendations Section
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Gợi ý nhanh (InnerTube)", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onRefreshRecommendations, enabled = !loadingHome) {
                    Icon(Icons.Default.Refresh, contentDescription = "Làm mới gợi ý")
                }
            }
            if (loadingHome) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        if (recommendations.isEmpty() && !loadingHome) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                        .padding(14.dp),
                ) {
                    Text(
                        text = if (authenticated) {
                            "Bấm nút Làm mới để tải gợi ý từ trang chủ YouTube Music."
                        } else {
                            "Đăng nhập tài khoản Google / YouTube Music để nhận gợi ý cá nhân hóa từ InnerTube."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(recommendations, key = { "rec_${it.videoId}" }, contentType = { "home_track" }) { track ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                        .clickable { onPlayRemoteTrack(track) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    RemoteThumbnail(
                        url = track.thumbnailUrl,
                        contentDescription = track.title,
                        size = 44.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artistName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { onEnqueueRemoteTrack(track) }) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Thêm vào hàng đợi")
                    }
                    IconButton(onClick = { onPlayRemoteTrack(track) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Phát", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        // Recent History Section
        if (recentHistory.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text("Nghe gần đây (${recentHistory.size})", style = MaterialTheme.typography.titleMedium)
            }
            items(recentHistory.take(10), key = { "hist_${it.videoId}" }, contentType = { "home_history" }) { item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight()
                        .clickable { onPlayHistoryItem(item) }
                        .padding(vertical = 8.dp),
                ) {
                    RemoteThumbnail(
                        url = item.thumbnailUrl,
                        contentDescription = item.title,
                        size = 40.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "${item.artist} · ${item.playCount} lượt",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (item.isWatchedOnYouTube != 0L) {
                                YouTubeWatchedBadge(percentWatched = item.youtubePercentWatched.toInt())
                            }
                        }
                    }
                    IconButton(onClick = { onPlayHistoryItem(item) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Phát lại")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            }
        }
    }
}
