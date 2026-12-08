@file:OptIn(ExperimentalFoundationStyleApi::class)

package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.player.PlaybackQuality
import com.ytmkmp.player.SleepTimerMode
import com.ytmkmp.player.SleepTimerState
import com.ytmkmp.shuffle.ShuffleRuleConfig
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnBadge
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSlider
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSwitch
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.BadgeVariant
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import kotlinx.coroutines.flow.StateFlow

enum class SettingsCategory(val title: String) {
    ACCOUNT("Tài khoản"),
    PLAYBACK("Chất lượng phát mặc định"),
    SHUFFLE("Trộn bài không lặp"),
    SLEEP_TIMER("Hẹn giờ ngủ"),
    CACHE("Bộ nhớ đệm"),
}

fun isAllowAdjacentSameArtistChecked(config: ShuffleRuleConfig): Boolean =
    !config.avoidSameArtistAdjacent

fun applyAllowAdjacentSameArtistToggle(
    config: ShuffleRuleConfig,
    allowAdjacentSameArtist: Boolean,
): ShuffleRuleConfig = config.copy(avoidSameArtistAdjacent = !allowAdjacentSameArtist)

@OptIn(ExperimentalLayoutApi::class)
@Suppress("UNUSED_PARAMETER")
@Composable
fun SettingsScreen(
    session: AuthSession?,
    config: ShuffleRuleConfig,
    recentHistory: List<PlaybackHistory> = emptyList(),
    audioCacheBytes: Long,
    imageCacheCount: Int,
    sleepTimerFlow: StateFlow<SleepTimerState>,
    hasCurrentTrack: Boolean,
    defaultPlaybackQuality: PlaybackQuality = PlaybackQuality.AUTO,
    onPlaybackQualityChange: (PlaybackQuality) -> Unit = {},
    onOpenAuth: () -> Unit,
    onLogout: () -> Unit,
    onSaveRules: (ShuffleRuleConfig) -> Unit,
    onClearCache: () -> Unit,
    onStartSleepTimerMinutes: (Int) -> Unit,
    onStartSleepAfterCurrentTrack: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    onOpenSleepTimerDialog: () -> Unit,
    showBatteryOptimizationSetting: Boolean = isAndroidBatteryOptimizationAvailable(),
    onRequestUnrestrictedBackground: () -> Boolean = { requestIgnoreBatteryOptimizations() },
) {
    var selectedCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    var cycleEnabled by remember(config) { mutableStateOf(config.cycleEnabled) }
    var cooldownCount by remember(config) { mutableStateOf(config.recentCooldownCount) }
    var preferLowPlay by remember(config) { mutableStateOf(config.preferLowPlayCount) }
    var artistSpacing by remember(config) { mutableStateOf(config.avoidSameArtistAdjacent) }

    fun currentRuleConfig(): ShuffleRuleConfig = ShuffleRuleConfig(
        cycleEnabled = cycleEnabled,
        recentCooldownCount = cooldownCount,
        preferLowPlayCount = preferLowPlay,
        avoidSameArtistAdjacent = artistSpacing,
    )

    val hasAuthCookie = session?.hasRequiredCookies == true

    if (selectedCategory == null) {
        val categories = listOf(
            SettingsCategory.ACCOUNT to Icons.Outlined.AccountCircle,
            SettingsCategory.PLAYBACK to Icons.Outlined.Tune,
            SettingsCategory.SHUFFLE to Icons.Default.Shuffle,
            SettingsCategory.SLEEP_TIMER to Icons.Outlined.Bedtime,
            SettingsCategory.CACHE to Icons.Outlined.Storage,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LumenColors.Canvas),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LumenColors.Canvas)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                YCubeBrandTitle()
                ShadcnBadge(
                    variant = BadgeVariant.Outline,
                    style = YtmShadcnStyles.badgeFlatMuted,
                ) {
                    ShadcnText(
                        text = "Cài đặt",
                        style = ShadcnTextStyle.LabelMedium,
                        color = LumenColors.TextMuted,
                    )
                }
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))
            LazyColumn(
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(categories, key = { it.first.name }) { (category, icon) ->
                    SettingsCategoryRow(
                        icon = icon,
                        title = category.title,
                        onClick = { selectedCategory = category },
                    )
                    ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                }
                if (showBatteryOptimizationSetting) {
                    item("unrestricted_background") {
                        SettingsCategoryRow(
                            icon = Icons.Outlined.BatteryChargingFull,
                            title = "Chạy nền không giới hạn",
                            onClick = { onRequestUnrestrictedBackground() },
                        )
                    }
                }
            }
        }
    } else {
        val activeCategory = selectedCategory!!
        PlatformBackHandler(enabled = true, onBack = { selectedCategory = null })

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LumenColors.Canvas),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                ShadcnButton(
                    onClick = { selectedCategory = null },
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Quay lại cài đặt",
                        tint = LumenColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                ShadcnText(
                    text = activeCategory.title,
                    style = ShadcnTextStyle.TitleLarge,
                    color = LumenColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                when (activeCategory) {
                    SettingsCategory.ACCOUNT -> {
                        item("account_action") {
                            FlatActionRow(
                                icon = if (hasAuthCookie) Icons.AutoMirrored.Filled.Logout else Icons.Outlined.AccountCircle,
                                title = if (hasAuthCookie) "Đăng xuất" else "Đăng nhập",
                                subtitle = if (hasAuthCookie) {
                                    "Xóa phiên đăng nhập khỏi thiết bị này"
                                } else {
                                    "Kết nối tài khoản Google / YouTube Music"
                                },
                                onClick = {
                                    if (hasAuthCookie) onLogout() else onOpenAuth()
                                },
                            )
                        }
                    }

                    SettingsCategory.PLAYBACK -> {
                        item("playback_quality_selector") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                ShadcnText(
                                    text = "Độ phân giải Video mặc định",
                                    style = ShadcnTextStyle.BodyLarge,
                                    color = LumenColors.TextPrimary,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                ShadcnText(
                                    text = "Áp dụng cho trình phát WebView khi mở chế độ Video",
                                    style = ShadcnTextStyle.BodySmall,
                                    color = LumenColors.TextMuted,
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    PlaybackQuality.entries.forEach { q ->
                                        YtmSelectChip(
                                            label = q.label,
                                            selected = defaultPlaybackQuality == q,
                                            onClick = { onPlaybackQualityChange(q) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SettingsCategory.SHUFFLE -> {
                        item("shuffle_cycle") {
                            FlatSwitchRow(
                                title = "Chia chu kỳ phát",
                                subtitle = "Không lặp lại bài đã nghe trong chu kỳ hiện tại",
                                checked = cycleEnabled,
                                onCheckedChange = { checked ->
                                    cycleEnabled = checked
                                    onSaveRules(currentRuleConfig().copy(cycleEnabled = checked))
                                },
                            )
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                        }
                        item("shuffle_low_play") {
                            FlatSwitchRow(
                                title = "Ưu tiên bài ít lượt nghe",
                                subtitle = "Đưa các bài có số lượt nghe thấp lên trước khi trộn",
                                checked = preferLowPlay,
                                onCheckedChange = { checked ->
                                    preferLowPlay = checked
                                    onSaveRules(currentRuleConfig().copy(preferLowPlayCount = checked))
                                },
                            )
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                        }
                        item("shuffle_artist_repeat") {
                            FlatSwitchRow(
                                title = "Lặp nghệ sĩ liên tiếp",
                                subtitle = "Cho phép xếp các bài của cùng một nghệ sĩ đứng cạnh nhau khi trộn",
                                checked = isAllowAdjacentSameArtistChecked(currentRuleConfig()),
                                onCheckedChange = { allowAdjacent ->
                                    val updated = applyAllowAdjacentSameArtistToggle(currentRuleConfig(), allowAdjacent)
                                    artistSpacing = updated.avoidSameArtistAdjacent
                                    onSaveRules(updated)
                                },
                            )
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                        }
                        item("shuffle_cooldown") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    ShadcnText(
                                        text = "Chặn lặp lại bài vừa nghe gần đây",
                                        style = ShadcnTextStyle.BodyLarge,
                                        color = LumenColors.TextPrimary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "$cooldownCount bài",
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = LumenColors.Primary,
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                ShadcnSlider(
                                    value = cooldownCount.toFloat(),
                                    onValueChange = { raw ->
                                        val nextCount = raw.toInt()
                                        if (nextCount != cooldownCount) {
                                            cooldownCount = nextCount
                                            onSaveRules(currentRuleConfig().copy(recentCooldownCount = nextCount))
                                        }
                                    },
                                    valueRange = 0f..25f,
                                    steps = 24,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    SettingsCategory.SLEEP_TIMER -> {
                        item("sleep_timer_list") {
                            SleepTimerFlatList(
                                sleepTimerFlow = sleepTimerFlow,
                                hasCurrentTrack = hasCurrentTrack,
                                onStartMinutes = onStartSleepTimerMinutes,
                                onStartEndOfTrack = onStartSleepAfterCurrentTrack,
                                onCancel = onCancelSleepTimer,
                                onOpenCustomDialog = onOpenSleepTimerDialog,
                            )
                        }
                    }

                    SettingsCategory.CACHE -> {
                        item("cache_audio") {
                            FlatInfoRow(
                                title = "Bộ nhớ đệm âm thanh",
                                value = formatBytes(audioCacheBytes),
                            )
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                        }
                        item("cache_images") {
                            FlatInfoRow(
                                title = "Ảnh bìa đang lưu tạm",
                                value = "$imageCacheCount mục",
                            )
                        }
                        item("cache_clear") {
                            ShadcnSeparator(
                                modifier = Modifier
                                    .padding(vertical = 4.dp)
                                    .height(0.5.dp)
                                    .background(LumenColors.Border.copy(alpha = 0.45f)),
                            )
                            FlatActionRow(
                                icon = Icons.Outlined.DeleteSweep,
                                title = "Xóa bộ nhớ đệm",
                                subtitle = "Giải phóng bộ nhớ âm thanh và ảnh bìa đang lưu tạm",
                                onClick = onClearCache,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LumenColors.Primary,
            modifier = Modifier.size(22.dp),
        )
        ShadcnText(
            text = title,
            style = ShadcnTextStyle.BodyLarge,
            color = LumenColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun FlatActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val contentTint = when {
        !enabled -> LumenColors.TextMuted.copy(alpha = 0.5f)
        selected -> LumenColors.Primary
        else -> LumenColors.TextPrimary
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentTint,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            ShadcnText(
                text = title,
                style = ShadcnTextStyle.BodyLarge,
                color = contentTint,
            )
            if (!subtitle.isNullOrBlank()) {
                ShadcnText(
                    text = subtitle,
                    style = ShadcnTextStyle.BodySmall,
                    color = LumenColors.TextMuted,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = LumenColors.Primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun FlatSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            ShadcnText(
                text = title,
                style = ShadcnTextStyle.BodyLarge,
                color = LumenColors.TextPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            ShadcnText(
                text = subtitle,
                style = ShadcnTextStyle.BodySmall,
                color = LumenColors.TextMuted,
            )
        }
        ShadcnSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun FlatInfoRow(
    title: String,
    value: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        ShadcnText(
            text = title,
            style = ShadcnTextStyle.BodyLarge,
            color = LumenColors.TextPrimary,
        )
        Text(
            text = value,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            color = LumenColors.TextMuted,
        )
    }
}

@Composable
private fun SleepTimerFlatList(
    sleepTimerFlow: StateFlow<SleepTimerState>,
    hasCurrentTrack: Boolean,
    onStartMinutes: (Int) -> Unit,
    onStartEndOfTrack: () -> Unit,
    onCancel: () -> Unit,
    onOpenCustomDialog: () -> Unit,
) {
    val timer by sleepTimerFlow.collectAsState()
    Column(modifier = Modifier.fillMaxWidth()) {
        if (timer.mode == SleepTimerMode.DURATION && timer.totalDurationMs > 0L) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = "Đang đếm ngược: ${formatSleepCountdown(timer.remainingMs)}",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    color = LumenColors.Primary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                ShadcnProgress(
                    value = (timer.remainingMs.toFloat() / timer.totalDurationMs.toFloat()).coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }
        }
        FlatActionRow(
            icon = Icons.Outlined.Bedtime,
            title = "Tắt",
            subtitle = "Không tự dừng phát",
            selected = timer.mode == SleepTimerMode.OFF,
            onClick = onCancel,
        )
        SLEEP_TIMER_PRESET_MINUTES.forEach { mins ->
            val selected = timer.mode == SleepTimerMode.DURATION && timer.totalDurationMs == mins * 60_000L
            FlatActionRow(
                icon = Icons.Outlined.Timer,
                title = "$mins phút",
                selected = selected,
                onClick = { onStartMinutes(mins) },
            )
        }
        FlatActionRow(
            icon = Icons.Outlined.MusicNote,
            title = "Hết bài hiện tại",
            subtitle = "Tự tạm dừng sau khi phát xong bài đang nghe",
            enabled = hasCurrentTrack,
            selected = timer.mode == SleepTimerMode.END_OF_TRACK,
            onClick = onStartEndOfTrack,
        )
        FlatActionRow(
            icon = Icons.Outlined.Tune,
            title = "Tùy chỉnh",
            subtitle = "Nhập số phút tùy ý",
            onClick = onOpenCustomDialog,
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${((kb * 10).toInt() / 10.0)} KB"
    val mb = kb / 1024.0
    return "${((mb * 10).toInt() / 10.0)} MB"
}
