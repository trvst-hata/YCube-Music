package com.ytmkmp

import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.StreamCipherResolver
import com.ytmkmp.player.CachedStreamEntry
import com.ytmkmp.player.extractStreamExpirySeconds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamCipherResolverTest {
    @Test
    fun parseQueryParamsDecodesSignatureCipherFields() {
        val raw = "s=ABCDEF&sp=sig&url=https%3A%2F%2Fexample.com%2Fvideoplayback%3Fid%3D123%26mime%3Daudio%252Fmp4"
        val parsed = StreamCipherResolver.parseQueryParams(raw)
        assertEquals("ABCDEF", parsed["s"])
        assertEquals("sig", parsed["sp"])
        assertEquals("https://example.com/videoplayback?id=123&mime=audio%2Fmp4", parsed["url"])
    }

    @Test
    fun appendOrReplaceQueryParamUpdatesExistingAndAddsNew() {
        val url = "https://example.com/playback?a=1&n=old"
        val updated = StreamCipherResolver.appendOrReplaceQueryParam(url, "n", "newVal")
        assertEquals("https://example.com/playback?a=1&n=newVal", updated)

        val withSig = StreamCipherResolver.appendOrReplaceQueryParam(updated, "sig", "xyz")
        assertEquals("https://example.com/playback?a=1&n=newVal&sig=xyz", withSig)
    }

    @Test
    fun decipherSignatureWithJsAppliesReverseSpliceSwap() {
        val syntheticJs = """
            var Ab={
                r1:function(a){a.reverse()},
                s2:function(a,b){a.splice(0,b)},
                w3:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}
            };
            decFn=function(a){a=a.split("");Ab.w3(a,2);Ab.s2(a,1);Ab.r1(a);return a.join("")};
        """.trimIndent()
        // "abcd" -> swap(0,2)="cbad" -> splice(0,1)="bad" -> reverse="dab"
        assertEquals("dab", StreamCipherResolver.decipherSignatureWithJs("abcd", syntheticJs))
    }

    @Test
    fun streamCacheRespectsExpireQueryParam() {
        val url = "https://rr1---sn.googlevideo.com/videoplayback?expire=1700010000&itag=140"
        val exp = extractStreamExpirySeconds(url, fallbackNowSeconds = 1700000000L)
        assertEquals(1700010000L, exp)

        val entry = CachedStreamEntry(
            info = PlaybackInfo("vid", "Title", "Artist", url),
            expiresAtSeconds = exp,
        )
        assertTrue(entry.isValid(nowSeconds = 1700005000L))
        assertFalse(entry.isValid(nowSeconds = 1700009800L)) // within 5-minute safety margin
    }
}
