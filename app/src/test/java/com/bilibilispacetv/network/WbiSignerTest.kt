package com.bilibilispacetv.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WbiSignerTest {

    @Test
    fun extractKeyFromUrl_extractsFilenameWithoutExtension() {
        val url = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png"
        assertEquals("7cd084941338484aae1ad9425b84077c", WbiSigner.extractKeyFromUrl(url))
    }

    @Test
    fun deriveMixinKey_matchesOfficialBilibiliVector() {
        val imgKey = "7cd084941338484aae1ad9425b84077c"
        val subKey = "4932caff0ff746eab6f01bf08b70ac45"
        val mixinKey = WbiSigner.deriveMixinKey(imgKey, subKey)
        assertEquals("ea1db124af3c7062474693fa704f4ff8", mixinKey)
    }

    @Test
    fun sign_filtersInvalidCharsSortsParamsAndComputesMd5() {
        val mixinKey = "ea1db124af3c7062474693fa704f4ff8"
        val signed = WbiSigner.sign(
            params = mapOf(
                "foo" to "114",
                "bar" to "514",
                "baz" to "1919810!"
            ),
            mixinKey = mixinKey,
            timestampSeconds = 1702204169L
        )
        assertTrue(signed.startsWith("bar=514&baz=1919810&foo=114&wts=1702204169&w_rid="))
        assertEquals(32, signed.substringAfter("w_rid=").length)
    }

    @Test
    fun encodeRfc3986_usesPercent20ForSpace() {
        assertEquals("hello%20world", WbiSigner.encodeRfc3986("hello world"))
    }
}
