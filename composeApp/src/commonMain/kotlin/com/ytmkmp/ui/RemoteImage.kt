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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

expect fun decodeImageBitmap(bytes: ByteArray): ImageBitmap?

object ImageMemoryCache {
    private val client by lazy { createPlatformHttpClient() }
    private val cache = LinkedHashMap<String, ImageBitmap>(64, 0.75f, true)

    suspend fun load(url: String): ImageBitmap? {
        synchronized(cache) {
            cache[url]?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val bytes = client.get(url).readRawBytes()
                val bmp = decodeImageBitmap(bytes) ?: return@runCatching null
                synchronized(cache) {
                    if (cache.size > 150) {
                        val firstKey = cache.keys.firstOrNull()
                        if (firstKey != null) cache.remove(firstKey)
                    }
                    cache[url] = bmp
                }
                bmp
            }.getOrNull()
        }
    }

    fun count(): Int = synchronized(cache) { cache.size }

    fun clear() {
        synchronized(cache) { cache.clear() }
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
    onBitmapLoaded: ((ImageBitmap?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(url) {
        val loaded = if (!url.isNullOrBlank()) ImageMemoryCache.load(url) else null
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
