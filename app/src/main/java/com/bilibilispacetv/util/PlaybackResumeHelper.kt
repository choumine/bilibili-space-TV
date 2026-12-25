package com.bilibilispacetv.util

import com.bilibilispacetv.model.PlaybackCheckpoint
import com.bilibilispacetv.model.VideoItem

object PlaybackResumeHelper {

    const val MIN_RESUME_POSITION_MS = 1_500L
    const val END_REWIND_MARGIN_MS = 3_000L
    const val MIN_DURATION_FOR_END_CLAMP_MS = 6_000L
    const val PERIODIC_SAVE_INTERVAL_MS = 3_000L
    const val MIN_POSITION_DELTA_MS = 1_500L
    const val MAX_RESUME_LOOKUP_PAGES = 5

    data class ResumeDecision(
        val index: Int,
        val positionMs: Long,
        val matchedCheckpoint: Boolean,
        val insertedFallbackVideo: Boolean = false
    )

    data class AnchoredWindowResult(
        val videos: List<VideoItem>,
        val anchorIndex: Int,
        val hasMoreBefore: Boolean,
        val hasMoreAfter: Boolean
    )

    /**
     * Merges a bidirectional Bilibili medialist lookup around an anchor video:
     * - [newerIncludingAnchor]: `direction=true&desc=true` (newest -> anchor)
     * - [olderIncludingAnchor]: `direction=false&desc=true` (anchor -> oldest)
     * Returns null if the anchor video is not present in either slice.
     */
    fun mergeAnchoredWindow(
        newerIncludingAnchor: List<VideoItem>,
        olderIncludingAnchor: List<VideoItem>,
        anchorBvid: String,
        anchorAid: Long,
        pageSize: Int,
        olderHasMore: Boolean
    ): AnchoredWindowResult? {
        val merged = mutableListOf<VideoItem>()
        val seen = mutableSetOf<String>()

        for (video in newerIncludingAnchor) {
            if (video.bvid.isNotBlank() && seen.add(video.bvid)) {
                merged.add(video)
            }
        }
        for (video in olderIncludingAnchor) {
            if (video.bvid.isNotBlank() && seen.add(video.bvid)) {
                merged.add(video)
            }
        }

        val anchorIndex = merged.indexOfFirst { item ->
            (anchorBvid.isNotBlank() && item.bvid == anchorBvid) ||
                (anchorAid > 0L && item.aid == anchorAid)
        }
        if (anchorIndex < 0) return null

        val hasMoreBefore = newerIncludingAnchor.size >= pageSize
        val hasMoreAfter = olderHasMore && merged.isNotEmpty()
        return AnchoredWindowResult(
            videos = merged,
            anchorIndex = anchorIndex,
            hasMoreBefore = hasMoreBefore,
            hasMoreAfter = hasMoreAfter
        )
    }

    /**
     * Sanitizes a persisted playback timestamp so resuming never seeks past the end
     * (which would immediately fire STATE_ENDED) or performs meaningless sub-second seeks.
     */
    fun sanitizeResumePositionMs(positionMs: Long, durationMs: Long): Long {
        if (positionMs < MIN_RESUME_POSITION_MS) return 0L
        if (durationMs <= 0L) return positionMs
        if (durationMs <= MIN_DURATION_FOR_END_CLAMP_MS) return 0L

        val maxSafePosition = (durationMs - END_REWIND_MARGIN_MS).coerceAtLeast(0L)
        return positionMs.coerceAtMost(maxSafePosition)
    }

    /**
     * Decides whether the periodic playback timer should write a new checkpoint.
     */
    fun shouldPersistPeriodicProgress(
        lastSavedBvid: String?,
        currentBvid: String,
        lastSavedPositionMs: Long,
        currentPositionMs: Long,
        lastSavedAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (currentBvid.isBlank()) return false
        if (lastSavedBvid != currentBvid) return true
        val elapsed = nowMs - lastSavedAtMs
        if (elapsed < PERIODIC_SAVE_INTERVAL_MS) return false
        return kotlin.math.abs(currentPositionMs - lastSavedPositionMs) >= MIN_POSITION_DELTA_MS
    }

    /**
     * Resolves which video index and position to play given a loaded playlist and checkpoint.
     * When [allowFallbackInsert] is true and the checkpoint video wasn't found in loaded pages,
     * callers can prepend `checkpoint.toVideoItem()` so deep-history videos still resume seamlessly.
     */
    fun resolveResumeInList(
        videos: List<VideoItem>,
        checkpoint: PlaybackCheckpoint?,
        allowFallbackInsert: Boolean
    ): ResumeDecision {
        if (checkpoint == null || checkpoint.bvid.isBlank()) {
            return ResumeDecision(index = 0, positionMs = 0L, matchedCheckpoint = false)
        }

        val foundIdx = videos.indexOfFirst { it.bvid == checkpoint.bvid }
        if (foundIdx >= 0) {
            val video = videos[foundIdx]
            val durationMs = maxOf(video.durationSeconds, checkpoint.durationSeconds) * 1000L
            return ResumeDecision(
                index = foundIdx,
                positionMs = sanitizeResumePositionMs(checkpoint.positionMs, durationMs),
                matchedCheckpoint = true
            )
        }

        if (allowFallbackInsert) {
            val durationMs = checkpoint.durationSeconds * 1000L
            return ResumeDecision(
                index = 0,
                positionMs = sanitizeResumePositionMs(checkpoint.positionMs, durationMs),
                matchedCheckpoint = true,
                insertedFallbackVideo = true
            )
        }

        return ResumeDecision(index = 0, positionMs = 0L, matchedCheckpoint = false)
    }
}
