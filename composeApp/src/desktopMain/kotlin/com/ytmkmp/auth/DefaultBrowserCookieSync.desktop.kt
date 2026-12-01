package com.ytmkmp.auth

import java.awt.Desktop
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.sql.DriverManager
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BrowserSyncResult(
    val session: AuthSession?,
    val browserLabel: String?,
    val message: String,
)

object DefaultBrowserCookieSync {

    private val LINUX_IV = IvParameterSpec("                ".toByteArray(Charsets.US_ASCII))
    private val SALT = "saltysalt".toByteArray(Charsets.US_ASCII)

    fun openUrlInDefaultBrowser(url: String): Boolean {
        return runCatching {
            val os = System.getProperty("os.name").lowercase()
            if (os.contains("linux")) {
                ProcessBuilder("xdg-open", url).start()
                true
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(url))
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun extractFromInstalledBrowsers(): BrowserSyncResult {
        val os = System.getProperty("os.name").lowercase()
        val home = System.getProperty("user.home")
        val attempts = mutableListOf<String>()

        if (os.contains("linux")) {
            val chromiumRoots = listOf(
                Triple("Brave Origin", File(home, ".config/BraveSoftware/Brave-Origin"), listOf("brave-origin", "brave", "chrome")),
                Triple("Brave", File(home, ".config/BraveSoftware/Brave-Browser"), listOf("brave", "chrome")),
                Triple("Brave Flatpak", File(home, ".var/app/com.brave.Browser/config/BraveSoftware/Brave-Browser"), listOf("brave", "chrome")),
                Triple("Brave Snap", File(home, "snap/brave/current/.config/BraveSoftware/Brave-Browser"), listOf("brave", "chrome")),
                Triple("Google Chrome", File(home, ".config/google-chrome"), listOf("chrome")),
                Triple("Chrome Flatpak", File(home, ".var/app/com.google.Chrome/config/google-chrome"), listOf("chrome")),
                Triple("Chromium", File(home, ".config/chromium"), listOf("chromium", "chrome")),
                Triple("Chromium Snap", File(home, "snap/chromium/current/.config/chromium"), listOf("chromium", "chrome")),
                Triple("Microsoft Edge", File(home, ".config/microsoft-edge"), listOf("microsoft-edge", "chrome")),
            )

            for ((label, rootDir, secretApps) in chromiumRoots) {
                if (!rootDir.isDirectory) continue
                for (cookieDb in findChromiumCookieFiles(rootDir)) {
                    val cookies = readChromiumCookiesLinux(cookieDb, secretApps)
                    val session = AuthSession(cookies = cookies, updatedAtMillis = currentUnixMillis())
                    if (session.hasRequiredCookies) {
                        return BrowserSyncResult(
                            session = session,
                            browserLabel = "$label (${cookieDb.parentFile.name})",
                            message = "Đã đồng bộ ${cookies.size} cookies từ $label.",
                        )
                    }
                    attempts += "$label (${cookieDb.parentFile.name}): ${cookies.size} cookies"
                }
            }

            val firefoxRoots = listOf(
                "Firefox" to File(home, ".mozilla/firefox"),
                "Firefox Flatpak" to File(home, ".var/app/org.mozilla.firefox/.mozilla/firefox"),
                "Zen Browser" to File(home, ".zen"),
            )
            for ((label, rootDir) in firefoxRoots) {
                if (!rootDir.isDirectory) continue
                for (cookieDb in findFirefoxCookieFiles(rootDir)) {
                    val cookies = readFirefoxCookies(cookieDb)
                    val session = AuthSession(cookies = cookies, updatedAtMillis = currentUnixMillis())
                    if (session.hasRequiredCookies) {
                        return BrowserSyncResult(
                            session = session,
                            browserLabel = "$label (${cookieDb.parentFile.name})",
                            message = "Đã đồng bộ ${cookies.size} cookies từ $label.",
                        )
                    }
                    attempts += "$label (${cookieDb.parentFile.name}): ${cookies.size} cookies"
                }
            }
        } else if (os.contains("win")) {
            val appData = System.getenv("APPDATA")
            if (!appData.isNullOrBlank()) {
                val ffRoot = File(appData, "Mozilla/Firefox/Profiles")
                if (ffRoot.isDirectory) {
                    for (cookieDb in findFirefoxCookieFiles(ffRoot)) {
                        val cookies = readFirefoxCookies(cookieDb)
                        val session = AuthSession(cookies = cookies, updatedAtMillis = currentUnixMillis())
                        if (session.hasRequiredCookies) {
                            return BrowserSyncResult(
                                session = session,
                                browserLabel = "Firefox (${cookieDb.parentFile.name})",
                                message = "Đã đồng bộ ${cookies.size} cookies từ Firefox.",
                            )
                        }
                    }
                }
            }
        }

        val hint = if (attempts.isEmpty()) {
            "Không tìm thấy profile trình duyệt nào đã đăng nhập music.youtube.com."
        } else {
            "Đã quét (${attempts.joinToString("; ")}) nhưng chưa thấy đủ cookie đăng nhập (SAPISID + SID). Hãy mở music.youtube.com và đăng nhập trên trình duyệt mặc định trước."
        }
        return BrowserSyncResult(session = null, browserLabel = null, message = hint)
    }

    private fun findChromiumCookieFiles(rootDir: File): List<File> {
        val candidates = mutableListOf<File>()
        fun addProfile(profDir: File) {
            if (!profDir.isDirectory) return
            File(profDir, "Cookies").takeIf { it.isFile }?.let { candidates += it }
            File(profDir, "Network/Cookies").takeIf { it.isFile }?.let { candidates += it }
        }
        addProfile(File(rootDir, "Default"))
        rootDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("Profile ") }?.forEach(::addProfile)
        return candidates
    }

    private fun findFirefoxCookieFiles(rootDir: File): List<File> =
        rootDir.listFiles()?.filter { it.isDirectory }?.mapNotNull { prof ->
            File(prof, "cookies.sqlite").takeIf { it.isFile }
        }.orEmpty()

    private fun copySqliteToTemp(source: File): File {
        val tempDir = Files.createTempDirectory("ytm-cookie-sync-").toFile()
        tempDir.deleteOnExit()
        val dest = File(tempDir, source.name)
        source.copyTo(dest, overwrite = true)
        listOf("-wal", "-shm").forEach { suffix ->
            val sidecar = File(source.parentFile, source.name + suffix)
            if (sidecar.isFile) {
                sidecar.copyTo(File(tempDir, sidecar.name), overwrite = true)
            }
        }
        return dest
    }

    private fun readFirefoxCookies(cookieFile: File): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val tempDb = runCatching { copySqliteToTemp(cookieFile) }.getOrNull() ?: return result
        runCatching {
            DriverManager.getConnection("jdbc:sqlite:${tempDb.absolutePath}").use { conn ->
                conn.createStatement().use { stmt ->
                    val rs = stmt.executeQuery(
                        """
                        SELECT host, name, value FROM moz_cookies
                        WHERE host LIKE '%youtube.com%' OR host LIKE '%google.com%'
                        ORDER BY CASE WHEN host LIKE '%youtube.com%' THEN 1 ELSE 0 END ASC
                        """.trimIndent(),
                    )
                    while (rs.next()) {
                        val name = rs.getString("name")?.trim().orEmpty()
                        val value = rs.getString("value")?.trim().orEmpty()
                        if (name.isNotEmpty() && value.isNotEmpty()) {
                            result[name] = value
                        }
                    }
                }
            }
        }
        tempDb.parentFile?.deleteRecursively()
        return result
    }

    private fun readChromiumCookiesLinux(
        cookieFile: File,
        secretApps: List<String>,
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val tempDb = runCatching { copySqliteToTemp(cookieFile) }.getOrNull() ?: return result
        var v11Password: String? = null
        var v11LookedUp = false

        runCatching {
            DriverManager.getConnection("jdbc:sqlite:${tempDb.absolutePath}").use { conn ->
                var dbVersion = 0
                runCatching {
                    conn.createStatement().use { st ->
                        val metaRs = st.executeQuery("SELECT value FROM meta WHERE key = 'version'")
                        if (metaRs.next()) {
                            dbVersion = metaRs.getString("value")?.toIntOrNull() ?: 0
                        }
                    }
                }

                conn.createStatement().use { stmt ->
                    val rs = stmt.executeQuery(
                        """
                        SELECT host_key, name, value, encrypted_value FROM cookies
                        WHERE host_key LIKE '%youtube.com%' OR host_key LIKE '%google.com%'
                        ORDER BY CASE WHEN host_key LIKE '%youtube.com%' THEN 1 ELSE 0 END ASC
                        """.trimIndent(),
                    )
                    while (rs.next()) {
                        val name = rs.getString("name")?.trim().orEmpty()
                        if (name.isEmpty()) continue

                        val plainVal = rs.getString("value")?.trim().orEmpty()
                        if (plainVal.isNotEmpty()) {
                            result[name] = plainVal
                            continue
                        }

                        val encrypted = rs.getBytes("encrypted_value") ?: continue
                        if (encrypted.size <= 3) continue
                        val prefix = String(encrypted, 0, 3, Charsets.US_ASCII)
                        val password = when (prefix) {
                            "v10" -> "peanuts"
                            "v11" -> {
                                if (!v11LookedUp) {
                                    v11LookedUp = true
                                    v11Password = lookupLinuxSecretPassword(secretApps)
                                }
                                v11Password
                            }
                            else -> null
                        } ?: continue

                        val decrypted = decryptChromiumLinuxValue(
                            encryptedBytes = encrypted,
                            password = password,
                            stripHostDigest = dbVersion >= 24,
                        )
                        if (!decrypted.isNullOrBlank()) {
                            result[name] = decrypted
                        }
                    }
                }
            }
        }
        tempDb.parentFile?.deleteRecursively()
        return result
    }

    internal fun decryptChromiumLinuxValue(
        encryptedBytes: ByteArray,
        password: String,
        stripHostDigest: Boolean,
    ): String? = runCatching {
        if (encryptedBytes.size <= 3) return null
        val payload = encryptedBytes.copyOfRange(3, encryptedBytes.size)
        val key = derivePbkdf2Key(password)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, key, LINUX_IV)
        val decrypted = cipher.doFinal(payload)
        val valueBytes = if (stripHostDigest && decrypted.size > 32) {
            decrypted.copyOfRange(32, decrypted.size)
        } else {
            decrypted
        }
        valueBytes.toString(Charsets.UTF_8).trim()
    }.getOrNull()

    private fun derivePbkdf2Key(password: String): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        val spec = PBEKeySpec(password.toCharArray(), SALT, 1, 128)
        val encoded = factory.generateSecret(spec).encoded
        return SecretKeySpec(encoded, "AES")
    }

    private fun lookupLinuxSecretPassword(apps: List<String>): String? {
        for (app in apps) {
            val out = runSecretTool("lookup", "application", app)
            if (!out.isNullOrBlank()) return out
        }
        val v2Schemas = listOf(
            "chrome_libsecret_os_crypt_password_v2",
            "brave_libsecret_os_crypt_password_v2",
        )
        for (schema in v2Schemas) {
            val out = runSecretTool("lookup", "xdg:schema", schema)
            if (!out.isNullOrBlank()) return out
        }
        return null
    }

    private fun runSecretTool(vararg args: String): String? = runCatching {
        val proc = ProcessBuilder(listOf("secret-tool") + args.toList())
            .redirectErrorStream(true)
            .start()
        val text = proc.inputStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        if (code == 0 && text.isNotEmpty()) text else null
    }.getOrNull()
}
