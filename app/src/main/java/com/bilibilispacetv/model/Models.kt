package com.bilibilispacetv.model

data class SpaceChannel(
    val mid: String,
    val name: String = "",
    val avatarUrl: String = ""
) {
    fun displayName(): String = name.ifBlank { "UP主 $mid" }
}

data class VideoItem(
    val bvid: String,
    val aid: Long,
    val cid: Long,
    val title: String,
    val coverUrl: String,
    val durationSeconds: Int,
    val authorName: String,
    val playCount: Long = 0L,
    val pubTime: Long = 0L
)

data class PlaybackCheckpoint(
    val spaceMid: String,
    val bvid: String,
    val aid: Long = 0L,
    val cid: Long = 0L,
    val title: String = "",
    val coverUrl: String = "",
    val durationSeconds: Int = 0,
    val authorName: String = "",
    val playCount: Long = 0L,
    val pubTime: Long = 0L,
    val positionMs: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    fun toVideoItem(): VideoItem = VideoItem(
        bvid = bvid,
        aid = aid,
        cid = cid,
        title = title.ifBlank { bvid },
        coverUrl = coverUrl,
        durationSeconds = durationSeconds,
        authorName = authorName,
        playCount = playCount,
        pubTime = pubTime
    )
}

data class SpaceVideosPage(
    val videos: List<VideoItem>,
    val hasMore: Boolean,
    val nextPage: Int,
    val nextOid: Long?,
    val usedMedialist: Boolean,
    val spaceName: String? = null
)

data class SpaceAnchoredPlaylist(
    val videos: List<VideoItem>,
    val anchorIndex: Int,
    val hasMoreBefore: Boolean,
    val hasMoreAfter: Boolean,
    val spaceName: String? = null
)

sealed class PlayStreamInfo {
    abstract val quality: Int
    abstract val qualityDesc: String
    abstract val fallback: PlayStreamInfo?
    abstract fun withFallback(nextFallback: PlayStreamInfo?): PlayStreamInfo

    data class Dash(
        val videoUrls: List<String>,
        val audioUrls: List<String>,
        override val quality: Int,
        override val qualityDesc: String,
        val codecLabel: String,
        override val fallback: PlayStreamInfo? = null
    ) : PlayStreamInfo() {
        override fun withFallback(nextFallback: PlayStreamInfo?): PlayStreamInfo =
            copy(fallback = nextFallback)
    }

    data class Progressive(
        val urls: List<String>,
        override val quality: Int,
        override val qualityDesc: String,
        override val fallback: PlayStreamInfo? = null
    ) : PlayStreamInfo() {
        override fun withFallback(nextFallback: PlayStreamInfo?): PlayStreamInfo =
            copy(fallback = nextFallback)
    }
}

data class UserAccount(
    val isLoggedIn: Boolean,
    val mid: Long = 0L,
    val uname: String = "",
    val avatarUrl: String = "",
    val isVip: Boolean = false
)

data class QrCodeSession(
    val qrcodeKey: String,
    val url: String
)

sealed class QrPollResult {
    data object WaitingScan : QrPollResult()
    data object ScannedWaitingConfirm : QrPollResult()
    data object Expired : QrPollResult()
    data class Success(
        val cookies: Map<String, String>,
        val refreshToken: String
    ) : QrPollResult()

    data class Error(val message: String) : QrPollResult()
}
