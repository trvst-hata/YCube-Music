package com.ytmkmp.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Wake-capable AlarmManager receiver so the Sleep Timer pauses ExoPlayer in [PlaybackService]
 * reliably even when the screen is off or the device is in Doze mode.
 */
class SleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        PlaybackService.triggerSleepPauseNow(context.applicationContext)
    }
}
