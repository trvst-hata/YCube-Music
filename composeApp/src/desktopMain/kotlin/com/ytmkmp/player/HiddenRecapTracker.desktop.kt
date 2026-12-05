package com.ytmkmp.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ytmkmp.auth.AuthSession
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop fallback: Desktop playback already uses InnerTubeClient.reportPlaybackStart/reportWatchtime
 * without spawning a redundant embedded JavaFX browser instance during normal playback.
 */
@Composable
actual fun HiddenRecapTrackerHost(
    session: AuthSession?,
    playerState: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    modifier: Modifier,
) {
    // No-op on Desktop
}
