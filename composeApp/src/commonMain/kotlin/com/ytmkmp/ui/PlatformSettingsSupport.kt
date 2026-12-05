package com.ytmkmp.ui

expect fun isDesktopSettingsEnvironment(): Boolean

expect fun openOrCopyDesktopRemoteUrl(url: String): Boolean
