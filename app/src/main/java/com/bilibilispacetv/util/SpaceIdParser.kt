package com.bilibilispacetv.util

import java.util.Locale

object SpaceIdParser {

    private val spaceUrlRegex = Regex(
        """(?:space\.bilibili\.com/|m\.bilibili\.com/space/)(\d+)""",
        RegexOption.IGNORE_CASE
    )
    private val digitsOnlyRegex = Regex("""^\d{1,16}$""")
    private val anyDigitsRegex = Regex("""(\d{1,16})""")

    /**
     * Extracts a numeric Bilibili Space ID (MID) from either raw digits or a Space URL,
     * e.g. "https://space.bilibili.com/1343321779/upload/video" -> "1343321779".
     */
    fun extractSpaceId(rawInput: String?): String? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val urlMatch = spaceUrlRegex.find(trimmed)
        val candidate = when {
            urlMatch != null -> urlMatch.groupValues[1]
            digitsOnlyRegex.matches(trimmed) -> trimmed
            else -> anyDigitsRegex.find(trimmed)?.groupValues?.get(1)
        } ?: return null

        val numeric = candidate.toLongOrNull() ?: return null
        return if (numeric > 0L) numeric.toString() else null
    }

    fun formatDuration(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        val seconds = safe % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun parseDurationString(lengthText: String?): Int {
        if (lengthText.isNullOrBlank()) return 0
        val parts = lengthText.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            1 -> parts[0]
            else -> 0
        }
    }

    fun formatPlayCount(count: Long): String {
        return when {
            count <= 0L -> ""
            count >= 100_000_000L -> String.format(Locale.US, "%.1f亿播放", count / 100_000_000.0)
            count >= 10_000L -> String.format(Locale.US, "%.1f万播放", count / 10_000.0)
            else -> "${count}播放"
        }
    }

    fun normalizeUrl(url: String?): String {
        val raw = url?.trim().orEmpty()
        return when {
            raw.isEmpty() -> ""
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://") -> "https://${raw.removePrefix("http://")}"
            else -> raw
        }
    }

    fun qualityLabel(qn: Int): String = when (qn) {
        127 -> "8K"
        126 -> "杜比视界"
        125 -> "HDR"
        120 -> "4K"
        116 -> "1080P60"
        112 -> "1080P+"
        80 -> "1080P"
        74 -> "720P60"
        64 -> "720P"
        32 -> "480P"
        16 -> "360P"
        else -> "${qn}P"
    }
}
