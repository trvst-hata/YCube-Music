package com.ytmkmp

import com.ytmkmp.auth.buildSapisidHash
import com.ytmkmp.auth.parseCookieInput
import com.ytmkmp.auth.sha1Hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SapisidHashTest {
    @Test
    fun sha1MatchesKnownVector() {
        assertEquals(
            "a94a8fe5ccb19ba61c4c0873d391e987982fbbd3",
            sha1Hex("test"),
        )
    }

    @Test
    fun sapisidHashMatchesGoogleFormat() {
        val header = buildSapisidHash(
            sapisid = "SAPISID_VAL",
            origin = "https://music.youtube.com",
            timestampSeconds = 1700000000L,
        )
        assertTrue(header.startsWith("SAPISIDHASH 1700000000_"))
        assertEquals(40, header.substringAfter("_").length)
    }

    @Test
    fun parseCookieInputSupportsRawHeadersAndJson() {
        val raw = """
            accept: */*
            cookie: SAPISID=abc; SID=def; __Secure-3PAPISID=ghi
            x-goog-authuser: 1
        """.trimIndent()
        val parsed = parseCookieInput(raw)
        assertNotNull(parsed)
        assertEquals("1", parsed.authUser)
        assertEquals("ghi", parsed.sapisid)
        assertTrue(parsed.hasRequiredCookies)
    }
}
