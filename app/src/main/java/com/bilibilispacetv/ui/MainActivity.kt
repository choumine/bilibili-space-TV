package com.bilibilispacetv.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.recyclerview.widget.LinearLayoutManager
import coil.ImageLoader
import coil.load
import coil.transform.CircleCropTransformation
import com.bilibilispacetv.R
import com.bilibilispacetv.data.BilibiliSessionStore
import com.bilibilispacetv.databinding.ActivityMainBinding
import com.bilibilispacetv.model.PlayStreamInfo
import com.bilibilispacetv.model.PlaybackCheckpoint
import com.bilibilispacetv.model.QrPollResult
import com.bilibilispacetv.model.SpaceChannel
import com.bilibilispacetv.model.UserAccount
import com.bilibilispacetv.model.VideoItem
import com.bilibilispacetv.network.BilibiliApiClient
import com.bilibilispacetv.util.PlaybackResumeHelper
import com.bilibilispacetv.util.QrCodeGenerator
import com.bilibilispacetv.util.SpaceIdParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private data class SpacePlaylistState(
        val videos: MutableList<VideoItem> = mutableListOf(),
        val seenBvids: MutableSet<String> = mutableSetOf(),
        var currentIndex: Int = 0,
        var nextPage: Int = 1,
        var nextOid: Long? = null,
        var firstOid: Long? = null,
        var hasMore: Boolean = true,
        var hasMoreBefore: Boolean = false,
        var usedMedialist: Boolean = false,
        var isLoadingMore: Boolean = false,
        var isLoadingBefore: Boolean = false
    )

    private lateinit var binding: ActivityMainBinding
    private lateinit var sessionStore: BilibiliSessionStore
    private lateinit var apiClient: BilibiliApiClient
    private lateinit var imageLoader: ImageLoader

    private var player: ExoPlayer? = null
    private lateinit var playlistAdapter: PlaylistAdapter
    private lateinit var spaceAdapter: SpaceChannelAdapter

    private val spaceStates = mutableMapOf<String, SpacePlaylistState>()
    private var currentSpaceId: String = BilibiliSessionStore.DEFAULT_SPACE_ID
    private var currentStream: PlayStreamInfo? = null
    private var currentVideo: VideoItem? = null
    private var currentVideoSpaceId: String? = null
    private var currentStreamUrlAttempt: Int = 0
    private var activeQualityLabel: String = ""

    private var loadSpaceJob: Job? = null
    private var loadMoreJob: Job? = null
    private var loadBeforeJob: Job? = null
    private var playVideoJob: Job? = null
    private var qrLoginJob: Job? = null
    private var addSpaceJob: Job? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideHudRunnable = Runnable { hideHud() }
    private val hideOsdRunnable = Runnable { binding.osdBanner.visibility = View.GONE }
    private val progressUpdateRunnable = object : Runnable {
        override fun run() {
            updatePlaybackProgress()
            uiHandler.postDelayed(this, 500L)
        }
    }

    // Long-press DPAD_CENTER fallback to open Menu on minimal remotes without a physical Menu key
    private var centerKeyDownPending = false
    private var centerLongPressTriggered = false
    private val centerLongPressRunnable = Runnable {
        if (centerKeyDownPending && !isMenuVisible() && !isPlaylistVisible()) {
            centerLongPressTriggered = true
            openMenu()
        }
    }

    private var lastBackPressMs: Long = 0L
    private var wasPlayingBeforeStop: Boolean = false

    // Resume-from-interruption tracking state
    private var pendingResumePositionMs: Long = 0L
    private var lastKnownPositionMs: Long = 0L
    private var hasReachedReadyForCurrentVideo: Boolean = false
    private var lastPersistedBvid: String? = null
    private var lastPersistedPositionMs: Long = 0L
    private var lastPersistedAtMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        enableImmersiveFullscreen()

        sessionStore = BilibiliSessionStore(applicationContext)
        apiClient = BilibiliApiClient(sessionStore)
        currentSpaceId = sessionStore.getCurrentSpaceId()

        imageLoader = ImageLoader.Builder(this)
            .okHttpClient {
                apiClient.okHttpClient.newBuilder()
                    .addInterceptor { chain ->
                        val req = chain.request().newBuilder()
                            .header("User-Agent", BilibiliApiClient.USER_AGENT)
                            .header("Referer", BilibiliApiClient.DEFAULT_REFERER)
                            .build()
                        chain.proceed(req)
                    }
                    .build()
            }
            .build()

        initPlayer()
        initAdapters()
        initButtonListeners()
        updateSpaceHeaderUi()
        updateAccountBadgeUi(UserAccount(isLoggedIn = sessionStore.hasLoginCookies()))

        bootstrapAndPlay()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveFullscreen()
        }
    }

    override fun onStart() {
        super.onStart()
        uiHandler.removeCallbacks(progressUpdateRunnable)
        uiHandler.post(progressUpdateRunnable)
        if (wasPlayingBeforeStop) {
            wasPlayingBeforeStop = false
            player?.play()
        }
    }

    override fun onPause() {
        super.onPause()
        persistCurrentPlaybackState(commitSync = true)
    }

    override fun onStop() {
        super.onStop()
        uiHandler.removeCallbacks(progressUpdateRunnable)
        persistCurrentPlaybackState(commitSync = true)
        wasPlayingBeforeStop = player?.isPlaying == true
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        persistCurrentPlaybackState(commitSync = true)
        uiHandler.removeCallbacksAndMessages(null)
        qrLoginJob?.cancel()
        loadSpaceJob?.cancel()
        loadMoreJob?.cancel()
        loadBeforeJob?.cancel()
        playVideoJob?.cancel()
        addSpaceJob?.cancel()
        player?.release()
        player = null
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun initPlayer() {
        val exoPlayer = ExoPlayer.Builder(this).build().apply {
            playWhenReady = true
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> {
                            if (binding.errorActionsRow.visibility != View.VISIBLE) {
                                showLoading("正在缓冲视频...")
                            }
                        }

                        Player.STATE_READY -> {
                            hasReachedReadyForCurrentVideo = true
                            pendingResumePositionMs = 0L
                            hideLoading()
                            updatePlaybackProgress()
                            updatePlayPauseButtonText()
                        }

                        Player.STATE_ENDED -> {
                            playNextVideo(autoAdvance = true)
                        }

                        Player.STATE_IDLE -> Unit
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updatePlayPauseButtonText()
                    updatePlaybackProgress()
                }

                override fun onPlayerError(error: PlaybackException) {
                    handlePlaybackError(error)
                }
            })
        }
        player = exoPlayer
        binding.playerView.player = exoPlayer
    }

    private fun initAdapters() {
        playlistAdapter = PlaylistAdapter(
            imageLoader = imageLoader,
            onVideoSelected = { index ->
                closePlaylist()
                playVideoAtIndex(index, showOsdHint = false)
            },
            onNearStartFocused = {
                loadPreviousVideosIfNeeded(currentSpaceId)
            },
            onNearEndFocused = {
                loadMoreVideosIfNeeded(currentSpaceId)
            }
        )
        binding.playlistRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = playlistAdapter
            itemAnimator = null
        }

        spaceAdapter = SpaceChannelAdapter(
            onPlayClick = { channel ->
                closeMenu()
                if (channel.mid != currentSpaceId || currentSpaceState().videos.isEmpty()) {
                    selectSpaceAndPlay(channel.mid)
                } else {
                    showOsd("当前正在播放：${channel.displayName()}")
                }
            },
            onDeleteClick = { channel ->
                handleDeleteSpace(channel)
            }
        )
        binding.spacesRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = spaceAdapter
            itemAnimator = null
        }
    }

    private fun initButtonListeners() {
        // Error recovery buttons
        binding.btnErrorRetry.setOnClickListener {
            val state = currentSpaceState()
            if (state.videos.isEmpty()) {
                loadSpacePlaylist(currentSpaceId, forceReload = true, restoreCheckpoint = true)
            } else {
                playVideoAtIndex(
                    index = state.currentIndex,
                    showOsdHint = false,
                    resumePositionMs = effectiveCurrentPositionMs()
                )
            }
        }
        binding.btnErrorOpenMenu.setOnClickListener {
            openMenu()
        }

        // Playlist top action buttons
        binding.btnPlaylistPlayPause.setOnClickListener {
            togglePlayPause()
        }
        binding.btnPlaylistOpenMenu.setOnClickListener {
            closePlaylist()
            openMenu()
        }

        // Menu: Add Space ID input + built-in TV numeric keypad
        binding.btnAddSpace.setOnClickListener {
            submitNewSpaceId()
        }
        binding.spaceIdInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                submitNewSpaceId()
                true
            } else {
                false
            }
        }

        val digitButtons = listOf(
            binding.key0 to "0",
            binding.key1 to "1",
            binding.key2 to "2",
            binding.key3 to "3",
            binding.key4 to "4",
            binding.key5 to "5",
            binding.key6 to "6",
            binding.key7 to "7",
            binding.key8 to "8",
            binding.key9 to "9"
        )
        for ((button, digit) in digitButtons) {
            button.setOnClickListener {
                val current = binding.spaceIdInput.text?.toString().orEmpty()
                if (current.length < 24) {
                    binding.spaceIdInput.setText(current + digit)
                    binding.spaceIdInput.setSelection(binding.spaceIdInput.text.length)
                }
            }
        }
        binding.keyBackspace.setOnClickListener {
            val current = binding.spaceIdInput.text?.toString().orEmpty()
            if (current.isNotEmpty()) {
                binding.spaceIdInput.setText(current.dropLast(1))
                binding.spaceIdInput.setSelection(binding.spaceIdInput.text.length)
            }
        }
        binding.keyClear.setOnClickListener {
            binding.spaceIdInput.setText("")
        }

        // Menu: QR Login & Account actions
        binding.btnRefreshQr.setOnClickListener {
            startQrLoginFlow()
        }
        binding.btnRefreshPlaylist.setOnClickListener {
            persistCurrentPlaybackState(commitSync = false)
            closeMenu()
            loadSpacePlaylist(currentSpaceId, forceReload = true, restoreCheckpoint = true)
        }
        binding.btnLogout.setOnClickListener {
            performLogout()
        }
        binding.btnCloseMenu.setOnClickListener {
            closeMenu()
        }
    }

    private fun bootstrapAndPlay() {
        showLoading("正在初始化 Bilibili 会话...")
        lifecycleScope.launch {
            try {
                val account = apiClient.ensureSessionInitialized(forceRefreshNav = true)
                updateAccountBadgeUi(account)
            } catch (_: Exception) {
                // Still proceed to fetch space playlist; fallback handles guest session
            }
            loadSpacePlaylist(currentSpaceId, forceReload = false, restoreCheckpoint = true)
        }
    }

    private fun currentSpaceState(mid: String = currentSpaceId): SpacePlaylistState {
        return spaceStates.getOrPut(mid) { SpacePlaylistState() }
    }

    private fun effectiveCurrentPositionMs(): Long {
        val exoPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        return if (hasReachedReadyForCurrentVideo) {
            lastKnownPositionMs = exoPos
            exoPos
        } else {
            maxOf(pendingResumePositionMs, lastKnownPositionMs)
        }
    }

    private fun persistCurrentPlaybackState(
        commitSync: Boolean = false,
        overridePositionMs: Long? = null
    ) {
        val video = currentVideo ?: return
        val spaceMid = currentVideoSpaceId ?: return
        val posMs = (overridePositionMs ?: effectiveCurrentPositionMs()).coerceAtLeast(0L)
        val exoDurationMs = player?.duration?.takeIf { it > 0L } ?: 0L
        val effectiveDurationSec = if (exoDurationMs > 0L) {
            (exoDurationMs / 1000L).toInt().coerceAtLeast(video.durationSeconds)
        } else {
            video.durationSeconds
        }
        val nowMs = System.currentTimeMillis()
        val checkpoint = PlaybackCheckpoint(
            spaceMid = spaceMid,
            bvid = video.bvid,
            aid = video.aid,
            cid = video.cid,
            title = video.title,
            coverUrl = video.coverUrl,
            durationSeconds = effectiveDurationSec,
            authorName = video.authorName,
            playCount = video.playCount,
            pubTime = video.pubTime,
            positionMs = posMs,
            updatedAtMs = nowMs
        )
        sessionStore.savePlaybackCheckpoint(checkpoint, commitSync = commitSync)
        lastPersistedBvid = video.bvid
        lastPersistedPositionMs = posMs
        lastPersistedAtMs = nowMs
    }

    private fun maybePersistPeriodicProgress() {
        val video = currentVideo ?: return
        if (!hasReachedReadyForCurrentVideo) return
        val posMs = effectiveCurrentPositionMs()
        val nowMs = System.currentTimeMillis()
        if (PlaybackResumeHelper.shouldPersistPeriodicProgress(
                lastSavedBvid = lastPersistedBvid,
                currentBvid = video.bvid,
                lastSavedPositionMs = lastPersistedPositionMs,
                currentPositionMs = posMs,
                lastSavedAtMs = lastPersistedAtMs,
                nowMs = nowMs
            )
        ) {
            persistCurrentPlaybackState(commitSync = false, overridePositionMs = posMs)
        }
    }

    private fun selectSpaceAndPlay(targetMid: String) {
        if (targetMid != currentSpaceId) {
            persistCurrentPlaybackState(commitSync = false)
            currentVideo = null
            currentVideoSpaceId = null
            currentStream = null
            hasReachedReadyForCurrentVideo = false
            pendingResumePositionMs = 0L
            lastKnownPositionMs = 0L
        }
        currentSpaceId = targetMid
        sessionStore.setCurrentSpaceId(targetMid)
        updateSpaceHeaderUi()

        val channel = sessionStore.getSpaces().find { it.mid == targetMid }
        showOsd("切换到空间：${channel?.displayName() ?: targetMid} ($targetMid)")
        showHudTemporary()

        val state = currentSpaceState(targetMid)
        if (state.videos.isNotEmpty()) {
            val checkpoint = sessionStore.getPlaybackCheckpoint(targetMid)
            val decision = PlaybackResumeHelper.resolveResumeInList(
                videos = state.videos,
                checkpoint = checkpoint,
                allowFallbackInsert = false
            )
            val targetIdx = if (decision.matchedCheckpoint) {
                decision.index
            } else {
                state.currentIndex.coerceIn(0, state.videos.lastIndex)
            }
            state.currentIndex = targetIdx
            refreshPlaylistAdapter()
            val resumePos = if (decision.matchedCheckpoint) decision.positionMs else 0L
            val resumeHint = if (resumePos > 0L) {
                "已切换到 ${channel?.displayName() ?: targetMid}，从 ${
                    SpaceIdParser.formatDuration((resumePos / 1000L).toInt())
                } 续播"
            } else {
                null
            }
            playVideoAtIndex(
                index = targetIdx,
                showOsdHint = false,
                resumePositionMs = resumePos,
                customOsdHint = resumeHint
            )
        } else {
            loadSpacePlaylist(targetMid, forceReload = false, restoreCheckpoint = true)
        }
    }

    private fun loadSpacePlaylist(
        mid: String,
        forceReload: Boolean,
        restoreCheckpoint: Boolean = true
    ) {
        loadSpaceJob?.cancel()
        loadMoreJob?.cancel()
        loadBeforeJob?.cancel()
        playVideoJob?.cancel()

        val state = if (forceReload) {
            SpacePlaylistState().also { spaceStates[mid] = it }
        } else {
            currentSpaceState(mid)
        }

        val checkpoint = if (restoreCheckpoint) sessionStore.getPlaybackCheckpoint(mid) else null
        val channel = sessionStore.getSpaces().find { it.mid == mid }
        showLoading("正在获取 ${channel?.displayName() ?: "UP主 $mid"} 的视频列表...")

        loadSpaceJob = lifecycleScope.launch {
            try {
                // Also resolve space name via card API in parallel if still default/blank
                launch {
                    try {
                        val card = apiClient.fetchSpaceCard(mid)
                        if (card != null) {
                            sessionStore.updateSpaceMetadata(mid, card.name, card.avatarUrl)
                            if (mid == currentSpaceId) {
                                updateSpaceHeaderUi()
                            }
                            if (isMenuVisible()) {
                                refreshSpaceListAdapter()
                            }
                        }
                    } catch (_: Exception) {
                        // Optional metadata enhancement
                    }
                }

                val page = apiClient.fetchSpaceVideos(
                    mid = mid,
                    page = 1,
                    lastOid = null,
                    preferMedialist = false
                )

                if (!page.spaceName.isNullOrBlank()) {
                    sessionStore.updateSpaceMetadata(mid, page.spaceName)
                }

                state.videos.clear()
                state.seenBvids.clear()
                for (video in page.videos) {
                    if (state.seenBvids.add(video.bvid)) {
                        state.videos.add(video)
                    }
                }
                state.currentIndex = 0
                state.nextPage = page.nextPage
                state.firstOid = state.videos.firstOrNull()?.aid
                state.nextOid = page.nextOid
                state.hasMore = page.hasMore
                state.hasMoreBefore = false
                state.usedMedialist = page.usedMedialist
                state.isLoadingMore = false
                state.isLoadingBefore = false

                // If resuming a video that is NOT on page 1, jump directly to its true position in
                // the UP's playlist using bidirectional medialist cursors (newer + older around aid)
                // so Up/Down keys and the Playlist drawer stay accurately positioned.
                if (checkpoint != null && checkpoint.bvid.isNotBlank() &&
                    checkpoint.bvid !in state.seenBvids
                ) {
                    if (mid != currentSpaceId) return@launch
                    showLoading("正在定位上次播放列表位置：${checkpoint.title.ifBlank { checkpoint.bvid }}...")

                    val anchored = try {
                        apiClient.fetchSpaceVideosAnchored(
                            mid = mid,
                            anchorBvid = checkpoint.bvid,
                            anchorAid = checkpoint.aid,
                            ps = 30
                        )
                    } catch (_: Exception) {
                        null
                    }

                    if (anchored != null && anchored.videos.isNotEmpty()) {
                        if (!anchored.spaceName.isNullOrBlank()) {
                            sessionStore.updateSpaceMetadata(mid, anchored.spaceName)
                        }
                        state.videos.clear()
                        state.seenBvids.clear()
                        for (video in anchored.videos) {
                            if (state.seenBvids.add(video.bvid)) {
                                state.videos.add(video)
                            }
                        }
                        state.currentIndex = anchored.anchorIndex.coerceIn(0, state.videos.lastIndex)
                        state.firstOid = state.videos.firstOrNull()?.aid
                        state.nextOid = state.videos.lastOrNull()?.aid
                        state.hasMoreBefore = anchored.hasMoreBefore
                        state.hasMore = anchored.hasMoreAfter
                        state.usedMedialist = true
                    } else if (state.hasMore) {
                        // Fallback: scan up to MAX_RESUME_LOOKUP_PAGES sequentially if anchor wasn't found
                        var pagesFetched = 1
                        while (pagesFetched < PlaybackResumeHelper.MAX_RESUME_LOOKUP_PAGES &&
                            checkpoint.bvid !in state.seenBvids && state.hasMore
                        ) {
                            if (mid != currentSpaceId) return@launch
                            try {
                                val nextPageResult = apiClient.fetchSpaceVideos(
                                    mid = mid,
                                    page = state.nextPage,
                                    lastOid = state.nextOid,
                                    preferMedialist = state.usedMedialist
                                )
                                var addedCount = 0
                                for (video in nextPageResult.videos) {
                                    if (state.seenBvids.add(video.bvid)) {
                                        state.videos.add(video)
                                        addedCount++
                                    }
                                }
                                state.nextPage = nextPageResult.nextPage
                                state.nextOid = nextPageResult.nextOid
                                state.usedMedialist = nextPageResult.usedMedialist
                                state.hasMore = nextPageResult.hasMore && addedCount > 0
                                pagesFetched++
                                if (addedCount == 0) break
                            } catch (_: Exception) {
                                break
                            }
                        }
                    }
                }

                if (mid != currentSpaceId) return@launch

                if (state.videos.isEmpty()) {
                    updateSpaceHeaderUi()
                    refreshPlaylistAdapter()
                    showError("该 Space ID ($mid) 暂无公开投稿视频")
                } else {
                    val decision = PlaybackResumeHelper.resolveResumeInList(
                        videos = state.videos,
                        checkpoint = checkpoint,
                        allowFallbackInsert = true
                    )
                    if (decision.insertedFallbackVideo && checkpoint != null) {
                        val fallbackVideo = checkpoint.toVideoItem()
                        if (state.seenBvids.add(fallbackVideo.bvid)) {
                            state.videos.add(0, fallbackVideo)
                        }
                    }

                    state.currentIndex = decision.index.coerceIn(0, state.videos.lastIndex)
                    updateSpaceHeaderUi()
                    refreshPlaylistAdapter()

                    val targetVideo = state.videos[state.currentIndex]
                    val resumeOsd = when {
                        decision.matchedCheckpoint && decision.positionMs > 0L -> {
                            "已从上次中断位置 ${
                                SpaceIdParser.formatDuration((decision.positionMs / 1000L).toInt())
                            } 续播：${targetVideo.title}"
                        }

                        decision.matchedCheckpoint &&
                            (state.currentIndex > 0 || state.hasMoreBefore || decision.insertedFallbackVideo) -> {
                            "已恢复至上次视频：${targetVideo.title}"
                        }

                        else -> null
                    }
                    playVideoAtIndex(
                        index = state.currentIndex,
                        showOsdHint = false,
                        resumePositionMs = decision.positionMs,
                        customOsdHint = resumeOsd
                    )
                }
            } catch (e: Exception) {
                if (mid != currentSpaceId) return@launch
                showError("获取播放列表失败：${e.message ?: "请检查网络"}")
            }
        }
    }

    private fun loadPreviousVideosIfNeeded(mid: String, onLoaded: ((Int) -> Unit)? = null) {
        val state = currentSpaceState(mid)
        if (!state.hasMoreBefore || state.isLoadingBefore) {
            onLoaded?.invoke(0)
            return
        }
        val anchorOid = state.firstOid ?: state.videos.firstOrNull()?.aid ?: 0L
        if (anchorOid <= 0L) {
            state.hasMoreBefore = false
            onLoaded?.invoke(0)
            return
        }

        state.isLoadingBefore = true
        loadBeforeJob = lifecycleScope.launch {
            var prependedCount = 0
            try {
                val page = apiClient.fetchSpaceVideosBefore(
                    mid = mid,
                    firstOid = anchorOid,
                    ps = 30
                )
                val newItems = page.videos.filter { it.bvid.isNotBlank() && it.bvid !in state.seenBvids }
                if (newItems.isNotEmpty()) {
                    for (video in newItems) {
                        state.seenBvids.add(video.bvid)
                    }
                    state.videos.addAll(0, newItems)
                    state.currentIndex += newItems.size
                    state.firstOid = state.videos.firstOrNull()?.aid
                    state.hasMoreBefore = page.hasMore
                    prependedCount = newItems.size

                    if (mid == currentSpaceId) {
                        playlistAdapter.prependItems(newItems, state.currentIndex, state.hasMoreBefore)
                        updatePlaylistHeaderSubtitle()
                        updateVideoHudInfo()
                    }
                } else {
                    state.hasMoreBefore = false
                    if (mid == currentSpaceId) {
                        playlistAdapter.setHasMoreBefore(false)
                        updatePlaylistHeaderSubtitle()
                        updateVideoHudInfo()
                    }
                }
            } catch (_: Exception) {
                // Non-fatal upward pagination error; user can retry pressing Up
            } finally {
                state.isLoadingBefore = false
            }
            onLoaded?.invoke(prependedCount)
        }
    }

    private fun loadMoreVideosIfNeeded(mid: String, onLoaded: (() -> Unit)? = null) {
        val state = currentSpaceState(mid)
        if (!state.hasMore || state.isLoadingMore) {
            onLoaded?.invoke()
            return
        }
        state.isLoadingMore = true
        loadMoreJob = lifecycleScope.launch {
            try {
                val page = apiClient.fetchSpaceVideos(
                    mid = mid,
                    page = state.nextPage,
                    lastOid = state.nextOid,
                    preferMedialist = state.usedMedialist
                )
                val addedItems = mutableListOf<VideoItem>()
                for (video in page.videos) {
                    if (state.seenBvids.add(video.bvid)) {
                        state.videos.add(video)
                        addedItems.add(video)
                    }
                }
                state.nextPage = page.nextPage
                state.nextOid = page.nextOid
                state.usedMedialist = page.usedMedialist
                state.hasMore = page.hasMore && addedItems.isNotEmpty()
                if (mid == currentSpaceId) {
                    playlistAdapter.appendItems(addedItems)
                    updatePlaylistHeaderSubtitle()
                    updateVideoHudInfo()
                }
                onLoaded?.invoke()
            } catch (_: Exception) {
                // Non-fatal pagination error; user can retry scrolling
            } finally {
                state.isLoadingMore = false
            }
        }
    }

    private fun playVideoAtIndex(
        index: Int,
        showOsdHint: Boolean,
        resumePositionMs: Long = 0L,
        customOsdHint: String? = null
    ) {
        val state = currentSpaceState()
        if (state.videos.isEmpty()) return
        val safeIndex = index.coerceIn(0, state.videos.lastIndex)
        state.currentIndex = safeIndex

        val video = state.videos[safeIndex]
        val safeResumeMs = resumePositionMs.coerceAtLeast(0L)
        currentVideo = video
        currentVideoSpaceId = currentSpaceId
        currentStream = null
        currentStreamUrlAttempt = 0
        activeQualityLabel = ""
        pendingResumePositionMs = safeResumeMs
        lastKnownPositionMs = safeResumeMs
        hasReachedReadyForCurrentVideo = false

        persistCurrentPlaybackState(commitSync = false, overridePositionMs = safeResumeMs)

        playlistAdapter.updatePlayingIndex(safeIndex)
        updateVideoHudInfo()
        showHudTemporary()

        if (!customOsdHint.isNullOrBlank()) {
            showOsd(customOsdHint, durationMs = 3200L)
        } else if (showOsdHint) {
            val prefix = if (state.hasMoreBefore) {
                "正在播放"
            } else {
                "正在播放 (${safeIndex + 1}/${state.videos.size})"
            }
            showOsd("$prefix：${video.title}")
        }

        if (safeIndex <= 5 && state.hasMoreBefore) {
            loadPreviousVideosIfNeeded(currentSpaceId)
        }
        if (safeIndex >= state.videos.size - 5) {
            loadMoreVideosIfNeeded(currentSpaceId)
        }

        playVideoJob?.cancel()
        showLoading("正在解析播放地址：${video.title}")

        playVideoJob = lifecycleScope.launch {
            try {
                val stream = apiClient.resolveVideoStream(video)
                if (currentVideo?.bvid != video.bvid) return@launch
                currentStream = stream
                currentStreamUrlAttempt = 0
                startExoPlayerStream(video, stream, urlIndex = 0, startPositionMs = safeResumeMs)
            } catch (e: Exception) {
                if (currentVideo?.bvid != video.bvid) return@launch
                showError("视频解析失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private fun startExoPlayerStream(
        video: VideoItem,
        stream: PlayStreamInfo,
        urlIndex: Int,
        startPositionMs: Long = 0L
    ) {
        val exoPlayer = player ?: return
        val safeStartMs = startPositionMs.coerceAtLeast(0L)
        pendingResumePositionMs = safeStartMs
        lastKnownPositionMs = safeStartMs
        hasReachedReadyForCurrentVideo = false

        val dataSourceFactory = OkHttpDataSource.Factory(apiClient.mediaOkHttpClient)
            .setDefaultRequestProperties(apiClient.buildMediaHeaders(video.bvid))
        val mediaSourceFactory = ProgressiveMediaSource.Factory(dataSourceFactory)

        val mediaSource = when (stream) {
            is PlayStreamInfo.Dash -> {
                val vUrl = stream.videoUrls.getOrNull(urlIndex) ?: stream.videoUrls.first()
                val aUrl = stream.audioUrls.getOrNull(urlIndex) ?: stream.audioUrls.first()
                val videoSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(vUrl))
                val audioSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(aUrl))
                activeQualityLabel = "${stream.qualityDesc} ${stream.codecLabel}"
                MergingMediaSource(videoSource, audioSource)
            }

            is PlayStreamInfo.Progressive -> {
                val url = stream.urls.getOrNull(urlIndex) ?: stream.urls.first()
                activeQualityLabel = "${stream.qualityDesc} MP4"
                mediaSourceFactory.createMediaSource(MediaItem.fromUri(url))
            }
        }

        updateAccountBadgeUi(apiClient.currentAccount)
        exoPlayer.stop()
        if (safeStartMs > 0L) {
            exoPlayer.setMediaSource(mediaSource, safeStartMs)
        } else {
            exoPlayer.setMediaSource(mediaSource)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val video = currentVideo
        val stream = currentStream
        val resumePos = effectiveCurrentPositionMs()
        if (video != null && stream != null) {
            val maxUrls = when (stream) {
                is PlayStreamInfo.Dash -> maxOf(stream.videoUrls.size, stream.audioUrls.size)
                is PlayStreamInfo.Progressive -> stream.urls.size
            }
            val nextAttempt = currentStreamUrlAttempt + 1
            if (nextAttempt < maxUrls) {
                currentStreamUrlAttempt = nextAttempt
                showLoading("主节点异常，正在切换备用线路...")
                startExoPlayerStream(
                    video = video,
                    stream = stream,
                    urlIndex = nextAttempt,
                    startPositionMs = resumePos
                )
                return
            }
            val fallback = stream.fallback
            if (fallback != null) {
                currentStream = fallback
                currentStreamUrlAttempt = 0
                showLoading("正在切换备用播放格式 (${fallback.qualityDesc})...")
                startExoPlayerStream(
                    video = video,
                    stream = fallback,
                    urlIndex = 0,
                    startPositionMs = resumePos
                )
                return
            }
        }
        persistCurrentPlaybackState(commitSync = true, overridePositionMs = resumePos)
        showError("播放出错 (${error.errorCodeName})，请按确认重试或切换视频")
    }

    private fun playPreviousVideo() {
        val state = currentSpaceState()
        if (state.videos.isEmpty()) return
        if (state.currentIndex > 0) {
            playVideoAtIndex(state.currentIndex - 1, showOsdHint = true)
            return
        }
        if (state.hasMoreBefore) {
            showOsd("正在加载更新的视频...")
            loadPreviousVideosIfNeeded(currentSpaceId) { addedCount ->
                val updated = currentSpaceState()
                if (addedCount > 0 && updated.currentIndex > 0) {
                    playVideoAtIndex(updated.currentIndex - 1, showOsdHint = true)
                } else {
                    showOsd("已经是最新（第一个）视频")
                    showHudTemporary()
                }
            }
        } else {
            showOsd("已经是最新（第一个）视频")
            showHudTemporary()
        }
    }

    private fun playNextVideo(autoAdvance: Boolean = false) {
        val state = currentSpaceState()
        if (state.videos.isEmpty()) return
        val nextIndex = state.currentIndex + 1
        if (nextIndex < state.videos.size) {
            playVideoAtIndex(nextIndex, showOsdHint = !autoAdvance)
        } else if (state.hasMore) {
            showOsd("正在加载更多视频...")
            loadMoreVideosIfNeeded(currentSpaceId) {
                val updated = currentSpaceState()
                if (nextIndex < updated.videos.size) {
                    playVideoAtIndex(nextIndex, showOsdHint = !autoAdvance)
                } else if (autoAdvance && updated.videos.isNotEmpty()) {
                    playVideoAtIndex(0, showOsdHint = true)
                } else {
                    showOsd("已经是最后一个视频")
                }
            }
        } else if (autoAdvance) {
            showOsd("播放列表已播完，从头循环播放")
            if (state.hasMoreBefore) {
                loadSpacePlaylist(currentSpaceId, forceReload = true, restoreCheckpoint = false)
            } else {
                playVideoAtIndex(0, showOsdHint = false)
            }
        } else {
            showOsd("已经是最后一个视频")
            showHudTemporary()
        }
    }

    private fun switchSpace(delta: Int) {
        val spaces = sessionStore.getSpaces()
        if (spaces.size <= 1) {
            showOsd("当前仅有 1 个 Space ID，按「菜单键」可添加更多")
            showHudTemporary()
            return
        }
        val currentIdx = spaces.indexOfFirst { it.mid == currentSpaceId }.coerceAtLeast(0)
        val nextIdx = (currentIdx + delta + spaces.size) % spaces.size
        selectSpaceAndPlay(spaces[nextIdx].mid)
    }

    private fun togglePlayPause() {
        val exoPlayer = player ?: return
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
            persistCurrentPlaybackState(commitSync = false)
            showOsd("已暂停")
        } else {
            exoPlayer.play()
            showOsd("继续播放")
        }
        showHudTemporary()
        updatePlayPauseButtonText()
    }

    // region Playlist Overlay

    private fun isPlaylistVisible(): Boolean = binding.playlistOverlay.visibility == View.VISIBLE

    private fun openPlaylist() {
        val state = currentSpaceState()
        if (state.videos.isEmpty()) {
            showOsd("播放列表为空，请稍候或按菜单键管理空间")
            return
        }
        hideHud()
        refreshPlaylistAdapter()
        updatePlayPauseButtonText()
        binding.playlistOverlay.visibility = View.VISIBLE

        val targetIndex = state.currentIndex.coerceIn(0, state.videos.lastIndex)
        focusPlaylistItem(targetIndex, retriesLeft = 5)
    }

    private fun focusPlaylistItem(targetIndex: Int, retriesLeft: Int) {
        if (!isPlaylistVisible()) return
        binding.playlistRecyclerView.post {
            if (!isPlaylistVisible()) return@post
            val lm = binding.playlistRecyclerView.layoutManager as? LinearLayoutManager
            lm?.scrollToPositionWithOffset(targetIndex, 120)
            binding.playlistRecyclerView.postOnAnimation {
                if (!isPlaylistVisible()) return@postOnAnimation
                val holder = binding.playlistRecyclerView.findViewHolderForAdapterPosition(targetIndex)
                if (holder != null) {
                    holder.itemView.requestFocus()
                } else if (retriesLeft > 0) {
                    focusPlaylistItem(targetIndex, retriesLeft - 1)
                } else {
                    binding.playlistRecyclerView.requestFocus()
                }
            }
        }
    }

    private fun closePlaylist() {
        binding.playlistOverlay.visibility = View.GONE
        showHudTemporary()
    }

    private fun refreshPlaylistAdapter() {
        val state = currentSpaceState()
        updatePlaylistHeaderSubtitle()
        playlistAdapter.submitData(state.videos, state.currentIndex, state.hasMoreBefore)
    }

    private fun updatePlaylistHeaderSubtitle() {
        val state = currentSpaceState()
        val channel = sessionStore.getSpaces().find { it.mid == currentSpaceId }
        binding.playlistHeaderTitle.text = channel?.displayName() ?: "播放列表"
        val moreHint = if (state.hasMore) "+" else ""
        binding.playlistHeaderSubtitle.text = if (state.hasMoreBefore) {
            "Space ID: $currentSpaceId · 已定位续播附近 ${state.videos.size}$moreHint 个视频（上下翻页可继续加载）"
        } else {
            "Space ID: $currentSpaceId · 已加载 ${state.videos.size}$moreHint 个视频"
        }
    }

    private fun updatePlayPauseButtonText() {
        val playing = player?.isPlaying == true
        binding.btnPlaylistPlayPause.text = if (playing) "暂停" else "继续"
    }

    // endregion

    // region Menu Overlay (Space ID Manager + Bilibili QR Login)

    private fun isMenuVisible(): Boolean = binding.menuOverlay.visibility == View.VISIBLE

    private fun openMenu() {
        hideHud()
        binding.playlistOverlay.visibility = View.GONE
        binding.addSpaceStatus.visibility = View.GONE
        refreshSpaceListAdapter()
        updateMenuAccountPanel(apiClient.currentAccount)

        binding.menuOverlay.visibility = View.VISIBLE
        binding.menuOverlay.post {
            // Focus on keypad "1" or close/add button instead of EditText so IME doesn't immediately obscure TV screen
            binding.key1.requestFocus()
        }

        if (!apiClient.currentAccount.isLoggedIn) {
            startQrLoginFlow()
        }
    }

    private fun closeMenu() {
        qrLoginJob?.cancel()
        qrLoginJob = null
        binding.menuOverlay.visibility = View.GONE
        showHudTemporary()
    }

    private fun refreshSpaceListAdapter() {
        val spaces = sessionStore.getSpaces()
        binding.spacesListHeader.text = "已添加的空间（${spaces.size}）· 左右键可快速切换"
        spaceAdapter.submitData(spaces, currentSpaceId)
        updateSpaceHeaderUi()
    }

    private fun submitNewSpaceId() {
        val raw = binding.spaceIdInput.text?.toString().orEmpty()
        val mid = SpaceIdParser.extractSpaceId(raw)
        if (mid == null) {
            showAddSpaceStatus("请输入有效的数字 Space ID 或 B 站空间链接", isError = true)
            return
        }

        val existing = sessionStore.getSpaces().find { it.mid == mid }
        if (existing != null) {
            showAddSpaceStatus("该 Space ID 已存在：${existing.displayName()} ($mid)", isError = false)
            return
        }

        addSpaceJob?.cancel()
        showAddSpaceStatus("正在查询 Space ID $mid 的 UP 主信息...", isError = false)
        binding.btnAddSpace.isEnabled = false

        addSpaceJob = lifecycleScope.launch {
            try {
                val card = try {
                    apiClient.fetchSpaceCard(mid)
                } catch (_: Exception) {
                    null
                }
                val newChannel = card ?: SpaceChannel(mid = mid, name = "UP主 $mid")
                sessionStore.addSpace(newChannel)
                binding.spaceIdInput.setText("")
                refreshSpaceListAdapter()
                showAddSpaceStatus(
                    "已添加：${newChannel.displayName()} ($mid)，可点击「切换」或关闭后用左右键切换",
                    isError = false
                )
            } finally {
                binding.btnAddSpace.isEnabled = true
            }
        }
    }

    private fun handleDeleteSpace(channel: SpaceChannel) {
        val currentSpaces = sessionStore.getSpaces()
        if (currentSpaces.size <= 1) {
            showAddSpaceStatus("至少需要保留 1 个 Bilibili Space ID", isError = true)
            return
        }
        val wasCurrent = channel.mid == currentSpaceId
        val remaining = sessionStore.removeSpace(channel.mid)
        spaceStates.remove(channel.mid)

        if (wasCurrent && remaining.isNotEmpty()) {
            currentVideo = null
            currentVideoSpaceId = null
            currentStream = null
            hasReachedReadyForCurrentVideo = false
            pendingResumePositionMs = 0L
            lastKnownPositionMs = 0L
            currentSpaceId = remaining.first().mid
            sessionStore.setCurrentSpaceId(currentSpaceId)
            refreshSpaceListAdapter()
            showAddSpaceStatus("已删除 ${channel.displayName()}，已切换到 ${remaining.first().displayName()}", isError = false)
            loadSpacePlaylist(currentSpaceId, forceReload = false, restoreCheckpoint = true)
        } else {
            refreshSpaceListAdapter()
            showAddSpaceStatus("已删除：${channel.displayName()} (${channel.mid})", isError = false)
        }
    }

    private fun showAddSpaceStatus(message: String, isError: Boolean) {
        binding.addSpaceStatus.visibility = View.VISIBLE
        binding.addSpaceStatus.text = message
        binding.addSpaceStatus.setTextColor(
            ContextCompat.getColor(this, if (isError) R.color.tv_danger else R.color.bili_blue)
        )
    }

    private fun updateMenuAccountPanel(account: UserAccount) {
        updateAccountBadgeUi(account)
        if (account.isLoggedIn) {
            binding.loginQrContainer.visibility = View.GONE
            binding.loggedInContainer.visibility = View.VISIBLE
            binding.accountNameText.text = account.uname.ifBlank { "Bilibili 用户" }
            val vipText = if (account.isVip) "大会员" else "正式会员"
            binding.accountDetailText.text = "UID: ${account.mid} · $vipText"
            if (account.avatarUrl.isNotBlank()) {
                binding.accountAvatarImage.load(account.avatarUrl, imageLoader) {
                    transformations(CircleCropTransformation())
                }
            }
        } else {
            binding.loginQrContainer.visibility = View.VISIBLE
            binding.loggedInContainer.visibility = View.GONE
        }
    }

    private fun startQrLoginFlow() {
        qrLoginJob?.cancel()
        binding.qrLoadingSpinner.visibility = View.VISIBLE
        binding.qrCodeImageView.setImageDrawable(null)
        binding.qrStatusText.setTextColor(ContextCompat.getColor(this, R.color.tv_text_primary))
        binding.qrStatusText.text = "正在生成登录二维码..."

        qrLoginJob = lifecycleScope.launch {
            try {
                val session = apiClient.generateLoginQrCode()
                val bitmap = withContext(Dispatchers.Default) {
                    QrCodeGenerator.generateBitmap(session.url, 420)
                }
                binding.qrLoadingSpinner.visibility = View.GONE
                binding.qrCodeImageView.setImageBitmap(bitmap)
                binding.qrStatusText.text = getString(R.string.qr_waiting_scan)

                while (isActive && isMenuVisible()) {
                    delay(2000L)
                    when (val result = apiClient.pollLoginQrCode(session.qrcodeKey)) {
                        QrPollResult.WaitingScan -> {
                            binding.qrStatusText.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.tv_text_primary)
                            )
                            binding.qrStatusText.text = getString(R.string.qr_waiting_scan)
                        }

                        QrPollResult.ScannedWaitingConfirm -> {
                            binding.qrStatusText.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.bili_blue)
                            )
                            binding.qrStatusText.text = getString(R.string.qr_scanned_confirm)
                        }

                        QrPollResult.Expired -> {
                            binding.qrStatusText.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.tv_danger)
                            )
                            binding.qrStatusText.text = getString(R.string.qr_expired)
                            break
                        }

                        is QrPollResult.Success -> {
                            binding.qrStatusText.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.tv_success)
                            )
                            binding.qrStatusText.text = getString(R.string.qr_login_success)
                            val account = apiClient.currentAccount
                            updateMenuAccountPanel(account)
                            showOsd("登录成功：${account.uname}，正在升级高清画质！")

                            // Re-resolve current video at higher quality while preserving playback position
                            val resumePos = effectiveCurrentPositionMs()
                            val state = currentSpaceState()
                            if (state.videos.isNotEmpty()) {
                                playVideoAtIndex(
                                    index = state.currentIndex,
                                    showOsdHint = false,
                                    resumePositionMs = resumePos
                                )
                            } else {
                                loadSpacePlaylist(currentSpaceId, forceReload = true, restoreCheckpoint = true)
                            }
                            break
                        }

                        is QrPollResult.Error -> {
                            binding.qrStatusText.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.tv_danger)
                            )
                            binding.qrStatusText.text = "扫码状态检查异常：${result.message}"
                        }
                    }
                }
            } catch (e: Exception) {
                binding.qrLoadingSpinner.visibility = View.GONE
                binding.qrStatusText.setTextColor(
                    ContextCompat.getColor(this@MainActivity, R.color.tv_danger)
                )
                binding.qrStatusText.text = "生成二维码失败：${e.message ?: "请检查网络"}"
            }
        }
    }

    private fun performLogout() {
        lifecycleScope.launch {
            val account = apiClient.logout()
            updateMenuAccountPanel(account)
            showOsd("已退出 Bilibili 登录")
            if (isMenuVisible()) {
                startQrLoginFlow()
            }
        }
    }

    // endregion

    // region HUD / Loading / OSD Helpers

    private fun updateSpaceHeaderUi() {
        val spaces = sessionStore.getSpaces()
        val idx = spaces.indexOfFirst { it.mid == currentSpaceId }.coerceAtLeast(0)
        val channel = spaces.getOrNull(idx) ?: SpaceChannel(currentSpaceId)
        binding.hudSpaceBadge.text = "${channel.displayName()} · ${channel.mid}"
        binding.hudSpacePager.text = "空间 ${idx + 1} / ${spaces.size}"
    }

    private fun updateAccountBadgeUi(account: UserAccount) {
        val qualityPart = if (activeQualityLabel.isNotBlank()) "$activeQualityLabel · " else ""
        binding.hudQualityAccountBadge.text = if (account.isLoggedIn) {
            "${qualityPart}已登录 ${account.uname}"
        } else {
            "${qualityPart}未登录（按菜单扫码解锁1080P+）"
        }
    }

    private fun updateVideoHudInfo() {
        val state = currentSpaceState()
        val video = state.videos.getOrNull(state.currentIndex)
        if (video == null) {
            binding.hudVideoTitle.text = "暂无视频"
            binding.hudVideoMeta.text = ""
            return
        }
        binding.hudVideoTitle.text = video.title
        val moreHint = if (state.hasMore) "+" else ""
        val playStatus = if (player?.isPlaying == true) "播放中" else "已暂停"
        binding.hudVideoMeta.text = if (state.hasMoreBefore) {
            "已定位续播队列（当前窗口 ${state.currentIndex + 1} / ${state.videos.size}$moreHint）  ·  $playStatus"
        } else {
            "第 ${state.currentIndex + 1} / ${state.videos.size}$moreHint 个视频  ·  $playStatus"
        }
    }

    private fun updatePlaybackProgress() {
        val exoPlayer = player ?: return
        val durationMs = exoPlayer.duration.takeIf { it > 0L }
            ?: ((currentVideo?.durationSeconds ?: 0) * 1000L)
        val positionMs = effectiveCurrentPositionMs()
        val bufferedMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)

        if (durationMs > 0L) {
            val progress = ((positionMs * 1000L) / durationMs).toInt().coerceIn(0, 1000)
            val secondary = ((bufferedMs * 1000L) / durationMs).toInt().coerceIn(0, 1000)
            binding.hudProgressBar.progress = progress
            binding.hudProgressBar.secondaryProgress = secondary
            binding.hudTimeText.text =
                "${SpaceIdParser.formatDuration((positionMs / 1000L).toInt())} / ${
                    SpaceIdParser.formatDuration((durationMs / 1000L).toInt())
                }"
        } else {
            binding.hudProgressBar.progress = 0
            binding.hudTimeText.text = "00:00 / 00:00"
        }
        updateVideoHudInfo()
        maybePersistPeriodicProgress()
    }

    private fun showHudTemporary(durationMs: Long = 4500L) {
        if (isMenuVisible() || isPlaylistVisible()) return
        binding.hudOverlay.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideHudRunnable)
        uiHandler.postDelayed(hideHudRunnable, durationMs)
    }

    private fun hideHud() {
        uiHandler.removeCallbacks(hideHudRunnable)
        binding.hudOverlay.visibility = View.GONE
    }

    private fun showLoading(message: String) {
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingSpinner.visibility = View.VISIBLE
        binding.errorActionsRow.visibility = View.GONE
        binding.loadingMessage.text = message
    }

    private fun hideLoading() {
        binding.loadingOverlay.visibility = View.GONE
        binding.errorActionsRow.visibility = View.GONE
    }

    private fun showError(message: String) {
        binding.loadingOverlay.visibility = View.VISIBLE
        binding.loadingSpinner.visibility = View.GONE
        binding.errorActionsRow.visibility = View.VISIBLE
        binding.loadingMessage.text = message
        binding.btnErrorRetry.post {
            binding.btnErrorRetry.requestFocus()
        }
    }

    private fun showOsd(message: String, durationMs: Long = 2400L) {
        binding.osdBanner.text = message
        binding.osdBanner.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideOsdRunnable)
        uiHandler.postDelayed(hideOsdRunnable, durationMs)
    }

    // endregion

    // region Android TV Remote Control Key Handling

    private fun isMenuTriggerKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_MENU ||
            keyCode == KeyEvent.KEYCODE_SETTINGS ||
            keyCode == KeyEvent.KEYCODE_INFO ||
            keyCode == KeyEvent.KEYCODE_BOOKMARK ||
            keyCode == KeyEvent.KEYCODE_MEDIA_TOP_MENU ||
            keyCode == KeyEvent.KEYCODE_M
    }

    private fun isConfirmKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action

        // Swallow trailing repeat/UP events after a long-press DPAD_CENTER opened the Menu
        if (isConfirmKey(keyCode) && centerLongPressTriggered) {
            if (action == KeyEvent.ACTION_UP) {
                centerLongPressTriggered = false
                centerKeyDownPending = false
            }
            return true
        }

        // 1. Menu overlay active
        if (isMenuVisible()) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_UP) {
                    closeMenu()
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    closeMenu()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // 2. Playlist overlay active
        if (isPlaylistVisible()) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_UP) {
                    closePlaylist()
                }
                return true
            }
            if (isMenuTriggerKey(keyCode)) {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    closePlaylist()
                    openMenu()
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE
            ) {
                if (action == KeyEvent.ACTION_DOWN) togglePlayPause()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // 3. Error recovery buttons visible: let D-Pad focus the Retry / Menu buttons
        if (binding.errorActionsRow.visibility == View.VISIBLE) {
            if (isMenuTriggerKey(keyCode)) {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    openMenu()
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_UP) handleBackExit()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // 4. Full-screen playback mode: direct TV remote shortcuts
        when {
            // Confirm key: tap opens Playlist; long-press opens Menu (fallback for minimal remotes)
            isConfirmKey(keyCode) -> {
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        centerKeyDownPending = true
                        centerLongPressTriggered = false
                        uiHandler.removeCallbacks(centerLongPressRunnable)
                        uiHandler.postDelayed(centerLongPressRunnable, 650L)
                    }
                } else if (action == KeyEvent.ACTION_UP) {
                    uiHandler.removeCallbacks(centerLongPressRunnable)
                    val shouldOpenPlaylist = centerKeyDownPending && !centerLongPressTriggered
                    centerKeyDownPending = false
                    centerLongPressTriggered = false
                    if (shouldOpenPlaylist) {
                        openPlaylist()
                    }
                }
                return true
            }

            // Up key: Previous video
            keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                keyCode == KeyEvent.KEYCODE_CHANNEL_UP ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    playPreviousVideo()
                }
                return true
            }

            // Down key: Next video
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN ||
                keyCode == KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    playNextVideo(autoAdvance = false)
                }
                return true
            }

            // Left key: Previous added Bilibili Space ID
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    switchSpace(-1)
                }
                return true
            }

            // Right key: Next added Bilibili Space ID
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    switchSpace(+1)
                }
                return true
            }

            // Menu key: Open Space ID Manager & QR Code Login
            isMenuTriggerKey(keyCode) -> {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    openMenu()
                }
                return true
            }

            // Media Play / Pause keys
            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                keyCode == KeyEvent.KEYCODE_SPACE -> {
                if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    togglePlayPause()
                }
                return true
            }

            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (action == KeyEvent.ACTION_DOWN) {
                    player?.play()
                    showOsd("继续播放")
                    showHudTemporary()
                }
                return true
            }

            keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (action == KeyEvent.ACTION_DOWN) {
                    player?.pause()
                    persistCurrentPlaybackState(commitSync = false)
                    showOsd("已暂停")
                    showHudTemporary()
                }
                return true
            }

            keyCode == KeyEvent.KEYCODE_BACK -> {
                if (action == KeyEvent.ACTION_UP) {
                    if (binding.hudOverlay.visibility == View.VISIBLE) {
                        hideHud()
                    } else {
                        handleBackExit()
                    }
                }
                return true
            }
        }

        return super.dispatchKeyEvent(event)
    }

    private fun handleBackExit() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressMs < 2000L) {
            persistCurrentPlaybackState(commitSync = true)
            finish()
        } else {
            lastBackPressMs = now
            showOsd("再按一次返回键退出应用", durationMs = 2000L)
        }
    }

    // endregion
}
