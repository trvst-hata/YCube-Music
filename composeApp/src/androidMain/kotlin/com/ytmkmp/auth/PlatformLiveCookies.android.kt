package com.ytmkmp.auth

import android.webkit.CookieManager

actual fun readLivePlatformYouTubeCookies(): Map<String, String> = runCatching {
    val cm = CookieManager.getInstance()
    val www = cm.getCookie("https://www.youtube.com").orEmpty()
    val music = cm.getCookie("https://music.youtube.com").orEmpty()
    val mobile = cm.getCookie("https://m.youtube.com").orEmpty()
    linkedMapOf<String, String>().apply {
        putAll(parseCookiePairs(www))
        putAll(parseCookiePairs(music))
        putAll(parseCookiePairs(mobile))
    }
}.getOrDefault(emptyMap())
