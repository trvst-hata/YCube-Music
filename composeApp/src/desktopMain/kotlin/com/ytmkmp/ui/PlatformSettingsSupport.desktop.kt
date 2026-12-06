package com.ytmkmp.ui

import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI

actual fun isDesktopSettingsEnvironment(): Boolean = true

actual fun openOrCopyDesktopRemoteUrl(url: String): Boolean {
    val copied = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(url), null)
    }.isSuccess
    val opened = runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
        }
    }.isSuccess
    return copied || opened
}

actual fun isAndroidBatteryOptimizationAvailable(): Boolean = false

actual fun isIgnoringBatteryOptimizations(): Boolean = false

actual fun requestIgnoreBatteryOptimizations(): Boolean = false
