package com.ytmkmp.player

import com.ytmkmp.db.PlaybackProgress

const val WATCHED_COMPLETION_RATIO: Double = 0.95

fun computeEffectiveWatchedMs(
    positionMs: Long,
    durationMs: Long,
    youtubePercentWatched: Long = 0L,
): Long {
    val localMs = positionMs.coerceAtLeast(0L)
    val ytMs = if (durationMs > 0L && youtubePercentWatched > 0L) {
        ((durationMs.toDouble() * youtubePercentWatched.coerceIn(0L, 100L).toDouble()) / 100.0).toLong()
    } else {
        0L
    }
    return maxOf(localMs, ytMs)
}

/**
 * Một bài hát/video chỉ được tính là "Đã nghe / Đã xem" (gạch bỏ) khi đạt >= 95% thời lượng
 * (hoặc được đánh dấu trực tiếp khi trình phát kết thúc tự nhiên / thao tác thủ công trên menu 3 chấm).
 * Các bài nghe dở (< 95%) chỉ lưu mốc PlaybackProgress để nghe tiếp.
 */
fun isConsideredWatched(
    positionMs: Long,
    durationMs: Long,
    youtubePercentWatched: Long = 0L,
    isWatchedOnYouTube: Boolean = false,
): Boolean {
    if (durationMs > 0L) {
        val effectiveMs = computeEffectiveWatchedMs(
            positionMs = positionMs,
            durationMs = durationMs,
            youtubePercentWatched = youtubePercentWatched,
        )
        return effectiveMs >= (durationMs * WATCHED_COMPLETION_RATIO).toLong()
    }
    if (isWatchedOnYouTube && youtubePercentWatched >= 95L) {
        return true
    }
    return false
}

/**
 * Trong một Playlist theo Cycle, trạng thái gạch bỏ của vòng hiện tại chỉ tính từ `cycleStartedAtMs`
 * trở đi (hoặc cờ `isPlayedInCycle` đã reset khi qua Cycle mới), đảm bảo vòng mới làm mới gạch bỏ.
 */
fun isTrackPlayedInCurrentCycle(
    isPlayedInCycleFlag: Long,
    progress: PlaybackProgress?,
    durationSeconds: Long,
    cycleStartedAtMs: Long,
): Boolean {
    if (isPlayedInCycleFlag != 0L) return true
    if (progress == null) return false
    if (cycleStartedAtMs > 0L && progress.updatedAt < cycleStartedAtMs) return false
    val effectiveDurMs = progress.durationMs.takeIf { it > 0L }
        ?: (durationSeconds.coerceAtLeast(0L) * 1000L)
    return isConsideredWatched(
        positionMs = progress.positionMs,
        durationMs = effectiveDurMs,
        youtubePercentWatched = progress.youtubePercentWatched,
        isWatchedOnYouTube = progress.isWatchedOnYouTube != 0L,
    )
}
