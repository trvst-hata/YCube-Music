package com.ytmkmp.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates the sleep timer using monotonic elapsed time so countdowns
 * do not drift when the screen turns off or the UI leaves composition.
 * Supports preset durations, custom durations, +5m extension, end-of-track,
 * and a smooth 5-second fade-out with volume restoration after pausing.
 */
class SleepTimerManager(
    private val scope: CoroutineScope,
    private val elapsedRealtimeProvider: () -> Long = { currentElapsedRealtimeMs() },
    private val onSchedulePlatformTimer: (Long) -> Unit,
    private val onSetPlatformEndOfTrack: (Boolean) -> Unit,
    private val onCancelPlatformTimer: () -> Unit,
    private val getCurrentVolume: () -> Float,
    private val setEngineVolume: (Float) -> Unit,
    private val onPausePlayback: () -> Unit,
    private val onNotify: (String) -> Unit,
) {
    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private var timerJob: Job? = null
    private var endElapsedMs: Long = 0L
    private var preFadeVolume: Float? = null

    fun startMinutes(minutes: Int) {
        startDurationMs(minutes.coerceAtLeast(1) * 60_000L)
    }

    fun startDurationMs(durationMs: Long) {
        val safeMs = durationMs.coerceAtLeast(1_000L)
        restorePreFadeVolumeIfNeeded()
        timerJob?.cancel()
        endElapsedMs = elapsedRealtimeProvider() + safeMs
        _state.value = SleepTimerState(
            mode = SleepTimerMode.DURATION,
            totalDurationMs = safeMs,
            remainingMs = safeMs,
        )
        onSchedulePlatformTimer(safeMs)
        launchCountdownLoop()
        onNotify("Đã bật hẹn giờ ngủ: ${formatTimerDuration(safeMs)}.")
    }

    fun extendByMinutes(minutes: Int = 5) {
        val addMs = minutes.coerceAtLeast(1) * 60_000L
        val current = _state.value
        if (current.mode != SleepTimerMode.DURATION) {
            startMinutes(minutes)
            return
        }
        val now = elapsedRealtimeProvider()
        val remaining = (endElapsedMs - now).coerceAtLeast(0L)
        val newRemaining = remaining + addMs
        val newTotal = maxOf(current.totalDurationMs + addMs, newRemaining)
        restorePreFadeVolumeIfNeeded()
        endElapsedMs = now + newRemaining
        _state.value = SleepTimerState(
            mode = SleepTimerMode.DURATION,
            totalDurationMs = newTotal,
            remainingMs = newRemaining,
        )
        onSchedulePlatformTimer(newRemaining)
        if (timerJob?.isActive != true) {
            launchCountdownLoop()
        }
        onNotify("Đã cộng thêm +$minutes phút (còn ${formatTimerDuration(newRemaining)}).")
    }

    fun startEndOfTrack() {
        restorePreFadeVolumeIfNeeded()
        timerJob?.cancel()
        timerJob = null
        endElapsedMs = 0L
        onSetPlatformEndOfTrack(true)
        _state.value = SleepTimerState(mode = SleepTimerMode.END_OF_TRACK)
        onNotify("Sẽ tự tạm dừng khi hết bài hiện tại.")
    }

    fun cancel(silent: Boolean = false) {
        val wasActive = _state.value.isActive
        timerJob?.cancel()
        timerJob = null
        endElapsedMs = 0L
        onCancelPlatformTimer()
        restorePreFadeVolumeIfNeeded()
        _state.value = SleepTimerState()
        if (wasActive && !silent) {
            onNotify("Đã hủy hẹn giờ ngủ.")
        }
    }

    /**
     * Called when playback reaches the end of the active track.
     * Returns true if the timer intercepted the transition and paused playback.
     */
    fun handleTrackEnded(): Boolean {
        if (_state.value.mode != SleepTimerMode.END_OF_TRACK) return false
        triggerExpiry()
        return true
    }

    fun handlePlatformTimerExpired() {
        if (!_state.value.isActive) return
        triggerExpiry()
    }

    private fun launchCountdownLoop() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive && _state.value.mode == SleepTimerMode.DURATION) {
                val remaining = (endElapsedMs - elapsedRealtimeProvider()).coerceAtLeast(0L)
                if (remaining <= 0L) {
                    triggerExpiry()
                    break
                }
                if (remaining <= FADE_OUT_WINDOW_MS) {
                    val baseVol = preFadeVolume ?: getCurrentVolume().also { preFadeVolume = it }
                    val scale = (remaining.toFloat() / FADE_OUT_WINDOW_MS.toFloat()).coerceIn(0f, 1f)
                    setEngineVolume(baseVol * scale)
                }
                _state.update { cur ->
                    if (cur.mode == SleepTimerMode.DURATION) cur.copy(remainingMs = remaining) else cur
                }
                val stepDelay = if (remaining <= FADE_OUT_WINDOW_MS) 100L else minOf(500L, remaining)
                delay(stepDelay)
            }
        }
    }

    private fun triggerExpiry() {
        if (!_state.value.isActive) return
        timerJob?.cancel()
        timerJob = null
        endElapsedMs = 0L
        onCancelPlatformTimer()
        _state.value = SleepTimerState()
        onPausePlayback()
        restorePreFadeVolumeIfNeeded()
        onNotify("Hẹn giờ ngủ đã kết thúc — đã tạm dừng phát.")
    }

    private fun restorePreFadeVolumeIfNeeded() {
        val saved = preFadeVolume ?: return
        preFadeVolume = null
        setEngineVolume(saved)
    }

    fun release() {
        timerJob?.cancel()
        timerJob = null
    }

    companion object {
        const val FADE_OUT_WINDOW_MS = 5_000L

        private fun formatTimerDuration(durationMs: Long): String {
            val totalSec = ((durationMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            return if (totalSec >= 60 && totalSec % 60 == 0) {
                "${totalSec / 60} phút"
            } else {
                val mins = totalSec / 60
                val secs = totalSec % 60
                "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
            }
        }
    }
}
