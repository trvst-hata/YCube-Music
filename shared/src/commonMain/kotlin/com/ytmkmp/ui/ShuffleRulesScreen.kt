package com.ytmkmp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import com.ytmkmp.db.PlayHistoryEntity
import com.ytmkmp.shuffle.ShuffleRuleConfig

@Composable
fun ShuffleRulesScreen(
    config: ShuffleRuleConfig,
    recentHistory: List<PlayHistoryEntity>,
    onSaveRules: (ShuffleRuleConfig) -> Unit,
) {
    var cycleEnabled by remember(config) { mutableStateOf(config.cycleEnabled) }
    var cooldownCount by remember(config) { mutableStateOf(config.recentCooldownCount) }
    var preferLowPlay by remember(config) { mutableStateOf(config.preferLowPlayCount) }
    var artistSpacing by remember(config) { mutableStateOf(config.avoidSameArtistAdjacent) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Cấu hình luật trộn bài", style = MaterialTheme.typography.titleMedium)
        Spacer(modifier = Modifier.height(12.dp))

        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(16.dp),
            ) {
                RuleToggleRow(
                    title = "Chia chu kỳ phát",
                    subtitle = "Không lặp lại bài đã nghe trong chu kỳ hiện tại; tự qua vòng mới khi nghe hết.",
                    checked = cycleEnabled,
                    onCheckedChange = { cycleEnabled = it },
                )
                RuleToggleRow(
                    title = "Ưu tiên bài ít lượt nghe",
                    subtitle = "Đưa các bài có số lượt nghe thấp lên trước trong mỗi đợt trộn.",
                    checked = preferLowPlay,
                    onCheckedChange = { preferLowPlay = it },
                )
                RuleToggleRow(
                    title = "Chống lặp nghệ sĩ liên tiếp",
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
                        shape = RoundedCornerShape(6.dp),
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
                        Text("Lưu cấu hình")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text("Lịch sử phát gần đây (${recentHistory.size})", style = MaterialTheme.typography.titleSmall)
        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(recentHistory, key = { it.id }, contentType = { "history_item" }) { item ->
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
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
}

@Composable
private fun RuleToggleRow(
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
