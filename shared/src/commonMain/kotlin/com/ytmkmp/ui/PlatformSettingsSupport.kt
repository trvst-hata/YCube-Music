package com.ytmkmp.ui

expect fun isAndroidBatteryOptimizationAvailable(): Boolean

expect fun isIgnoringBatteryOptimizations(): Boolean

expect fun requestIgnoreBatteryOptimizations(): Boolean
