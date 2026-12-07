package com.ytmkmp.ui

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.security.MessageDigest

internal object AndroidImageCacheDir {
    @Volatile
    var dir: File? = null

    fun resolve(): File = (dir ?: File(System.getProperty("java.io.tmpdir"), "ycube_thumbs")).apply {
        if (!exists()) mkdirs()
    }
}

private fun cacheFileForKey(key: String): File {
    val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    val hex = digest.joinToString("") { "%02x".format(it) }
    return File(AndroidImageCacheDir.resolve(), "$hex.img")
}

actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

actual fun readDiskImageCache(key: String): ByteArray? = runCatching {
    val file = cacheFileForKey(key)
    if (file.isFile && file.length() > 0L) file.readBytes() else null
}.getOrNull()

actual fun writeDiskImageCache(key: String, bytes: ByteArray) {
    runCatching {
        val dir = AndroidImageCacheDir.resolve()
        val files = dir.listFiles()
        if (files != null && files.size > 600) {
            files.sortedBy { it.lastModified() }.take(files.size - 500).forEach { it.delete() }
        }
        cacheFileForKey(key).writeBytes(bytes)
    }
}

actual fun clearDiskImageCache() {
    runCatching {
        AndroidImageCacheDir.resolve().listFiles()?.forEach { it.delete() }
    }
}
