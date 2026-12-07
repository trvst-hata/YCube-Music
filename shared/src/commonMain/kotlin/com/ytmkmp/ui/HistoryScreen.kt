@file:OptIn(ExperimentalFoundationStyleApi::class, ExperimentalMaterial3Api::class)

package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.data.isActualWatchedHistoryItem
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.player.isConsideredWatched
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnBadge
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmpty
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyContent
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyDescription
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyHeader
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyMedia
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyTitle
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSpinner
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextField
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.BadgeVariant
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import io.github.ronjunevaldoz.shadcncompose.styles.TextFieldVariant

enum class HistoryFilterTab(val label: String) {
    LOCAL("Trên máy"),
    YOUTUBE("YouTube"),
}

fun isHistoryItemWatched(item: PlaybackHistory): Boolean = isConsideredWatched(
    positionMs = maxOf(item.positionMs, item.maxPositionMs),
    durationMs = item.durationMs,
    youtubePercentWatched = item.youtubePercentWatched,
    isWatchedOnYouTube = item.isWatchedOnYouTube != 0L,
)

fun filterUnifiedHistory(
    items: List<PlaybackHistory>,
    hideWatched: Boolean = false,
    query: String = "",
): List<PlaybackHistory> {
    val actualItems = items.filter(::isActualWatchedHistoryItem)
    val watchedFiltered = if (hideWatched) {
        actualItems.filterNot(::isHistoryItemWatched)
    } else {
        actualItems
    }
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return watchedFiltered
    val normQuery = InnerTubeClient.normalizeSearchText(trimmed)
    val tokens = normQuery.split(' ').filter { it.isNotEmpty() }
    return watchedFiltered.filter { item ->
        val rawMatch = item.title.contains(trimmed, ignoreCase = true) ||
            item.artist.contains(trimmed, ignoreCase = true)
        if (rawMatch) return@filter true
        if (normQuery.isEmpty()) return@filter false
        val titleNorm = InnerTubeClient.normalizeSearchText(item.title)
        val artistNorm = InnerTubeClient.normalizeSearchText(item.artist)
        val combined = "$titleNorm $artistNorm"
        tokens.all { combined.contains(it) }
    }
}

fun filterPlaybackHistory(
    items: List<PlaybackHistory>,
    tab: HistoryFilterTab,
    hideWatched: Boolean = false,
    query: String = "",
): List<PlaybackHistory> {
    val tabFiltered = when (tab) {
        HistoryFilterTab.LOCAL -> items
        HistoryFilterTab.YOUTUBE -> items.filter { it.isWatchedOnYouTube != 0L }
    }
    return filterUnifiedHistory(items = tabFiltered, hideWatched = hideWatched, query = query)
}

@Composable
fun WatchedStatusBadge(
    label: String = "Đã nghe",
    modifier: Modifier = Modifier,
) {
    ShadcnBadge(
        variant = BadgeVariant.Outline,
        style = YtmShadcnStyles.badgeFlatMuted,
        modifier = modifier,
    ) {
        ShadcnText(
            text = label,
            style = ShadcnTextStyle.LabelSmall,
            color = LumenColors.TextMuted,
            maxLines = 1,
        )
    }
}

@Composable
fun YouTubeWatchedBadge(
    percentWatched: Int = 0,
    modifier: Modifier = Modifier,
) {
    val label = if (percentWatched > 0) "Đã xem trên YT · $percentWatched%" else "Đã xem trên YT"
    ShadcnBadge(
        variant = BadgeVariant.Outline,
        style = YtmShadcnStyles.badgeFlatAccent,
        modifier = modifier,
    ) {
        ShadcnText(
            text = label,
            style = ShadcnTextStyle.LabelSmall,
            color = LumenColors.Primary,
            maxLines = 1,
        )
    }
}

@Composable
fun HistoryScreen(
    historyItems: List<PlaybackHistory>,
    authenticated: Boolean,
    syncingYouTubeHistory: Boolean,
    onRefreshHistory: () -> Unit = {},
    onPlayHistoryItem: (PlaybackHistory, resumeFromSaved: Boolean) -> Unit,
    onPlayHistoryQueue: ((List<PlaybackHistory>, Int, Boolean) -> Unit)? = null,
    onDeleteHistoryItem: (String) -> Unit,
    onClearAllHistory: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var openMenuVideoId by remember { mutableStateOf<String?>(null) }
    var userPullRefreshing by remember { mutableStateOf(false) }

    LaunchedEffect(syncingYouTubeHistory) {
        if (!syncingYouTubeHistory) {
            userPullRefreshing = false
        }
    }

    val actualHistory = remember(historyItems) { historyItems.filter(::isActualWatchedHistoryItem) }
    val visibleItems = remember(actualHistory, searchQuery) {
        filterUnifiedHistory(actualHistory, hideWatched = false, query = searchQuery)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LumenColors.Canvas),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(LumenColors.Canvas)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ShadcnText(
                    text = "Lịch sử (${visibleItems.size})",
                    style = ShadcnTextStyle.TitleLarge,
                    color = LumenColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                if (syncingYouTubeHistory) {
                    ShadcnSpinner(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .size(18.dp)
                            .testTag("history_sync_spinner"),
                    )
                }
                if (actualHistory.isNotEmpty()) {
                    ShadcnButton(
                        onClick = onClearAllHistory,
                        variant = ButtonVariant.Ghost,
                        size = ButtonSize.Icon,
                        style = YtmShadcnStyles.ghostIconButton,
                    ) {
                        Icon(
                            Icons.Default.DeleteSweep,
                            contentDescription = "Xóa tất cả",
                            tint = LumenColors.Danger,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (actualHistory.isNotEmpty()) {
                ShadcnTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "Lọc lịch sử...",
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = LumenColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    Icons.Default.Clear,
                                    contentDescription = "Xóa từ khóa tìm kiếm",
                                    tint = LumenColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    variant = TextFieldVariant.Default,
                    style = YtmShadcnStyles.flatInput,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

        PullToRefreshBox(
            isRefreshing = userPullRefreshing,
            onRefresh = {
                userPullRefreshing = true
                onRefreshHistory()
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            if (visibleItems.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                ) {
                    ShadcnEmpty {
                        ShadcnEmptyHeader {
                            ShadcnEmptyMedia {
                                Icon(
                                    Icons.Default.History,
                                    contentDescription = null,
                                    tint = LumenColors.TextMuted,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            val emptyMsg = when {
                                searchQuery.isNotBlank() && actualHistory.isNotEmpty() ->
                                    "Không tìm thấy mục nào khớp \"$searchQuery\"."
                                !authenticated ->
                                    "Chưa có lịch sử phát. Đăng nhập để đồng bộ lịch sử YouTube theo thời gian thực."
                                else ->
                                    "Chưa có lịch sử phát."
                            }
                            ShadcnEmptyTitle("Lịch sử trống")
                            ShadcnEmptyDescription(emptyMsg)
                        }
                        if (searchQuery.isNotBlank() && actualHistory.isNotEmpty()) {
                            ShadcnEmptyContent {
                                ShadcnButton(
                                    onClick = { searchQuery = "" },
                                    variant = ButtonVariant.Outline,
                                    size = ButtonSize.Sm,
                                    style = YtmShadcnStyles.secondaryButton,
                                ) {
                                    ShadcnText("Xóa bộ lọc", color = LumenColors.TextPrimary)
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(vertical = 4.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(visibleItems, key = { _, it -> it.videoId }, contentType = { _, _ -> "playback_history_row" }) { index, item ->
                        val ratio = when {
                            item.durationMs > 0L && item.positionMs > 0L ->
                                (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
                            item.youtubePercentWatched > 0L ->
                                (item.youtubePercentWatched.toFloat() / 100f).coerceIn(0f, 1f)
                            else -> 0f
                        }
                        val canResume = item.positionMs > 5_000L &&
                            (item.durationMs <= 0L || (item.durationMs - item.positionMs) > com.ytmkmp.player.WATCHED_END_TOLERANCE_MS)
                        val posLabel = formatMmSs((item.positionMs / 1000L).toInt())
                        val durLabel = if (item.durationMs > 0L) formatMmSs((item.durationMs / 1000L).toInt()) else ""
                        val subtitle = when {
                            canResume && durLabel.isNotBlank() -> "${item.artist} • PAUSED $posLabel/$durLabel"
                            canResume -> "${item.artist} • PAUSED $posLabel"
                            durLabel.isNotBlank() -> "${item.artist} • $durLabel"
                            else -> item.artist
                        }

                        val resolvedFallbackThumb = "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg"
                        val resolvedThumb = item.thumbnailUrl?.takeIf { it.isNotBlank() }
                            ?: resolvedFallbackThumb

                        MediaTrackRow(
                            title = item.title,
                            subtitle = subtitle,
                            thumbnailUrl = resolvedThumb,
                            fallbackThumbnailUrl = resolvedFallbackThumb,
                            progressRatio = ratio,
                            isWatched = false,
                            badgeText = null,
                            badgeIsPrimary = canResume,
                            onClick = {
                                onPlayHistoryQueue?.invoke(visibleItems, index, canResume)
                                    ?: onPlayHistoryItem(item, canResume)
                            },
                            trailingContent = {
                                Box {
                                    ShadcnButton(
                                        onClick = { openMenuVideoId = item.videoId },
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
                                        expanded = openMenuVideoId == item.videoId,
                                        onDismissRequest = { openMenuVideoId = null },
                                    ) {
                                        if (canResume) {
                                            DropdownMenuItem(
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Default.PlayArrow,
                                                        contentDescription = null,
                                                        tint = LumenColors.Primary,
                                                    )
                                                },
                                                text = { ShadcnText("Phát tiếp ($posLabel)", color = LumenColors.TextPrimary) },
                                                onClick = {
                                                    openMenuVideoId = null
                                                    onPlayHistoryItem(item, true)
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.PlayArrow,
                                                    contentDescription = null,
                                                    tint = LumenColors.TextPrimary,
                                                )
                                            },
                                            text = { ShadcnText("Phát từ đầu", color = LumenColors.TextPrimary) },
                                            onClick = {
                                                openMenuVideoId = null
                                                onPlayHistoryItem(item, false)
                                            },
                                        )
                                        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = LumenColors.Danger,
                                                )
                                            },
                                            text = { ShadcnText("Xóa khỏi lịch sử", color = LumenColors.Danger) },
                                            onClick = {
                                                openMenuVideoId = null
                                                onDeleteHistoryItem(item.videoId)
                                            },
                                        )
                                    }
                                }
                            },
                        )
                        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                    }
                }
            }
        }
    }
}
