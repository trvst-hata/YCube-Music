@file:OptIn(ExperimentalFoundationStyleApi::class)

package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ytmkmp.player.SleepTimerMode
import com.ytmkmp.player.SleepTimerState
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnBadge
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnChip
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextField
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.BadgeVariant
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import io.github.ronjunevaldoz.shadcncompose.styles.TextFieldVariant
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
        ShadcnButton(
            onClick = onClick,
            variant = ButtonVariant.Ghost,
            size = ButtonSize.Icon,
            style = YtmShadcnStyles.ghostIconButton,
            modifier = modifier,
        ) {
            Icon(
                imageVector = Icons.Default.Bedtime,
                contentDescription = "Hẹn giờ ngủ",
                tint = LumenColors.TextMuted,
                modifier = Modifier.size(18.dp),
            )
        }
    } else {
        val label = when (timer.mode) {
            SleepTimerMode.DURATION -> formatSleepCountdown(timer.remainingMs)
            SleepTimerMode.END_OF_TRACK -> "Hết bài"
            SleepTimerMode.OFF -> ""
        }
        ShadcnBadge(
            variant = BadgeVariant.Outline,
            style = YtmShadcnStyles.badgeFlatAccent,
            modifier = modifier.clickable(onClick = onClick),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Bedtime,
                    contentDescription = "Hẹn giờ ngủ đang bật",
                    tint = LumenColors.Primary,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = label,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = LumenColors.Primary,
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

    val shape = RoundedCornerShape(6.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LumenColors.SurfaceElevated,
        shape = shape,
        icon = {
            Icon(
                imageVector = Icons.Default.Bedtime,
                contentDescription = null,
                tint = LumenColors.Primary,
            )
        },
        title = {
            ShadcnText(
                text = "Hẹn giờ ngủ",
                style = ShadcnTextStyle.TitleMedium,
                color = LumenColors.TextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (timer.isActive) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(LumenColors.Canvas)
                            .border(0.5.dp, LumenColors.Primary, shape)
                            .padding(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ShadcnText(
                                text = if (timer.mode == SleepTimerMode.DURATION) {
                                    "Sẽ tự tạm dừng sau"
                                } else {
                                    "Sẽ tạm dừng khi hết bài hiện tại"
                                },
                                style = ShadcnTextStyle.LabelMedium,
                                color = LumenColors.TextMuted,
                            )
                            if (timer.mode == SleepTimerMode.DURATION) {
                                Text(
                                    text = formatSleepCountdown(timer.remainingMs),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = LumenColors.Primary,
                                )
                            }
                        }
                        if (timer.mode == SleepTimerMode.DURATION && timer.totalDurationMs > 0L) {
                            val fraction = (timer.remainingMs.toFloat() / timer.totalDurationMs.toFloat()).coerceIn(0f, 1f)
                            ShadcnProgress(
                                value = fraction,
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                            )
                        } else if (timer.mode == SleepTimerMode.END_OF_TRACK && !currentTrackTitle.isNullOrBlank()) {
                            ShadcnText(
                                text = currentTrackTitle,
                                style = ShadcnTextStyle.BodySmall,
                                color = LumenColors.Primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (timer.mode == SleepTimerMode.DURATION) {
                            Row(
                                horizontalArrangement = Arrangement.End,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ShadcnButton(
                                    onClick = onExtendFiveMinutes,
                                    variant = ButtonVariant.Outline,
                                    size = ButtonSize.Sm,
                                    style = YtmShadcnStyles.secondaryButton,
                                ) {
                                    ShadcnText("+5 phút", style = ShadcnTextStyle.LabelMedium, color = LumenColors.TextPrimary)
                                }
                            }
                        }
                    }
                } else {
                    ShadcnText(
                        text = "Tự động tạm dừng phát nhạc/video khi hết giờ (hoạt động cả khi tắt màn hình).",
                        style = ShadcnTextStyle.BodySmall,
                        color = LumenColors.TextMuted,
                    )
                }

                ShadcnText(
                    text = "Chọn nhanh",
                    style = ShadcnTextStyle.LabelMedium,
                    color = LumenColors.TextMuted,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SLEEP_TIMER_PRESET_MINUTES.forEach { mins ->
                        val selected = timer.mode == SleepTimerMode.DURATION &&
                            timer.totalDurationMs == mins * 60_000L
                        ShadcnChip(
                            label = "$mins phút",
                            selected = selected,
                            onClick = {
                                onStartMinutes(mins)
                                onDismiss()
                            },
                            leadingIcon = { iconMod ->
                                Icon(
                                    Icons.Default.Timer,
                                    contentDescription = null,
                                    tint = if (selected) LumenColors.Primary else LumenColors.TextMuted,
                                    modifier = iconMod,
                                )
                            },
                            style = if (selected) YtmShadcnStyles.chipSelected else YtmShadcnStyles.chipUnselected,
                        )
                    }
                    val endSelected = timer.mode == SleepTimerMode.END_OF_TRACK
                    ShadcnChip(
                        label = "Hết bài hiện tại",
                        selected = endSelected,
                        enabled = !currentTrackTitle.isNullOrBlank(),
                        onClick = {
                            onStartEndOfTrack()
                            onDismiss()
                        },
                        leadingIcon = { iconMod ->
                            Icon(
                                Icons.Default.MusicNote,
                                contentDescription = null,
                                tint = if (endSelected) LumenColors.Primary else LumenColors.TextMuted,
                                modifier = iconMod,
                            )
                        },
                        style = if (endSelected) YtmShadcnStyles.chipSelected else YtmShadcnStyles.chipUnselected,
                    )
                }

                ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

                ShadcnText(
                    text = "Số phút tùy chỉnh",
                    style = ShadcnTextStyle.LabelMedium,
                    color = LumenColors.TextMuted,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ShadcnTextField(
                        value = customMinutesInput,
                        onValueChange = { next ->
                            customMinutesInput = next.filter { it.isDigit() }.take(3)
                            customError = null
                        },
                        placeholder = "VD: 20, 90",
                        singleLine = true,
                        isError = customError != null,
                        variant = TextFieldVariant.Default,
                        style = YtmShadcnStyles.flatInput,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitCustom() }),
                        modifier = Modifier.weight(1f),
                    )
                    ShadcnButton(
                        onClick = { submitCustom() },
                        enabled = customMinutesInput.isNotBlank(),
                        size = ButtonSize.Md,
                        style = YtmShadcnStyles.primaryButton,
                    ) {
                        ShadcnText("Đặt", color = LumenColors.OnPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (customError != null) {
                    ShadcnText(
                        text = customError!!,
                        style = ShadcnTextStyle.LabelSmall,
                        color = LumenColors.Danger,
                    )
                }
            }
        },
        confirmButton = {
            ShadcnButton(
                onClick = onDismiss,
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.secondaryButton,
            ) {
                ShadcnText("Đóng", color = LumenColors.TextPrimary)
            }
        },
        dismissButton = {
            if (timer.isActive) {
                ShadcnButton(
                    onClick = {
                        onCancel()
                        onDismiss()
                    },
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = null,
                        tint = LumenColors.Danger,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    ShadcnText("Hủy hẹn giờ", color = LumenColors.Danger)
                }
            }
        },
    )
}
