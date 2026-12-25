package com.bilibilispacetv.util

import com.bilibilispacetv.model.PlaybackCheckpoint
import com.bilibilispacetv.model.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumeHelperTest {

    private fun sampleVideo(bvid: String, durationSeconds: Int = 300): VideoItem = VideoItem(
        bvid = bvid,
        aid = 100L,
        cid = 200L,
        title = "Video $bvid",
        coverUrl = "",
        durationSeconds = durationSeconds,
        authorName = "UP"
    )

    @Test
    fun sanitizeResumePositionMs_handlesNearStartMiddleAndNearEnd() {
        assertEquals(0L, PlaybackResumeHelper.sanitizeResumePositionMs(0L, 300_000L))
        assertEquals(0L, PlaybackResumeHelper.sanitizeResumePositionMs(1_000L, 300_000L))
        assertEquals(95_000L, PlaybackResumeHelper.sanitizeResumePositionMs(95_000L, 300_000L))
        assertEquals(297_000L, PlaybackResumeHelper.sanitizeResumePositionMs(299_500L, 300_000L))
        assertEquals(297_000L, PlaybackResumeHelper.sanitizeResumePositionMs(350_000L, 300_000L))
    }

    @Test
    fun sanitizeResumePositionMs_handlesShortOrUnknownDuration() {
        assertEquals(0L, PlaybackResumeHelper.sanitizeResumePositionMs(3_000L, 5_000L))
        assertEquals(42_000L, PlaybackResumeHelper.sanitizeResumePositionMs(42_000L, 0L))
    }

    @Test
    fun shouldPersistPeriodicProgress_respectsIntervalAndDelta() {
        // New video always persists immediately
        assertTrue(
            PlaybackResumeHelper.shouldPersistPeriodicProgress(
                lastSavedBvid = "BV1",
                currentBvid = "BV2",
                lastSavedPositionMs = 10_000L,
                currentPositionMs = 0L,
                lastSavedAtMs = 1_000L,
                nowMs = 1_500L
            )
        )
        // Too soon (< 3s)
        assertFalse(
            PlaybackResumeHelper.shouldPersistPeriodicProgress(
                lastSavedBvid = "BV1",
                currentBvid = "BV1",
                lastSavedPositionMs = 10_000L,
                currentPositionMs = 12_500L,
                lastSavedAtMs = 1_000L,
                nowMs = 3_500L
            )
        )
        // Elapsed >= 3s but paused (position didn't move)
        assertFalse(
            PlaybackResumeHelper.shouldPersistPeriodicProgress(
                lastSavedBvid = "BV1",
                currentBvid = "BV1",
                lastSavedPositionMs = 10_000L,
                currentPositionMs = 10_500L,
                lastSavedAtMs = 1_000L,
                nowMs = 5_000L
            )
        )
        // Elapsed >= 3s and moved >= 1.5s
        assertTrue(
            PlaybackResumeHelper.shouldPersistPeriodicProgress(
                lastSavedBvid = "BV1",
                currentBvid = "BV1",
                lastSavedPositionMs = 10_000L,
                currentPositionMs = 13_500L,
                lastSavedAtMs = 1_000L,
                nowMs = 4_500L
            )
        )
    }

    @Test
    fun resolveResumeInList_findsExistingVideoAndSanitizesPosition() {
        val list = listOf(sampleVideo("BV1"), sampleVideo("BV2"), sampleVideo("BV3"))
        val checkpoint = PlaybackCheckpoint(
            spaceMid = "1343321779",
            bvid = "BV2",
            durationSeconds = 300,
            positionMs = 125_000L
        )
        val decision = PlaybackResumeHelper.resolveResumeInList(
            videos = list,
            checkpoint = checkpoint,
            allowFallbackInsert = true
        )
        assertEquals(1, decision.index)
        assertEquals(125_000L, decision.positionMs)
        assertTrue(decision.matchedCheckpoint)
        assertFalse(decision.insertedFallbackVideo)
    }

    @Test
    fun resolveResumeInList_insertsFallbackWhenMissingAndAllowed() {
        val list = listOf(sampleVideo("BV1"), sampleVideo("BV2"))
        val checkpoint = PlaybackCheckpoint(
            spaceMid = "1343321779",
            bvid = "BV_OLD",
            title = "Deep History Video",
            durationSeconds = 200,
            positionMs = 80_000L
        )
        val decision = PlaybackResumeHelper.resolveResumeInList(
            videos = list,
            checkpoint = checkpoint,
            allowFallbackInsert = true
        )
        assertEquals(0, decision.index)
        assertEquals(80_000L, decision.positionMs)
        assertTrue(decision.matchedCheckpoint)
        assertTrue(decision.insertedFallbackVideo)
    }

    @Test
    fun resolveResumeInList_fallsBackToZeroWhenNoCheckpoint() {
        val list = listOf(sampleVideo("BV1"), sampleVideo("BV2"))
        val decision = PlaybackResumeHelper.resolveResumeInList(
            videos = list,
            checkpoint = null,
            allowFallbackInsert = true
        )
        assertEquals(0, decision.index)
        assertEquals(0L, decision.positionMs)
        assertFalse(decision.matchedCheckpoint)
        assertFalse(decision.insertedFallbackVideo)
    }

    @Test
    fun mergeAnchoredWindow_stitchesPreviousAndNextVideosInExactOrder() {
        val vPrev2 = sampleVideo("BV100").copy(aid = 100L)
        val vPrev1 = sampleVideo("BV101").copy(aid = 101L)
        val vAnchor = sampleVideo("BV102").copy(aid = 102L)
        val vNext1 = sampleVideo("BV103").copy(aid = 103L)
        val vNext2 = sampleVideo("BV104").copy(aid = 104L)

        // Newer slice (direction=true, ps=3) ends with anchor and is full -> hasMoreBefore = true
        val result = PlaybackResumeHelper.mergeAnchoredWindow(
            newerIncludingAnchor = listOf(vPrev2, vPrev1, vAnchor),
            olderIncludingAnchor = listOf(vAnchor, vNext1, vNext2),
            anchorBvid = "BV102",
            anchorAid = 102L,
            pageSize = 3,
            olderHasMore = true
        )

        requireNotNull(result)
        assertEquals(listOf("BV100", "BV101", "BV102", "BV103", "BV104"), result.videos.map { it.bvid })
        assertEquals(2, result.anchorIndex)
        assertEquals("BV101", result.videos[result.anchorIndex - 1].bvid)
        assertEquals("BV103", result.videos[result.anchorIndex + 1].bvid)
        assertTrue(result.hasMoreBefore)
        assertTrue(result.hasMoreAfter)
    }

    @Test
    fun mergeAnchoredWindow_setsHasMoreBeforeFalseWhenNearTopOfSpace() {
        val vTop = sampleVideo("BV1").copy(aid = 1L)
        val vAnchor = sampleVideo("BV2").copy(aid = 2L)
        val vNext = sampleVideo("BV3").copy(aid = 3L)

        val result = PlaybackResumeHelper.mergeAnchoredWindow(
            newerIncludingAnchor = listOf(vTop, vAnchor),
            olderIncludingAnchor = listOf(vAnchor, vNext),
            anchorBvid = "BV2",
            anchorAid = 2L,
            pageSize = 30,
            olderHasMore = false
        )

        requireNotNull(result)
        assertEquals(listOf("BV1", "BV2", "BV3"), result.videos.map { it.bvid })
        assertEquals(1, result.anchorIndex)
        assertFalse(result.hasMoreBefore)
        assertFalse(result.hasMoreAfter)
    }

    @Test
    fun mergeAnchoredWindow_returnsNullWhenAnchorMissing() {
        val result = PlaybackResumeHelper.mergeAnchoredWindow(
            newerIncludingAnchor = listOf(sampleVideo("BV1").copy(aid = 1L)),
            olderIncludingAnchor = listOf(sampleVideo("BV2").copy(aid = 2L)),
            anchorBvid = "BV_DELETED",
            anchorAid = 999L,
            pageSize = 30,
            olderHasMore = false
        )
        assertEquals(null, result)
    }
}
