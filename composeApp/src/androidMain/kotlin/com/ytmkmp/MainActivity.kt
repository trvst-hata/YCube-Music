package com.ytmkmp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.ytmkmp.auth.AuthStorage
import com.ytmkmp.data.DatabaseDriverFactory
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController

class MainActivity : ComponentActivity() {
    private var controllerRef: PlaybackController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }

        val authStorage = AuthStorage(applicationContext)
        val driverFactory = DatabaseDriverFactory(applicationContext)
        val audioEngine = PlatformAudioEngine(applicationContext)

        setContent {
            YtmKmpApp(
                authStorage = authStorage,
                driverFactory = driverFactory,
                audioEngine = audioEngine,
                onControllerReady = { controllerRef = it },
            )
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            controllerRef?.ensureAudioOnlyOnBackground()
        }
    }
}
