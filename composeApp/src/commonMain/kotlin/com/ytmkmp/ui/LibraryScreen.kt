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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.db.TrackEntity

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
    onPlayTrack: (TrackEntity) -> Unit,
    onMarkPlayed: (TrackEntity, Boolean) -> Unit,
    onPushToPlaylist: (String) -> Unit,
    onOpenCreatePlaylist: () -> Unit,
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
                    items(playlists, key = { it.playlist.id }) { stats ->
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
                onSmartShuffle = onSmartShuffle,
                onPlayTrack = onPlayTrack,
                onMarkPlayed = onMarkPlayed,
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
        // Mobile Portrait Layout
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text("Playlists", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { showImportDialog = true }, enabled = !busy) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Import Link")
                    }
                    OutlinedButton(onClick = onOpenCreatePlaylist) {
                        Text("Tạo mới")
                    }
                    Button(onClick = onSyncLibrary, enabled = !busy) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text("Sync")
                    }
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(playlists, key = { it.playlist.id }) { stats ->
                    PlaylistChip(
                        stats = stats,
                        selected = stats.playlist.id == activePlaylistId,
                        onClick = { onSelectPlaylist(stats.playlist.id) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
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
                onSmartShuffle = onSmartShuffle,
                onPlayTrack = onPlayTrack,
                onMarkPlayed = onMarkPlayed,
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
    val pct = if (stats.totalTracks > 0) stats.playedTracks.toFloat() / stats.totalTracks else 0f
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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "C${stats.playlist.currentCycle}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "${stats.playedTracks}/${stats.totalTracks} đã nghe",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!stats.playlist.lastTimestamp.isNullOrBlank()) {
                    Text(
                        text = "@${stats.playlist.lastTimestamp}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { pct },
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
                text = "C${stats.playlist.currentCycle} · ${stats.playedTracks}/${stats.totalTracks}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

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
    onSmartShuffle: () -> Unit,
    onPlayTrack: (TrackEntity) -> Unit,
    onMarkPlayed: (TrackEntity, Boolean) -> Unit,
    onPushToPlaylist: (String) -> Unit,
    onRequestDeleteTrack: (TrackEntity) -> Unit,
    onRequestDeleteSelected: () -> Unit,
    onRequestDeletePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Toolbar
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeStats?.playlist?.title ?: "Chưa chọn Playlist",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activeStats != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Cycle #${activeStats.playlist.currentCycle} · ${activeStats.playedTracks}/${activeStats.totalTracks} played",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Icon(
                                        Icons.Default.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.height(14.dp).width(14.dp),
                                    )
                                    Text(
                                        text = "Read-Only",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(onClick = onSyncLibrary, enabled = !busy) {
                                Text("Sync (Đọc)")
                            }
                            Button(
                                onClick = onSmartShuffle,
                                enabled = !busy && tracks.isNotEmpty(),
                            ) {
                                Icon(
                                    Icons.Default.Shuffle,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                                Text(if (busy) "Đang xử lý..." else "Trộn bài (Local)")
                            }
                            if (activeStats != null) {
                                IconButton(
                                    onClick = onRequestDeletePlaylist,
                                    enabled = !busy,
                                ) {
                                    Icon(
                                        Icons.Default.DeleteForever,
                                        contentDescription = "Xóa playlist khỏi YouTube Music",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }

                    if (tracks.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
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
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            LazyColumn(
                contentPadding = PaddingValues(bottom = if (selectedTrackIds.isNotEmpty()) 76.dp else 12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(tracks, key = { it.id }) { track ->
                    val isPlayed = track.isPlayedInCycle != 0L
                    val isSelected = track.id in selectedTrackIds
                    val isResumeTarget = activeStats?.playlist?.lastTrackId == track.videoId
                    val progress = trackProgressMap[track.videoId]
                    val progressRatio = if (progress != null && progress.durationMs > 0L) {
                        (progress.positionMs.toFloat() / progress.durationMs.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val hasResumeProgress = progress != null && progress.positionMs > 5_000L

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                } else {
                                    MaterialTheme.colorScheme.background
                                },
                            )
                            .clickable { onPlayTrack(track) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onToggleSelectTrack(track.id) },
                        )
                        Text(
                            text = (track.position + 1).toString().padStart(2, '0'),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(32.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textDecoration = if (isPlayed) TextDecoration.LineThrough else TextDecoration.None,
                                    color = if (isPlayed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isResumeTarget && !activeStats?.playlist?.lastTimestamp.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "PAUSED ${activeStats?.playlist?.lastTimestamp}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else if (hasResumeProgress) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Đã nghe ${formatMmSs((progress!!.positionMs / 1000L).toInt())}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Text(
                                text = "${track.artistName} · ${track.duration} · ${track.playCount} lượt",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (hasResumeProgress && progressRatio > 0f) {
                                Spacer(modifier = Modifier.height(3.dp))
                                LinearProgressIndicator(
                                    progress = { progressRatio },
                                    modifier = Modifier.fillMaxWidth().height(2.dp),
                                )
                            }
                        }
                        IconButton(onClick = { onPlayTrack(track) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Phát")
                        }
                        IconButton(onClick = { onMarkPlayed(track, !isPlayed) }) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Đánh dấu đã nghe",
                                tint = if (isPlayed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { onRequestDeleteTrack(track) },
                            enabled = !busy,
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Xóa khỏi YouTube Music",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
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
                    .padding(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "${selectedTrackIds.size} đã chọn",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    OutlinedButton(onClick = onClearSelection) {
                        Text("Bỏ chọn")
                    }
                    Box {
                        Button(
                            onClick = { onShowPushMenuChange(true) },
                            enabled = targets.isNotEmpty() && !busy,
                        ) {
                            Text("Đẩy sang Playlist")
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
                        Text("Xóa khỏi YouTube Music (${selectedTrackIds.size})")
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

@Composable
private fun ImportPlaylistUrlDialog(
    authenticated: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onImport: (urlOrId: String, saveToYouTubeAccount: Boolean, customTitle: String?, privacy: PlaylistPrivacy) -> Unit,
) {
    var urlInput by remember { mutableStateOf("") }
    var customTitle by remember { mutableStateOf("") }
    var saveToAccount by remember { mutableStateOf(false) }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Link, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Import Playlist từ Link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Dán link playlist công khai hoặc không công khai từ YouTube / YouTube Music (?list=...).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("URL hoặc Playlist ID *") },
                    placeholder = { Text("https://music.youtube.com/playlist?list=PL...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = customTitle,
                    onValueChange = { customTitle = it },
                    label = { Text("Tên Playlist (tùy chọn)") },
                    placeholder = { Text("Để trống để giữ nguyên tên gốc") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Chế độ lưu bản sao",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !saveToAccount,
                        onClick = { saveToAccount = false },
                        label = { Text("Lưu cục bộ (SQLite)") },
                    )
                    FilterChip(
                        selected = saveToAccount,
                        onClick = { saveToAccount = true },
                        label = { Text("Đẩy lên YouTube Music") },
                    )
                }
                if (saveToAccount) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            text = "Cần đăng nhập Google để tạo bản sao lên tài khoản YouTube Music cá nhân.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = urlInput.isNotBlank() && !busy && (!saveToAccount || authenticated),
                onClick = {
                    onImport(
                        urlInput.trim(),
                        saveToAccount,
                        customTitle.trim().takeIf { it.isNotBlank() },
                        privacy,
                    )
                },
            ) {
                Text(if (saveToAccount) "Clone lên YTM" else "Lưu cục bộ")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        },
    )
}
