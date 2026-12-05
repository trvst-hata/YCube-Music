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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.InnerTubeClient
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
    val watchedFiltered = if (hideWatched) {
        tabFiltered.filterNot(::isHistoryItemWatched)
    } else {
        tabFiltered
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

@Composable
fun WatchedStatusBadge(
    label: String = "Đã xem (>30s)",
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

@Composable
fun HistoryScreen(
    historyItems: List<PlaybackHistory>,
    authenticated: Boolean,
    syncingYouTubeHistory: Boolean,
    lastYouTubeSyncAtMs: Long = 0L,
    onSyncYouTubeHistory: () -> Unit,
    onPlayHistoryItem: (PlaybackHistory, resumeFromSaved: Boolean) -> Unit,
    onDeleteHistoryItem: (String) -> Unit,
    onClearAllHistory: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf(HistoryFilterTab.LOCAL) }
    var hideWatched by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var openMenuVideoId by remember { mutableStateOf<String?>(null) }

    val ytCount = remember(historyItems) { historyItems.count { it.isWatchedOnYouTube != 0L } }
    val watchedCount = remember(historyItems) { historyItems.count(::isHistoryItemWatched) }
    val visibleItems = remember(historyItems, selectedTab, hideWatched, searchQuery) {
        filterPlaybackHistory(historyItems, selectedTab, hideWatched, searchQuery)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact Header + Single Horizontal Chip Bar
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
                    if (authenticated) {
                        if (syncingYouTubeHistory) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.padding(horizontal = 10.dp).size(18.dp),
                            )
                        } else {
                            IconButton(onClick = onSyncYouTubeHistory) {
                                Icon(
                                    Icons.Default.CloudSync,
                                    contentDescription = "Đồng bộ YT",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    if (historyItems.isNotEmpty()) {
                        IconButton(onClick = onClearAllHistory) {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = "Xóa tất cả",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                if (historyItems.isNotEmpty()) {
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

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                ) {
                    item("tab_local") {
                        FilterChip(
                            selected = selectedTab == HistoryFilterTab.LOCAL,
                            onClick = { selectedTab = HistoryFilterTab.LOCAL },
                            label = {
                                Text(
                                    text = "${HistoryFilterTab.LOCAL.label} (${historyItems.size})",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                    item("tab_youtube") {
                        FilterChip(
                            selected = selectedTab == HistoryFilterTab.YOUTUBE,
                            onClick = { selectedTab = HistoryFilterTab.YOUTUBE },
                            label = {
                                Text(
                                    text = "${HistoryFilterTab.YOUTUBE.label} ($ytCount)",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                    item("hide_watched") {
                        FilterChip(
                            selected = hideWatched,
                            onClick = { hideWatched = !hideWatched },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (hideWatched) Icons.Default.VisibilityOff else Icons.Default.DoneAll,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = "Ẩn đã xem >30s ($watchedCount)",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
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
                        searchQuery.isNotBlank() && historyItems.isNotEmpty() ->
                            "Không tìm thấy mục nào khớp \"$searchQuery\"."
                        hideWatched && historyItems.isNotEmpty() ->
                            "Tất cả mục đều đã xem (>30s)."
                        selectedTab == HistoryFilterTab.YOUTUBE && !authenticated ->
                            "Đăng nhập để đồng bộ lịch sử YouTube."
                        selectedTab == HistoryFilterTab.YOUTUBE ->
                            "Chưa có dữ liệu YouTube. Bấm Đồng bộ YT."
                        else ->
                            "Chưa có lịch sử phát."
                    }
                    Text(
                        text = emptyMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (searchQuery.isNotBlank() && historyItems.isNotEmpty()) {
                        OutlinedButton(onClick = { searchQuery = "" }) {
                            Text("Xóa bộ lọc")
                        }
                    } else if (selectedTab == HistoryFilterTab.YOUTUBE && authenticated) {
                        OutlinedButton(onClick = onSyncYouTubeHistory, enabled = !syncingYouTubeHistory) {
                            Text("Đồng bộ YT")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(visibleItems, key = { it.videoId }, contentType = { "playback_history_row" }) { item ->
                    val watched = isHistoryItemWatched(item)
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
                    val badge = when {
                        item.isWatchedOnYouTube != 0L && item.youtubePercentWatched > 0L -> "YT ${item.youtubePercentWatched}%"
                        item.isWatchedOnYouTube != 0L -> "YT"
                        watched -> if (item.durationMs in 1L..30_000L && item.positionMs <= 30_000L) "≥80%" else ">30s"
                        else -> null
                    }
                    val subtitle = "${item.artist} • $posLabel/$durLabel"

                    MediaTrackRow(
                        title = item.title,
                        subtitle = subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                        progressRatio = ratio,
                        isWatched = watched,
                        badgeText = badge,
                        badgeIsPrimary = item.isWatchedOnYouTube != 0L,
                        onClick = { onPlayHistoryItem(item, canResume) },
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
