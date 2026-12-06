package com.ytmkmp.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
    playlists: List<PlaylistStats> = emptyList(),
    recommendations: List<RemoteTrack>,
    recentHistory: List<PlaybackHistory> = emptyList(),
    loadingMore: Boolean = false,
    hasMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onResumePlaylist: (PlaylistStats) -> Unit = {},
    onPlayRemoteTrack: (RemoteTrack) -> Unit,
    onPlayQueue: (List<RemoteTrack>, Int) -> Unit = { list, idx ->
        list.getOrNull(idx)?.let(onPlayRemoteTrack)
    },
    onEnqueueRemoteTrack: (RemoteTrack) -> Unit,
    onPlayHistoryItem: (PlaybackHistory) -> Unit = {},
    onRefreshRecommendations: () -> Unit,
    onOpenCreatePlaylist: () -> Unit = {},
    onOpenAuth: () -> Unit,
) {
    // Keep unused legacy callbacks cleanly referenced without unused warnings when signature is shared
    @Suppress("UNUSED_VARIABLE")
    val keepCompatRefs = playlists.size + recentHistory.size +
        onResumePlaylist.hashCode() + onPlayHistoryItem.hashCode() + onOpenCreatePlaylist.hashCode()

    var openRecommendationMenuId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val reachedEnd by remember(recommendations.size, hasMore, loadingMore, loadingHome) {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 4
        }
    }

    LaunchedEffect(reachedEnd, hasMore, loadingMore, loadingHome) {
        if (reachedEnd && hasMore && !loadingMore && !loadingHome) {
            onLoadMore()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = "YCube Music",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onOpenSearch,
                modifier = Modifier.size(38.dp).testTag("home_search_button"),
            ) {
                Icon(
                    Icons.Default.Search,
                    contentDescription = "Tìm kiếm",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            IconButton(
                onClick = onRefreshRecommendations,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = "Làm mới",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!authenticated) {
                IconButton(
                    onClick = onOpenAuth,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        Icons.Default.AccountCircle,
                        contentDescription = "Đăng nhập",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        if (loadingHome && recommendations.isEmpty()) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
        }

        if (!loadingHome && recommendations.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().padding(24.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (authenticated) {
                            "Chưa tải được đề xuất trang chủ."
                        } else {
                            "Đăng nhập hoặc thử làm mới để xem đề xuất YouTube."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(onClick = onRefreshRecommendations) {
                        Text("Thử tải lại")
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.fillMaxSize().testTag("home_feed_list"),
            ) {
                itemsIndexed(
                    items = recommendations,
                    key = { _, track -> "home_rec_${track.videoId}" },
                    contentType = { _, _ -> "home_recommendation_row" },
                ) { index, track ->
                    val fallbackThumb = "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg"
                    val resolvedThumb = track.thumbnailUrl?.takeIf { it.isNotBlank() } ?: fallbackThumb
                    val subtitle = if (track.duration.isNotBlank() && track.duration != "--:--") {
                        "${track.artistName} • ${track.duration}"
                    } else {
                        track.artistName
                    }
                    MediaTrackRow(
                        title = track.title,
                        subtitle = subtitle,
                        thumbnailUrl = resolvedThumb,
                        fallbackThumbnailUrl = fallbackThumb,
                        progressRatio = 0f,
                        isWatched = false,
                        badgeText = null,
                        onClick = { onPlayQueue(recommendations, index) },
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
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        },
                                        text = { Text("Phát ngay") },
                                        onClick = {
                                            openRecommendationMenuId = null
                                            onPlayQueue(recommendations, index)
                                        },
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = {
                                            Icon(
                                                Icons.AutoMirrored.Filled.QueueMusic,
                                                contentDescription = null,
                                            )
                                        },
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
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                }

                if (loadingMore) {
                    item(key = "home_load_more", contentType = "home_load_more") {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }
}
