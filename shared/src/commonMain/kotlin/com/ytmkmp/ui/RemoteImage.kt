package com.ytmkmp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.createPlatformHttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

expect fun decodeImageBitmap(bytes: ByteArray): ImageBitmap?
expect fun readDiskImageCache(key: String): ByteArray?
expect fun writeDiskImageCache(key: String, bytes: ByteArray)
expect fun clearDiskImageCache()

private val GOOGLE_USERCONTENT_SIZE_REGEX = Regex("""=[whs]\d+[^/?#]*$""")

/**
 * Downscales or upscales known YouTube / Google image CDN URLs to match the rendered slot size,
 * cutting decode memory and bandwidth dramatically inside scrolling lists (120px vs 544px).
 */
fun normalizeThumbnailUrl(url: String?, targetPx: Int = 120): String? {
    val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val httpsUrl = if (raw.startsWith("//")) "https:$raw" else raw
    val safePx = targetPx.coerceIn(64, 1080)

    if (httpsUrl.contains("googleusercontent.com") || httpsUrl.contains("ggpht.com")) {
        return if (GOOGLE_USERCONTENT_SIZE_REGEX.containsMatchIn(httpsUrl)) {
            GOOGLE_USERCONTENT_SIZE_REGEX.replace(httpsUrl, "=w${safePx}-h${safePx}-l90-rj")
        } else if (!httpsUrl.contains("?") && !httpsUrl.substringAfterLast('/').contains('=')) {
            "$httpsUrl=w${safePx}-h${safePx}-l90-rj"
        } else {
            httpsUrl
        }
    }

    if (httpsUrl.contains("i.ytimg.com") || httpsUrl.contains("img.youtube.com")) {
        return if (safePx <= 240) {
            httpsUrl
                .replace("/maxresdefault.jpg", "/mqdefault.jpg")
                .replace("/sddefault.jpg", "/mqdefault.jpg")
                .replace("/hqdefault.jpg", "/mqdefault.jpg")
        } else {
            httpsUrl
                .replace("/mqdefault.jpg", "/hqdefault.jpg")
                .replace("/default.jpg", "/hqdefault.jpg")
        }
    }

    return httpsUrl
}

object ImageMemoryCache {
    private val client by lazy { createPlatformHttpClient() }
    private val cache = LinkedHashMap<String, ImageBitmap>(128, 0.75f, true)
    private val inFlight = mutableMapOf<String, CompletableDeferred<ImageBitmap?>>()
    private val fetchSemaphore = Semaphore(4)
    private const val MAX_RAM_ENTRIES = 200

    fun getCachedImmediate(url: String): ImageBitmap? = synchronized(cache) { cache[url] }

    suspend fun load(url: String): ImageBitmap? {
        getCachedImmediate(url)?.let { return it }

        val existingDeferred: CompletableDeferred<ImageBitmap?>?
        val ownDeferred: CompletableDeferred<ImageBitmap?>?
        synchronized(inFlight) {
            val pending = inFlight[url]
            if (pending != null) {
                existingDeferred = pending
                ownDeferred = null
            } else {
                existingDeferred = null
                ownDeferred = CompletableDeferred<ImageBitmap?>().also { inFlight[url] = it }
            }
        }
        if (existingDeferred != null) {
            return existingDeferred.await()
        }

        val deferred = ownDeferred!!
        return try {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val diskBytes = readDiskImageCache(url)
                    val bytes = diskBytes ?: fetchSemaphore.withPermit {
                        val response = client.get(url)
                        if (response.status.value in 200..299) {
                            response.readRawBytes().also { downloaded ->
                                if (downloaded.isNotEmpty()) {
                                    writeDiskImageCache(url, downloaded)
                                }
                            }
                        } else {
                            ByteArray(0)
                        }
                    }
                    if (bytes.isEmpty()) return@runCatching null
                    val bmp = decodeImageBitmap(bytes) ?: return@runCatching null
                    synchronized(cache) {
                        if (cache.size >= MAX_RAM_ENTRIES) {
                            val firstKey = cache.keys.firstOrNull()
                            if (firstKey != null) cache.remove(firstKey)
                        }
                        cache[url] = bmp
                    }
                    bmp
                }.getOrNull()
            }
            deferred.complete(loaded)
            loaded
        } finally {
            synchronized(inFlight) {
                inFlight.remove(url)
            }
        }
    }

    fun count(): Int = synchronized(cache) { cache.size }

    fun clearRamOnly() {
        synchronized(cache) { cache.clear() }
    }

    fun clear() {
        clearRamOnly()
        clearDiskImageCache()
    }
}

/**
 * Extracts a rich, darkened dominant color from an ImageBitmap for the Now Playing backdrop.
 */
fun extractDominantColor(bitmap: ImageBitmap, fallback: Color = Color(0xFF064E3B)): Color {
    return runCatching {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return fallback
        val map = bitmap.toPixelMap()
        val stepX = max(1, w / 16)
        val stepY = max(1, h / 16)

        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var totalWeight = 0.0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = map[x, y]
                val maxC = max(c.red, max(c.green, c.blue))
                val minC = min(c.red, min(c.green, c.blue))
                val sat = if (maxC > 0f) (maxC - minC) / maxC else 0f
                // Prefer colorful mid-tone pixels over pure black/white margins
                val luma = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue
                val weight = if (luma in 0.08f..0.92f) 0.4 + sat * 2.5 else 0.05
                rSum += c.red * weight
                gSum += c.green * weight
                bSum += c.blue * weight
                totalWeight += weight
                x += stepX
            }
            y += stepY
        }

        if (totalWeight <= 0.0) return fallback
        val r = (rSum / totalWeight).toFloat().coerceIn(0f, 1f)
        val g = (gSum / totalWeight).toFloat().coerceIn(0f, 1f)
        val b = (bSum / totalWeight).toFloat().coerceIn(0f, 1f)
        Color(red = r * 0.65f, green = g * 0.65f, blue = b * 0.65f, alpha = 1f)
    }.getOrDefault(fallback)
}

@Composable
fun RemoteThumbnail(
    url: String?,
    contentDescription: String?,
    size: Dp = 44.dp,
    shape: Shape = MaterialTheme.shapes.small,
    fallbackUrl: String? = null,
    onBitmapLoaded: ((ImageBitmap?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val targetPx = if (size >= 140.dp) 544 else 120
    val normalizedUrl = remember(url, targetPx) { normalizeThumbnailUrl(url, targetPx) }
    val cleanFallback = remember(fallbackUrl) { fallbackUrl?.trim()?.takeIf { it.isNotEmpty() } }
    var bitmap by remember(normalizedUrl, cleanFallback) {
        mutableStateOf<ImageBitmap?>(
            normalizedUrl?.let(ImageMemoryCache::getCachedImmediate)
                ?: cleanFallback?.let(ImageMemoryCache::getCachedImmediate),
        )
    }

    LaunchedEffect(normalizedUrl, cleanFallback) {
        var loaded = if (normalizedUrl != null) ImageMemoryCache.load(normalizedUrl) else null
        if (loaded == null && cleanFallback != null && cleanFallback != normalizedUrl) {
            loaded = ImageMemoryCache.load(cleanFallback)
        }
        bitmap = loaded
        onBitmapLoaded?.invoke(loaded)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape),
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        } else {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size * 0.5f),
            )
        }
    }
}
