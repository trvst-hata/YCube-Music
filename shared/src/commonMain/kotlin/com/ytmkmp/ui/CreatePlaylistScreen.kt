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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter

@Composable
fun CreatePlaylistScreen(
    isWideScreen: Boolean,
    authenticated: Boolean,
    searching: Boolean,
    creating: Boolean,
    searchResults: List<RemoteTrack>,
    selectedTracks: Map<String, RemoteTrack>,
    onSearch: (String, SearchFilter) -> Unit,
    onToggleSelectTrack: (RemoteTrack) -> Unit,
    onRemoveSelectedTrack: (String) -> Unit,
    onClearSelectedTracks: () -> Unit,
    onCreateAndPush: (title: String, description: String, privacy: PlaylistPrivacy, tracks: List<RemoteTrack>) -> Unit,
    onRequireAuth: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(PlaylistPrivacy.PRIVATE) }
    var query by remember { mutableStateOf("") }
    var searchFilter by remember { mutableStateOf(SearchFilter.SONGS) }
    var showReviewDialog by remember { mutableStateOf(false) }

    val selectedList = selectedTracks.values.toList()

    if (showReviewDialog) {
        AlertDialog(
            onDismissRequest = { showReviewDialog = false },
            title = { Text("Danh sách đã chọn (${selectedList.size} bài hát)") },
            text = {
                if (selectedList.isEmpty()) {
                    Text(
                        text = "Chưa có bài hát nào được chọn.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                    ) {
                        items(selectedList, key = { it.videoId }, contentType = { "selected_track" }) { track ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .wrapContentHeight()
                                    .padding(vertical = 8.dp),
                            ) {
                                RemoteThumbnail(
                                    url = track.thumbnailUrl,
                                    contentDescription = track.title,
                                    size = 38.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${track.artistName} · ${track.duration}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { onRemoveSelectedTrack(track.videoId) }) {
                                    Icon(Icons.Default.Close, contentDescription = "Bỏ tick")
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showReviewDialog = false }) {
                    Text("Đóng")
                }
            },
            dismissButton = {
                if (selectedList.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            onClearSelectedTracks()
                            showReviewDialog = false
                        },
                    ) {
                        Text("Bỏ chọn tất cả")
                    }
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        val mainModifier = Modifier.weight(1f).fillMaxWidth()

        if (isWideScreen) {
            Row(modifier = mainModifier) {
                PlaylistMetadataForm(
                    title = title,
                    description = description,
                    privacy = privacy,
                    onTitleChange = { title = it },
                    onDescriptionChange = { description = it },
                    onPrivacyChange = { privacy = it },
                    modifier = Modifier
                        .width(340.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .padding(16.dp),
                )

                BatchSearchPane(
                    authenticated = authenticated,
                    searching = searching,
                    query = query,
                    filter = searchFilter,
                    results = searchResults,
                    selectedVideoIds = selectedTracks.keys,
                    onQueryChange = { query = it },
                    onFilterChange = { searchFilter = it },
                    onSearch = { onSearch(query, searchFilter) },
                    onToggleSelect = onToggleSelectTrack,
                    onRequireAuth = onRequireAuth,
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(16.dp),
                )
            }
        } else {
            Column(modifier = mainModifier.padding(12.dp)) {
                PlaylistMetadataForm(
                    title = title,
                    description = description,
                    privacy = privacy,
                    onTitleChange = { title = it },
                    onDescriptionChange = { description = it },
                    onPrivacyChange = { privacy = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                        .padding(12.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                BatchSearchPane(
                    authenticated = authenticated,
                    searching = searching,
                    query = query,
                    filter = searchFilter,
                    results = searchResults,
                    selectedVideoIds = selectedTracks.keys,
                    onQueryChange = { query = it },
                    onFilterChange = { searchFilter = it },
                    onSearch = { onSearch(query, searchFilter) },
                    onToggleSelect = onToggleSelectTrack,
                    onRequireAuth = onRequireAuth,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }

        // Bottom Selection & Push Bar
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Đã chọn ${selectedList.size} bài hát",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { showReviewDialog = true },
                    enabled = selectedList.isNotEmpty(),
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text("Xem lại")
                }
                Button(
                    enabled = title.isNotBlank() && !creating,
                    shape = RoundedCornerShape(6.dp),
                    onClick = {
                        if (!authenticated) {
                            onRequireAuth()
                        } else {
                            onCreateAndPush(title.trim(), description.trim(), privacy, selectedList)
                        }
                    },
                ) {
                    Icon(
                        Icons.Default.CloudUpload,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(if (creating) "Đang đẩy..." else "Tạo & Đẩy lên YouTube Music")
                }
            }
        }
    }
}

@Composable
private fun PlaylistMetadataForm(
    title: String,
    description: String,
    privacy: PlaylistPrivacy,
    onTitleChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onPrivacyChange: (PlaylistPrivacy) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier,
    ) {
        Text("Tạo Playlist Mới", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text("Tên Playlist *") },
            placeholder = { Text("Ví dụ: Focus Mix 2026") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = description,
            onValueChange = onDescriptionChange,
            label = { Text("Mô tả") },
            placeholder = { Text("Ghi chú ngắn cho playlist...") },
            minLines = 2,
            maxLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Chế độ hiển thị",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlaylistPrivacy.entries.forEach { option ->
                FilterChip(
                    selected = privacy == option,
                    onClick = { onPrivacyChange(option) },
                    label = { Text(option.label) },
                )
            }
        }
    }
}

@Composable
private fun BatchSearchPane(
    authenticated: Boolean,
    searching: Boolean,
    query: String,
    filter: SearchFilter,
    results: List<RemoteTrack>,
    selectedVideoIds: Set<String>,
    onQueryChange: (String) -> Unit,
    onFilterChange: (SearchFilter) -> Unit,
    onSearch: () -> Unit,
    onToggleSelect: (RemoteTrack) -> Unit,
    onRequireAuth: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Tìm bài hát / video âm nhạc trên InnerTube...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        if (authenticated && query.isNotBlank() && !searching) onSearch()
                    },
                ),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    if (!authenticated) onRequireAuth() else onSearch()
                },
                enabled = !searching && (query.isNotBlank() || !authenticated),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(if (authenticated) "Tìm" else "Đăng nhập")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(SearchFilter.ALL, SearchFilter.SONGS, SearchFilter.VIDEOS).forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { onFilterChange(f) },
                    label = { Text(f.label) },
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "${results.size} kết quả",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (!authenticated) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Hãy đăng nhập tài khoản Google / YouTube Music để tìm kiếm và chọn bài hàng loạt.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (searching) {
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        if (results.isEmpty() && !searching) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                Text(
                    text = "Tìm kiếm qua nhiều từ khóa khác nhau — các bài đã tick sẽ luôn được giữ lại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(results, key = { it.videoId }, contentType = { "batch_result" }) { track ->
                    val isChecked = track.videoId in selectedVideoIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .background(
                                if (isChecked) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                } else {
                                    MaterialTheme.colorScheme.background
                                },
                            )
                            .clickable { onToggleSelect(track) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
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
                                text = if (track.duration.isNotBlank()) "${track.artistName} · ${track.duration}" else track.artistName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = { onToggleSelect(track) },
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                }
            }
        }
    }
}
