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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemoteBrowseItem
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.db.TrackEntity
import com.ytmkmp.player.isTrackPlayedInCurrentCycle
import kotlinx.coroutines.launch

@Immutable
data class PlaylistTrackEntry(
    val originalIndex: Int,
    val track: TrackEntity,
)

fun filterPlaylistTracks(tracks: List<TrackEntity>, query: String): List<PlaylistTrackEntry> {
    val trimmed = query.trim()
    val indexed = tracks.mapIndexed { idx, track ->
        val orig = (track.position.toInt() + 1).takeIf { it > 0 } ?: (idx + 1)
        PlaylistTrackEntry(originalIndex = orig, track = track)
    }
    if (trimmed.isEmpty()) return indexed
    val normQuery = InnerTubeClient.normalizeSearchText(trimmed)
    val tokens = normQuery.split(' ').filter { it.isNotEmpty() }
    return indexed.filter { entry ->
        val titleNorm = InnerTubeClient.normalizeSearchText(entry.track.title)
        val artistNorm = InnerTubeClient.normalizeSearchText(entry.track.artistName)
        val rawMatch = entry.track.title.contains(trimmed, ignoreCase = true) ||
            entry.track.artistName.contains(trimmed, ignoreCase = true)
        if (rawMatch) return@filter true
        if (normQuery.isEmpty()) return@filter false
        val combined = "$titleNorm $artistNorm"
        tokens.all { combined.contains(it) }
    }
}

/**
 * Keeps all unwatched tracks in the current cycle at the top (preserving originalIndex order)
 * and moves watched/crossed-out tracks to the bottom while retaining their original #index label.
 */
fun orderPlaylistEntriesWatchedLast(
    entries: List<PlaylistTrackEntry>,
    trackProgressMap: Map<String, PlaybackProgress>,
    cycleStartedAtMs: Long,
): List<PlaylistTrackEntry> {
    if (entries.size <= 1) return entries
    val unwatched = ArrayList<PlaylistTrackEntry>(entries.size)
    val watched = ArrayList<PlaylistTrackEntry>()
    for (entry in entries) {
        val t = entry.track
        val isPlayed = isTrackPlayedInCurrentCycle(
            isPlayedInCycleFlag = t.isPlayedInCycle,
            progress = trackProgressMap[t.videoId],
            durationSeconds = t.durationSeconds,
            cycleStartedAtMs = cycleStartedAtMs,
        )
        if (isPlayed) {
            watched += entry
        } else {
            unwatched += entry
        }
    }
    if (watched.isEmpty() || unwatched.isEmpty()) return entries
    return unwatched + watched
}

private sealed interface PendingDeleteAction {
    data class Tracks(
        val playlistId: String,
        val playlistTitle: String,
        val trackIds: Set<Long>,
        val summary: String,
    ) : PendingDeleteAction

    data class Playlist(
        val playlistId: String,
        val playlistTitle: String,
        val trackCount: Int,
    ) : PendingDeleteAction
}

@Composable
fun LibraryScreen(
    isWideScreen: Boolean,
    authenticated: Boolean,
    playlists: List<PlaylistStats>,
    activePlaylistId: String?,
    tracks: List<TrackEntity>,
    trackProgressMap: Map<String, PlaybackProgress>,
    selectedTrackIds: Set<Long>,
    busy: Boolean,
    onSelectPlaylist: (String) -> Unit,
    onToggleSelectTrack: (Long) -> Unit,
    onToggleSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onSyncLibrary: () -> Unit,
    onSmartShuffle: () -> Unit,
    onResumePlaylist: (PlaylistStats) -> Unit,
    onAdvanceCycle: (String) -> Unit,
    onPlayTrack: (TrackEntity) -> Unit,
    onMarkPlayed: (TrackEntity, Boolean) -> Unit,
    onMarkAllPreviousWatched: (playlistId: String, targetTrack: TrackEntity) -> Unit,
    onPushToPlaylist: (String) -> Unit,
    onOpenCreatePlaylist: () -> Unit,
    onSearchPlaylists: suspend (String) -> List<RemoteBrowseItem>,
    onImportPlaylistUrl: (urlOrId: String, saveToYouTubeAccount: Boolean, customTitle: String?, privacy: PlaylistPrivacy) -> Unit,
    onDeleteTracksExplicit: (playlistId: String, trackIds: Set<Long>) -> Unit,
    onDeletePlaylistExplicit: (playlistId: String) -> Unit,
) {
    var showPushMenu by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PendingDeleteAction?>(null) }

    val activeStats = playlists.firstOrNull { it.playlist.id == activePlaylistId }

    if (showImportDialog) {
        ImportPlaylistUrlDialog(
            authenticated = authenticated,
            busy = busy,
            onDismiss = { showImportDialog = false },
            onSearchPlaylists = onSearchPlaylists,
            onImport = { urlOrId, toAccount, title, privacy ->
                showImportDialog = false
                onImportPlaylistUrl(urlOrId, toAccount, title, privacy)
            },
        )
    }

    pendingDelete?.let { action ->
        TwoStepDeleteConfirmDialog(
            action = action,
            onDismiss = { pendingDelete = null },
            onConfirmed = {
                pendingDelete = null
                when (action) {
                    is PendingDeleteAction.Tracks -> onDeleteTracksExplicit(action.playlistId, action.trackIds)
                    is PendingDeleteAction.Playlist -> onDeletePlaylistExplicit(action.playlistId)
                }
            },
        )
    }

    if (isWideScreen) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Left Sidebar
            Column(
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.background)
                    .border(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                ) {
                    Text("PLAYLISTS (${playlists.size})", style = MaterialTheme.typography.labelMedium)
                    Row {
                        IconButton(onClick = { showImportDialog = true }, enabled = !busy) {
                            Icon(Icons.Default.Link, contentDescription = "Import Playlist từ Link")
                        }
                        IconButton(onClick = onOpenCreatePlaylist) {
                            Icon(Icons.Default.Add, contentDescription = "Tạo Playlist mới")
                        }
                        IconButton(onClick = onSyncLibrary, enabled = !busy) {
                            Icon(
                                Icons.Default.CloudSync,
                                contentDescription = "Sync 1 chạm (Chỉ đọc)",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                LazyColumn(
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(playlists, key = { it.playlist.id }, contentType = { "sidebar_playlist" }) { stats ->
                        PlaylistCardItem(
                            stats = stats,
                            selected = stats.playlist.id == activePlaylistId,
                            onClick = { onSelectPlaylist(stats.playlist.id) },
                        )
                    }
                }
            }

            // Right Track Pane
            TrackListPane(
                activeStats = activeStats,
                playlists = playlists,
                tracks = tracks,
                trackProgressMap = trackProgressMap,
                selectedTrackIds = selectedTrackIds,
                busy = busy,
                showPushMenu = showPushMenu,
                onShowPushMenuChange = { showPushMenu = it },
                onToggleSelectTrack = onToggleSelectTrack,
                onToggleSelectAll = onToggleSelectAll,
                onClearSelection = onClearSelection,
                onSyncLibrary = onSyncLibrary,
                onOpenImport = { showImportDialog = true },
                onOpenCreatePlaylist = onOpenCreatePlaylist,
                onSmartShuffle = onSmartShuffle,
                onResumePlaylist = onResumePlaylist,
                onAdvanceCycle = onAdvanceCycle,
                onPlayTrack = onPlayTrack,
                onMarkPlayed = onMarkPlayed,
                onMarkAllPreviousWatched = onMarkAllPreviousWatched,
                onPushToPlaylist = onPushToPlaylist,
                onRequestDeleteTrack = { track ->
                    val stats = activeStats ?: return@TrackListPane
                    pendingDelete = PendingDeleteAction.Tracks(
                        playlistId = stats.playlist.id,
                        playlistTitle = stats.playlist.title,
                        trackIds = setOf(track.id),
                        summary = "'${track.title}' — ${track.artistName}",
                    )
                },
                onRequestDeleteSelected = {
                    val stats = activeStats ?: return@TrackListPane
                    pendingDelete = PendingDeleteAction.Tracks(
                        playlistId = stats.playlist.id,
                        playlistTitle = stats.playlist.title,
                        trackIds = selectedTrackIds,
                        summary = "${selectedTrackIds.size} bài hát đã chọn trong '${stats.playlist.title}'",
                    )
                },
                onRequestDeletePlaylist = {
                    val stats = activeStats ?: return@TrackListPane
                    pendingDelete = PendingDeleteAction.Playlist(
                        playlistId = stats.playlist.id,
                        playlistTitle = stats.playlist.title,
                        trackCount = stats.totalTracks,
                    )
                },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    } else {
        // Mobile Portrait Layout: compact natural height playlist strip, single weight(1f) on track list
        Column(modifier = Modifier.fillMaxSize()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .wrapContentHeight(),
            ) {
                items(playlists, key = { it.playlist.id }, contentType = { "mobile_playlist_chip" }) { stats ->
                    PlaylistChip(
                        stats = stats,
                        selected = stats.playlist.id == activePlaylistId,
                        onClick = { onSelectPlaylist(stats.playlist.id) },
                    )
                }
            }

            TrackListPane(
                activeStats = activeStats,
                playlists = playlists,
                tracks = tracks,
                trackProgressMap = trackProgressMap,
                selectedTrackIds = selectedTrackIds,
                busy = busy,
                showPushMenu = showPushMenu,
                onShowPushMenuChange = { showPushMenu = it },
                onToggleSelectTrack = onToggleSelectTrack,
                onToggleSelectAll = onToggleSelectAll,
                onClearSelection = onClearSelection,
                onSyncLibrary = onSyncLibrary,
                onOpenImport = { showImportDialog = true },
                onOpenCreatePlaylist = onOpenCreatePlaylist,
                onSmartShuffle = onSmartShuffle,
                onResumePlaylist = onResumePlaylist,
                onAdvanceCycle = onAdvanceCycle,
                onPlayTrack = onPlayTrack,
                onMarkPlayed = onMarkPlayed,
                onMarkAllPreviousWatched = onMarkAllPreviousWatched,
                onPushToPlaylist = onPushToPlaylist,
                onRequestDeleteTrack = { track ->
                    val stats = activeStats ?: return@TrackListPane
                    pendingDelete = PendingDeleteAction.Tracks(
                        playlistId = stats.playlist.id,
                        playlistTitle = stats.playlist.title,
                        trackIds = setOf(track.id),
                        summary = "'${track.title}' — ${track.artistName}",
                    )
                },
                onRequestDeleteSelected = {
                    val stats = activeStats ?: return@TrackListPane
                    pendingDelete = PendingDeleteAction.Tracks(
                        playlistId = stats.playlist.id,
                        playlistTitle = stats.playlist.title,
                        trackIds = selectedTrackIds,
                        summary = "${selectedTrackIds.size} bài hát đã chọn trong '${stats.playlist.title}'",
                    )
                },
                onRequestDeletePlaylist = {
                    val stats = activeStats ?: return@TrackListPane
                    pendingDelete = PendingDeleteAction.Playlist(
                        playlistId = stats.playlist.id,
                        playlistTitle = stats.playlist.title,
                        trackCount = stats.totalTracks,
                    )
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PlaylistCardItem(
    stats: PlaylistStats,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val r = stats.resumeState
    val cyclePct = if (stats.totalTracks > 0) stats.playedTracks.toFloat() / stats.totalTracks else 0f
    val resumePct = if (r != null && r.durationMs > 0L) {
        (r.positionMs.toFloat() / r.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        cyclePct
    }
    val cycleNum = r?.currentCycle ?: stats.playlist.currentCycle
    val completedNum = r?.completedCycles ?: stats.playlist.completedCycles
    val resumeMmSs = when {
        r != null && r.positionMs > 5_000L -> formatMmSs((r.positionMs / 1000L).toInt())
        !stats.playlist.lastTimestamp.isNullOrBlank() -> stats.playlist.lastTimestamp
        else -> null
    }

    Surface(
        color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                MaterialTheme.shapes.small,
            )
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stats.playlist.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (stats.playlist.isEditable != 0L) "Tự tạo" else "Đã lưu",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (stats.playlist.isEditable != 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "C$cycleNum",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (resumeMmSs != null && !stats.resumeTrackTitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${stats.resumeTrackTitle} · $resumeMmSs",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${stats.playedTracks}/${stats.totalTracks} · đã qua $completedNum",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (resumeMmSs != null) {
                    Text(
                        text = "@$resumeMmSs",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { resumePct },
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        }
    }
}

@Composable
private fun PlaylistChip(
    stats: PlaylistStats,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val r = stats.resumeState
    val cycleNum = r?.currentCycle ?: stats.playlist.currentCycle
    val completedNum = r?.completedCycles ?: stats.playlist.completedCycles
    val resumeLabel = if (r != null && r.positionMs > 5_000L) {
        " · @${formatMmSs((r.positionMs / 1000L).toInt())}"
    } else {
        ""
    }
    Surface(
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                MaterialTheme.shapes.small,
            )
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = stats.playlist.title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "C$cycleNum ($completedNum) · ${stats.playedTracks}/${stats.totalTracks}$resumeLabel",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackListPane(
    activeStats: PlaylistStats?,
    playlists: List<PlaylistStats>,
    tracks: List<TrackEntity>,
    trackProgressMap: Map<String, PlaybackProgress>,
    selectedTrackIds: Set<Long>,
    busy: Boolean,
    showPushMenu: Boolean,
    onShowPushMenuChange: (Boolean) -> Unit,
    onToggleSelectTrack: (Long) -> Unit,
    onToggleSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onSyncLibrary: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenCreatePlaylist: () -> Unit,
    onSmartShuffle: () -> Unit,
    onResumePlaylist: (PlaylistStats) -> Unit,
    onAdvanceCycle: (String) -> Unit,
    onPlayTrack: (TrackEntity) -> Unit,
    onMarkPlayed: (TrackEntity, Boolean) -> Unit,
    onMarkAllPreviousWatched: (playlistId: String, targetTrack: TrackEntity) -> Unit,
    onPushToPlaylist: (String) -> Unit,
    onRequestDeleteTrack: (TrackEntity) -> Unit,
    onRequestDeleteSelected: () -> Unit,
    onRequestDeletePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var inPlaylistQuery by remember(activeStats?.playlist?.id) { mutableStateOf("") }
    var hidePlayedInCycle by remember(activeStats?.playlist?.id) { mutableStateOf(false) }
    var openTrackMenuId by remember(activeStats?.playlist?.id) { mutableStateOf<Long?>(null) }
    var showMarkPreviousPicker by remember(activeStats?.playlist?.id) { mutableStateOf(false) }

    if (showMarkPreviousPicker && activeStats != null && tracks.size > 1) {
        MarkPreviousPickerDialog(
            playlistTitle = activeStats.playlist.title,
            currentCycle = activeStats.resumeState?.currentCycle ?: activeStats.playlist.currentCycle,
            tracks = tracks,
            onDismiss = { showMarkPreviousPicker = false },
            onSelectTarget = { targetTrack ->
                showMarkPreviousPicker = false
                onMarkAllPreviousWatched(activeStats.playlist.id, targetTrack)
            },
        )
    }
    val cycleStartedAt = activeStats?.resumeState?.cycleStartedAt?.takeIf { it > 0L }
        ?: activeStats?.playlist?.cycleStartedAt
        ?: 0L
    val filteredEntries = remember(tracks, inPlaylistQuery) {
        filterPlaylistTracks(tracks, inPlaylistQuery)
    }
    val visibleEntries = remember(filteredEntries, hidePlayedInCycle, trackProgressMap, cycleStartedAt) {
        if (hidePlayedInCycle) {
            filteredEntries.filterNot { entry ->
                val t = entry.track
                isTrackPlayedInCurrentCycle(
                    isPlayedInCycleFlag = t.isPlayedInCycle,
                    progress = trackProgressMap[t.videoId],
                    durationSeconds = t.durationSeconds,
                    cycleStartedAtMs = cycleStartedAt,
                )
            }
        } else {
            orderPlaylistEntriesWatchedLast(
                entries = filteredEntries,
                trackProgressMap = trackProgressMap,
                cycleStartedAtMs = cycleStartedAt,
            )
        }
    }

    Box(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Toolbar with natural height (never steals weight from track LazyColumn)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = activeStats?.playlist?.title ?: "Chưa chọn Playlist",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (activeStats != null) {
                            val activeResume = activeStats.resumeState
                            val activeCycle = activeResume?.currentCycle ?: activeStats.playlist.currentCycle
                            val completedCycles = activeResume?.completedCycles ?: activeStats.playlist.completedCycles
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Cycle #$activeCycle (đã qua $completedCycles) · ${activeStats.playedTracks}/${activeStats.totalTracks} played",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.height(14.dp).width(14.dp),
                                )
                                Text(
                                    text = if (activeStats.playlist.isEditable != 0L) "Read-Only" else "Đã lưu (Chỉ đọc)",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (activeResume != null && activeResume.positionMs > 5_000L && !activeStats.resumeTrackTitle.isNullOrBlank()) {
                                Text(
                                    text = "Nghe dở: ${activeStats.resumeTrackTitle} @ ${formatMmSs((activeResume.positionMs / 1000L).toInt())}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                    ) {
                        if (activeStats != null && tracks.isNotEmpty()) {
                            val hasResume = activeStats.resumeState != null && activeStats.resumeState.positionMs > 5_000L
                            item("resume") {
                                Button(
                                    onClick = { onResumePlaylist(activeStats) },
                                    enabled = !busy,
                                ) {
                                    Icon(
                                        Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                    Text(if (hasResume) "Nghe tiếp" else "Phát Playlist", maxLines = 1)
                                }
                            }
                            item("shuffle") {
                                OutlinedButton(
                                    onClick = onSmartShuffle,
                                    enabled = !busy,
                                ) {
                                    Icon(
                                        Icons.Default.Shuffle,
                                        contentDescription = null,
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                    Text(if (busy) "Đang xử lý..." else "Trộn bài", maxLines = 1)
                                }
                            }
                        }
                        item("import") {
                            OutlinedButton(
                                onClick = onOpenImport,
                                enabled = !busy,
                            ) {
                                Icon(
                                    Icons.Default.Link,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                                Text("Import", maxLines = 1)
                            }
                        }
                        item("create") {
                            OutlinedButton(
                                onClick = onOpenCreatePlaylist,
                                enabled = !busy,
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                                Text("Tạo mới", maxLines = 1)
                            }
                        }
                        if (activeStats != null && tracks.isNotEmpty()) {
                            item("cycle") {
                                OutlinedButton(
                                    onClick = { onAdvanceCycle(activeStats.playlist.id) },
                                    enabled = !busy,
                                ) {
                                    Text("Qua cycle mới", maxLines = 1)
                                }
                            }
                            if (tracks.size > 1) {
                                item("mark_prev") {
                                    OutlinedButton(
                                        onClick = { showMarkPreviousPicker = true },
                                        enabled = !busy,
                                    ) {
                                        Icon(
                                            Icons.Default.DoneAll,
                                            contentDescription = null,
                                            modifier = Modifier.padding(end = 4.dp).width(16.dp).height(16.dp),
                                        )
                                        Text("Gạch bài trước...", maxLines = 1)
                                    }
                                }
                            }
                        }
                        item("sync") {
                            OutlinedButton(onClick = onSyncLibrary, enabled = !busy) {
                                Text("Sync (Đọc)", maxLines = 1)
                            }
                        }
                        if (tracks.isNotEmpty()) {
                            item("hide_watched") {
                                FilterChip(
                                    selected = hidePlayedInCycle,
                                    onClick = { hidePlayedInCycle = !hidePlayedInCycle },
                                    label = { Text("Ẩn đã nghe", maxLines = 1) },
                                )
                            }
                        }
                        if (activeStats != null) {
                            item("delete_playlist") {
                                OutlinedButton(
                                    onClick = onRequestDeletePlaylist,
                                    enabled = !busy,
                                ) {
                                    Icon(
                                        Icons.Default.DeleteForever,
                                        contentDescription = "Xóa playlist khỏi YouTube Music",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(end = 4.dp).width(16.dp).height(16.dp),
                                    )
                                    Text(
                                        text = "Xóa",
                                        maxLines = 1,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }

                    if (tracks.isNotEmpty()) {
                        OutlinedTextField(
                            value = inPlaylistQuery,
                            onValueChange = { inPlaylistQuery = it },
                            placeholder = { Text("Tìm tên video / bài hát trong playlist...") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (inPlaylistQuery.isNotEmpty()) {
                                    IconButton(onClick = { inPlaylistQuery = "" }) {
                                        Icon(Icons.Default.Clear, contentDescription = "Xóa từ khóa lọc")
                                    }
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = selectedTrackIds.size == tracks.size && tracks.isNotEmpty(),
                                    onCheckedChange = { onToggleSelectAll() },
                                )
                                Text(
                                    text = "Chọn tất cả (${selectedTrackIds.size}/${tracks.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (inPlaylistQuery.isNotBlank() || hidePlayedInCycle) {
                                Text(
                                    text = "${visibleEntries.size}/${tracks.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            if (tracks.isNotEmpty() && visibleEntries.isEmpty() && (inPlaylistQuery.isNotBlank() || hidePlayedInCycle)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (inPlaylistQuery.isNotBlank()) {
                                "Không có video/bài hát nào khớp \"$inPlaylistQuery\"."
                            } else {
                                val cNum = activeStats?.resumeState?.currentCycle ?: activeStats?.playlist?.currentCycle ?: 1L
                                "Tất cả bài trong Cycle #$cNum đã được đánh dấu đã nghe (>30s)."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = {
                                inPlaylistQuery = ""
                                hidePlayedInCycle = false
                            },
                        ) {
                            Text("Hiện lại toàn bộ danh sách")
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = if (selectedTrackIds.isNotEmpty()) 96.dp else 12.dp),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    items(visibleEntries, key = { it.track.id }, contentType = { "library_track" }) { entry ->
                        val track = entry.track
                        val progress = trackProgressMap[track.videoId]
                        val isPlayed = isTrackPlayedInCurrentCycle(
                            isPlayedInCycleFlag = track.isPlayedInCycle,
                            progress = progress,
                            durationSeconds = track.durationSeconds,
                            cycleStartedAtMs = cycleStartedAt,
                        )
                        val isSelected = track.id in selectedTrackIds
                        val isResumeTarget = activeStats?.playlist?.lastTrackId == track.videoId
                        val watchedOnYt = progress != null && progress.isWatchedOnYouTube != 0L
                        val progressRatio = when {
                            progress != null && progress.durationMs > 0L && progress.positionMs > 0L ->
                                (progress.positionMs.toFloat() / progress.durationMs.toFloat()).coerceIn(0f, 1f)
                            progress != null && progress.youtubePercentWatched > 0L ->
                                (progress.youtubePercentWatched.toFloat() / 100f).coerceIn(0f, 1f)
                            else -> 0f
                        }
                        val hasResumeProgress = progress != null && progress.positionMs > 5_000L

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .wrapContentHeight()
                                .background(
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                    } else {
                                        MaterialTheme.colorScheme.background
                                    },
                                )
                                .clickable { onPlayTrack(track) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { onToggleSelectTrack(track.id) },
                            )
                            Text(
                                text = entry.originalIndex.toString().padStart(2, '0'),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(30.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textDecoration = if (isPlayed) TextDecoration.LineThrough else TextDecoration.None,
                                    color = if (isPlayed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "${track.artistName} · ${track.duration} · ${track.playCount} lượt",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isResumeTarget && !activeStats?.playlist?.lastTimestamp.isNullOrBlank()) {
                                        Text(
                                            text = "PAUSED ${activeStats?.playlist?.lastTimestamp}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    } else if (hasResumeProgress) {
                                        Text(
                                            text = "Đã nghe ${formatMmSs((progress!!.positionMs / 1000L).toInt())}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    if (isPlayed) {
                                        WatchedStatusBadge(label = "Đã nghe (>30s)")
                                    }
                                    if (watchedOnYt) {
                                        YouTubeWatchedBadge(percentWatched = progress!!.youtubePercentWatched.toInt())
                                    }
                                }
                                if ((hasResumeProgress || watchedOnYt) && progressRatio > 0f) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                    LinearProgressIndicator(
                                        progress = { progressRatio },
                                        modifier = Modifier.fillMaxWidth().height(2.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onPlayTrack(track) },
                                modifier = Modifier.width(34.dp),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Phát")
                            }
                            IconButton(
                                onClick = { onMarkPlayed(track, !isPlayed) },
                                modifier = Modifier.width(34.dp),
                            ) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = "Đánh dấu đã nghe",
                                    tint = if (isPlayed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { openTrackMenuId = track.id },
                                    enabled = !busy,
                                    modifier = Modifier.width(34.dp),
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "Thao tác bài hát",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                DropdownMenu(
                                    expanded = openTrackMenuId == track.id,
                                    onDismissRequest = { openTrackMenuId = null },
                                ) {
                                    DropdownMenuItem(
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.DoneAll,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        },
                                        text = {
                                            Column {
                                                Text("Gạch tất cả bài/tập trước đó")
                                                if (entry.originalIndex > 1) {
                                                    Text(
                                                        text = "Đánh dấu ${entry.originalIndex - 1} mục trước & đặt mốc nghe tiếp",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        },
                                        enabled = entry.originalIndex > 1 && !busy,
                                        onClick = {
                                            openTrackMenuId = null
                                            onMarkAllPreviousWatched(track.playlistId, track)
                                        },
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        text = {
                                            Text(
                                                "Xóa khỏi YouTube Music",
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        enabled = !busy,
                                        onClick = {
                                            openTrackMenuId = null
                                            onRequestDeleteTrack(track)
                                        },
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    }
                }
            }
        }

        // Bulk Action Bar
        if (selectedTrackIds.isNotEmpty()) {
            val targets = playlists.filter { it.playlist.id != activeStats?.playlist?.id }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(10.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "${selectedTrackIds.size} đã chọn",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    OutlinedButton(onClick = onClearSelection) {
                        Text("Bỏ chọn", maxLines = 1)
                    }
                    if (selectedTrackIds.size == 1 && activeStats != null) {
                        val selectedSingle = tracks.firstOrNull { it.id == selectedTrackIds.first() }
                        val singleIdx = selectedSingle?.let { tracks.indexOf(it) } ?: -1
                        if (selectedSingle != null && singleIdx > 0) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = {
                                    onClearSelection()
                                    onMarkAllPreviousWatched(activeStats.playlist.id, selectedSingle)
                                },
                            ) {
                                Text("Gạch $singleIdx bài trước", maxLines = 1)
                            }
                        }
                    }
                    Box {
                        Button(
                            onClick = { onShowPushMenuChange(true) },
                            enabled = targets.isNotEmpty() && !busy,
                        ) {
                            Text("Đẩy sang Playlist", maxLines = 1)
                        }
                        DropdownMenu(
                            expanded = showPushMenu,
                            onDismissRequest = { onShowPushMenuChange(false) },
                        ) {
                            targets.forEach { target ->
                                DropdownMenuItem(
                                    text = { Text(target.playlist.title) },
                                    onClick = {
                                        onShowPushMenuChange(false)
                                        onPushToPlaylist(target.playlist.id)
                                    },
                                )
                            }
                        }
                    }
                    Button(
                        onClick = onRequestDeleteSelected,
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Text("Xóa (${selectedTrackIds.size})", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun TwoStepDeleteConfirmDialog(
    action: PendingDeleteAction,
    onDismiss: () -> Unit,
    onConfirmed: () -> Unit,
) {
    var step by remember(action) { mutableStateOf(1) }
    var ackChecked by remember(action) { mutableStateOf(false) }

    val isRemote = when (action) {
        is PendingDeleteAction.Tracks -> !action.playlistId.startsWith("DEMO_")
        is PendingDeleteAction.Playlist -> !action.playlistId.startsWith("DEMO_")
    }
    val targetDesc = when (action) {
        is PendingDeleteAction.Tracks -> action.summary
        is PendingDeleteAction.Playlist -> "Toàn bộ playlist '${action.playlistTitle}' (${action.trackCount} bài hát)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        title = {
            Text(
                if (step == 1) {
                    "Cảnh báo Xóa Có Chủ Đích (Lớp 1/2)"
                } else {
                    "Xác nhận xóa vĩnh viễn (Lớp 2/2)"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (step == 1) {
                        if (isRemote) {
                            "Bạn đang chuẩn bị XÓA VĨNH VIỄN khỏi tài khoản YouTube Music gốc và cơ sở dữ liệu local:"
                        } else {
                            "Bạn đang chuẩn bị xóa khỏi danh sách local:"
                        }
                    } else {
                        "Xác nhận lần cuối trước khi gửi lệnh xóa thực sự lên YouTube Music:"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = targetDesc,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                if (step == 2) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { ackChecked = !ackChecked },
                    ) {
                        Checkbox(
                            checked = ackChecked,
                            onCheckedChange = { ackChecked = it },
                        )
                        Text(
                            text = "Tôi hiểu hành động này xóa vĩnh viễn trên YouTube Music gốc và không thể hoàn tác.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (step == 1) {
                Button(
                    onClick = { step = 2 },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Tiếp tục xác nhận")
                }
            } else {
                Button(
                    enabled = ackChecked,
                    onClick = onConfirmed,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Xóa khỏi YouTube Music")
                }
            }
        },
        dismissButton = {
            if (step == 2) {
                TextButton(onClick = { step = 1 }) { Text("Quay lại") }
            } else {
                TextButton(onClick = onDismiss) { Text("Hủy") }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportPlaylistUrlDialog(
    authenticated: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSearchPlaylists: suspend (String) -> List<RemoteBrowseItem>,
    onImport: (urlOrId: String, saveToYouTubeAccount: Boolean, customTitle: String?, privacy: PlaylistPrivacy) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var queryOrUrl by remember { mutableStateOf("") }
    var customTitle by remember { mutableStateOf("") }
    var saveToAccount by remember { mutableStateOf(false) }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchResults by remember { mutableStateOf<List<RemoteBrowseItem>>(emptyList()) }

    val detectedPlaylistId = remember(queryOrUrl) {
        InnerTubeClient.detectPlaylistIdStrict(queryOrUrl)
    }

    fun triggerSearch() {
        val q = queryOrUrl.trim()
        if (q.isEmpty() || detectedPlaylistId != null || searching) return
        scope.launch {
            searching = true
            searchError = null
            runCatching { onSearchPlaylists(q) }
                .onSuccess { list ->
                    searchResults = list
                    if (list.isEmpty()) searchError = "Không tìm thấy playlist công cộng nào khớp từ khóa."
                }
                .onFailure { err ->
                    searchError = err.message ?: "Lỗi tìm kiếm playlist."
                }
            searching = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Tìm kiếm Playlist hoặc Import từ Link") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
            ) {
                Text(
                    text = "Nhập từ khóa để tìm playlist công cộng (YT Music & YouTube) hoặc dán trực tiếp link ?list=...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = queryOrUrl,
                        onValueChange = {
                            queryOrUrl = it
                            searchError = null
                        },
                        label = { Text("Từ khóa hoặc URL / Playlist ID") },
                        placeholder = { Text("lofi chill hoặc https://music.youtube.com/playlist?list=PL...") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { triggerSearch() }),
                        modifier = Modifier.weight(1f),
                    )
                    if (detectedPlaylistId == null) {
                        Button(
                            onClick = { triggerSearch() },
                            enabled = queryOrUrl.isNotBlank() && !searching && !busy,
                        ) {
                            Text("Tìm")
                        }
                    }
                }

                if (searching) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (detectedPlaylistId != null) {
                    Text(
                        text = "Đã nhận diện Playlist ID: $detectedPlaylistId",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    OutlinedTextField(
                        value = customTitle,
                        onValueChange = { customTitle = it },
                        label = { Text("Tên Playlist (tùy chọn)") },
                        placeholder = { Text("Để trống để giữ nguyên tên gốc") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterChip(
                            selected = !saveToAccount,
                            onClick = { saveToAccount = false },
                            label = { Text("Lưu về máy (SQLite)") },
                        )
                        FilterChip(
                            selected = saveToAccount,
                            onClick = { saveToAccount = true },
                            label = { Text("Lưu lên YT Music") },
                        )
                    }
                    if (saveToAccount) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PlaylistPrivacy.entries.forEach { p ->
                                FilterChip(
                                    selected = privacy == p,
                                    onClick = { privacy = p },
                                    label = { Text(p.label) },
                                )
                            }
                        }
                        if (!authenticated) {
                            Text(
                                text = "Cần đăng nhập Google để lưu playlist lên tài khoản YouTube Music.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                } else {
                    if (!searchError.isNullOrBlank()) {
                        Text(
                            text = searchError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (searchResults.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                        ) {
                            items(searchResults, key = { it.browseId }, contentType = { "import_playlist_result" }) { item ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(vertical = 8.dp),
                                    ) {
                                        RemoteThumbnail(item.thumbnailUrl, item.title, size = 44.dp)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = item.subtitle.ifBlank { "Playlist công cộng" },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    OutlinedButton(
                                        onClick = { onImport(item.browseId, false, item.title, privacy) },
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(Icons.Default.BookmarkAdd, contentDescription = "Lưu về máy")
                                    }
                                    if (authenticated) {
                                        IconButton(
                                            onClick = { onImport(item.browseId, true, item.title, privacy) },
                                            enabled = !busy,
                                        ) {
                                            Icon(
                                                Icons.Default.CloudUpload,
                                                contentDescription = "Lưu lên YT Music",
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (detectedPlaylistId != null) {
                Button(
                    enabled = !busy && (!saveToAccount || authenticated),
                    onClick = {
                        onImport(
                            queryOrUrl.trim(),
                            saveToAccount,
                            customTitle.trim().takeIf { it.isNotBlank() },
                            privacy,
                        )
                    },
                ) {
                    Text(if (saveToAccount) "Lưu lên YTM" else "Lưu về máy")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        },
    )
}

@Composable
private fun MarkPreviousPickerDialog(
    playlistTitle: String,
    currentCycle: Long,
    tracks: List<TrackEntity>,
    onDismiss: () -> Unit,
    onSelectTarget: (TrackEntity) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.DoneAll,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text("Gạch tất cả bài/tập trước đó") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            ) {
                Text(
                    text = "Chọn bài/tập đích trong '$playlistTitle' (Cycle #$currentCycle). Toàn bộ các mục đứng trước đó sẽ được gạch đã xem và đặt làm mốc nghe tiếp.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(tracks.drop(1), key = { it.id }) { track ->
                        val idx = tracks.indexOf(track)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectTarget(track) }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                        ) {
                            Text(
                                text = (idx + 1).toString().padStart(2, '0'),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(28.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Gạch $idx bài trước · Tiếp từ #${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        },
    )
}
