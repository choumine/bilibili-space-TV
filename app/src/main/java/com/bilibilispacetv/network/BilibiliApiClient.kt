package com.bilibilispacetv.network

import com.bilibilispacetv.data.BilibiliSessionStore
import com.bilibilispacetv.model.PlayStreamInfo
import com.bilibilispacetv.model.QrCodeSession
import com.bilibilispacetv.model.QrPollResult
import com.bilibilispacetv.model.SpaceAnchoredPlaylist
import com.bilibilispacetv.model.SpaceChannel
import com.bilibilispacetv.model.SpaceVideosPage
import com.bilibilispacetv.model.UserAccount
import com.bilibilispacetv.model.VideoItem
import com.bilibilispacetv.util.PlaybackResumeHelper
import com.bilibilispacetv.util.SpaceIdParser
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class BilibiliApiClient(
    private val sessionStore: BilibiliSessionStore
) {

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val DEFAULT_REFERER = "https://www.bilibili.com/"

        private const val WBI_KEY_TTL_MS = 6 * 60 * 60 * 1000L

        private const val DM_IMG_STR = "V2ViR0wgMS4wIChPcGVuR0wgRVMgMi4wIENocm9taXVtKQ"
        private const val DM_COVER_IMG_STR =
            "QU5HTEUgKE5WSURJQSwgTlZJRElBIEdlRm9yY2UgUlRYIDMwNjAgTGFwdG9wIEdQVSAoMHgwMDAwMjUyMCkgRGlyZWN0M0QxMSB2c181XzAgcHNfNV8wLCBEM0QxMSlHb29nbGUgSW5jLiAoTlZJRElBKQ"
        private const val DM_IMG_INTER = """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}"""
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val mediaOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Volatile
    private var cachedMixinKey: String? = null

    @Volatile
    private var mixinKeyTimestampMs: Long = 0L

    @Volatile
    var currentAccount: UserAccount = UserAccount(isLoggedIn = false)
        private set

    fun buildMediaHeaders(bvid: String? = null): Map<String, String> {
        val referer = if (!bvid.isNullOrBlank()) {
            "https://www.bilibili.com/video/$bvid"
        } else {
            DEFAULT_REFERER
        }
        return mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to referer,
            "Origin" to "https://www.bilibili.com"
        )
    }

    suspend fun ensureSessionInitialized(forceRefreshNav: Boolean = false): UserAccount =
        withContext(Dispatchers.IO) {
            ensureBuvidCookies()
            if (forceRefreshNav || cachedMixinKey.isNullOrBlank() ||
                System.currentTimeMillis() - mixinKeyTimestampMs > WBI_KEY_TTL_MS
            ) {
                refreshNavAndWbiKeys()
            } else {
                currentAccount
            }
        }

    private fun ensureBuvidCookies() {
        val existing = sessionStore.getCookies()
        if (existing["buvid3"].isNullOrBlank() || existing["b_nut"].isNullOrBlank()) {
            try {
                executeRequest("https://www.bilibili.com/", referer = null).use { response ->
                    captureResponseCookies(response)
                }
            } catch (_: Exception) {
                // Continue to SPI endpoint fallback
            }
        }
        val afterHome = sessionStore.getCookies()
        if (afterHome["buvid3"].isNullOrBlank() || afterHome["buvid4"].isNullOrBlank()) {
            try {
                val root = getJson("https://api.bilibili.com/x/frontend/finger/spi")
                val data = root.obj("data")
                val b3 = data.str("b_3")
                val b4 = data.str("b_4")
                val cookies = mutableMapOf<String, String>()
                if (b3.isNotBlank() && afterHome["buvid3"].isNullOrBlank()) cookies["buvid3"] = b3
                if (b4.isNotBlank()) cookies["buvid4"] = b4
                sessionStore.putCookies(cookies)
            } catch (_: Exception) {
                // Non-fatal; subsequent requests still attempt with available cookies
            }
        }
    }

    suspend fun refreshNavAndWbiKeys(): UserAccount = withContext(Dispatchers.IO) {
        val root = getJson("https://api.bilibili.com/x/web-interface/nav")
        val data = root.obj("data")
        val wbiImg = data.obj("wbi_img")
        val imgUrl = wbiImg.str("img_url")
        val subUrl = wbiImg.str("sub_url")
        if (imgUrl.isNotBlank() && subUrl.isNotBlank()) {
            val imgKey = WbiSigner.extractKeyFromUrl(imgUrl)
            val subKey = WbiSigner.extractKeyFromUrl(subUrl)
            cachedMixinKey = WbiSigner.deriveMixinKey(imgKey, subKey)
            mixinKeyTimestampMs = System.currentTimeMillis()
        }
        val isLogin = data.bool("isLogin")
        val account = if (isLogin) {
            UserAccount(
                isLoggedIn = true,
                mid = data.long("mid"),
                uname = data.str("uname"),
                avatarUrl = SpaceIdParser.normalizeUrl(data.str("face")),
                isVip = data.int("vipStatus") == 1
            )
        } else {
            UserAccount(isLoggedIn = false)
        }
        currentAccount = account
        account
    }

    suspend fun fetchSpaceCard(mid: String): SpaceChannel? = withContext(Dispatchers.IO) {
        ensureBuvidCookies()
        val root = getJson(
            url = "https://api.bilibili.com/x/web-interface/card?mid=$mid",
            referer = "https://space.bilibili.com/$mid/upload/video"
        )
        if (root.int("code") != 0) return@withContext null
        val card = root.obj("data").obj("card")
        val name = card.str("name")
        val avatar = SpaceIdParser.normalizeUrl(card.str("face"))
        if (name.isBlank()) return@withContext null
        SpaceChannel(mid = mid, name = name, avatarUrl = avatar)
    }

    suspend fun fetchSpaceVideos(
        mid: String,
        page: Int = 1,
        lastOid: Long? = null,
        preferMedialist: Boolean = false
    ): SpaceVideosPage = withContext(Dispatchers.IO) {
        ensureSessionInitialized()

        // When logged in and starting/continuing WBI arc/search, try official /upload/video API first.
        if (currentAccount.isLoggedIn && !preferMedialist) {
            try {
                val wbiResult = fetchViaWbiArcSearch(mid = mid, page = page)
                if (wbiResult != null && (wbiResult.videos.isNotEmpty() || page > 1)) {
                    return@withContext wbiResult
                }
            } catch (_: Exception) {
                // Fall back to medialist below
            }
        }

        // Works reliably even without login (once buvid3/buvid4 are present) and as -352/412 fallback.
        fetchViaMedialist(mid = mid, page = page, lastOid = lastOid, directionNewer = false)
    }

    /**
     * Directly loads a contiguous playlist window centered around [anchorBvid] / [anchorAid]
     * using Bilibili's bidirectional medialist cursor (`direction=true` for newer/previous videos
     * and `direction=false` for older/next videos). Allows instant positioning even hundreds of
     * videos deep into an UP's upload history.
     */
    suspend fun fetchSpaceVideosAnchored(
        mid: String,
        anchorBvid: String,
        anchorAid: Long,
        ps: Int = 30
    ): SpaceAnchoredPlaylist? = withContext(Dispatchers.IO) {
        ensureSessionInitialized()

        val resolvedAid = if (anchorAid > 0L) anchorAid else fetchVideoAid(anchorBvid)
        if (resolvedAid <= 0L) return@withContext null

        val newerPage = fetchViaMedialist(
            mid = mid,
            page = 1,
            lastOid = resolvedAid,
            directionNewer = true,
            ps = ps
        )
        val olderPage = fetchViaMedialist(
            mid = mid,
            page = 1,
            lastOid = resolvedAid,
            directionNewer = false,
            ps = ps
        )

        val merged = PlaybackResumeHelper.mergeAnchoredWindow(
            newerIncludingAnchor = newerPage.videos,
            olderIncludingAnchor = olderPage.videos,
            anchorBvid = anchorBvid,
            anchorAid = resolvedAid,
            pageSize = ps,
            olderHasMore = olderPage.hasMore
        ) ?: return@withContext null

        SpaceAnchoredPlaylist(
            videos = merged.videos,
            anchorIndex = merged.anchorIndex,
            hasMoreBefore = merged.hasMoreBefore,
            hasMoreAfter = merged.hasMoreAfter,
            spaceName = newerPage.spaceName ?: olderPage.spaceName
        )
    }

    /**
     * Loads newer (previous) videos above [firstOid] using `direction=true&desc=true`.
     */
    suspend fun fetchSpaceVideosBefore(
        mid: String,
        firstOid: Long,
        ps: Int = 30
    ): SpaceVideosPage = withContext(Dispatchers.IO) {
        ensureSessionInitialized()
        val page = fetchViaMedialist(
            mid = mid,
            page = 1,
            lastOid = firstOid,
            directionNewer = true,
            ps = ps
        )
        // Bilibili medialist with direction=true may still report has_more=true when fewer than ps
        // items remain at the top; rely on returned count >= ps.
        page.copy(hasMore = page.videos.size >= ps)
    }

    private fun fetchViaWbiArcSearch(mid: String, page: Int): SpaceVideosPage? {
        val mixinKey = cachedMixinKey ?: return null
        val ps = 30
        val params = mapOf(
            "mid" to mid,
            "ps" to ps.toString(),
            "tid" to "0",
            "pn" to page.toString(),
            "keyword" to "",
            "order" to "pubdate",
            "platform" to "web",
            "web_location" to "1550101",
            "order_avoided" to "true",
            "dm_img_list" to "[]",
            "dm_img_str" to DM_IMG_STR,
            "dm_cover_img_str" to DM_COVER_IMG_STR,
            "dm_img_inter" to DM_IMG_INTER
        )
        val signedQuery = WbiSigner.sign(params, mixinKey)
        val root = getJson(
            url = "https://api.bilibili.com/x/space/wbi/arc/search?$signedQuery",
            referer = "https://space.bilibili.com/$mid/upload/video",
            origin = "https://space.bilibili.com"
        )
        val code = root.int("code")
        if (code != 0) return null

        val data = root.obj("data")
        val pageObj = data.obj("page")
        val count = pageObj.int("count")
        val vlist = data.obj("list").arr("vlist")
        val items = mutableListOf<VideoItem>()
        var spaceName: String? = null

        for (el in vlist) {
            val obj = el.asJsonObject
            val bvid = obj.str("bvid")
            if (bvid.isBlank()) continue
            val author = obj.str("author")
            if (spaceName.isNullOrBlank() && author.isNotBlank()) {
                spaceName = author
            }
            items.add(
                VideoItem(
                    bvid = bvid,
                    aid = obj.long("aid"),
                    cid = 0L,
                    title = obj.str("title"),
                    coverUrl = SpaceIdParser.normalizeUrl(obj.str("pic")),
                    durationSeconds = SpaceIdParser.parseDurationString(obj.str("length")),
                    authorName = author,
                    playCount = obj.long("play"),
                    pubTime = obj.long("created")
                )
            )
        }

        val hasMore = page * ps < count && items.isNotEmpty()
        return SpaceVideosPage(
            videos = items,
            hasMore = hasMore,
            nextPage = page + 1,
            nextOid = items.lastOrNull()?.aid,
            usedMedialist = false,
            spaceName = spaceName
        )
    }

    private fun fetchViaMedialist(
        mid: String,
        page: Int,
        lastOid: Long?,
        directionNewer: Boolean = false,
        ps: Int = 30
    ): SpaceVideosPage {
        val direction = if (directionNewer) "true" else "false"
        val urlBuilder = StringBuilder(
            "https://api.bilibili.com/x/v2/medialist/resource/list?type=1&otype=2&biz_id=$mid&ps=$ps&direction=$direction&desc=true"
        )
        if (lastOid != null && lastOid > 0L) {
            urlBuilder.append("&oid=").append(lastOid)
        }

        val root = getJson(
            url = urlBuilder.toString(),
            referer = "https://space.bilibili.com/$mid/upload/video"
        )
        val code = root.int("code")
        if (code != 0) {
            val msg = root.str("message").ifBlank { "错误码 $code" }
            throw IOException("获取视频列表失败：$msg")
        }

        val data = root.obj("data")
        val hasMore = data.bool("has_more")
        val mediaList = data.arr("media_list")
        val items = mutableListOf<VideoItem>()
        var spaceName: String? = null

        for (el in mediaList) {
            val obj = el.asJsonObject
            val bvid = obj.str("bv_id")
            if (bvid.isBlank()) continue
            val upperName = obj.obj("upper").str("name")
            if (spaceName.isNullOrBlank() && upperName.isNotBlank()) {
                spaceName = upperName
            }
            val firstCid = obj.arr("pages").firstOrNull()?.asJsonObject?.long("id") ?: 0L
            items.add(
                VideoItem(
                    bvid = bvid,
                    aid = obj.long("id"),
                    cid = firstCid,
                    title = obj.str("title"),
                    coverUrl = SpaceIdParser.normalizeUrl(obj.str("cover")),
                    durationSeconds = obj.int("duration"),
                    authorName = upperName,
                    playCount = obj.obj("cnt_info").long("play"),
                    pubTime = obj.long("pubtime")
                )
            )
        }

        return SpaceVideosPage(
            videos = items,
            hasMore = hasMore && items.isNotEmpty(),
            nextPage = page + 1,
            nextOid = items.lastOrNull()?.aid,
            usedMedialist = true,
            spaceName = spaceName
        )
    }

    suspend fun resolveVideoStream(video: VideoItem): PlayStreamInfo = withContext(Dispatchers.IO) {
        ensureSessionInitialized()

        val cid = if (video.cid > 0L) video.cid else fetchCid(video.bvid)
        if (cid <= 0L) {
            throw IOException("无法获取视频分P信息 (cid)")
        }

        val dashStream = tryFetchDashPlayUrl(video.bvid, cid)

        // Empirical Bilibili behavior:
        // - Logged in: DASH returns 1080P (80) / 1080P+ (112) / 1080P60 (116) / 4K (120).
        // - Guest (not logged in): DASH is capped at 480P (32), while html5 high_quality MP4
        //   often provides 720P (64). Prefer whichever delivers higher quality and keep the other as fallback!
        val needMp4 = dashStream == null || (!currentAccount.isLoggedIn && dashStream.quality < 64)
        val mp4Stream = if (needMp4) {
            tryFetchProgressivePlayUrl(video.bvid, cid)
        } else {
            null
        }

        when {
            dashStream != null && mp4Stream != null -> {
                if (mp4Stream.quality > dashStream.quality) {
                    mp4Stream.withFallback(dashStream)
                } else {
                    dashStream.withFallback(mp4Stream)
                }
            }

            dashStream != null -> dashStream
            mp4Stream != null -> mp4Stream
            else -> throw IOException("无法获取可播放的视频流，请尝试按菜单键扫码登录 Bilibili")
        }
    }

    private fun fetchCid(bvid: String): Long {
        val root = getJson(
            url = "https://api.bilibili.com/x/web-interface/view?bvid=$bvid",
            referer = "https://www.bilibili.com/video/$bvid"
        )
        if (root.int("code") != 0) return 0L
        return root.obj("data").long("cid")
    }

    private fun fetchVideoAid(bvid: String): Long {
        if (bvid.isBlank()) return 0L
        return try {
            val root = getJson(
                url = "https://api.bilibili.com/x/web-interface/view?bvid=$bvid",
                referer = "https://www.bilibili.com/video/$bvid"
            )
            if (root.int("code") != 0) 0L else root.obj("data").long("aid")
        } catch (_: Exception) {
            0L
        }
    }

    private fun tryFetchDashPlayUrl(bvid: String, cid: Long): PlayStreamInfo? {
        return try {
            val mixinKey = cachedMixinKey
            val params = mutableMapOf(
                "bvid" to bvid,
                "cid" to cid.toString(),
                "qn" to if (currentAccount.isLoggedIn) "112" else "80",
                "fnval" to "4048",
                "fnver" to "0",
                "fourk" to "1"
            )
            if (!currentAccount.isLoggedIn) {
                params["try_look"] = "1"
            }

            val url = if (!mixinKey.isNullOrBlank()) {
                "https://api.bilibili.com/x/player/wbi/playurl?${WbiSigner.sign(params, mixinKey)}"
            } else {
                val query = params.entries.joinToString("&") { "${it.key}=${it.value}" }
                "https://api.bilibili.com/x/player/playurl?$query"
            }

            val root = getJson(url = url, referer = "https://www.bilibili.com/video/$bvid")
            if (root.int("code") != 0) return null

            val data = root.obj("data")
            val dash = data.objOrNull("dash")
            if (dash != null) {
                val videos = dash.arr("video").mapNotNull { parseDashTrack(it.asJsonObject) }
                val audios = dash.arr("audio").mapNotNull { parseDashTrack(it.asJsonObject) }
                val bestVideo = selectBestDashVideo(videos)
                val bestAudio = audios.maxWithOrNull(
                    compareBy<DashTrack> { it.id }.thenBy { it.bandwidth }
                )
                if (bestVideo != null && bestAudio != null) {
                    val qn = bestVideo.id
                    return PlayStreamInfo.Dash(
                        videoUrls = bestVideo.urls,
                        audioUrls = bestAudio.urls,
                        quality = qn,
                        qualityDesc = SpaceIdParser.qualityLabel(qn),
                        codecLabel = bestVideo.codecLabel
                    )
                }
            }

            // Some older videos return durl instead of dash
            val durl = data.arr("durl").firstOrNull()?.asJsonObject ?: return null
            val urls = extractStreamUrls(durl, primaryKey = "url", backupKey = "backup_url")
            if (urls.isEmpty()) return null
            val qn = data.int("quality").takeIf { it > 0 } ?: 32
            PlayStreamInfo.Progressive(
                urls = urls,
                quality = qn,
                qualityDesc = SpaceIdParser.qualityLabel(qn)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun tryFetchProgressivePlayUrl(bvid: String, cid: Long): PlayStreamInfo.Progressive? {
        return try {
            val url =
                "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&qn=64&fnval=1&platform=html5&high_quality=1"
            val root = getJson(url = url, referer = "https://www.bilibili.com/video/$bvid")
            if (root.int("code") != 0) return null
            val data = root.obj("data")
            val durl = data.arr("durl").firstOrNull()?.asJsonObject ?: return null
            val urls = extractStreamUrls(durl, primaryKey = "url", backupKey = "backup_url")
            if (urls.isEmpty()) return null
            val qn = data.int("quality").takeIf { it > 0 } ?: 64
            PlayStreamInfo.Progressive(
                urls = urls,
                quality = qn,
                qualityDesc = SpaceIdParser.qualityLabel(qn)
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun generateLoginQrCode(): QrCodeSession = withContext(Dispatchers.IO) {
        ensureBuvidCookies()
        val root = getJson("https://passport.bilibili.com/x/passport-login/web/qrcode/generate")
        if (root.int("code") != 0) {
            throw IOException("获取登录二维码失败：${root.str("message")}")
        }
        val data = root.obj("data")
        val key = data.str("qrcode_key")
        val qrUrl = data.str("url")
        if (key.isBlank() || qrUrl.isBlank()) {
            throw IOException("二维码数据为空")
        }
        QrCodeSession(qrcodeKey = key, url = qrUrl)
    }

    suspend fun pollLoginQrCode(qrcodeKey: String): QrPollResult = withContext(Dispatchers.IO) {
        val url = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=$qrcodeKey"
        executeRequest(url, referer = "https://passport.bilibili.com/login").use { response ->
            val headerCookies = parseSetCookieHeaders(response)
            val bodyText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return@withContext QrPollResult.Error("HTTP ${response.code}")
            }
            val root = JsonParser.parseString(bodyText).asJsonObject
            if (root.int("code") != 0) {
                return@withContext QrPollResult.Error(root.str("message").ifBlank { "轮询失败" })
            }
            val data = root.obj("data")
            when (val status = data.int("code")) {
                86101 -> QrPollResult.WaitingScan
                86090 -> QrPollResult.ScannedWaitingConfirm
                86038 -> QrPollResult.Expired
                0 -> {
                    val mergedCookies = mutableMapOf<String, String>()
                    // Fallback: extract auth cookies from data.url query string first
                    val redirectUrl = data.str("url")
                    mergedCookies.putAll(extractLoginCookiesFromUrl(redirectUrl))
                    // Prefer exact Set-Cookie header values when present
                    mergedCookies.putAll(headerCookies)

                    sessionStore.putCookies(mergedCookies)
                    val refreshToken = data.str("refresh_token")
                    if (refreshToken.isNotBlank()) {
                        sessionStore.setRefreshToken(refreshToken)
                    }
                    // Immediately refresh nav + WBI keys with new logged-in cookies
                    try {
                        refreshNavAndWbiKeys()
                    } catch (_: Exception) {
                        // Will retry on next API call
                    }
                    QrPollResult.Success(cookies = mergedCookies, refreshToken = refreshToken)
                }

                else -> QrPollResult.Error(data.str("message").ifBlank { "未知状态 ($status)" })
            }
        }
    }

    suspend fun logout(): UserAccount = withContext(Dispatchers.IO) {
        sessionStore.clearLoginCookies()
        cachedMixinKey = null
        currentAccount = UserAccount(isLoggedIn = false)
        try {
            refreshNavAndWbiKeys()
        } catch (_: Exception) {
            currentAccount
        }
    }

    private fun getJson(
        url: String,
        referer: String? = DEFAULT_REFERER,
        origin: String? = null
    ): JsonObject {
        executeRequest(url, referer = referer, origin = origin).use { response ->
            captureResponseCookies(response)
            val bodyText = response.body?.string().orEmpty()
            if (response.code == 412) {
                throw IOException("触发 B 站风控校验 (HTTP 412)，请稍后重试或扫码登录")
            }
            if (!response.isSuccessful) {
                throw IOException("网络请求失败 (HTTP ${response.code})")
            }
            val parsed = JsonParser.parseString(bodyText)
            if (!parsed.isJsonObject) {
                throw IOException("响应格式异常")
            }
            return parsed.asJsonObject
        }
    }

    private fun executeRequest(
        url: String,
        referer: String? = DEFAULT_REFERER,
        origin: String? = null
    ): Response {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")

        if (!referer.isNullOrBlank()) {
            builder.header("Referer", referer)
        }
        if (!origin.isNullOrBlank()) {
            builder.header("Origin", origin)
        }
        val cookieHeader = sessionStore.getCookieHeader()
        if (cookieHeader.isNotBlank()) {
            builder.header("Cookie", cookieHeader)
        }
        return okHttpClient.newCall(builder.build()).execute()
    }

    private fun captureResponseCookies(response: Response) {
        val parsed = parseSetCookieHeaders(response)
        if (parsed.isNotEmpty()) {
            sessionStore.putCookies(parsed)
        }
    }

    private fun parseSetCookieHeaders(response: Response): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (rawHeader in response.headers("Set-Cookie")) {
            val pair = rawHeader.substringBefore(';')
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val name = pair.substring(0, eqIdx).trim()
                val value = pair.substring(eqIdx + 1).trim()
                if (name.isNotBlank() && value.isNotBlank()) {
                    map[name] = value
                }
            }
        }
        return map
    }

    private fun extractLoginCookiesFromUrl(redirectUrl: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        if (redirectUrl.isBlank()) return result
        val targetKeys = setOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5")
        val rawQuery = redirectUrl.substringAfter('?', "")
        if (rawQuery.isNotBlank()) {
            for (segment in rawQuery.split('&')) {
                val eq = segment.indexOf('=')
                if (eq > 0) {
                    val key = segment.substring(0, eq)
                    val rawVal = segment.substring(eq + 1)
                    if (key in targetKeys && rawVal.isNotBlank()) {
                        result[key] = rawVal
                    }
                }
            }
        }
        if (result.isEmpty()) {
            val httpUrl = redirectUrl.toHttpUrlOrNull()
            if (httpUrl != null) {
                for (key in targetKeys) {
                    val value = httpUrl.queryParameter(key)
                    if (!value.isNullOrBlank()) {
                        result[key] = value
                    }
                }
            }
        }
        return result
    }

    private data class DashTrack(
        val id: Int,
        val codecId: Int,
        val codecs: String,
        val bandwidth: Long,
        val urls: List<String>
    ) {
        val codecPriority: Int
            get() = when {
                codecId == 7 || codecs.startsWith("avc", ignoreCase = true) -> 3
                codecId == 12 || codecs.startsWith("hev", ignoreCase = true) ||
                    codecs.startsWith("hvc", ignoreCase = true) -> 2
                else -> 1
            }

        val codecLabel: String
            get() = when (codecPriority) {
                3 -> "AVC"
                2 -> "HEVC"
                else -> "AV1"
            }
    }

    private fun parseDashTrack(obj: JsonObject): DashTrack? {
        val urls = extractStreamUrls(obj, primaryKey = "baseUrl", altPrimaryKey = "base_url",
            backupKey = "backupUrl", altBackupKey = "backup_url")
        if (urls.isEmpty()) return null
        return DashTrack(
            id = obj.int("id"),
            codecId = obj.int("codecid"),
            codecs = obj.str("codecs"),
            bandwidth = obj.long("bandwidth"),
            urls = urls
        )
    }

    private fun selectBestDashVideo(tracks: List<DashTrack>): DashTrack? {
        if (tracks.isEmpty()) return null
        // Prefer AVC or HEVC over AV1 to ensure smooth hardware decoding on Android TV boxes
        val hwFriendly = tracks.filter { it.codecPriority >= 2 }
        val pool = hwFriendly.ifEmpty { tracks }
        return pool.maxWithOrNull(
            compareBy<DashTrack> { it.id }
                .thenBy { it.codecPriority }
                .thenBy { it.bandwidth }
        )
    }

    private fun extractStreamUrls(
        obj: JsonObject,
        primaryKey: String,
        altPrimaryKey: String? = null,
        backupKey: String? = null,
        altBackupKey: String? = null
    ): List<String> {
        val urls = LinkedHashSet<String>()
        val primary = obj.str(primaryKey).ifBlank { altPrimaryKey?.let { obj.str(it) }.orEmpty() }
        if (primary.isNotBlank()) urls.add(primary)

        val backups = obj.arr(backupKey ?: "")
            .ifEmpty { if (altBackupKey != null) obj.arr(altBackupKey) else emptyList() }
        for (el in backups) {
            val u = el.safeString()
            if (u.isNotBlank()) urls.add(u)
        }
        return urls.toList()
    }

    // Safe Gson JsonObject extensions
    private fun JsonObject.obj(key: String): JsonObject {
        val el = get(key)
        return if (el != null && el.isJsonObject) el.asJsonObject else JsonObject()
    }

    private fun JsonObject.objOrNull(key: String): JsonObject? {
        val el = get(key)
        return if (el != null && el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.arr(key: String): List<JsonElement> {
        if (key.isBlank()) return emptyList()
        val el = get(key)
        return if (el != null && el.isJsonArray) el.asJsonArray.toList() else emptyList()
    }

    private fun JsonObject.str(key: String): String = get(key)?.safeString().orEmpty()

    private fun JsonObject.int(key: String): Int {
        val el = get(key) ?: return 0
        return try {
            if (el.isJsonPrimitive) el.asInt else 0
        } catch (_: Exception) {
            el.safeString().toIntOrNull() ?: 0
        }
    }

    private fun JsonObject.long(key: String): Long {
        val el = get(key) ?: return 0L
        return try {
            if (el.isJsonPrimitive) el.asLong else 0L
        } catch (_: Exception) {
            el.safeString().toLongOrNull() ?: 0L
        }
    }

    private fun JsonObject.bool(key: String): Boolean {
        val el = get(key) ?: return false
        return try {
            el.isJsonPrimitive && el.asBoolean
        } catch (_: Exception) {
            false
        }
    }

    private fun JsonElement.safeString(): String {
        return try {
            if (isJsonNull) "" else asString
        } catch (_: Exception) {
            ""
        }
    }
}
