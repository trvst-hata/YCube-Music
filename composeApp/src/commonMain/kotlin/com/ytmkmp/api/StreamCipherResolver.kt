package com.ytmkmp.api

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders

/**
 * Pure-Kotlin helper for parsing YouTube `signatureCipher` payloads,
 * extracting player JS signature/n-transform steps and `visitorData`/`sts`,
 * and manipulating URL query parameters cleanly across KMP targets.
 */
object StreamCipherResolver {
    private var cachedPlayerJsUrl: String? = null
    private var cachedPlayerJsBody: String? = null
    private var cachedVisitorData: String? = null
    private var cachedSignatureTimestamp: Int? = null

    fun parseQueryParams(query: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        query.split("&").forEach { part ->
            if (part.isEmpty()) return@forEach
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = decodeUrlComponent(part.substring(0, idx))
                val v = decodeUrlComponent(part.substring(idx + 1))
                out[k] = v
            }
        }
        return out
    }

    fun decodeUrlComponent(input: String): String {
        val out = ByteArray(input.length)
        var outLen = 0
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                c == '+' -> {
                    out[outLen++] = ' '.code.toByte()
                    i++
                }
                c == '%' && i + 2 < input.length -> {
                    val hex = input.substring(i + 1, i + 3).toIntOrNull(16)
                    if (hex != null) {
                        out[outLen++] = hex.toByte()
                        i += 3
                    } else {
                        out[outLen++] = c.code.toByte()
                        i++
                    }
                }
                else -> {
                    val bytes = c.toString().encodeToByteArray()
                    for (b in bytes) {
                        if (outLen < out.size) {
                            out[outLen++] = b
                        }
                    }
                    i++
                }
            }
        }
        return out.copyOf(outLen).decodeToString()
    }

    fun encodeUrlComponent(input: String): String {
        val bytes = input.encodeToByteArray()
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val isUnreserved = (code in 'a'.code..'z'.code) ||
                (code in 'A'.code..'Z'.code) ||
                (code in '0'.code..'9'.code) ||
                code == '-'.code || code == '_'.code || code == '.'.code || code == '~'.code
            if (isUnreserved) {
                sb.append(code.toChar())
            } else {
                sb.append('%')
                sb.append("0123456789ABCDEF"[code ushr 4])
                sb.append("0123456789ABCDEF"[code and 0x0F])
            }
        }
        return sb.toString()
    }

    fun appendOrReplaceQueryParam(url: String, key: String, value: String): String {
        val qIdx = url.indexOf('?')
        val encKey = encodeUrlComponent(key)
        val encVal = encodeUrlComponent(value)
        if (qIdx < 0) return "$url?$encKey=$encVal"

        val base = url.substring(0, qIdx)
        val query = url.substring(qIdx + 1)
        val parts = query.split("&").filter { it.isNotEmpty() }.toMutableList()
        var replaced = false
        for (i in parts.indices) {
            val pKey = decodeUrlComponent(parts[i].substringBefore('='))
            if (pKey == key) {
                parts[i] = "$encKey=$encVal"
                replaced = true
                break
            }
        }
        if (!replaced) {
            parts += "$encKey=$encVal"
        }
        return "$base?${parts.joinToString("&")}"
    }

    /**
     * Deciphers `signatureCipher` (`url=...&sp=sig&s=...`) using extracted player JS rules.
     */
    suspend fun resolveStreamUrl(
        httpClient: HttpClient,
        directUrl: String?,
        signatureCipher: String?,
    ): String? {
        if (!directUrl.isNullOrBlank()) {
            return directUrl
        }
        if (signatureCipher.isNullOrBlank()) return null

        val params = parseQueryParams(signatureCipher)
        val baseUrl = params["url"] ?: return null
        val encryptedSig = params["s"] ?: return baseUrl
        val sigParam = params["sp"] ?: "sig"

        val jsBody = fetchPlayerJsIfNeeded(httpClient)
        val decipheredSig = if (jsBody != null) {
            decipherSignatureWithJs(encryptedSig, jsBody) ?: encryptedSig
        } else {
            encryptedSig
        }

        return appendOrReplaceQueryParam(baseUrl, sigParam, decipheredSig)
    }

    /**
     * Applies YouTube's standard 3-op cipher (`reverse`, `splice`, `swap`) extracted from `base.js`.
     */
    internal fun decipherSignatureWithJs(signature: String, playerJs: String): String? {
        val sigFuncMatch = Regex("""\b[a-zA-Z0-9_$]+\s*=\s*function\(\s*a\s*\)\s*\{\s*a\s*=\s*a\.split\(\s*""\s*\);([^}]+);return\s+a\.join\(\s*""\s*\)\s*\}""")
            .find(playerJs) ?: return null
        val body = sigFuncMatch.groupValues[1]

        val helperName = Regex("""([a-zA-Z0-9_$]+)\.[a-zA-Z0-9_$]+\(a(?:,\d+)?\)""")
            .find(body)?.groupValues?.get(1) ?: return null

        val escapedHelper = Regex.escape(helperName)
        val helperBlock = Regex("""var\s+$escapedHelper\s*=\s*\{([\s\S]*?)\};""")
            .find(playerJs)?.groupValues?.get(1) ?: return null

        val methodTypes = mutableMapOf<String, String>()
        Regex("""([a-zA-Z0-9_$]+)\s*:\s*function\([^)]*\)\s*\{([^}]+)\}""")
            .findAll(helperBlock)
            .forEach { m ->
                val methodName = m.groupValues[1]
                val methodBody = m.groupValues[2]
                methodTypes[methodName] = when {
                    methodBody.contains("reverse") -> "reverse"
                    methodBody.contains("splice") -> "splice"
                    else -> "swap"
                }
            }

        val chars = signature.toMutableList()
        for (stmt in body.split(";")) {
            val call = Regex("""$escapedHelper\.([a-zA-Z0-9_$]+)\(a(?:,(\d+))?\)""").find(stmt.trim()) ?: continue
            val op = methodTypes[call.groupValues[1]] ?: continue
            val arg = call.groupValues[2].toIntOrNull() ?: 0
            when (op) {
                "reverse" -> chars.reverse()
                "splice" -> {
                    val count = arg.coerceIn(0, chars.size)
                    repeat(count) { if (chars.isNotEmpty()) chars.removeAt(0) }
                }
                "swap" -> if (chars.isNotEmpty()) {
                    val idx = arg % chars.size
                    val tmp = chars[0]
                    chars[0] = chars[idx]
                    chars[idx] = tmp
                }
            }
        }
        return chars.joinToString("")
    }

    /**
     * Fetches and caches YouTube `VISITOR_DATA` and `STS` from `www.youtube.com` so mobile InnerTube
     * player requests (`ANDROID`, `IOS`, `ANDROID_VR`) pass precondition checks reliably.
     */
    suspend fun getOrFetchVisitorData(httpClient: HttpClient): String? {
        cachedVisitorData?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val html = httpClient.get("https://www.youtube.com/") {
                header(HttpHeaders.UserAgent, InnerTubeClient.DEFAULT_USER_AGENT)
            }.bodyAsText()
            Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)?.also {
                cachedVisitorData = it
            }
            Regex(""""STS"\s*:\s*(\d+)""").find(html)?.groupValues?.get(1)?.toIntOrNull()?.let {
                cachedSignatureTimestamp = it
            }
            cachedVisitorData
        }.getOrNull()
    }

    internal fun updateVisitorDataIfPresent(visitorData: String?) {
        if (!visitorData.isNullOrBlank() && cachedVisitorData.isNullOrBlank()) {
            cachedVisitorData = visitorData
        }
    }

    /**
     * Forces a fresh `VISITOR_DATA` & `STS` fetch after encountering HTTP 403 / BOT_CHECK.
     */
    suspend fun refreshVisitorData(httpClient: HttpClient): String? {
        cachedVisitorData = null
        cachedSignatureTimestamp = null
        return getOrFetchVisitorData(httpClient)
    }

    fun extractExpiresAtMs(streamUrl: String?, fallbackNowMs: Long): Long {
        if (streamUrl.isNullOrBlank()) return fallbackNowMs + 3_600_000L
        val query = streamUrl.substringAfter('?', "")
        val expSec = parseQueryParams(query)["expire"]?.toLongOrNull()
        return if (expSec != null && expSec > 0L) expSec * 1000L else (fallbackNowMs + 3_600_000L)
    }

    fun isStreamUrlExpired(
        expiresAtMs: Long,
        nowMs: Long,
        safetyMarginMs: Long = 60_000L,
    ): Boolean = expiresAtMs > 0L && nowMs >= (expiresAtMs - safetyMarginMs)

    internal fun getCachedSignatureTimestamp(): Int? = cachedSignatureTimestamp

    private suspend fun fetchPlayerJsIfNeeded(httpClient: HttpClient): String? {
        cachedPlayerJsBody?.let { return it }
        return runCatching {
            val html = httpClient.get("https://music.youtube.com/").bodyAsText()
            val relJs = Regex("""(/s/player/[a-zA-Z0-9_-]+/[^"'\s]+base\.js)""")
                .find(html)?.groupValues?.get(1) ?: return@runCatching null
            val fullUrl = "https://music.youtube.com$relJs"
            if (cachedPlayerJsUrl == fullUrl && cachedPlayerJsBody != null) {
                return@runCatching cachedPlayerJsBody
            }
            val js = httpClient.get(fullUrl).bodyAsText()
            cachedPlayerJsUrl = fullUrl
            cachedPlayerJsBody = js
            js
        }.getOrNull()
    }
}
