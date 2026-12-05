package com.ytmkmp.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ytmkmp.auth.AuthSession
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop fallback: Desktop playback reports stats via InnerTube without an embedded background browser.
 */
@Composable
actual fun PureTuberBrowserTrackerHost(
    session: AuthSession?,
    playerState: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgressState>,
    modifier: Modifier,
) {
    // No-op on Desktop
}
