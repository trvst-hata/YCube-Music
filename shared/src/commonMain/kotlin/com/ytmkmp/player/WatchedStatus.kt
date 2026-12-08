package com.ytmkmp.player

import com.ytmkmp.db.PlaybackProgress

const val WATCHED_END_TOLERANCE_MS: Long = 2_000L

/**
 * Một bài hát/video chỉ được tính là "Đã nghe / Đã xem" khi phát hết 100% đến kết thúc tự nhiên
 * (hoặc chạm sát mốc kết thúc <= 2 giây, hoặc YouTube báo 100%).
 * Tuyệt đối không đánh dấu hoàn tất sớm ở 30s, 90%, hay 95%.
 */
fun isConsideredWatched(
    positionMs: Long,
    durationMs: Long,
    youtubePercentWatched: Long = 0L,
    isWatchedOnYouTube: Boolean = false,
    isCompletedFlag: Boolean = false,
): Boolean {
    if (isCompletedFlag) return true
    if (durationMs > 0L && positionMs > 0L && (durationMs - positionMs) <= WATCHED_END_TOLERANCE_MS) {
        return true
    }
    if (isWatchedOnYouTube && youtubePercentWatched >= 100L) {
        return true
    }
    return false
}

/**
 * Trong một Playlist theo Cycle, trạng thái gạch bỏ của vòng hiện tại chỉ tính từ `cycleStartedAtMs`
 * trở đi (hoặc cờ `isPlayedInCycle` / `PlaybackProgress.isCompleted`), đảm bảo vòng mới làm mới gạch bỏ.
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
        isCompletedFlag = progress.isCompleted != 0L,
    )
}
