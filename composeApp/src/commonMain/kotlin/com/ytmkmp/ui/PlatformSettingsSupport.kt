package com.ytmkmp.ui

expect fun isDesktopSettingsEnvironment(): Boolean

expect fun openOrCopyDesktopRemoteUrl(url: String): Boolean

expect fun isAndroidBatteryOptimizationAvailable(): Boolean

expect fun isIgnoringBatteryOptimizations(): Boolean

expect fun requestIgnoreBatteryOptimizations(): Boolean
