package com.ytmkmp.auth

import kotlinx.serialization.Serializable

@Serializable
data class AuthSession(
    val cookies: Map<String, String>,
    val authUser: String = "0",
    val visitorData: String = "",
    val updatedAtMillis: Long = 0L,
) {
    val sapisid: String?
        get() = cookies["__Secure-3PAPISID"]
            ?: cookies["SAPISID"]
            ?: cookies["__Secure-1PAPISID"]

    val hasRequiredCookies: Boolean
        get() = sapisid != null && (cookies.containsKey("SID") || cookies.containsKey("__Secure-3PSID"))

    fun toCookieHeader(): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun buildAuthorizationHeader(
        timestampSeconds: Long = currentUnixSeconds(),
        origin: String = YTM_ORIGIN,
    ): String? {
        val sap = sapisid ?: return null
        return buildSapisidHash(sap, origin, timestampSeconds)
    }

    companion object {
        const val YTM_ORIGIN = "https://music.youtube.com"
        const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https://music.youtube.com"

        val IMPORTANT_COOKIE_KEYS = listOf(
            "SAPISID",
            "SID",
            "HSID",
            "SSID",
            "APISID",
            "__Secure-3PAPISID",
            "__Secure-1PAPISID",
            "__Secure-1PSID",
            "__Secure-3PSID",
            "LOGIN_INFO",
        )
    }
}

expect fun currentUnixSeconds(): Long
expect fun currentUnixMillis(): Long

fun buildSapisidHash(
    sapisid: String,
    origin: String = AuthSession.YTM_ORIGIN,
    timestampSeconds: Long = currentUnixSeconds(),
): String {
    val digest = sha1Hex("$timestampSeconds $sapisid $origin")
    return "SAPISIDHASH ${timestampSeconds}_$digest"
}

/**
 * Parses either:
 *  - raw Cookie header string (`SAPISID=...; SID=...`)
 *  - DevTools raw request headers block containing a `cookie: ...` line
 *  - JSON object containing `"cookie": "..."`
 */
fun parseCookieInput(rawInput: String): AuthSession? {
    val trimmed = rawInput.trim().trimStart('\uFEFF')
    if (trimmed.isEmpty()) return null

    var cookieLine = trimmed
    var authUser = "0"

    if (trimmed.startsWith("{")) {
        // Lightweight JSON extraction for {"cookie": "..."}
        val cookieMatch = Regex(""""cookie"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(trimmed)
        if (cookieMatch != null) {
            cookieLine = cookieMatch.groupValues[1].replace("\\\"", "\"")
        }
        val authUserMatch = Regex(""""x-goog-authuser"\s*:\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(trimmed)
        if (authUserMatch != null) {
            authUser = authUserMatch.groupValues[1]
        }
    } else if (trimmed.contains("\n")) {
        for (line in trimmed.lines()) {
            val lower = line.lowercase()
            if (lower.startsWith("cookie:")) {
                cookieLine = line.substringAfter(":").trim()
            } else if (lower.startsWith("x-goog-authuser:")) {
                authUser = line.substringAfter(":").trim()
            }
        }
    } else if (cookieLine.lowercase().startsWith("cookie:")) {
        cookieLine = cookieLine.substringAfter(":").trim()
    }

    val map = parseCookiePairs(cookieLine)
    if (map.isEmpty()) return null

    val session = AuthSession(
        cookies = map,
        authUser = authUser.ifBlank { "0" },
        updatedAtMillis = currentUnixMillis(),
    )
    return if (session.sapisid != null) session else null
}

fun parseCookiePairs(rawCookieHeader: String): Map<String, String> {
    val result = linkedMapOf<String, String>()
    rawCookieHeader.split(";").forEach { part ->
        val idx = part.indexOf('=')
        if (idx > 0) {
            val key = part.substring(0, idx).trim()
            val value = part.substring(idx + 1).trim().removeSurrounding("\"")
            if (key.isNotEmpty() && value.isNotEmpty()) {
                result[key] = value
            }
        }
    }
    return result
}

/**
 * Pure Kotlin RFC 3174 SHA-1 implementation so SAPISIDHASH works uniformly
 * across all KMP targets and commonTest without platform-specific APIs.
 */
fun sha1Hex(input: String): String {
    val bytes = input.encodeToByteArray()
    val bitLen = bytes.size.toLong() * 8L

    val totalLen = ((bytes.size + 8) / 64 + 1) * 64
    val padded = ByteArray(totalLen)
    bytes.copyInto(padded)
    padded[bytes.size] = 0x80.toByte()
    for (i in 0 until 8) {
        padded[totalLen - 1 - i] = ((bitLen ushr (i * 8)) and 0xFFL).toByte()
    }

    var h0 = 0x67452301
    var h1 = 0xEFCDAB89.toInt()
    var h2 = 0x98BADCFE.toInt()
    var h3 = 0x10325476
    var h4 = 0xC3D2E1F0.toInt()

    val w = IntArray(80)
    for (offset in 0 until totalLen step 64) {
        for (i in 0 until 16) {
            val base = offset + i * 4
            w[i] = ((padded[base].toInt() and 0xFF) shl 24) or
                ((padded[base + 1].toInt() and 0xFF) shl 16) or
                ((padded[base + 2].toInt() and 0xFF) shl 8) or
                (padded[base + 3].toInt() and 0xFF)
        }
        for (i in 16 until 80) {
            val v = w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]
            w[i] = (v shl 1) or (v ushr 31)
        }

        var a = h0
        var b = h1
        var c = h2
        var d = h3
        var e = h4

        for (i in 0 until 80) {
            val f: Int
            val k: Int
            when (i) {
                in 0..19 -> {
                    f = (b and c) or (b.inv() and d)
                    k = 0x5A827999
                }
                in 20..39 -> {
                    f = b xor c xor d
                    k = 0x6ED9EBA1
                }
                in 40..59 -> {
                    f = (b and c) or (b and d) or (c and d)
                    k = 0x8F1BBCDC.toInt()
                }
                else -> {
                    f = b xor c xor d
                    k = 0xCA62C1D6.toInt()
                }
            }
            val temp = ((a shl 5) or (a ushr 27)) + f + e + k + w[i]
            e = d
            d = c
            c = (b shl 30) or (b ushr 2)
            b = a
            a = temp
        }

        h0 += a
        h1 += b
        h2 += c
        h3 += d
        h4 += e
    }

    val out = StringBuilder(40)
    for (h in intArrayOf(h0, h1, h2, h3, h4)) {
        for (shift in 28 downTo 0 step 4) {
            out.append("0123456789abcdef"[(h ushr shift) and 0xF])
        }
    }
    return out.toString()
}
