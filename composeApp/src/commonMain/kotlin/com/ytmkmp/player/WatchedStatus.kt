package com.ytmkmp.player

import com.ytmkmp.db.PlaybackProgress

const val WATCHED_THRESHOLD_MS: Long = 30_000L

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
 * Một bài hát/video được tính là "Đã nghe / Đã xem" (gạch bỏ) ngay khi đạt > 30 giây,
 * hoặc >= 80% thời lượng đối với video ngắn <= 30 giây.
 * Áp dụng thống nhất cho cả tiến độ cục bộ lẫn lịch sử đồng bộ từ YouTube.
 */
fun isConsideredWatched(
    positionMs: Long,
    durationMs: Long,
    youtubePercentWatched: Long = 0L,
    isWatchedOnYouTube: Boolean = false,
): Boolean {
    val effectiveMs = computeEffectiveWatchedMs(
        positionMs = positionMs,
        durationMs = durationMs,
        youtubePercentWatched = youtubePercentWatched,
    )
    if (effectiveMs > WATCHED_THRESHOLD_MS) return true
    if (durationMs in 1L..WATCHED_THRESHOLD_MS && effectiveMs >= (durationMs * 0.8).toLong()) {
        return true
    }
    if (durationMs <= 0L && isWatchedOnYouTube && youtubePercentWatched >= 80L) {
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
