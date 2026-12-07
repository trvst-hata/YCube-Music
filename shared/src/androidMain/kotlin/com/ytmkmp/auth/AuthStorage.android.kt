package com.ytmkmp.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

actual fun currentUnixSeconds(): Long = System.currentTimeMillis() / 1000L
actual fun currentUnixMillis(): Long = System.currentTimeMillis()

actual class AuthStorage(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val authFile: File get() = File(context.filesDir, "ytm_auth.enc")

    actual fun loadSession(): AuthSession? {
        if (!authFile.isFile) return null
        return runCatching {
            val raw = authFile.readBytes()
            if (raw.size <= IV_SIZE) return null
            val iv = raw.copyOfRange(0, IV_SIZE)
            val cipherText = raw.copyOfRange(IV_SIZE, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(TAG_BITS, iv))
            val plain = cipher.doFinal(cipherText).decodeToString()
            json.decodeFromString<AuthSession>(plain)
        }.getOrNull()
    }

    actual fun saveSession(session: AuthSession) {
        val plain = json.encodeToString(session).encodeToByteArray()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain)
        authFile.writeBytes(iv + encrypted)
    }

    actual fun clearSession() {
        if (authFile.exists()) {
            authFile.delete()
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "ytm_kmp_cookie_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
