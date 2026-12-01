package com.ytmkmp.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.db.PlayHistoryEntity
import com.ytmkmp.shuffle.ShuffleRuleConfig

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    session: AuthSession?,
    config: ShuffleRuleConfig,
    recentHistory: List<PlayHistoryEntity>,
    audioCacheBytes: Long,
    imageCacheCount: Int,
    onOpenAuth: () -> Unit,
    onLogout: () -> Unit,
    onSaveRules: (ShuffleRuleConfig) -> Unit,
    onClearCache: () -> Unit,
) {
    var cycleEnabled by remember(config) { mutableStateOf(config.cycleEnabled) }
    var cooldownCount by remember(config) { mutableStateOf(config.recentCooldownCount) }
    var preferLowPlay by remember(config) { mutableStateOf(config.preferLowPlayCount) }
    var artistSpacing by remember(config) { mutableStateOf(config.avoidSameArtistAdjacent) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Text("Cài đặt", style = MaterialTheme.typography.titleLarge)
        }

        // Account Management
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Default.AccountCircle,
                            contentDescription = null,
                            tint = if (session != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Tài khoản Google / YouTube Music", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (session != null) {
                                    "Đã kết nối (${session.cookies.size} cookies · AuthUser=${session.authUser})"
                                } else {
                                    "Chưa đăng nhập"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (session != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onOpenAuth) {
                            Text(if (session != null) "Đăng nhập lại / Đổi tài khoản" else "Đăng nhập Google", maxLines = 1)
                        }
                        if (session != null) {
                            OutlinedButton(onClick = onLogout) {
                                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                                Text("Đăng xuất", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // Shuffle Rules
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp),
                ) {
                    Text("Luật trộn bài không lặp (Local SQLite)", style = MaterialTheme.typography.titleMedium)
                    SettingToggleRow(
                        title = "Chia chu kỳ phát (Cycle Non-Repeat)",
                        subtitle = "Không lặp lại bài đã nghe trong chu kỳ hiện tại; tự qua vòng mới khi nghe hết.",
                        checked = cycleEnabled,
                        onCheckedChange = { cycleEnabled = it },
                    )
                    SettingToggleRow(
                        title = "Ưu tiên bài ít lượt nghe",
                        subtitle = "Đưa các bài có số lượt nghe thấp lên trước trong mỗi đợt trộn.",
                        checked = preferLowPlay,
                        onCheckedChange = { preferLowPlay = it },
                    )
                    SettingToggleRow(
                        title = "Chống lặp nghệ sĩ liên tiếp (Artist Spacing)",
                        subtitle = "Rải đều nghệ sĩ để 2 bài cùng nghệ sĩ không đứng cạnh nhau.",
                        checked = artistSpacing,
                        onCheckedChange = { artistSpacing = it },
                    )
                    Column {
                        Text(
                            text = "Chặn lặp lại bài vừa nghe gần đây: $cooldownCount bài",
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                        )
                        Slider(
                            value = cooldownCount.toFloat(),
                            onValueChange = { cooldownCount = it.toInt() },
                            valueRange = 0f..25f,
                            steps = 24,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                onSaveRules(
                                    ShuffleRuleConfig(
                                        cycleEnabled = cycleEnabled,
                                        recentCooldownCount = cooldownCount,
                                        preferLowPlayCount = preferLowPlay,
                                        avoidSameArtistAdjacent = artistSpacing,
                                    ),
                                )
                            },
                        ) {
                            Text("Lưu cấu hình trộn")
                        }
                    }
                }
            }
        }

        // Cache Management
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bộ nhớ đệm (Audio & Ảnh bìa)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Audio cache: ${formatBytes(audioCacheBytes)} · Ảnh trong RAM: $imageCacheCount mục",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onClearCache) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                        Text("Xóa Cache")
                    }
                }
            }
        }

        // Play History
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text("Lịch sử phát gần đây (${recentHistory.size})", style = MaterialTheme.typography.titleSmall)
        }
        items(recentHistory, key = { it.id }, contentType = { "history_item" }) { item ->
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(item.title, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        item.artistName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${((kb * 10).toInt() / 10.0)} KB"
    val mb = kb / 1024.0
    return "${((mb * 10).toInt() / 10.0)} MB"
}
