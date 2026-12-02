package com.bilibilispacetv.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpaceIdParserTest {

    @Test
    fun extractSpaceId_parsesFullSpaceUploadUrl() {
        assertEquals(
            "1343321779",
            SpaceIdParser.extractSpaceId("https://space.bilibili.com/1343321779/upload/video")
        )
    }

    @Test
    fun extractSpaceId_parsesMobileUrlAndRawDigits() {
        assertEquals("1343321779", SpaceIdParser.extractSpaceId("  1343321779  "))
        assertEquals("946974", SpaceIdParser.extractSpaceId("https://m.bilibili.com/space/946974?from=web"))
        assertEquals("12345", SpaceIdParser.extractSpaceId("UID: 12345"))
    }

    @Test
    fun extractSpaceId_rejectsEmptyOrZero() {
        assertNull(SpaceIdParser.extractSpaceId(""))
        assertNull(SpaceIdParser.extractSpaceId("   "))
        assertNull(SpaceIdParser.extractSpaceId("0"))
        assertNull(SpaceIdParser.extractSpaceId("not-a-space-id"))
    }

    @Test
    fun durationFormattingAndParsing_workForMinutesAndHours() {
        assertEquals("05:05", SpaceIdParser.formatDuration(305))
        assertEquals("1:02:03", SpaceIdParser.formatDuration(3723))
        assertEquals(305, SpaceIdParser.parseDurationString("05:05"))
        assertEquals(3723, SpaceIdParser.parseDurationString("1:02:03"))
    }

    @Test
    fun normalizeUrl_convertsProtocolRelativeAndHttpToHttps() {
        assertEquals("https://i0.hdslb.com/a.jpg", SpaceIdParser.normalizeUrl("//i0.hdslb.com/a.jpg"))
        assertEquals("https://i0.hdslb.com/a.jpg", SpaceIdParser.normalizeUrl("http://i0.hdslb.com/a.jpg"))
        assertEquals("https://i0.hdslb.com/a.jpg", SpaceIdParser.normalizeUrl("https://i0.hdslb.com/a.jpg"))
    }
}
