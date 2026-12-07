@file:OptIn(ExperimentalFoundationStyleApi::class)

package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackHistory
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmpty
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyContent
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyDescription
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyHeader
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyTitle
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSpinner
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LumenColors.Canvas),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(LumenColors.Canvas)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            YCubeBrandTitle(modifier = Modifier.weight(1f))
            ShadcnButton(
                onClick = onOpenSearch,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
                modifier = Modifier.testTag("home_search_button"),
            ) {
                Icon(
                    Icons.Default.Search,
                    contentDescription = "Tìm kiếm",
                    tint = LumenColors.TextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
            ShadcnButton(
                onClick = onRefreshRecommendations,
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Icon,
                style = YtmShadcnStyles.ghostIconButton,
            ) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = "Làm mới",
                    tint = LumenColors.TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (!authenticated) {
                ShadcnButton(
                    onClick = onOpenAuth,
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(
                        Icons.Default.AccountCircle,
                        contentDescription = "Đăng nhập",
                        tint = LumenColors.Primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

        if (loadingHome && recommendations.isEmpty()) {
            ShadcnProgress(value = 0.5f, modifier = Modifier.fillMaxWidth().height(2.dp))
        }

        if (!loadingHome && recommendations.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().padding(24.dp),
            ) {
                ShadcnEmpty {
                    ShadcnEmptyHeader {
                        ShadcnEmptyTitle("Chưa có đề xuất")
                        ShadcnEmptyDescription(
                            if (authenticated) {
                                "Chưa tải được đề xuất trang chủ."
                            } else {
                                "Đăng nhập hoặc thử làm mới để xem đề xuất YouTube."
                            },
                        )
                    }
                    ShadcnEmptyContent {
                        ShadcnButton(
                            onClick = onRefreshRecommendations,
                            size = ButtonSize.Sm,
                            style = YtmShadcnStyles.primaryButton,
                        ) {
                            ShadcnText("Thử tải lại", color = LumenColors.OnPrimary)
                        }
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
                                ShadcnButton(
                                    onClick = { openRecommendationMenuId = track.videoId },
                                    variant = ButtonVariant.Ghost,
                                    size = ButtonSize.Icon,
                                    style = YtmShadcnStyles.ghostIconButton,
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "Thao tác",
                                        tint = LumenColors.TextMuted,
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
                                                tint = LumenColors.Primary,
                                            )
                                        },
                                        text = { ShadcnText("Phát ngay", color = LumenColors.TextPrimary) },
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
                                                tint = LumenColors.TextPrimary,
                                            )
                                        },
                                        text = { ShadcnText("Thêm vào hàng đợi", color = LumenColors.TextPrimary) },
                                        onClick = {
                                            openRecommendationMenuId = null
                                            onEnqueueRemoteTrack(track)
                                        },
                                    )
                                }
                            }
                        },
                    )
                    ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                }

                if (loadingMore) {
                    item(key = "home_load_more", contentType = "home_load_more") {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                        ) {
                            ShadcnSpinner(modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }
}
