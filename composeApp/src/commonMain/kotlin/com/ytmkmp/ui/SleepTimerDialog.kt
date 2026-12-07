package com.ytmkmp.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.player.SleepTimerMode
import com.ytmkmp.player.SleepTimerState
import kotlinx.coroutines.flow.StateFlow

val SLEEP_TIMER_PRESET_MINUTES = listOf(15, 30, 45, 60)

fun formatSleepCountdown(remainingMs: Long): String {
    val totalSec = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
    val hours = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hours > 0) {
        "${hours}:${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    } else {
        "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    }
}

@Composable
fun SleepTimerCompactBadge(
    sleepTimerFlow: StateFlow<SleepTimerState>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val timer by sleepTimerFlow.collectAsState()
    if (!timer.isActive) {
        IconButton(
            onClick = onClick,
            modifier = modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Bedtime,
                contentDescription = "Hẹn giờ ngủ",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    } else {
        val label = when (timer.mode) {
            SleepTimerMode.DURATION -> formatSleepCountdown(timer.remainingMs)
            SleepTimerMode.END_OF_TRACK -> "Hết bài"
            SleepTimerMode.OFF -> ""
        }
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
            shape = RoundedCornerShape(6.dp),
            modifier = modifier
                .border(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                .clickable(onClick = onClick),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Bedtime,
                    contentDescription = "Hẹn giờ ngủ đang bật",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepTimerDialog(
    sleepTimerFlow: StateFlow<SleepTimerState>,
    currentTrackTitle: String?,
    onStartMinutes: (Int) -> Unit,
    onExtendFiveMinutes: () -> Unit,
    onStartEndOfTrack: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val timer by sleepTimerFlow.collectAsState()
    var customMinutesInput by remember { mutableStateOf("") }
    var customError by remember { mutableStateOf<String?>(null) }

    fun submitCustom() {
        val parsed = customMinutesInput.trim().toIntOrNull()
        if (parsed == null || parsed !in 1..720) {
            customError = "Nhập số phút hợp lệ (1 – 720 phút)."
            return
        }
        customError = null
        onStartMinutes(parsed)
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Bedtime,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = { Text("Hẹn giờ ngủ") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (timer.isActive) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), MaterialTheme.shapes.small),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = if (timer.mode == SleepTimerMode.DURATION) {
                                        "Sẽ tự tạm dừng sau"
                                    } else {
                                        "Sẽ tạm dừng khi hết bài hiện tại"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (timer.mode == SleepTimerMode.DURATION) {
                                    Text(
                                        text = formatSleepCountdown(timer.remainingMs),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            if (timer.mode == SleepTimerMode.DURATION && timer.totalDurationMs > 0L) {
                                val fraction = (timer.remainingMs.toFloat() / timer.totalDurationMs.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth().height(3.dp),
                                )
                            } else if (timer.mode == SleepTimerMode.END_OF_TRACK && !currentTrackTitle.isNullOrBlank()) {
                                Text(
                                    text = currentTrackTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (timer.mode == SleepTimerMode.DURATION) {
                                Row(
                                    horizontalArrangement = Arrangement.End,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    OutlinedButton(
                                        onClick = onExtendFiveMinutes,
                                        shape = RoundedCornerShape(6.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    ) {
                                        Text("+5 phút", fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Tự động tạm dừng phát nhạc/video khi hết giờ (hoạt động cả khi tắt màn hình).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = "Chọn nhanh",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SLEEP_TIMER_PRESET_MINUTES.forEach { mins ->
                        val selected = timer.mode == SleepTimerMode.DURATION &&
                            timer.totalDurationMs == mins * 60_000L
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onStartMinutes(mins)
                                onDismiss()
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Timer,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = "$mins phút",
                                    fontFamily = FontFamily.Monospace,
                                )
                            },
                        )
                    }
                    FilterChip(
                        selected = timer.mode == SleepTimerMode.END_OF_TRACK,
                        enabled = !currentTrackTitle.isNullOrBlank(),
                        onClick = {
                            onStartEndOfTrack()
                            onDismiss()
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.MusicNote,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("Hết bài hiện tại") },
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                Text(
                    text = "Số phút tùy chỉnh",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = customMinutesInput,
                        onValueChange = { next ->
                            customMinutesInput = next.filter { it.isDigit() }.take(3)
                            customError = null
                        },
                        placeholder = { Text("VD: 20, 90") },
                        singleLine = true,
                        isError = customError != null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitCustom() }),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { submitCustom() },
                        enabled = customMinutesInput.isNotBlank(),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text("Đặt")
                    }
                }
                if (customError != null) {
                    Text(
                        text = customError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Đóng")
            }
        },
        dismissButton = {
            if (timer.isActive) {
                OutlinedButton(
                    onClick = {
                        onCancel()
                        onDismiss()
                    },
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Hủy hẹn giờ")
                }
            }
        },
    )
}
