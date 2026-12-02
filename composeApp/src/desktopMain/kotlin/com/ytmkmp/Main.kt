package com.ytmkmp

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.ytmkmp.auth.AuthStorage
import com.ytmkmp.data.DatabaseDriverFactory
import com.ytmkmp.player.DesktopTrayController
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController
import javax.imageio.ImageIO

fun main() {
    // Fix JavaFX WebView & Media rendering on Linux (Wayland/Mesa)
    System.setProperty("prism.order", "sw")
    System.setProperty("prism.text", "t2k")
    System.setProperty("prism.lcdtext", "false")

    application {
        val authStorage = remember { AuthStorage() }
        val driverFactory = remember { DatabaseDriverFactory() }
        val audioEngine = remember { PlatformAudioEngine() }
        var controllerRef by remember { mutableStateOf<PlaybackController?>(null) }
        var windowVisible by remember { mutableStateOf(true) }

        val trayController = remember {
            DesktopTrayController(
                onPlayPause = { controllerRef?.togglePlayPause() },
                onNext = { controllerRef?.next() },
                onPrevious = { controllerRef?.previous() },
                onShowWindow = { windowVisible = true },
                onExit = {
                    controllerRef?.flushSnapshotSync(reason = "TRAY_EXIT")
                    audioEngine.release()
                    exitApplication()
                },
            )
        }

        DisposableEffect(Unit) {
            trayController.install()
            val shutdownHook = Thread {
                runCatching { controllerRef?.flushSnapshotSync(reason = "JVM_SHUTDOWN") }
            }
            runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }
            onDispose {
                runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
                controllerRef?.flushSnapshotSync(reason = "WINDOW_DISPOSE")
                trayController.uninstall()
            }
        }

        val windowIcon = remember {
            runCatching {
                Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")?.use { stream ->
                    BitmapPainter(ImageIO.read(stream).toComposeImageBitmap())
                }
            }.getOrNull()
        }

        Window(
            visible = windowVisible,
            onCloseRequest = {
                controllerRef?.flushSnapshotSync()
                if (trayController.isInstalled) {
                    windowVisible = false
                } else {
                    audioEngine.release()
                    trayController.uninstall()
                    exitApplication()
                }
            },
            title = "YCube Music",
            icon = windowIcon,
            state = rememberWindowState(width = 1240.dp, height = 800.dp),
            onPreviewKeyEvent = { event ->
                if (event.type == KeyEventType.KeyDown) {
                    val ctrl = controllerRef
                    when {
                        event.key == Key.MediaPlayPause || event.key == Key.MediaPlay -> {
                            ctrl?.togglePlayPause(); true
                        }
                        event.key == Key.MediaNext -> {
                            ctrl?.next(); true
                        }
                        event.key == Key.MediaPrevious -> {
                            ctrl?.previous(); true
                        }
                        event.isCtrlPressed && event.key == Key.DirectionRight -> {
                            ctrl?.next(); true
                        }
                        event.isCtrlPressed && event.key == Key.DirectionLeft -> {
                            ctrl?.previous(); true
                        }
                        event.isCtrlPressed && event.key == Key.P -> {
                            ctrl?.togglePlayPause(); true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            },
        ) {
            YtmKmpApp(
                authStorage = authStorage,
                driverFactory = driverFactory,
                audioEngine = audioEngine,
                onControllerReady = { controllerRef = it },
                onPlayerStateChanged = { st ->
                    trayController.updateState(
                        trackTitle = st.currentTrack?.title,
                        artist = st.currentTrack?.artistName,
                        isPlaying = st.isPlaying,
                    )
                },
            )
        }
    }
}
