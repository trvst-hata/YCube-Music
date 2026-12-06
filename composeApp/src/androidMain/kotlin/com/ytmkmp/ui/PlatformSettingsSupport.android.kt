package com.ytmkmp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

private var settingsAppContext: Context? = null

fun initPlatformSettingsContext(context: Context) {
    settingsAppContext = context.applicationContext
}

actual fun isDesktopSettingsEnvironment(): Boolean = false

actual fun openOrCopyDesktopRemoteUrl(url: String): Boolean = false

actual fun isAndroidBatteryOptimizationAvailable(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

actual fun isIgnoringBatteryOptimizations(): Boolean {
    val ctx = settingsAppContext ?: return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return runCatching { pm.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(false)
}

@SuppressLint("BatteryLife")
actual fun requestIgnoreBatteryOptimizations(): Boolean {
    val ctx = settingsAppContext ?: return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${ctx.packageName}"),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        ctx.startActivity(direct)
        true
    }.getOrElse {
        runCatching {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(fallback)
            true
        }.getOrDefault(false)
    }
}
