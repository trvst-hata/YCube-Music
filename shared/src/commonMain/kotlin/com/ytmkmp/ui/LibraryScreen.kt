@file:OptIn(ExperimentalFoundationStyleApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.ytmkmp.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Link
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ytmkmp.shuffle.ShuffleEngine
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemoteBrowseItem
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.data.YouTubePlaylistTrack
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.player.isTrackPlayedInCurrentCycle
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnCheckbox
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSpinner
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextField
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import io.github.ronjunevaldoz.shadcncompose.styles.TextFieldVariant
import kotlinx.coroutines.launch

@Immutable
data class PlaylistTrackEntry(
    val originalIndex: Int,
    val track: YouTubePlaylistTrack,
)

fun filterPlaylistTracks(tracks: List<YouTubePlaylistTrack>, query: String): List<PlaylistTrackEntry> {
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

enum class PlaylistDurationFilter(val label: String) {
    ALL("Tất cả"),
    SHORT("< 5 phút"),
    MEDIUM("5 – 30 phút"),
    LONG("> 30 phút"),
}

enum class PlaylistWatchFilter(val label: String) {
    ALL("Tất cả"),
    UNWATCHED("Chưa nghe"),
    IN_PROGRESS("Đang nghe dở"),
    COMPLETED("Đã nghe hết"),
}

fun extractPlaylistArtists(tracks: List<YouTubePlaylistTrack>): List<String> {
    if (tracks.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Int>()
    val displayByNorm = LinkedHashMap<String, String>()
    for (track in tracks) {
        val displayTokens = ShuffleEngine.extractDisplayArtistTokens(track.artistName)
        for (raw in displayTokens) {
            val norm = raw.trim().lowercase()
            if (norm.isBlank() || norm == "unknown" || norm == "unknown artist") continue
            counts[norm] = (counts[norm] ?: 0) + 1
            displayByNorm.putIfAbsent(norm, raw.trim())
        }
    }
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .mapNotNull { displayByNorm[it.key] }
}

@Immutable
data class FacetCount(
    val label: String,
    val count: Int,
)

@Immutable
data class AdvancedPlaylistFilterState(
    val minMinutesText: String = "",
    val maxMinutesText: String = "",
    val durationPresets: Set<PlaylistDurationFilter> = emptySet(),
    val selectedArtists: Set<String> = emptySet(),
    val selectedChannels: Set<String> = emptySet(),
    val watchStatuses: Set<PlaylistWatchFilter> = emptySet(),
) {
    val minMinutes: Int? get() = minMinutesText.trim().toIntOrNull()?.coerceAtLeast(0)
    val maxMinutes: Int? get() = maxMinutesText.trim().toIntOrNull()?.coerceAtLeast(0)

    val effectiveDurationPresets: Set<PlaylistDurationFilter>
        get() = durationPresets.filterNotTo(linkedSetOf()) { it == PlaylistDurationFilter.ALL }

    val effectiveWatchStatuses: Set<PlaylistWatchFilter>
        get() = watchStatuses.filterNotTo(linkedSetOf()) { it == PlaylistWatchFilter.ALL }

    val hasAnyFilter: Boolean
        get() = minMinutes != null ||
            maxMinutes != null ||
            effectiveDurationPresets.isNotEmpty() ||
            selectedArtists.isNotEmpty() ||
            selectedChannels.isNotEmpty() ||
            effectiveWatchStatuses.isNotEmpty()
}

fun extractPlaylistArtistCounts(tracks: List<YouTubePlaylistTrack>): List<FacetCount> {
    if (tracks.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Int>()
    val displayByNorm = LinkedHashMap<String, String>()
    for (track in tracks) {
        val seenInTrack = HashSet<String>()
        for (raw in ShuffleEngine.extractDisplayArtistTokens(track.artistName)) {
            val clean = raw.trim()
            val norm = clean.lowercase()
            if (norm.isBlank() || norm == "unknown" || norm == "unknown artist") continue
            if (seenInTrack.add(norm)) {
                counts[norm] = (counts[norm] ?: 0) + 1
                displayByNorm.putIfAbsent(norm, clean)
            }
        }
    }
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .mapNotNull { entry -> displayByNorm[entry.key]?.let { FacetCount(it, entry.value) } }
}

fun extractPlaylistChannelCounts(tracks: List<YouTubePlaylistTrack>): List<FacetCount> {
    if (tracks.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Int>()
    val displayByNorm = LinkedHashMap<String, String>()
    for (track in tracks) {
        val clean = track.artistName.trim()
        val norm = clean.lowercase()
        if (norm.isBlank() || norm == "unknown" || norm == "unknown artist") continue
        counts[norm] = (counts[norm] ?: 0) + 1
        displayByNorm.putIfAbsent(norm, clean)
    }
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .mapNotNull { entry -> displayByNorm[entry.key]?.let { FacetCount(it, entry.value) } }
}

fun filterPlaylistTracksAdvanced(
    tracks: List<YouTubePlaylistTrack>,
    query: String = "",
    filter: AdvancedPlaylistFilterState = AdvancedPlaylistFilterState(),
    trackProgressMap: Map<String, PlaybackProgress> = emptyMap(),
    cycleStartedAtMs: Long = 0L,
): List<PlaylistTrackEntry> {
    var entries = filterPlaylistTracks(tracks, query)

    val minSec = filter.minMinutes?.let { it.toLong() * 60L }
    val maxSec = filter.maxMinutes?.let { it.toLong() * 60L }
    if (minSec != null || maxSec != null) {
        entries = entries.filter { entry ->
            val sec = entry.track.durationSeconds
            sec > 0L && (minSec == null || sec >= minSec) && (maxSec == null || sec <= maxSec)
        }
    }

    val durPresets = filter.effectiveDurationPresets
    if (durPresets.isNotEmpty()) {
        entries = entries.filter { entry ->
            val sec = entry.track.durationSeconds
            durPresets.any { preset ->
                when (preset) {
                    PlaylistDurationFilter.ALL -> true
                    PlaylistDurationFilter.SHORT -> sec in 1L until 300L
                    PlaylistDurationFilter.MEDIUM -> sec in 300L..1800L
                    PlaylistDurationFilter.LONG -> sec > 1800L
                }
            }
        }
    }

    if (filter.selectedArtists.isNotEmpty()) {
        val targetArtistTokens = filter.selectedArtists
            .flatMap { ShuffleEngine.extractArtistTokens(it) }
            .toSet()
        entries = entries.filter { entry ->
            val trackTokens = ShuffleEngine.extractArtistTokens(entry.track.artistName)
            trackTokens.any { it in targetArtistTokens }
        }
    }

    if (filter.selectedChannels.isNotEmpty()) {
        val targetChannelsNorm = filter.selectedChannels.map { it.trim().lowercase() }.toSet()
        entries = entries.filter { entry ->
            entry.track.artistName.trim().lowercase() in targetChannelsNorm
        }
    }

    val watches = filter.effectiveWatchStatuses
    if (watches.isNotEmpty()) {
        entries = entries.filter { entry ->
            val t = entry.track
            val prog = trackProgressMap[t.videoId]
            val completed = isTrackPlayedInCurrentCycle(
                isPlayedInCycleFlag = t.isPlayedInCycle,
                progress = prog,
                durationSeconds = t.durationSeconds,
                cycleStartedAtMs = cycleStartedAtMs,
            )
            val posMs = prog?.positionMs ?: 0L
            watches.any { w ->
                when (w) {
                    PlaylistWatchFilter.ALL -> true
                    PlaylistWatchFilter.COMPLETED -> completed
                    PlaylistWatchFilter.IN_PROGRESS -> !completed && posMs > 5_000L
                    PlaylistWatchFilter.UNWATCHED -> !completed && posMs <= 5_000L
                }
            }
        }
    }
    return entries
}

fun filterPlaylistTracksMulti(
    tracks: List<YouTubePlaylistTrack>,
    query: String = "",
    selectedArtist: String? = null,
    durationFilter: PlaylistDurationFilter = PlaylistDurationFilter.ALL,
    watchFilter: PlaylistWatchFilter = PlaylistWatchFilter.ALL,
    trackProgressMap: Map<String, PlaybackProgress> = emptyMap(),
    cycleStartedAtMs: Long = 0L,
): List<PlaylistTrackEntry> {
    var entries = filterPlaylistTracks(tracks, query)
    val cleanArtist = selectedArtist?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanArtist != null) {
        val targetTokens = ShuffleEngine.extractArtistTokens(cleanArtist)
        entries = entries.filter { entry ->
            val trackTokens = ShuffleEngine.extractArtistTokens(entry.track.artistName)
            trackTokens.any { it in targetTokens }
        }
    }
    if (durationFilter != PlaylistDurationFilter.ALL) {
        entries = entries.filter { entry ->
            val sec = entry.track.durationSeconds
            when (durationFilter) {
                PlaylistDurationFilter.ALL -> true
                PlaylistDurationFilter.SHORT -> sec in 1L until 300L
                PlaylistDurationFilter.MEDIUM -> sec in 300L..1800L
                PlaylistDurationFilter.LONG -> sec > 1800L
            }
        }
    }
    if (watchFilter != PlaylistWatchFilter.ALL) {
        entries = entries.filter { entry ->
            val t = entry.track
            val prog = trackProgressMap[t.videoId]
            val completed = isTrackPlayedInCurrentCycle(
                isPlayedInCycleFlag = t.isPlayedInCycle,
                progress = prog,
                durationSeconds = t.durationSeconds,
                cycleStartedAtMs = cycleStartedAtMs,
            )
            val posMs = prog?.positionMs ?: 0L
            when (watchFilter) {
                PlaylistWatchFilter.ALL -> true
                PlaylistWatchFilter.COMPLETED -> completed
                PlaylistWatchFilter.IN_PROGRESS -> !completed && posMs > 5_000L
                PlaylistWatchFilter.UNWATCHED -> !completed && posMs <= 5_000L
            }
        }
    }
    return entries
}

@Composable
fun LibraryScreen(
    isWideScreen: Boolean,
    authenticated: Boolean,
    playlists: List<PlaylistStats>,
    activePlaylistId: String?,
    tracks: List<YouTubePlaylistTrack>,
    trackProgressMap: Map<String, PlaybackProgress>,
    selectedTrackIds: Set<Long>,
    busy: Boolean,
    onSelectPlaylist: (String) -> Unit,
    onNavigateBackToPlaylists: () -> Unit = {},
    onToggleSelectTrack: (Long) -> Unit,
    onToggleSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onSyncLibrary: () -> Unit,
    onSmartShuffle: () -> Unit,
    onResumePlaylist: (PlaylistStats) -> Unit,
    onPlayFilteredTracks: ((List<YouTubePlaylistTrack>, Boolean) -> Unit)? = null,
    onAdvanceCycle: (String) -> Unit,
    onPlayTrack: (YouTubePlaylistTrack) -> Unit,
    onMarkPlayed: (YouTubePlaylistTrack, Boolean) -> Unit,
    onMarkAllPreviousWatched: (playlistId: String, targetTrack: YouTubePlaylistTrack) -> Unit,
    onPushToPlaylist: (String) -> Unit,
    onOpenCreatePlaylist: () -> Unit,
    onQuickCreatePlaylist: (title: String, privacy: PlaylistPrivacy) -> Unit = { _, _ -> },
    onSearchPlaylists: suspend (String) -> List<RemoteBrowseItem>,
    onImportPlaylistUrl: (urlOrId: String, saveToYouTubeAccount: Boolean, customTitle: String?, privacy: PlaylistPrivacy) -> Unit,
    onDeleteTracksExplicit: (playlistId: String, trackIds: Set<Long>) -> Unit,
    onDeletePlaylistExplicit: (playlistId: String) -> Unit,
) {
    var showPushMenu by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showQuickCreateDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PendingDeleteAction?>(null) }

    val activeStats = playlists.firstOrNull { it.playlist.id == activePlaylistId }

    if (showQuickCreateDialog) {
        QuickCreatePlaylistDialog(
            authenticated = authenticated,
            busy = busy,
            onDismiss = { showQuickCreateDialog = false },
            onCreate = { title, privacy ->
                showQuickCreateDialog = false
                onQuickCreatePlaylist(title, privacy)
            },
            onOpenFullCreate = {
                showQuickCreateDialog = false
                onOpenCreatePlaylist()
            },
        )
    }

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
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    ShadcnText(
                        text = "Thư viện",
                        style = ShadcnTextStyle.TitleLarge,
                        color = Color(0xFFFFFFFF),
                        fontWeight = FontWeight.SemiBold,
                    )
                    ShadcnButton(
                        onClick = { showQuickCreateDialog = true },
                        enabled = !busy,
                        variant = ButtonVariant.Ghost,
                        size = ButtonSize.Icon,
                        style = YtmShadcnStyles.ghostIconButton,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Tạo Playlist mới trên YouTube",
                            tint = Color(0xFFFFFFFF),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                LazyColumn(
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(playlists, key = { it.playlist.id }, contentType = { "sidebar_playlist" }) { stats ->
                        VerticalPlaylistRow(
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
                showBackButton = false,
                onNavigateBack = {},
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
                onPlayFilteredTracks = onPlayFilteredTracks,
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
    } else if (activeStats == null) {
        // Tier 1: Minimalist TopBar (Title + single "+" button) + PullToRefresh Direct YouTube List
        Column(modifier = Modifier.fillMaxSize().background(LumenColors.Canvas)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LumenColors.Canvas)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag("library_tier1_topbar"),
            ) {
                ShadcnText(
                    text = "Thư viện",
                    style = ShadcnTextStyle.TitleLarge,
                    color = Color(0xFFFFFFFF),
                    fontWeight = FontWeight.SemiBold,
                )
                ShadcnButton(
                    onClick = { showQuickCreateDialog = true },
                    enabled = !busy,
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                    modifier = Modifier.testTag("library_add_playlist_button"),
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = "Tạo Playlist mới trên YouTube",
                        tint = Color(0xFFFFFFFF),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

            PullToRefreshBox(
                isRefreshing = busy,
                onRefresh = onSyncLibrary,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                if (playlists.isEmpty()) {
                    LazyColumn(
                        contentPadding = PaddingValues(24.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item("empty_library") {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillParentMaxSize(),
                            ) {
                                Text(
                                    text = if (authenticated) {
                                        if (busy) "Đang tải thư viện trực tiếp từ YouTube..." else "Chưa có playlist nào. Kéo xuống để làm mới hoặc bấm +."
                                    } else {
                                        "Đăng nhập tài khoản Google / YouTube Music ở tab Cài đặt để xem thư viện."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(playlists, key = { it.playlist.id }, contentType = { "vertical_playlist_row" }) { stats ->
                            VerticalPlaylistRow(
                                stats = stats,
                                selected = false,
                                onClick = { onSelectPlaylist(stats.playlist.id) },
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Tier 2: Playlist Detail with system BackHandler
        PlatformBackHandler(enabled = true, onBack = onNavigateBackToPlaylists)
        TrackListPane(
            activeStats = activeStats,
            playlists = playlists,
            tracks = tracks,
            trackProgressMap = trackProgressMap,
            selectedTrackIds = selectedTrackIds,
            busy = busy,
            showBackButton = true,
            onNavigateBack = onNavigateBackToPlaylists,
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
            onPlayFilteredTracks = onPlayFilteredTracks,
            onAdvanceCycle = onAdvanceCycle,
            onPlayTrack = onPlayTrack,
            onMarkPlayed = onMarkPlayed,
            onMarkAllPreviousWatched = onMarkAllPreviousWatched,
            onPushToPlaylist = onPushToPlaylist,
            onRequestDeleteTrack = { track ->
                pendingDelete = PendingDeleteAction.Tracks(
                    playlistId = activeStats.playlist.id,
                    playlistTitle = activeStats.playlist.title,
                    trackIds = setOf(track.id),
                    summary = "'${track.title}' — ${track.artistName}",
                )
            },
            onRequestDeleteSelected = {
                pendingDelete = PendingDeleteAction.Tracks(
                    playlistId = activeStats.playlist.id,
                    playlistTitle = activeStats.playlist.title,
                    trackIds = selectedTrackIds,
                    summary = "${selectedTrackIds.size} bài hát đã chọn trong '${activeStats.playlist.title}'",
                )
            },
            onRequestDeletePlaylist = {
                pendingDelete = PendingDeleteAction.Playlist(
                    playlistId = activeStats.playlist.id,
                    playlistTitle = activeStats.playlist.title,
                    trackCount = activeStats.totalTracks,
                )
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun VerticalPlaylistRow(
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
    val isOwned = stats.playlist.isEditable
    val cycleProgressText = buildString {
        append("C$cycleNum ($completedNum) • ${stats.playedTracks}/${stats.totalTracks}")
        if (resumeMmSs != null) append(" • @$resumeMmSs")
    }
    val thumbShape = RoundedCornerShape(8.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f) else Color.Transparent)
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            RemoteThumbnail(
                url = stats.thumbnailUrl,
                contentDescription = stats.playlist.title,
                size = 56.dp,
                shape = thumbShape,
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stats.playlist.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (isOwned) "Của tôi" else "Đã lưu YT",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isOwned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = cycleProgressText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!stats.resumeTrackTitle.isNullOrBlank() && resumeMmSs != null) {
                    Text(
                        text = stats.resumeTrackTitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                LinearProgressIndicator(
                    progress = { resumePct },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackListPane(
    activeStats: PlaylistStats?,
    playlists: List<PlaylistStats>,
    tracks: List<YouTubePlaylistTrack>,
    trackProgressMap: Map<String, PlaybackProgress>,
    selectedTrackIds: Set<Long>,
    busy: Boolean,
    showBackButton: Boolean = false,
    onNavigateBack: () -> Unit = {},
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
    onPlayFilteredTracks: ((List<YouTubePlaylistTrack>, Boolean) -> Unit)? = null,
    onAdvanceCycle: (String) -> Unit,
    onPlayTrack: (YouTubePlaylistTrack) -> Unit,
    onMarkPlayed: (YouTubePlaylistTrack, Boolean) -> Unit,
    onMarkAllPreviousWatched: (playlistId: String, targetTrack: YouTubePlaylistTrack) -> Unit,
    onPushToPlaylist: (String) -> Unit,
    onRequestDeleteTrack: (YouTubePlaylistTrack) -> Unit,
    onRequestDeleteSelected: () -> Unit,
    onRequestDeletePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var inPlaylistQuery by remember(activeStats?.playlist?.id) { mutableStateOf("") }
    var searchExpanded by remember(activeStats?.playlist?.id) { mutableStateOf(false) }
    var showFilterOverlay by remember(activeStats?.playlist?.id) { mutableStateOf(false) }
    var appliedFilter by remember(activeStats?.playlist?.id) { mutableStateOf(AdvancedPlaylistFilterState()) }
    var overflowMenuOpen by remember(activeStats?.playlist?.id) { mutableStateOf(false) }
    var openTrackMenuId by remember(activeStats?.playlist?.id) { mutableStateOf<Long?>(null) }

    val cycleStartedAt = activeStats?.resumeState?.cycleStartedAt?.takeIf { it > 0L }
        ?: activeStats?.playlist?.cycleStartedAt
        ?: 0L
    val artistFacets = remember(tracks) { extractPlaylistArtistCounts(tracks) }
    val channelFacets = remember(tracks) { extractPlaylistChannelCounts(tracks) }
    val hasActiveFilter = inPlaylistQuery.isNotBlank() || appliedFilter.hasAnyFilter

    val filteredEntries = remember(
        tracks,
        inPlaylistQuery,
        appliedFilter,
        trackProgressMap,
        cycleStartedAt,
    ) {
        filterPlaylistTracksAdvanced(
            tracks = tracks,
            query = inPlaylistQuery,
            filter = appliedFilter,
            trackProgressMap = trackProgressMap,
            cycleStartedAtMs = cycleStartedAt,
        )
    }
    val visibleEntries = remember(filteredEntries, appliedFilter, trackProgressMap, cycleStartedAt) {
        if (appliedFilter.effectiveWatchStatuses.isEmpty()) {
            orderPlaylistEntriesWatchedLast(
                entries = filteredEntries,
                trackProgressMap = trackProgressMap,
                cycleStartedAtMs = cycleStartedAt,
            )
        } else {
            filteredEntries
        }
    }

    if (showFilterOverlay) {
        AdvancedFilterFullScreenOverlay(
            tracks = tracks,
            inPlaylistQuery = inPlaylistQuery,
            initialFilter = appliedFilter,
            artistFacets = artistFacets,
            channelFacets = channelFacets,
            trackProgressMap = trackProgressMap,
            cycleStartedAtMs = cycleStartedAt,
            onDismiss = { showFilterOverlay = false },
            onApply = { nextFilter ->
                appliedFilter = nextFilter
                showFilterOverlay = false
            },
        )
    }

    Box(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact Top Bar + Collapsible Search & 3-Criteria Filter
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .animateContentSize()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (showBackButton) {
                        IconButton(onClick = onNavigateBack, modifier = Modifier.size(36.dp)) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Quay lại danh sách playlist",
                            )
                        }
                    }
                    if (searchExpanded && tracks.isNotEmpty()) {
                        ShadcnTextField(
                            value = inPlaylistQuery,
                            onValueChange = { inPlaylistQuery = it },
                            placeholder = "Tìm trong playlist...",
                            singleLine = true,
                            variant = TextFieldVariant.Default,
                            style = YtmShadcnStyles.flatInput,
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        if (inPlaylistQuery.isNotEmpty()) {
                                            inPlaylistQuery = ""
                                        } else {
                                            searchExpanded = false
                                        }
                                    },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Clear,
                                        contentDescription = "Đóng tìm kiếm",
                                        tint = LumenColors.TextMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("playlist_search_input"),
                        )
                    } else {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeStats?.playlist?.title ?: "Chưa chọn Playlist",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activeStats != null) {
                                val activeResume = activeStats.resumeState
                                val activeCycle = activeResume?.currentCycle ?: activeStats.playlist.currentCycle
                                val completedCycles = activeResume?.completedCycles ?: activeStats.playlist.completedCycles
                                val resumeTxt = if (activeResume != null && activeResume.positionMs > 5_000L) {
                                    " · @${formatMmSs((activeResume.positionMs / 1000L).toInt())}"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "C$activeCycle ($completedCycles) · ${activeStats.playedTracks}/${activeStats.totalTracks}$resumeTxt",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (tracks.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                searchExpanded = !searchExpanded
                                if (!searchExpanded) inPlaylistQuery = ""
                            },
                            modifier = Modifier.size(36.dp).testTag("playlist_search_toggle"),
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = "Tìm trong playlist",
                                tint = if (searchExpanded || inPlaylistQuery.isNotBlank()) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { showFilterOverlay = true },
                            modifier = Modifier.size(36.dp).testTag("playlist_filter_toggle"),
                        ) {
                            Icon(
                                Icons.Default.FilterList,
                                contentDescription = "Bộ lọc nâng cao",
                                tint = if (appliedFilter.hasAnyFilter) {
                                    LumenColors.Primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    IconButton(onClick = onSyncLibrary, enabled = !busy, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Default.CloudSync,
                            contentDescription = "Đồng bộ thư viện",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { overflowMenuOpen = true },
                            enabled = !busy,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Tùy chọn playlist",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = overflowMenuOpen,
                            onDismissRequest = { overflowMenuOpen = false },
                        ) {
                            if (activeStats != null && tracks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Qua cycle mới") },
                                    onClick = {
                                        overflowMenuOpen = false
                                        onAdvanceCycle(activeStats.playlist.id)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Link, contentDescription = null) },
                                text = { Text("Import playlist") },
                                onClick = {
                                    overflowMenuOpen = false
                                    onOpenImport()
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                                text = { Text("Tạo playlist mới") },
                                onClick = {
                                    overflowMenuOpen = false
                                    onOpenCreatePlaylist()
                                },
                            )
                            if (activeStats != null && activeStats.playlist.isEditable) {
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.DeleteForever,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    text = { Text("Xóa playlist", color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        overflowMenuOpen = false
                                        onRequestDeletePlaylist()
                                    },
                                )
                            }
                        }
                    }
                }

                if (activeStats != null && tracks.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val hasResume = !hasActiveFilter && activeStats.resumeState != null && activeStats.resumeState.positionMs > 5_000L
                        ShadcnButton(
                            onClick = {
                                if (hasActiveFilter && onPlayFilteredTracks != null) {
                                    onPlayFilteredTracks(visibleEntries.map { it.track }, false)
                                } else {
                                    onResumePlaylist(activeStats)
                                }
                            },
                            enabled = !busy && visibleEntries.isNotEmpty(),
                            variant = ButtonVariant.Default,
                            size = ButtonSize.Md,
                            style = YtmShadcnStyles.primaryButton,
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = LumenColors.OnPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            ShadcnText(
                                text = if (hasResume) "Nghe tiếp" else "Phát tất cả",
                                color = LumenColors.OnPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                        ShadcnButton(
                            onClick = {
                                if (hasActiveFilter && onPlayFilteredTracks != null) {
                                    onPlayFilteredTracks(visibleEntries.map { it.track }, true)
                                } else {
                                    onSmartShuffle()
                                }
                            },
                            enabled = !busy && visibleEntries.isNotEmpty(),
                            variant = ButtonVariant.Outline,
                            size = ButtonSize.Md,
                            style = YtmShadcnStyles.secondaryButton,
                        ) {
                            Icon(
                                Icons.Default.Shuffle,
                                contentDescription = null,
                                tint = LumenColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            ShadcnText(
                                text = if (busy) "Đang xử lý..." else "Trộn bài",
                                color = LumenColors.TextPrimary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.clickable { onToggleSelectAll() }.padding(vertical = 4.dp),
                        ) {
                            ShadcnCheckbox(
                                checked = selectedTrackIds.size == tracks.size && tracks.isNotEmpty(),
                                onCheckedChange = { onToggleSelectAll() },
                            )
                            ShadcnText(
                                text = "Chọn tất cả (${selectedTrackIds.size}/${tracks.size})",
                                style = ShadcnTextStyle.LabelMedium,
                                color = LumenColors.TextMuted,
                            )
                        }
                        if (hasActiveFilter) {
                            Text(
                                text = "${visibleEntries.size}/${tracks.size}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = LumenColors.Primary,
                            )
                        }
                    }
                }
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

            if (tracks.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (busy) {
                            ShadcnSpinner(modifier = Modifier.size(28.dp))
                            ShadcnText(
                                text = "Đang tải danh sách trực tiếp từ YouTube...",
                                style = ShadcnTextStyle.BodyMedium,
                                color = LumenColors.TextMuted,
                            )
                        } else {
                            ShadcnText(
                                text = "Playlist chưa có bài hát nào hoặc không tải được.",
                                style = ShadcnTextStyle.BodyMedium,
                                color = LumenColors.TextMuted,
                            )
                        }
                    }
                }
            } else if (tracks.isNotEmpty() && visibleEntries.isEmpty() && hasActiveFilter) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ShadcnText(
                            text = if (inPlaylistQuery.isNotBlank()) {
                                "Không có video/bài hát nào khớp \"$inPlaylistQuery\"."
                            } else {
                                "Không có video/bài hát nào khớp bộ lọc đang chọn."
                            },
                            style = ShadcnTextStyle.BodyMedium,
                            color = LumenColors.TextMuted,
                        )
                        ShadcnButton(
                            onClick = {
                                inPlaylistQuery = ""
                                appliedFilter = AdvancedPlaylistFilterState()
                            },
                            variant = ButtonVariant.Outline,
                            size = ButtonSize.Sm,
                            style = YtmShadcnStyles.secondaryButton,
                        ) {
                            ShadcnText("Xóa bộ lọc", color = LumenColors.TextPrimary)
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
                        val badgeText = when {
                            watchedOnYt && progress!!.youtubePercentWatched > 0L -> "YT ${progress.youtubePercentWatched}%"
                            watchedOnYt -> "YT"
                            isResumeTarget && !activeStats?.playlist?.lastTimestamp.isNullOrBlank() ->
                                "PAUSED ${activeStats?.playlist?.lastTimestamp}"
                            hasResumeProgress -> "Đã nghe ${formatMmSs((progress!!.positionMs / 1000L).toInt())}"
                            isPlayed -> "Đã nghe"
                            else -> null
                        }
                        val thumbUrl = "https://i.ytimg.com/vi/${track.videoId}/mqdefault.jpg"
                        val subtitle = "${track.artistName} • ${track.duration} • ${track.playCount} lượt"

                        MediaTrackRow(
                            title = track.title,
                            subtitle = subtitle,
                            thumbnailUrl = thumbUrl,
                            progressRatio = progressRatio,
                            isWatched = isPlayed,
                            isSelected = isSelected,
                            badgeText = badgeText,
                            badgeIsPrimary = watchedOnYt || isResumeTarget || hasResumeProgress,
                            onClick = { onPlayTrack(track) },
                            leadingContent = {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { onToggleSelectTrack(track.id) },
                                )
                                Text(
                                    text = "#${entry.originalIndex.toString().padStart(2, '0')}",
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.widthIn(min = 38.dp),
                                )
                            },
                            trailingContent = {
                                Box {
                                    IconButton(
                                        onClick = { openTrackMenuId = track.id },
                                        enabled = !busy,
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = "Thao tác bài hát",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = openTrackMenuId == track.id,
                                        onDismissRequest = { openTrackMenuId = null },
                                    ) {
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            },
                                            text = { Text("Đánh dấu là đã nghe") },
                                            enabled = !isPlayed && !busy,
                                            onClick = {
                                                openTrackMenuId = null
                                                onMarkPlayed(track, true)
                                            },
                                        )
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Default.Clear,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            },
                                            text = { Text("Đánh dấu là chưa nghe") },
                                            enabled = isPlayed && !busy,
                                            onClick = {
                                                openTrackMenuId = null
                                                onMarkPlayed(track, false)
                                            },
                                        )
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
                                                    Text("Bắt đầu từ đây")
                                                    Text(
                                                        text = if (entry.originalIndex > 1) {
                                                            "Đã nghe ${entry.originalIndex - 1} mục trước · Nghe tiếp từ #${entry.originalIndex}"
                                                        } else {
                                                            "Đặt toàn bộ playlist về chưa nghe từ #1"
                                                        },
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            },
                                            enabled = !busy,
                                            onClick = {
                                                openTrackMenuId = null
                                                onMarkAllPreviousWatched(track.playlistId, track)
                                            },
                                        )
                                        if (activeStats?.playlist?.isEditable == true) {
                                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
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
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    }
                }
            }
        }

        // Bulk Action Bar
        if (selectedTrackIds.isNotEmpty()) {
            val targets = playlists.filter { it.playlist.id != activeStats?.playlist?.id }
            Surface(
                color = LumenColors.SurfaceElevated,
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 0.dp,
                border = BorderStroke(0.5.dp, LumenColors.Border),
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
                    ShadcnButton(
                        onClick = onClearSelection,
                        variant = ButtonVariant.Outline,
                        size = ButtonSize.Sm,
                        style = YtmShadcnStyles.secondaryButton,
                    ) {
                        ShadcnText("Bỏ chọn", color = LumenColors.TextPrimary, maxLines = 1)
                    }
                    if (selectedTrackIds.size == 1 && activeStats != null) {
                        val selectedSingle = tracks.firstOrNull { it.id == selectedTrackIds.first() }
                        val singleIdx = selectedSingle?.let { tracks.indexOf(it) } ?: -1
                        if (selectedSingle != null && singleIdx > 0) {
                            ShadcnButton(
                                enabled = !busy,
                                variant = ButtonVariant.Outline,
                                size = ButtonSize.Sm,
                                style = YtmShadcnStyles.secondaryButton,
                                onClick = {
                                    onClearSelection()
                                    onMarkAllPreviousWatched(activeStats.playlist.id, selectedSingle)
                                },
                            ) {
                                ShadcnText("Gạch $singleIdx bài trước", color = LumenColors.TextPrimary, maxLines = 1)
                            }
                        }
                    }
                    Box {
                        ShadcnButton(
                            onClick = { onShowPushMenuChange(true) },
                            enabled = targets.isNotEmpty() && !busy,
                            variant = ButtonVariant.Default,
                            size = ButtonSize.Sm,
                            style = YtmShadcnStyles.primaryButton,
                        ) {
                            ShadcnText("Đẩy sang Playlist", color = LumenColors.OnPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                        DropdownMenu(
                            expanded = showPushMenu,
                            onDismissRequest = { onShowPushMenuChange(false) },
                        ) {
                            targets.forEach { target ->
                                DropdownMenuItem(
                                    text = { ShadcnText(target.playlist.title, color = LumenColors.TextPrimary) },
                                    onClick = {
                                        onShowPushMenuChange(false)
                                        onPushToPlaylist(target.playlist.id)
                                    },
                                )
                            }
                        }
                    }
                    if (activeStats?.playlist?.isEditable == true) {
                        ShadcnButton(
                            onClick = onRequestDeleteSelected,
                            enabled = !busy,
                            variant = ButtonVariant.Destructive,
                            size = ButtonSize.Sm,
                            style = YtmShadcnStyles.destructiveButton,
                        ) {
                            ShadcnText("Xóa (${selectedTrackIds.size})", color = Color.White, maxLines = 1)
                        }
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
                    "Cảnh báo xóa playlist"
                } else {
                    "Xác nhận xóa vĩnh viễn"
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
                    shape = RoundedCornerShape(6.dp),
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
                    shape = RoundedCornerShape(6.dp),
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
                            shape = RoundedCornerShape(6.dp),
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
                        label = { Text("Tên playlist") },
                        placeholder = { Text("Để trống để giữ nguyên tên gốc") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        YtmSelectChip(
                            label = "Lưu trên máy",
                            selected = !saveToAccount,
                            onClick = { saveToAccount = false },
                        )
                        YtmSelectChip(
                            label = "Lưu lên YT Music",
                            selected = saveToAccount,
                            onClick = { saveToAccount = true },
                        )
                    }
                    if (saveToAccount) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PlaylistPrivacy.entries.forEach { p ->
                                YtmSelectChip(
                                    label = p.label,
                                    selected = privacy == p,
                                    onClick = { privacy = p },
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
                                        shape = RoundedCornerShape(6.dp),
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
                    shape = RoundedCornerShape(6.dp),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedFilterFullScreenOverlay(
    tracks: List<YouTubePlaylistTrack>,
    inPlaylistQuery: String,
    initialFilter: AdvancedPlaylistFilterState,
    artistFacets: List<FacetCount>,
    channelFacets: List<FacetCount>,
    trackProgressMap: Map<String, PlaybackProgress>,
    cycleStartedAtMs: Long,
    onDismiss: () -> Unit,
    onApply: (AdvancedPlaylistFilterState) -> Unit,
) {
    val bgDark = LumenColors.Canvas
    val inputBg = LumenColors.SurfaceElevated
    val borderSubtle = LumenColors.Border
    val accentGreen = LumenColors.Primary
    val tagShape = RoundedCornerShape(6.dp)

    var draft by remember(initialFilter) { mutableStateOf(initialFilter) }
    var durationSectionOpen by remember { mutableStateOf(true) }
    var artistSectionOpen by remember { mutableStateOf(true) }
    var channelSectionOpen by remember { mutableStateOf(true) }
    var watchSectionOpen by remember { mutableStateOf(true) }
    var artistSearchQuery by remember { mutableStateOf("") }
    var channelSearchQuery by remember { mutableStateOf("") }

    val draftMatchCount = remember(tracks, inPlaylistQuery, draft, trackProgressMap, cycleStartedAtMs) {
        filterPlaylistTracksAdvanced(
            tracks = tracks,
            query = inPlaylistQuery,
            filter = draft,
            trackProgressMap = trackProgressMap,
            cycleStartedAtMs = cycleStartedAtMs,
        ).size
    }

    val filteredArtists = remember(artistFacets, artistSearchQuery) {
        val q = artistSearchQuery.trim()
        if (q.isEmpty()) artistFacets else artistFacets.filter { it.label.contains(q, ignoreCase = true) }
    }
    val filteredChannels = remember(channelFacets, channelSearchQuery) {
        val q = channelSearchQuery.trim()
        if (q.isEmpty()) channelFacets else channelFacets.filter { it.label.contains(q, ignoreCase = true) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bgDark)
                .testTag("advanced_filter_overlay"),
        ) {
            // Flat Top Bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bgDark)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(40.dp).testTag("filter_close_button"),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Đóng bộ lọc",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = "Lọc nâng cao",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Spacer(modifier = Modifier.width(40.dp))
            }
            HorizontalDivider(thickness = 0.5.dp, color = borderSubtle)

            // Vertically scrollable multi-choice filter groups
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                // 1. Thời lượng (phút)
                CollapsibleFilterSectionHeader(
                    title = "Thời lượng (phút)",
                    expanded = durationSectionOpen,
                    onToggle = { durationSectionOpen = !durationSectionOpen },
                )
                if (durationSectionOpen) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            FlatNumericField(
                                value = draft.minMinutesText,
                                onValueChange = { raw ->
                                    val digits = raw.filter { it.isDigit() }.take(4)
                                    draft = draft.copy(minMinutesText = digits)
                                },
                                placeholder = "Từ (phút)",
                                modifier = Modifier.weight(1f).testTag("filter_min_minutes"),
                            )
                            Text(
                                text = "–",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlatNumericField(
                                value = draft.maxMinutesText,
                                onValueChange = { raw ->
                                    val digits = raw.filter { it.isDigit() }.take(4)
                                    draft = draft.copy(maxMinutesText = digits)
                                },
                                placeholder = "Đến (phút)",
                                modifier = Modifier.weight(1f).testTag("filter_max_minutes"),
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            listOf(
                                PlaylistDurationFilter.SHORT,
                                PlaylistDurationFilter.MEDIUM,
                                PlaylistDurationFilter.LONG,
                            ).forEach { preset ->
                                val selected = preset in draft.durationPresets
                                FlatMultiChoiceChip(
                                    label = preset.label,
                                    selected = selected,
                                    accentGreen = accentGreen,
                                    inputBg = inputBg,
                                    borderSubtle = borderSubtle,
                                    shape = tagShape,
                                    onClick = {
                                        val next = draft.durationPresets.toMutableSet()
                                        if (!next.add(preset)) next.remove(preset)
                                        draft = draft.copy(durationPresets = next)
                                    },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = borderSubtle)

                // 2. Nghệ sĩ (Multi-choice)
                CollapsibleFilterSectionHeader(
                    title = "Nghệ sĩ",
                    expanded = artistSectionOpen,
                    onToggle = { artistSectionOpen = !artistSectionOpen },
                )
                if (artistSectionOpen) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        if (artistFacets.size > 6) {
                            FlatSearchQueryField(
                                value = artistSearchQuery,
                                onValueChange = { artistSearchQuery = it },
                                placeholder = "Tìm nhanh nghệ sĩ...",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (filteredArtists.isEmpty()) {
                            Text(
                                text = "Không có nghệ sĩ phù hợp.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                filteredArtists.forEach { facet ->
                                    val selected = facet.label in draft.selectedArtists
                                    FlatMultiChoiceChip(
                                        label = "${facet.label} (${facet.count})",
                                        selected = selected,
                                        accentGreen = accentGreen,
                                        inputBg = inputBg,
                                        borderSubtle = borderSubtle,
                                        shape = tagShape,
                                        onClick = {
                                            val next = draft.selectedArtists.toMutableSet()
                                            if (!next.add(facet.label)) next.remove(facet.label)
                                            draft = draft.copy(selectedArtists = next)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = borderSubtle)

                // 3. Kênh đăng tải (Multi-choice)
                CollapsibleFilterSectionHeader(
                    title = "Kênh đăng tải",
                    expanded = channelSectionOpen,
                    onToggle = { channelSectionOpen = !channelSectionOpen },
                )
                if (channelSectionOpen) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        if (channelFacets.size > 6) {
                            FlatSearchQueryField(
                                value = channelSearchQuery,
                                onValueChange = { channelSearchQuery = it },
                                placeholder = "Tìm nhanh kênh đăng tải...",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (filteredChannels.isEmpty()) {
                            Text(
                                text = "Không có kênh phù hợp.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                filteredChannels.forEach { facet ->
                                    val selected = facet.label in draft.selectedChannels
                                    FlatMultiChoiceChip(
                                        label = "${facet.label} (${facet.count})",
                                        selected = selected,
                                        accentGreen = accentGreen,
                                        inputBg = inputBg,
                                        borderSubtle = borderSubtle,
                                        shape = tagShape,
                                        onClick = {
                                            val next = draft.selectedChannels.toMutableSet()
                                            if (!next.add(facet.label)) next.remove(facet.label)
                                            draft = draft.copy(selectedChannels = next)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = borderSubtle)

                // 4. Trạng thái nghe (Multi-choice)
                CollapsibleFilterSectionHeader(
                    title = "Trạng thái nghe",
                    expanded = watchSectionOpen,
                    onToggle = { watchSectionOpen = !watchSectionOpen },
                )
                if (watchSectionOpen) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        listOf(
                            PlaylistWatchFilter.UNWATCHED,
                            PlaylistWatchFilter.IN_PROGRESS,
                            PlaylistWatchFilter.COMPLETED,
                        ).forEach { status ->
                            val selected = status in draft.watchStatuses
                            FlatMultiChoiceChip(
                                label = status.label,
                                selected = selected,
                                accentGreen = accentGreen,
                                inputBg = inputBg,
                                borderSubtle = borderSubtle,
                                shape = tagShape,
                                onClick = {
                                    val next = draft.watchStatuses.toMutableSet()
                                    if (!next.add(status)) next.remove(status)
                                    draft = draft.copy(watchStatuses = next)
                                },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Fixed Flat Bottom Action Bar
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(borderSubtle))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bgDark)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                ShadcnButton(
                    onClick = { draft = AdvancedPlaylistFilterState() },
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Lg,
                    style = YtmShadcnStyles.secondaryButton,
                    modifier = Modifier.weight(1f).testTag("filter_reset_button"),
                ) {
                    ShadcnText(
                        text = "Xoá lọc",
                        style = ShadcnTextStyle.LabelLarge,
                        fontWeight = FontWeight.Medium,
                        color = LumenColors.TextPrimary,
                        maxLines = 1,
                    )
                }
                ShadcnButton(
                    onClick = { onApply(draft) },
                    variant = ButtonVariant.Default,
                    size = ButtonSize.Lg,
                    style = YtmShadcnStyles.primaryButton,
                    modifier = Modifier.weight(2f).testTag("filter_apply_button"),
                ) {
                    ShadcnText(
                        text = "Xem $draftMatchCount kết quả",
                        style = ShadcnTextStyle.LabelLarge,
                        fontWeight = FontWeight.Bold,
                        color = LumenColors.OnPrimary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleFilterSectionHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "Thu gọn" else "Mở rộng",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Suppress("UNUSED_PARAMETER")
@Composable
private fun FlatMultiChoiceChip(
    label: String,
    selected: Boolean,
    accentGreen: Color,
    inputBg: Color,
    borderSubtle: Color,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    YtmSelectChip(
        label = label,
        selected = selected,
        onClick = onClick,
    )
}

@Composable
private fun QuickCreatePlaylistDialog(
    authenticated: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (title: String, privacy: PlaylistPrivacy) -> Unit,
    onOpenFullCreate: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF151B23),
        shape = RoundedCornerShape(8.dp),
        title = {
            ShadcnText(
                text = "Tạo Playlist mới trên YouTube",
                style = ShadcnTextStyle.TitleMedium,
                color = Color(0xFFFFFFFF),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ShadcnTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = "Nhập tên playlist...",
                    singleLine = true,
                    variant = TextFieldVariant.Default,
                    style = YtmShadcnStyles.flatInput,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PlaylistPrivacy.entries.forEach { p ->
                        YtmSelectChip(
                            label = p.label,
                            selected = privacy == p,
                            onClick = { privacy = p },
                        )
                    }
                }
                if (!authenticated) {
                    ShadcnText(
                        text = "Cần đăng nhập Google / YouTube Music để tạo playlist trực tiếp.",
                        style = ShadcnTextStyle.BodySmall,
                        color = LumenColors.Danger,
                    )
                }
            }
        },
        confirmButton = {
            ShadcnButton(
                onClick = {
                    val clean = title.trim()
                    if (clean.isNotEmpty()) onCreate(clean, privacy)
                },
                enabled = authenticated && !busy && title.isNotBlank(),
                variant = ButtonVariant.Default,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.primaryButton,
            ) {
                ShadcnText("Tạo", color = LumenColors.OnPrimary, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShadcnButton(
                    onClick = onOpenFullCreate,
                    enabled = authenticated && !busy,
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    ShadcnText("Chọn bài", color = Color(0xFFB0BAC5))
                }
                ShadcnButton(
                    onClick = onDismiss,
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    ShadcnText("Đóng", color = Color(0xFFB0BAC5))
                }
            }
        },
    )
}

@Composable
private fun FlatNumericField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    ShadcnTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        singleLine = true,
        variant = TextFieldVariant.Default,
        style = YtmShadcnStyles.flatInput,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        modifier = modifier,
    )
}

@Composable
private fun FlatSearchQueryField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    ShadcnTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        singleLine = true,
        variant = TextFieldVariant.Default,
        style = YtmShadcnStyles.flatInput,
        leadingIcon = {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = LumenColors.TextMuted,
                modifier = Modifier.size(16.dp),
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.size(22.dp),
                ) {
                    Icon(
                        Icons.Default.Clear,
                        contentDescription = "Xóa",
                        tint = LumenColors.TextMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier,
    )
}
