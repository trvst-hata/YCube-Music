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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.data.isActualWatchedHistoryItem
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.player.isConsideredWatched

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
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        shape = MaterialTheme.shapes.extraSmall,
        modifier = modifier.border(
            1.dp,
            MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f),
            MaterialTheme.shapes.extraSmall,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.secondary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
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
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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

    Column(modifier = Modifier.fillMaxSize()) {
        // Unified History Header + Filter Controls (compact 18.dp spinner beside clear button)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Lịch sử (${visibleItems.size})",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    if (syncingYouTubeHistory) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .size(18.dp)
                                .testTag("history_sync_spinner"),
                        )
                    }
                    if (actualHistory.isNotEmpty()) {
                        IconButton(onClick = onClearAllHistory) {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = "Xóa tất cả",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                if (actualHistory.isNotEmpty()) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Lọc lịch sử...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Xóa từ khóa tìm kiếm")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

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
                            searchQuery.isNotBlank() && actualHistory.isNotEmpty() ->
                                "Không tìm thấy mục nào khớp \"$searchQuery\"."
                            !authenticated ->
                                "Chưa có lịch sử phát. Đăng nhập để đồng bộ lịch sử YouTube theo thời gian thực."
                            else ->
                                "Chưa có lịch sử phát."
                        }
                        Text(
                            text = emptyMsg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (searchQuery.isNotBlank() && actualHistory.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { searchQuery = "" },
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text("Xóa bộ lọc")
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
                                    IconButton(
                                        onClick = { openMenuVideoId = item.videoId },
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
                                        expanded = openMenuVideoId == item.videoId,
                                        onDismissRequest = { openMenuVideoId = null },
                                    ) {
                                        if (canResume) {
                                            DropdownMenuItem(
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Default.PlayArrow,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                    )
                                                },
                                                text = { Text("Phát tiếp ($posLabel)") },
                                                onClick = {
                                                    openMenuVideoId = null
                                                    onPlayHistoryItem(item, true)
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                                            text = { Text("Phát từ đầu") },
                                            onClick = {
                                                openMenuVideoId = null
                                                onPlayHistoryItem(item, false)
                                            },
                                        )
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            text = { Text("Xóa khỏi lịch sử", color = MaterialTheme.colorScheme.error) },
                                            onClick = {
                                                openMenuVideoId = null
                                                onDeleteHistoryItem(item.videoId)
                                            },
                                        )
                                    }
                                }
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    }
                }
            }
        }
    }
}
