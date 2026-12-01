package com.ytmkmp.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image
import java.io.File
import java.security.MessageDigest

private fun desktopThumbCacheDir(): File =
    File(File(System.getProperty("user.home"), ".ytm-kmp"), "cache/thumbs").apply {
        if (!exists()) mkdirs()
    }

private fun desktopThumbCacheFile(key: String): File {
    val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    val hex = digest.joinToString("") { "%02x".format(it) }
    return File(desktopThumbCacheDir(), "$hex.img")
}

actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
    Image.makeFromEncoded(bytes).toComposeImageBitmap()
}.getOrNull()

actual fun readDiskImageCache(key: String): ByteArray? = runCatching {
    val file = desktopThumbCacheFile(key)
    if (file.isFile && file.length() > 0L) file.readBytes() else null
}.getOrNull()

actual fun writeDiskImageCache(key: String, bytes: ByteArray) {
    runCatching {
        val dir = desktopThumbCacheDir()
        val files = dir.listFiles()
        if (files != null && files.size > 800) {
            files.sortedBy { it.lastModified() }.take(files.size - 650).forEach { it.delete() }
        }
        desktopThumbCacheFile(key).writeBytes(bytes)
    }
}

actual fun clearDiskImageCache() {
    runCatching {
        desktopThumbCacheDir().listFiles()?.forEach { it.delete() }
    }
}
