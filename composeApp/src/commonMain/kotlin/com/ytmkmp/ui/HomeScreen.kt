package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackHistory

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
    var openRecommendationMenuId by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact 1-row Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Text(
                text = "Trang chủ",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!authenticated) {
                IconButton(onClick = onOpenAuth) {
                    Icon(
                        Icons.Default.AccountCircle,
                        contentDescription = "Đăng nhập",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            IconButton(onClick = onRefreshRecommendations, enabled = !loadingHome) {
                Icon(Icons.Default.Refresh, contentDescription = "Làm mới gợi ý")
            }
            IconButton(onClick = onOpenCreatePlaylist) {
                Icon(Icons.Default.Add, contentDescription = "Tạo Playlist", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (loadingHome) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
        } else {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        }

        LazyColumn(
            contentPadding = PaddingValues(vertical = 8.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            if (resumePlaylists.isNotEmpty()) {
                item(key = "resume_header") {
                    Text(
                        text = "Nghe tiếp",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                item(key = "resume_strip") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(resumePlaylists, key = { it.playlist.id }, contentType = { "resume_card" }) { stats ->
                            val r = stats.resumeState
                            val posMmSs = if (r != null) {
                                formatMmSs((r.positionMs / 1000L).toInt())
                            } else {
                                stats.playlist.lastTimestamp ?: "00:00"
                            }
                            val cycleNum = r?.currentCycle ?: stats.playlist.currentCycle
                            val progress = if (r != null && r.durationMs > 0L) {
                                (r.positionMs.toFloat() / r.durationMs.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }

                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .width(240.dp)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                                    .clickable { onResumePlaylist(stats) },
                            ) {
                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stats.playlist.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val meta = buildString {
                                                stats.resumeTrackTitle?.takeIf { it.isNotBlank() }?.let {
                                                    append(it)
                                                    append(" • ")
                                                }
                                                append("@$posMmSs • C$cycleNum")
                                            }
                                            Text(
                                                text = meta,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Icon(
                                            Icons.Default.PlayArrow,
                                            contentDescription = "Nghe tiếp",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    if (progress > 0f) {
                                        LinearProgressIndicator(
                                            progress = { progress },
                                            modifier = Modifier.fillMaxWidth().height(2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            // Quick Recommendations Section
            item(key = "rec_header") {
                Text(
                    text = "Gợi ý",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            if (recommendations.isEmpty() && !loadingHome) {
                item(key = "rec_empty") {
                    Text(
                        text = if (authenticated) "Chưa có gợi ý. Bấm Làm mới để tải." else "Đăng nhập để tải gợi ý YouTube Music.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                items(recommendations, key = { "rec_${it.videoId}" }, contentType = { "home_track" }) { track ->
                    val subtitle = if (track.duration.isNotBlank()) {
                        "${track.artistName} • ${track.duration}"
                    } else {
                        track.artistName
                    }
                    MediaTrackRow(
                        title = track.title,
                        subtitle = subtitle,
                        thumbnailUrl = track.thumbnailUrl,
                        fallbackThumbnailUrl = "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg",
                        onClick = { onPlayRemoteTrack(track) },
                        trailingContent = {
                            Box {
                                IconButton(
                                    onClick = { openRecommendationMenuId = track.videoId },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "Thao tác",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = openRecommendationMenuId == track.videoId,
                                    onDismissRequest = { openRecommendationMenuId = null },
                                ) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text("Phát ngay") },
                                        onClick = {
                                            openRecommendationMenuId = null
                                            onPlayRemoteTrack(track)
                                        },
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                                        text = { Text("Thêm vào hàng đợi") },
                                        onClick = {
                                            openRecommendationMenuId = null
                                            onEnqueueRemoteTrack(track)
                                        },
                                    )
                                }
                            }
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                }
            }

            // Recent History Section
            if (recentHistory.isNotEmpty()) {
                item(key = "hist_header") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Nghe gần đây",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                items(recentHistory.take(10), key = { "hist_${it.videoId}" }, contentType = { "home_history" }) { item ->
                    val watched = isHistoryItemWatched(item)
                    val ratio = when {
                        item.durationMs > 0L && item.positionMs > 0L ->
                            (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
                        item.youtubePercentWatched > 0L ->
                            (item.youtubePercentWatched.toFloat() / 100f).coerceIn(0f, 1f)
                        else -> 0f
                    }
                    val durLabel = if (item.durationMs > 0L) formatMmSs((item.durationMs / 1000L).toInt()) else "--:--"
                    val badge = when {
                        item.isWatchedOnYouTube != 0L && item.youtubePercentWatched > 0L -> "YT ${item.youtubePercentWatched}%"
                        item.isWatchedOnYouTube != 0L -> "YT"
                        else -> null
                    }
                    val fallbackThumb = "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg"
                    MediaTrackRow(
                        title = item.title,
                        subtitle = "${item.artist} • $durLabel",
                        thumbnailUrl = item.thumbnailUrl?.takeIf { it.isNotBlank() } ?: fallbackThumb,
                        fallbackThumbnailUrl = fallbackThumb,
                        progressRatio = ratio,
                        isWatched = watched,
                        badgeText = badge,
                        onClick = { onPlayHistoryItem(item) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                }
            }
        }
    }
}
