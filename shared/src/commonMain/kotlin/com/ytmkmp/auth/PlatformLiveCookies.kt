package com.ytmkmp.auth

expect fun readLivePlatformYouTubeCookies(): Map<String, String>

/**
 * Overlays freshly read browser cookies (such as rotating `__Secure-1PSIDTS` / `SAPISID` tokens)
 * onto the persisted [AuthSession] so InnerTube and WebView share an up-to-date session.
 */
fun mergeSessionWithLiveCookies(
    session: AuthSession,
    liveCookies: Map<String, String>,
): AuthSession {
    if (liveCookies.isEmpty()) return session
    val merged = linkedMapOf<String, String>().apply {
        putAll(session.cookies)
        for ((k, v) in liveCookies) {
            val key = k.trim()
            val value = v.trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                put(key, value)
            }
        }
    }
    return session.copy(cookies = merged)
}
