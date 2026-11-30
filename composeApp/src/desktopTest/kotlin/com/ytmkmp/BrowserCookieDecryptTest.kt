package com.ytmkmp

import com.ytmkmp.auth.DefaultBrowserCookieSync
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserCookieDecryptTest {
    private fun encryptSynthetic(plain: ByteArray, prefix: String, password: String): ByteArray {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        val spec = PBEKeySpec(
            password.toCharArray(),
            "saltysalt".toByteArray(Charsets.US_ASCII),
            1,
            128,
        )
        val key = SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        val iv = IvParameterSpec("                ".toByteArray(Charsets.US_ASCII))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key, iv)
        return prefix.toByteArray(Charsets.US_ASCII) + cipher.doFinal(plain)
    }

    @Test
    fun decryptsChromiumV10WithoutDigest() {
        val encrypted = encryptSynthetic("SAPISID_TEST_123".toByteArray(), "v10", "peanuts")
        val out = DefaultBrowserCookieSync.decryptChromiumLinuxValue(
            encryptedBytes = encrypted,
            password = "peanuts",
            stripHostDigest = false,
        )
        assertEquals("SAPISID_TEST_123", out)
    }

    @Test
    fun decryptsChromiumV11WithDb24HostDigest() {
        val digest32 = ByteArray(32) { 0x42 }
        val valueBytes = "COOKIE_VAL_XYZ".toByteArray()
        val encrypted = encryptSynthetic(digest32 + valueBytes, "v11", "keyring-secret")
        val out = DefaultBrowserCookieSync.decryptChromiumLinuxValue(
            encryptedBytes = encrypted,
            password = "keyring-secret",
            stripHostDigest = true,
        )
        assertEquals("COOKIE_VAL_XYZ", out)
    }
}
