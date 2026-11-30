package com.ytmkmp.auth

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

actual fun currentUnixSeconds(): Long = System.currentTimeMillis() / 1000L
actual fun currentUnixMillis(): Long = System.currentTimeMillis()

actual class AuthStorage {
    private val json = Json { ignoreUnknownKeys = true }
    private val appDir = File(System.getProperty("user.home"), ".ytm-kmp").apply { mkdirs() }
    private val keyFile = File(appDir, "key.bin")
    private val sessionFile = File(appDir, "session.enc")

    actual fun loadSession(): AuthSession? {
        if (!sessionFile.isFile || !keyFile.isFile) return null
        return runCatching {
            val raw = sessionFile.readBytes()
            if (raw.size <= IV_SIZE) return null
            val iv = raw.copyOfRange(0, IV_SIZE)
            val cipherText = raw.copyOfRange(IV_SIZE, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            val plain = cipher.doFinal(cipherText).decodeToString()
            json.decodeFromString<AuthSession>(plain)
        }.getOrNull()
    }

    actual fun saveSession(session: AuthSession) {
        val plain = json.encodeToString(session).encodeToByteArray()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = ByteArray(IV_SIZE).also { SecureRandom().nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        val encrypted = cipher.doFinal(plain)
        sessionFile.writeBytes(iv + encrypted)
        restrictPermissions(sessionFile)
    }

    actual fun clearSession() {
        if (sessionFile.exists()) {
            sessionFile.delete()
        }
    }

    private fun getOrCreateKey(): SecretKey {
        if (keyFile.isFile) {
            val bytes = keyFile.readBytes()
            if (bytes.size == 32) {
                return SecretKeySpec(bytes, "AES")
            }
        }
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        val key = keyGen.generateKey()
        keyFile.writeBytes(key.encoded)
        restrictPermissions(keyFile)
        return key
    }

    private fun restrictPermissions(file: File) {
        runCatching {
            val perms = setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
            )
            Files.setPosixFilePermissions(file.toPath(), perms)
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
