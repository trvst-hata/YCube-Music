package com.ytmkmp

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ytmkmp.player.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityInstrumentedTest {

    @Test
    fun appContextPackageAndPlaybackServiceManifestAreValid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.ytmkmp.player", context.packageName)

        val serviceInfo = context.packageManager.getServiceInfo(
            ComponentName(context, PlaybackService::class.java),
            PackageManager.GET_META_DATA,
        )
        assertNotNull(serviceInfo)
        assertTrue(serviceInfo.exported)
    }

    @Test
    fun mainActivityLaunchesAndReachesResumedWithoutCrash() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
    }
}
