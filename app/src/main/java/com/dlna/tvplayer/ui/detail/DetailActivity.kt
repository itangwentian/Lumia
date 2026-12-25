package com.dlna.tvplayer.ui.detail

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.TransitionDrawable
import android.os.Build
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.core.content.ContextCompat
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.cover.CoverRecord
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.cover.CoverTarget
import com.dlna.tvplayer.cover.CoverTargets
import com.dlna.tvplayer.databinding.ActivityDetailBinding
import com.dlna.tvplayer.databinding.ItemReviewCardBinding
import com.dlna.tvplayer.metadata.MediaMetadata
import com.dlna.tvplayer.metadata.MediaReview
import com.dlna.tvplayer.playback.PlaybackProgress
import com.dlna.tvplayer.ui.MediaTitleUi
import com.dlna.tvplayer.ui.MiniPlayerHost
import com.dlna.tvplayer.ui.home.CoverQuery
import com.dlna.tvplayer.ui.home.CoverRequest
import com.dlna.tvplayer.ui.home.HomeListBuilder
import com.dlna.tvplayer.ui.home.PosterLoader
import com.dlna.tvplayer.ui.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 影视详情 v2：沉浸式大图详情 + 两列影评网格 + 长评阅读层。
 *
 * 详情页根节点持有焦点，方向键与确认键全部由页面按状态分发；播放提示只是装饰，
 * 确认键直接调用既有播放入口（含续播）。下键进入影评瀑布流（卡片始终显示全文，
 * 方向键浏览并自动滚动），首行上键回到详情。跨屏切换后需松开方向键才会继续导航。
 */
class DetailActivity : ComponentActivity() {

    private enum class Screen { DETAIL, REVIEWS }

    private enum class LoadState { LOADING, READY, FAILED }

    /** 进入屏保前用户最初打开的影片信息，用于返回键恢复。 */
    private data class OriginSnapshot(
        val mediaId: Long,
        val rawFileName: String,
        val fallbackTitle: String,
        val durationMs: Long?,
        val media: StoredMedia?,
    )

    private lateinit var binding: ActivityDetailBinding
    private lateinit var miniPlayerHost: MiniPlayerHost
    private lateinit var posterLoader: PosterLoader
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container by lazy { (application as TvPlayerApp).container }

    private var mediaId = 0L
    /** 进入详情页时最初打开的影片，用于返回首页时判断是否发生过左右键切换。 */
    private var originMediaId = 0L
    private var rawFileName = ""
    private var fallbackTitle = ""
    private var durationMs: Long? = null
    private var request: CoverRequest? = null

    private var screen = Screen.DETAIL
    private var loadState = LoadState.LOADING
    private var reviews: List<MediaReview> = emptyList()
    private var reviewsRefreshing = false
    private var currentMeta: MediaMetadata? = null
    private var reviewsLoadingMore = false
    private var reviewsExhausted = false

    private var displayTitle = ""
    private var reviewSelected = 0
    private var lastReviewIndex = 0
    private val reviewCardBindings = ArrayList<ItemReviewCardBinding>()
    private val reviewCardIds = ArrayList<String>()
    private var reviewCardsDirty = true
    private var confirmPending = false
    private var releaseLatchKey = 0

    private var resumeAvailable = false
    private var playLaunching = false

    private var coverMediaKey: String? = null
    private var loadedBackdropUrl: String? = null
    private var backdropUrls: List<String> = emptyList()
    private var backdropSlideJob: Job? = null
    private var currentBackdropBitmap: Bitmap? = null
    private var activityStarted = false

    private var directorySiblings: List<StoredMedia> = emptyList()
    private var metadataJob: Job? = null
    private var savedCoverJob: Job? = null
    private var playStateJob: Job? = null

    private var screensaverActive = false
    private var screensaverJob: Job? = null
    private var idleJob: Job? = null
    private var detailSwitchJob: Job? = null
    private var detailSwitchInProgress = false
    private val screensaverPicker = PosterScreensaverPolicy.Picker()
    private var screensaverGroup: List<StoredMedia> = emptyList()
    private var originSnapshot: OriginSnapshot? = null
    private var activityResumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveMode()
        applyDesignMetrics()

        posterLoader = PosterLoader(
            cache = container.mediaCache,
            metadataRepository = container.mediaMetadata,
            coverStore = container.coverStore,
        )
        miniPlayerHost = MiniPlayerHost(this, binding.miniPlayer, container.playback)

        mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, 0L)
        originMediaId = mediaId
        rawFileName = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty()
        fallbackTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L).takeIf { it > 0L }
        request = CoverQuery.fromTitle(rawFileName.ifBlank { fallbackTitle }, durationMs,
            intent.getStringExtra(EXTRA_CACHE_KEY)?.startsWith("adult:") == true,
        )

        initBrand()
        renderTitle(null)
        updatePlayPrompt()
        binding.detailRoot.setOnClickListener { playCurrent() }
        binding.detailRoot.post { binding.detailRoot.requestFocus() }

        onBackPressedDispatcher.addCallback(this) { handleBack() }

        observeCoverUpdates()
        loadSavedCover()
        refreshPlayState()
        renderReviews()
        loadMetadata()
        loadDirectorySiblings()
    }

    // ---------------- 按键契约 ----------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return super.dispatchKeyEvent(event)
        }

        if (screensaverActive) {
            return handleScreensaverKey(event) || super.dispatchKeyEvent(event)
        }
        noteUserInteraction()

        // 切屏那一次按住的键：只拦长按产生的重复事件，松开后再导航；
        // 新的一次点按（repeatCount=0）视为已松开，避免抬起事件丢失后卡住一次按键。
        if (releaseLatchKey != 0 && code == releaseLatchKey) {
            if (action == KeyEvent.ACTION_UP || event.repeatCount == 0) {
                releaseLatchKey = 0
            } else {
                return true
            }
        }

        if (isBackKey(code)) {
            if (action == KeyEvent.ACTION_UP) handleBack()
            return true
        }

        val handled = when (screen) {
            Screen.DETAIL -> handleDetailKey(event)
            Screen.REVIEWS -> handleReviewsKey(event)
        }
        return handled || super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (screensaverActive) {
                exitScreensaver(restoreOrigin = false)
            } else {
                noteUserInteraction()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** 屏保状态下的按键：确认播放当前随机影片，下键看影评，返回恢复最初影片；其余按键先退出屏保再走常规逻辑。 */
    private fun handleScreensaverKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (isBackKey(code)) {
            if (event.action == KeyEvent.ACTION_UP) exitScreensaver(restoreOrigin = true)
            return true
        }
        if (isConfirmKey(code)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) confirmPending = true
            } else if (confirmPending) {
                confirmPending = false
                exitScreensaver(restoreOrigin = false)
                playCurrent()
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                exitScreensaver(restoreOrigin = false)
                showReviewScreen()
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            exitScreensaver(restoreOrigin = false)
            return handleDetailKey(event)
        }
        return true
    }

    private fun handleDetailKey(event: KeyEvent): Boolean {
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A,
            -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) confirmPending = true
                } else if (confirmPending) {
                    confirmPending = false
                    playCurrent()
                }
                true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    showReviewScreen()
                }
                true
            }

            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val delta = if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    switchSibling(delta)
                }
                true
            }

            // 详情页上键忽略。
            KeyEvent.KEYCODE_DPAD_UP -> true

            else -> false
        }
    }

    private fun handleReviewsKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (isConfirmKey(code)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) confirmPending = true
            } else if (confirmPending) {
                confirmPending = false
                // 卡片始终显示全文，确认键不再展开；仅加载失败时用于重试。
                if (reviews.isEmpty() && !reviewsLoading() && loadState == LoadState.FAILED) {
                    retryLoad()
                }
            }
            return true
        }

        if (reviews.isEmpty()) {
            return when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) leaveReviewScreen()
                    true
                }

                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                -> true

                else -> false
            }
        }

        val move = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> ReviewMove.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> ReviewMove.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> ReviewMove.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> ReviewMove.RIGHT
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val target = DetailReviewPolicy.move(reviewSelected, move, reviews.size)
            if (target == DetailReviewPolicy.LEAVE_GRID) {
                leaveReviewScreen()
            } else if (target != reviewSelected) {
                reviewSelected = target
                renderReviewSelection()
            } else if (move == ReviewMove.DOWN) {
                // 已在末尾：若有更多影评则增量抓取。
                maybeLoadMoreReviews()
            }
        }
        return true
    }

    private fun isConfirmKey(code: Int): Boolean = code == KeyEvent.KEYCODE_DPAD_CENTER ||
        code == KeyEvent.KEYCODE_ENTER ||
        code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        code == KeyEvent.KEYCODE_BUTTON_A

    private fun isBackKey(code: Int): Boolean =
        code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE

    private fun handleBack() {
        confirmPending = false
        when (screen) {
            Screen.DETAIL -> finish()
            Screen.REVIEWS -> leaveReviewScreen()
        }
    }

    // ---------------- 屏幕切换 ----------------

    private fun showReviewScreen() {
        if (screen != Screen.DETAIL) return
        cancelIdleTimer()
        confirmPending = false
        screen = Screen.REVIEWS
        releaseLatchKey = KeyEvent.KEYCODE_DPAD_DOWN
        reviewSelected = lastReviewIndex.coerceIn(0, (reviews.size - 1).coerceAtLeast(0))

        binding.reviewScreen.animate().cancel()
        binding.reviewScreen.visibility = View.VISIBLE
        binding.reviewScreen.alpha = 0f
        binding.reviewScreen.translationY = px(SCREEN_TRANSLATION_DESIGN_PX).toFloat()
        binding.reviewScreen.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(SCREEN_TRANSITION_MS)
            .start()
        renderReviews()
        maybeLoadMoreReviews()

        binding.detailScreen.animate().cancel()
        binding.detailScreen.animate()
            .alpha(0f)
            .setDuration(SCREEN_TRANSITION_MS)
            .withEndAction {
                if (screen != Screen.DETAIL) binding.detailScreen.visibility = View.INVISIBLE
            }
            .start()
    }

    private fun leaveReviewScreen() {
        if (screen != Screen.REVIEWS) return
        lastReviewIndex = reviewSelected
        confirmPending = false
        screen = Screen.DETAIL
        releaseLatchKey = KeyEvent.KEYCODE_DPAD_UP

        binding.detailScreen.animate().cancel()
        binding.detailScreen.visibility = View.VISIBLE
        binding.detailScreen.alpha = 0f
        binding.detailScreen.animate()
            .alpha(1f)
            .setDuration(SCREEN_TRANSITION_MS)
            .start()

        binding.reviewScreen.animate().cancel()
        binding.reviewScreen.animate()
            .alpha(0f)
            .setDuration(SCREEN_TRANSITION_MS)
            .withEndAction {
                if (screen != Screen.REVIEWS) {
                    binding.reviewScreen.visibility = View.GONE
                    binding.reviewScreen.alpha = 1f
                }
            }
            .start()
        binding.detailRoot.requestFocus()
        resetIdleTimer()
    }

    // ---------------- 同分组影片切换 ----------------

    private fun loadDirectorySiblings() {
        val id = mediaId
        uiScope.launch {
            val playlist = withContext(Dispatchers.IO) {
                HomeListBuilder.groupVideosOf(container.mediaStore, id)
            }
            if (mediaId != id) return@launch
            directorySiblings = playlist
        }
    }

    /**
     * 详情首屏左右键切换同分组的上一部 / 下一部影片：在同一 Activity 内重置并加载目标影片的
     * 元数据、背景与影评，不堆叠新的详情页；已到分组首尾时保持当前影片。
     */
    private fun switchSibling(delta: Int) {
        if (screen != Screen.DETAIL || screensaverActive || detailSwitchInProgress) return
        val list = directorySiblings
        val index = list.indexOfFirst { it.id == mediaId }
        if (index < 0) return
        val targetIndex = index + delta
        if (targetIndex !in list.indices) return
        val target = list[targetIndex]
        detailSwitchInProgress = true
        detailSwitchJob = uiScope.launch {
            var bound = false
            try {
                fadeOutDetailContent()
                delay(SWITCH_FADE_OUT_MS)
                if (screen != Screen.DETAIL || screensaverActive) return@launch
                bindMedia(target)
                bound = true
                fadeInDetailContent()
            } finally {
                detailSwitchInProgress = false
                if (!bound && screen == Screen.DETAIL && !screensaverActive) resetDetailAlpha()
            }
        }
    }

    private fun bindMedia(
        media: StoredMedia,
        fallbackTitleOverride: String? = null,
    ) {
        metadataJob?.cancel()
        metadataJob = null
        savedCoverJob?.cancel()
        savedCoverJob = null
        playStateJob?.cancel()
        playStateJob = null
        backdropSlideJob?.cancel()
        backdropSlideJob = null

        mediaId = media.id
        rawFileName = media.title
        fallbackTitle = fallbackTitleOverride ?: media.title
        durationMs = media.durationMs
        request = CoverQuery.fromTitle(rawFileName.ifBlank { fallbackTitle }, durationMs,
            intent.getStringExtra(EXTRA_CACHE_KEY)?.startsWith("adult:") == true,
        )

        // 清空上一部影片的所有展示与抓取状态，第二屏影评随新影片重新加载。
        loadState = LoadState.LOADING
        reviews = emptyList()
        reviewsRefreshing = false
        reviewsLoadingMore = false
        reviewsExhausted = false
        currentMeta = null
        reviewSelected = 0
        lastReviewIndex = 0
        reviewCardsDirty = true
        resumeAvailable = false
        playLaunching = false
        confirmPending = false
        releaseLatchKey = 0
        coverMediaKey = null
        loadedBackdropUrl = null
        backdropUrls = emptyList()
        currentBackdropBitmap = null
        binding.detailBackdrop.setImageDrawable(null)
        binding.detailPoster.setImageDrawable(null)
        binding.detailPoster.visibility = View.GONE

        render(null)
        updatePlayPrompt()
        binding.detailRoot.requestFocus()
        loadSavedCover()
        refreshPlayState()
        loadMetadata()
    }

    // ---------------- 海报屏保 ----------------

    /** 任意主动操作：取消待进入的屏保并重新开始 5 分钟无操作计时。 */
    private fun noteUserInteraction() {
        if (screensaverActive) return
        screensaverJob?.cancel()
        screensaverJob = null
        originSnapshot = null
        resetIdleTimer()
    }

    private fun resetIdleTimer() {
        idleJob?.cancel()
        idleJob = null
        if (screensaverActive || screen != Screen.DETAIL || !activityResumed) return
        if (!container.settings.posterScreensaverEnabled) return
        idleJob = uiScope.launch {
            delay(PosterScreensaverPolicy.IDLE_TIMEOUT_MS)
            idleJob = null
            if (!screensaverActive && screen == Screen.DETAIL && activityResumed &&
                container.settings.posterScreensaverEnabled
            ) {
                enterScreensaver()
            }
        }
    }

    private fun cancelIdleTimer() {
        idleJob?.cancel()
        idleJob = null
    }

    private fun enterScreensaver() {
        if (screensaverActive || screen != Screen.DETAIL || !activityResumed) return
        cancelIdleTimer()
        val originId = mediaId
        val snapshot = OriginSnapshot(
            mediaId = originId,
            rawFileName = rawFileName,
            fallbackTitle = fallbackTitle,
            durationMs = durationMs,
            media = null,
        )
        screensaverJob?.cancel()
        screensaverJob = uiScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val origin = container.mediaStore.byId(originId) ?: return@withContext null
                origin to groupVideosOf(origin)
            }
            if (loaded == null) {
                resetIdleTimer()
                return@launch
            }
            if (screen != Screen.DETAIL || !activityResumed || screensaverActive) return@launch
            originSnapshot = snapshot.copy(media = loaded.first)
            screensaverActive = true
            confirmPending = false
            screensaverPicker.reset(listOf(originId))
            screensaverGroup = loaded.second
            switchScreensaverMedia()
            while (isActive && screensaverActive) {
                delay(PosterScreensaverPolicy.SWITCH_INTERVAL_MS)
                if (!screensaverActive || screen != Screen.DETAIL || !activityResumed) break
                switchScreensaverMedia()
            }
        }
    }

    private suspend fun switchScreensaverMedia() {
        if (!screensaverActive || screen != Screen.DETAIL) return
        val next = screensaverPicker.next(screensaverGroup, mediaId) ?: return
        fadeOutDetailContent()
        delay(SWITCH_FADE_OUT_MS)
        if (!screensaverActive || screen != Screen.DETAIL) {
            resetDetailAlpha()
            return
        }
        bindMedia(next)
        fadeInDetailContent()
    }

    private fun fadeOutDetailContent() {
        binding.detailScreen.animate().cancel()
        binding.detailBackdrop.animate().cancel()
        binding.detailPoster.animate().cancel()
        binding.detailScreen.animate()
            .alpha(0f)
            .setDuration(SWITCH_FADE_OUT_MS)
            .start()
        binding.detailBackdrop.animate()
            .alpha(0f)
            .setDuration(SWITCH_FADE_OUT_MS)
            .start()
        binding.detailPoster.animate()
            .alpha(0f)
            .setDuration(SWITCH_FADE_OUT_MS)
            .start()
    }

    private fun fadeInDetailContent() {
        binding.detailScreen.alpha = 0f
        binding.detailBackdrop.alpha = 0f
        binding.detailPoster.alpha = 0f
        binding.detailScreen.animate()
            .alpha(1f)
            .setDuration(SWITCH_FADE_IN_MS)
            .start()
        binding.detailBackdrop.animate()
            .alpha(1f)
            .setDuration(SWITCH_FADE_IN_MS)
            .start()
        binding.detailPoster.animate()
            .alpha(1f)
            .setDuration(SWITCH_FADE_IN_MS)
            .start()
    }

    /** 切换被打断时恢复详情内容与背景的不透明度，避免停在淡出中间态。 */
    private fun resetDetailAlpha() {
        binding.detailScreen.animate().cancel()
        binding.detailBackdrop.animate().cancel()
        binding.detailPoster.animate().cancel()
        binding.detailScreen.alpha = 1f
        binding.detailBackdrop.alpha = 1f
        binding.detailPoster.alpha = 1f
    }

    private fun exitScreensaver(restoreOrigin: Boolean) {
        if (!screensaverActive) return
        screensaverActive = false
        screensaverJob?.cancel()
        screensaverJob = null
        cancelIdleTimer()
        confirmPending = false
        resetDetailAlpha()
        val origin = originSnapshot
        originSnapshot = null
        val originMedia = origin?.media
        if (restoreOrigin && origin != null && originMedia != null) {
            bindMedia(
                originMedia,
                fallbackTitleOverride = origin.fallbackTitle,
            )
        }
        resetIdleTimer()
    }

    /** 按首页分组规则取当前影片所在分组的可播放影片列表。 */
    private fun groupVideosOf(media: StoredMedia): List<StoredMedia> =
        HomeListBuilder.groupVideosOf(container.mediaStore, media)

    // ---------------- 元数据与影评 ----------------

    private fun loadMetadata(forceRefresh: Boolean = false) {
        metadataJob?.cancel()
        val id = mediaId
        val req = request
        if (req == null) {
            loadState = LoadState.READY
            renderReviews()
            return
        }
        metadataJob = uiScope.launch {
            if (forceRefresh) {
                loadState = LoadState.LOADING
                renderReviews()
            }
            val cached = if (forceRefresh) {
                null
            } else {
                withContext(Dispatchers.IO) { container.mediaMetadata.peek(req) }
            }
            if (mediaId != id) return@launch
            if (cached?.found == true) {
                loadState = LoadState.READY
                render(cached)
            }

            val fetched = withContext(Dispatchers.IO) {
                if (forceRefresh) {
                    container.mediaMetadata.refresh(req)
                    container.mediaMetadata.peek(req)
                } else {
                    container.mediaMetadata.getOrFetch(req)
                }
            }
            if (mediaId != id) return@launch
            if (fetched != null && fetched.found) {
                loadState = LoadState.READY
                render(fetched)
                if (fetched.needsReviews) {
                    reviewsRefreshing = true
                    renderReviews()
                    val refreshed = withContext(Dispatchers.IO) {
                        container.mediaMetadata.refreshReviewsIfStale(req, fetched)
                    }
                    if (mediaId != id) return@launch
                    reviewsRefreshing = false
                    if (refreshed != null) {
                        render(refreshed)
                    } else {
                        renderReviews()
                    }
                }
            } else if (cached?.found != true) {
                loadState = LoadState.FAILED
                render(null)
            }
        }
    }

    private fun retryLoad() {
        if (loadState != LoadState.FAILED) return
        loadState = LoadState.LOADING
        renderReviews()
        loadMetadata(forceRefresh = true)
    }

    private fun render(meta: MediaMetadata?) {
        val found = meta?.takeIf { it.found }
        currentMeta = found
        reviewsExhausted = found?.reviewsExhausted ?: false
        renderTitle(found)
        renderDetailInfo(found)
        val incoming = found?.reviews.orEmpty()
        if (found?.usesTmdbReviews == true) {
            reviews = emptyList()
            applyReviews(incoming.filter { it.source == "TMDB" })
        } else applyReviews(incoming)
        loadBackdrop(found)
        updatePlayPrompt()
        renderReviews()
    }

    private fun renderTitle(meta: MediaMetadata?) {
        val raw = rawFileName.ifBlank { fallbackTitle }
        val cleaned = request?.title ?: raw
        val online = meta?.title?.trim()
        val display = MediaTitleUi.crossDisplay(raw, online).name
        val title = display.takeIf { it.isNotBlank() && it != raw.trim() } ?: cleaned
        displayTitle = title
        binding.detailTitle.text = title
        binding.detailTitle.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            sp(DetailReviewPolicy.titleDesignSizePx(title)),
        )
        renderReviewHeader()
    }

    private fun renderDetailInfo(meta: MediaMetadata?) {
        val original = meta?.originalTitle?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(displayTitle, ignoreCase = true) && it.length <= MAX_ORIGINAL_TITLE_LENGTH }
        binding.detailOriginalTitle.text = original.orEmpty()
        binding.detailOriginalTitle.visibility = if (original == null) View.GONE else View.VISIBLE

        val metaText = buildMetaLine(meta)
        binding.detailMeta.text = metaText
        binding.detailMeta.visibility = if (metaText == null) View.GONE else View.VISIBLE

        val castText = buildCastLine(meta)
        binding.detailCast.text = castText
        binding.detailCast.visibility = if (castText == null) View.GONE else View.VISIBLE

        val intro = meta?.episodeOverview?.trim()?.takeIf { it.isNotEmpty() }
            ?: meta?.intro?.trim()?.takeIf { it.isNotEmpty() }
        binding.detailIntro.text = intro.orEmpty()
        binding.detailIntro.visibility = if (intro == null) View.GONE else View.VISIBLE
    }

    private fun buildMetaLine(meta: MediaMetadata?): CharSequence? {
        if (meta == null) return null
        val segments = ArrayList<Pair<String, Boolean>>()
        meta.rating?.let {
            segments += String.format(Locale.US, "★ %.1f", it) to true
        }
        meta.year?.let { segments += it.toString() to false }
        val seasonEpisode = buildList {
            meta.seasonNumber?.let { add(getString(R.string.detail_season, it)) }
            meta.episodeNumber?.let { add(getString(R.string.detail_episode, it)) }
        }
        if (seasonEpisode.isNotEmpty()) segments += seasonEpisode.joinToString(" ") to false
        meta.durations?.trim()?.takeIf { it.isNotEmpty() }?.let { segments += it to false }
        val genres = meta.genres.map { it.trim() }.filter { it.isNotEmpty() }.take(3)
        if (genres.isNotEmpty()) segments += genres.joinToString(" / ") to false
        if (segments.isEmpty()) return null

        val text = SpannableStringBuilder()
        segments.forEachIndexed { index, (value, isRating) ->
            if (index > 0) {
                val start = text.length
                text.append("　·　")
                text.setSpan(
                    ForegroundColorSpan(color(R.color.detail_text_secondary)),
                    start,
                    text.length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            val start = text.length
            text.append(value)
            text.setSpan(
                ForegroundColorSpan(color(if (isRating) R.color.detail_gold else R.color.detail_text_body)),
                start,
                text.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return text
    }

    private fun buildCastLine(meta: MediaMetadata?): CharSequence? {
        val actors = meta?.actors.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_CAST)
        if (actors.isEmpty()) return null
        val label = getString(R.string.detail_cast_label)
        val text = SpannableStringBuilder(label)
        text.setSpan(
            ForegroundColorSpan(color(R.color.detail_text_secondary)),
            0,
            label.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        actors.forEach {
            text.append('　')
            text.append(it)
        }
        text.setSpan(
            ForegroundColorSpan(color(R.color.detail_text_body)),
            label.length,
            text.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return text
    }

    private fun applyReviews(incoming: List<MediaReview>) {
        val selectedId = reviews.getOrNull(reviewSelected)?.let(DetailReviewPolicy::stableId)
        reviews = DetailReviewPolicy.mergeReviews(reviews, incoming)
        if (selectedId != null) {
            val index = reviews.indexOfFirst { DetailReviewPolicy.stableId(it) == selectedId }
            if (index >= 0) reviewSelected = index
        }
        reviewSelected = reviewSelected.coerceIn(0, (reviews.size - 1).coerceAtLeast(0))
        reviewCardsDirty = true
    }

    private fun reviewsLoading(): Boolean =
        loadState == LoadState.LOADING ||
            (loadState == LoadState.READY && reviews.isEmpty() && reviewsRefreshing)

    private fun renderReviews() {
        renderReviewHeader()
        val count = reviews.size
        val loading = reviewsLoading()

        binding.reviewScroll.visibility = if (count > 0) View.VISIBLE else View.GONE
        binding.reviewState.visibility = if (count > 0) View.GONE else View.VISIBLE
        binding.reviewStatus.text = when {
            loading -> getString(R.string.detail_reviews_loading)
            loadState == LoadState.FAILED -> getString(R.string.detail_reviews_failed)
            else -> getString(R.string.detail_no_reviews)
        }
        binding.reviewRetry.visibility =
            if (count == 0 && !loading && loadState == LoadState.FAILED) View.VISIBLE else View.GONE

        binding.reviewCount.text = String.format(Locale.US, "%02d", count)
        binding.reviewCount.visibility = if (count > 0) View.VISIBLE else View.GONE

        renderReviewCards(smoothScroll = false)
        updateReviewHint()
    }

    private fun renderReviewHeader() {
        val text = SpannableStringBuilder()
        val brand = getString(R.string.detail_brand)
        val cineEnd = minOf(4, brand.length)
        text.append(brand)
        text.setSpan(
            ForegroundColorSpan(color(R.color.detail_brand_mint)),
            0,
            cineEnd,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        text.setSpan(
            ForegroundColorSpan(Color.WHITE),
            cineEnd,
            brand.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        val slashStart = text.length
        text.append("　/　")
        text.setSpan(
            ForegroundColorSpan(color(R.color.detail_text_secondary)),
            slashStart,
            text.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        val titleStart = text.length
        text.append(displayTitle)
        text.setSpan(
            ForegroundColorSpan(color(R.color.detail_text_primary)),
            titleStart,
            text.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        binding.reviewBrand.text = text
    }

    /** 两列瀑布流：所有影评按索引交替分到左右列，纵向滚动查看，不再翻页。 */
    private fun renderReviewCards(smoothScroll: Boolean) {
        if (reviewCardsDirty) {
            rebuildReviewCards()
            reviewCardsDirty = false
        }
        reviewCardBindings.forEachIndexed { index, card ->
            bindReviewCard(card, reviews[index], index == reviewSelected)
        }
        scrollSelectedIntoView(smoothScroll)
    }

    /**
     * 重建卡片：已有前缀完全一致（增量追加影评）时只往两列末尾追加新卡片，
     * 不重建已有视图，避免滚动位置与选中项跳动；否则整体重建。
     */
    private fun rebuildReviewCards() {
        val ids = reviews.map(DetailReviewPolicy::stableId)
        val appendOnly = reviewCardIds.isNotEmpty() &&
            ids.size >= reviewCardIds.size &&
            reviewCardIds.indices.all { ids[it] == reviewCardIds[it] }
        if (!appendOnly) {
            binding.reviewColumn0.removeAllViews()
            binding.reviewColumn1.removeAllViews()
            reviewCardBindings.clear()
            reviewCardIds.clear()
        }
        for (index in reviewCardIds.size until reviews.size) {
            val column = if (DetailReviewPolicy.columnOf(index) == 0) {
                binding.reviewColumn0
            } else {
                binding.reviewColumn1
            }
            val card = ItemReviewCardBinding.inflate(layoutInflater, column, false)
            applyReviewCardMetrics(card)
            bindReviewCard(card, reviews[index], false)
            column.addView(card.root)
            reviewCardBindings += card
            reviewCardIds += ids[index]
        }
    }

    /** 仅切换高亮卡片，并把选中卡片滚入可视区域。 */
    private fun renderReviewSelection() {
        if (reviewCardsDirty) {
            renderReviewCards(smoothScroll = true)
            return
        }
        reviewCardBindings.forEachIndexed { index, card ->
            bindReviewCard(card, reviews[index], index == reviewSelected)
        }
        scrollSelectedIntoView(smooth = true)
        maybeLoadMoreReviews()
    }

    /**
     * 浏览到瀑布流末尾附近时后台增量抓取下一页影评，抓到的条目按顺序追加到列表末尾，
     * 不打断当前浏览与选中；没有更多、整页重复或达到上限后停止请求。
     */
    private fun maybeLoadMoreReviews() {
        if (reviewsLoadingMore || reviewsExhausted) return
        if (screen != Screen.REVIEWS) return
        val count = reviews.size
        if (count == 0 || reviewSelected < count - REVIEW_PREFETCH_COUNT) return
        val req = request ?: return
        val meta = currentMeta ?: return
        reviewsLoadingMore = true
        val id = mediaId
        uiScope.launch {
            val updated = withContext(Dispatchers.IO) {
                container.mediaMetadata.loadMoreReviews(req, meta)
            }
            if (mediaId != id) return@launch
            reviewsLoadingMore = false
            if (updated == null) return@launch
            currentMeta = updated
            reviewsExhausted = updated.reviewsExhausted
            if (updated.reviews.size > reviews.size) {
                applyReviews(updated.reviews)
                renderReviews()
                if (screen == Screen.REVIEWS) maybeLoadMoreReviews()
            }
        }
    }

    private fun scrollSelectedIntoView(smooth: Boolean) {
        val card = reviewCardBindings.getOrNull(reviewSelected) ?: return
        binding.reviewScroll.post {
            if (screen != Screen.REVIEWS) return@post
            val root = card.root
            val column = root.parent as? View ?: return@post
            val viewport = binding.reviewScroll.height
            if (viewport <= 0 || root.height <= 0) {
                binding.reviewScroll.post { scrollSelectedIntoView(smooth) }
                return@post
            }
            val top = column.top + root.top
            val bottom = top + root.height
            val current = binding.reviewScroll.scrollY
            val rawTarget = when {
                top < current -> top
                bottom > current + viewport -> bottom - viewport
                else -> current
            }
            val maxScroll = (binding.reviewCards.height - viewport).coerceAtLeast(0)
            val target = rawTarget.coerceIn(0, maxScroll)
            if (target == current) return@post
            if (smooth) {
                binding.reviewScroll.smoothScrollTo(0, target)
            } else {
                binding.reviewScroll.scrollTo(0, target)
            }
        }
    }

    private fun bindReviewCard(card: ItemReviewCardBinding, review: MediaReview, selected: Boolean) {
        val author = review.author.trim().ifBlank { getString(R.string.detail_review_anonymous) }
        card.reviewAuthor.text = author

        val source = review.source.trim()
        card.reviewSource.text = source
        card.reviewSource.visibility = if (source.isEmpty()) View.GONE else View.VISIBLE

        val date = review.time.orEmpty().trim()
        card.reviewDate.text = date
        card.reviewDate.visibility = if (date.isEmpty()) View.GONE else View.VISIBLE

        val stars = review.stars ?: 0
        if (stars > 0) {
            card.reviewRating.text = getString(R.string.detail_review_rating, (stars * 2).coerceIn(0, 10))
            card.reviewRating.visibility = View.VISIBLE
        } else {
            card.reviewRating.visibility = View.GONE
        }

        card.reviewSummary.text = review.content.trim()

        val votes = review.votes ?: 0
        card.reviewVotes.text = if (votes > 0) getString(R.string.detail_review_votes, votes) else ""
        card.reviewVotes.visibility = if (votes > 0) View.VISIBLE else View.GONE
        card.root.isSelected = selected
    }

    private fun updateReviewHint() {
        val count = reviews.size
        binding.detailReviewHint.text = if (count > 0) {
            getString(R.string.detail_review_hint_count, count)
        } else {
            getString(R.string.detail_review_hint)
        }
    }

    private fun updatePlayPrompt() {
        val text = getString(
            if (resumeAvailable) R.string.detail_continue_play else R.string.detail_play_movie,
        )
        binding.detailPlay.text = text
        binding.detailPlay.contentDescription = text
    }

    // ---------------- 播放 ----------------

    private fun playCurrent() {
        if (mediaId <= 0L || playLaunching) return
        playLaunching = true
        binding.detailPlay.postDelayed({ playLaunching = false }, PLAY_START_LOCK_MS)
        PlayerActivity.start(this, mediaId)
    }

    /** 查询续播进度：有未看完进度时播放提示改为“继续播放”；播放器返回后刷新。 */
    private fun refreshPlayState() {
        playStateJob?.cancel()
        val id = mediaId
        playStateJob = uiScope.launch {
            val watch = withContext(Dispatchers.IO) {
                if (id > 0L) container.watchStore.find(id) else null
            }
            if (mediaId != id) return@launch
            resumeAvailable = watch != null &&
                PlaybackProgress.shouldOfferResume(watch.positionMs, watch.durationMs)
            updatePlayPrompt()
        }
    }

    // ---------------- 背景与封面 ----------------

    private fun loadSavedCover() {
        savedCoverJob?.cancel()
        val id = mediaId
        savedCoverJob = uiScope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveCoverTarget(id) } ?: return@launch
            if (mediaId != id) return@launch
            val (mediaKey, target) = resolved
            coverMediaKey = mediaKey
            val record = withContext(Dispatchers.IO) { container.coverStore.record(mediaKey) }
            if (mediaId != id) return@launch
            val version = record?.version ?: 0
            if (version > 0) {
                showSavedBackdrop(mediaKey, version, record)
            } else {
                container.coverEngine.enqueueAuto(target, COVER_VISIBLE_PRIORITY)
            }
        }
    }

    private fun observeCoverUpdates() {
        uiScope.launch {
            container.coverEngine.updates.collect { update ->
                if (update.mediaKey != coverMediaKey) return@collect
                val record = withContext(Dispatchers.IO) { container.coverStore.record(update.mediaKey) }
                showSavedBackdrop(update.mediaKey, update.version, record)
            }
        }
    }

    /**
     * 本地已保存封面作背景回退：优先后台读取截帧附带的横版图铺满背景；
     * 无横版时按主图方向处理——横版（旧截帧/横版剧照）铺满背景，
     * ADULT 路径的竖版海报以卡片形式展示在右侧，避免详情页只剩暗色渐变。
     * 非 ADULT 的竖版海报不展示；后续若拉到横版背景会替换竖版海报。
     */
    private fun showSavedBackdrop(mediaKey: String, version: Int, record: CoverRecord?) {
        if (record == null) return
        val hasLandscapeVariant = !record.landscapeFileName.isNullOrBlank()
        val primaryIsLandscape = record.width > record.height
        if (!hasLandscapeVariant && !primaryIsLandscape && request?.adult != true) return
        uiScope.launch {
            var usedLandscape = hasLandscapeVariant || primaryIsLandscape
            var bitmap = if (hasLandscapeVariant) {
                posterLoader.loadSaved(
                    mediaKey,
                    version,
                    BACKDROP_TARGET_W,
                    BACKDROP_TARGET_H,
                    COVER_VISIBLE_PRIORITY,
                    landscape = true,
                )
            } else {
                null
            }
            if (bitmap == null) {
                // 横版图缺失或损坏时退回主封面，按主图方向选择展示方式。
                usedLandscape = primaryIsLandscape
                if (!usedLandscape && request?.adult != true) return@launch
                bitmap = posterLoader.loadSaved(
                    mediaKey,
                    version,
                    BACKDROP_TARGET_W,
                    BACKDROP_TARGET_H,
                    COVER_VISIBLE_PRIORITY,
                )
            }
            if (bitmap == null) return@launch
            if (coverMediaKey != mediaKey || loadedBackdropUrl != null) return@launch
            if (usedLandscape) showLandscapeBackdrop(bitmap) else showPortraitPoster(bitmap)
        }
    }

    /** 横版背景铺满全屏，同时隐藏竖版海报，保证横版优先。 */
    private fun showLandscapeBackdrop(bitmap: Bitmap) {
        binding.detailPoster.setImageDrawable(null)
        binding.detailPoster.visibility = View.GONE
        showBackdrop(bitmap)
    }

    /** 竖版海报在右侧卡片区域内完整展示，不拉伸铺满全屏。 */
    private fun showPortraitPoster(bitmap: Bitmap) {
        currentBackdropBitmap = null
        binding.detailBackdrop.setImageDrawable(null)
        binding.detailPoster.setImageBitmap(bitmap)
        binding.detailPoster.visibility = View.VISIBLE
    }

    private fun resolveCoverTarget(mediaId: Long = this.mediaId): Pair<String, CoverTarget>? {
        val media = container.mediaStore.byId(mediaId) ?: return null
        val device = container.deviceStore.byId(media.deviceId) ?: return null
        return CoverTargets.resolve(
            coverStore = container.coverStore,
            media = media,
            deviceUdn = device.udn,
            directoryTitles = container.mediaStore.directoryTitles(media.deviceId),
            directoryParents = container.mediaStore.directoryParents(media.deviceId),
            controlUrl = device.controlUrl,
            titleKey = CoverQuery.fromTitle(media.title, media.durationMs, request?.adult == true)?.cacheKey,
        )
    }

    /**
     * 背景图依次使用：剧集单集剧照 / TMDB 横版背景，缺失时保留已显示的本地封面
     * （ADULT 竖版海报贴右侧展示），都没有时停在暗色渐变。多张背景按序轮播并交叉淡入。
     */
    private fun loadBackdrop(meta: MediaMetadata?) {
        val urls = buildList {
            meta?.episodeStillUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            meta?.backdropUrls.orEmpty()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { add(it) }
            meta?.backdropUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }.distinct()
        if (urls == backdropUrls) return
        backdropUrls = urls
        backdropSlideJob?.cancel()
        if (activityStarted && urls.isNotEmpty()) startBackdropCarousel()
    }

    private fun startBackdropCarousel() {
        backdropSlideJob?.cancel()
        val urls = backdropUrls
        if (urls.isEmpty()) return
        backdropSlideJob = uiScope.launch {
            var index = 0
            while (isActive) {
                val url = urls[index % urls.size]
                val bitmap = withContext(Dispatchers.IO) {
                    posterLoader.load(url, BACKDROP_TARGET_W, BACKDROP_TARGET_H, COVER_VISIBLE_PRIORITY)
                }
                if (!isActive) return@launch
                if (bitmap != null) {
                    loadedBackdropUrl = url
                    showLandscapeBackdrop(bitmap)
                }
                if (urls.size <= 1) break
                index = (index + 1) % urls.size
                delay(BACKDROP_INTERVAL_MS)
            }
        }
    }

    private fun showBackdrop(bitmap: Bitmap) {
        val previous = currentBackdropBitmap
        currentBackdropBitmap = bitmap
        // 仅在两张横版背景间交叉淡入；横竖版切换直接替换，避免过渡层拉伸竖版画面。
        val sameOrientation = previous != null &&
            (previous.width > previous.height) == (bitmap.width > bitmap.height)
        if (previous != null && previous !== bitmap && sameOrientation) {
            val transition = TransitionDrawable(
                arrayOf(BitmapDrawable(resources, previous), BitmapDrawable(resources, bitmap)),
            )
            transition.isCrossFadeEnabled = true
            binding.detailBackdrop.setImageDrawable(transition)
            transition.startTransition(BACKDROP_FADE_MS)
        } else {
            binding.detailBackdrop.setImageBitmap(bitmap)
        }
    }

    // ---------------- 生命周期 ----------------

    override fun onStart() {
        super.onStart()
        activityStarted = true
        miniPlayerHost.onStart()
        if (backdropUrls.isNotEmpty()) startBackdropCarousel()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        playLaunching = false
        miniPlayerHost.onResume()
        binding.detailRoot.requestFocus()
        refreshPlayState()
        if (screensaverActive) resumeScreensaverLoop() else resetIdleTimer()
    }

    private fun resumeScreensaverLoop() {
        screensaverJob?.cancel()
        screensaverJob = uiScope.launch {
            while (isActive && screensaverActive) {
                delay(PosterScreensaverPolicy.SWITCH_INTERVAL_MS)
                if (!screensaverActive || screen != Screen.DETAIL || !activityResumed) break
                switchScreensaverMedia()
            }
        }
    }

    override fun onPause() {
        activityResumed = false
        confirmPending = false
        cancelIdleTimer()
        screensaverJob?.cancel()
        screensaverJob = null
        detailSwitchJob?.cancel()
        detailSwitchJob = null
        if (screensaverActive) resetDetailAlpha() else originSnapshot = null
        detailSwitchInProgress = false
        super.onPause()
        miniPlayerHost.onPause()
    }

    override fun onStop() {
        activityStarted = false
        cancelIdleTimer()
        screensaverJob?.cancel()
        screensaverJob = null
        detailSwitchJob?.cancel()
        detailSwitchJob = null
        if (screensaverActive) resetDetailAlpha()
        backdropSlideJob?.cancel()
        backdropSlideJob = null
        super.onStop()
        miniPlayerHost.onStop()
    }

    override fun finish() {
        if (mediaId > 0L && mediaId != originMediaId) {
            setResult(RESULT_OK, Intent().putExtra(RESULT_MEDIA_ID, mediaId))
        }
        super.finish()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun initBrand() {
        val brand = getString(R.string.detail_brand)
        val text = SpannableString(brand)
        val cineEnd = minOf(4, brand.length)
        text.setSpan(
            ForegroundColorSpan(color(R.color.detail_brand_mint)),
            0,
            cineEnd,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        text.setSpan(
            ForegroundColorSpan(Color.WHITE),
            cineEnd,
            brand.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        binding.detailBrand.text = text
    }

    private fun applyImmersiveMode() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private val designScale: Float
        get() = resources.displayMetrics.widthPixels / DESIGN_WIDTH_PX

    private fun px(designPx: Int): Int = (designPx * designScale).roundToInt()

    private fun sp(designPx: Int): Float = designPx * designScale / resources.displayMetrics.density

    private fun setTextSize(view: TextView, designPx: Int) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(designPx))
    }

    private fun setTopMargin(view: View, designPx: Int) {
        (view.layoutParams as ViewGroup.MarginLayoutParams).topMargin = px(designPx)
        view.requestLayout()
    }

    private fun setStartMargin(view: View, designPx: Int) {
        (view.layoutParams as ViewGroup.MarginLayoutParams).marginStart = px(designPx)
        view.requestLayout()
    }

    private fun setBottomMargin(view: View, designPx: Int) {
        (view.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = px(designPx)
        view.requestLayout()
    }

    /**
     * 设计稿为 1920×1080：所有边距、尺寸与字号按屏宽等比换算，
     * 兼容 960dp（1080p@320dpi）、1280dp（1080p@240dpi）与 4K 电视。
     */
    private fun applyDesignMetrics() {
        binding.detailScreen.setPadding(px(100), px(64), px(100), px(54))
        setTextSize(binding.detailBrand, 28)
        binding.detailInfo.layoutParams = binding.detailInfo.layoutParams.apply { width = px(1080) }
        binding.detailPoster.layoutParams = (binding.detailPoster.layoutParams as ViewGroup.MarginLayoutParams).apply {
            width = px(520)
            height = px(780)
            topMargin = px(150)
            marginEnd = px(100)
        }

        setTextSize(binding.detailOriginalTitle, 24)
        setTopMargin(binding.detailOriginalTitle, 16)
        setTextSize(binding.detailMeta, 28)
        setTopMargin(binding.detailMeta, 44)
        setTextSize(binding.detailCast, 28)
        setTopMargin(binding.detailCast, 20)
        setTextSize(binding.detailIntro, 28)
        setTopMargin(binding.detailIntro, 32)
        binding.detailIntro.layoutParams = binding.detailIntro.layoutParams.apply { width = px(820) }
        binding.detailIntro.setLineSpacing(px(12).toFloat(), 1f)
        setTextSize(binding.detailPlay, 32)
        binding.detailPlay.layoutParams = binding.detailPlay.layoutParams.apply {
            width = px(298)
            height = px(82)
        }
        setTopMargin(binding.detailPlay, 44)
        setTextSize(binding.detailReviewHint, 25)
        setTopMargin(binding.detailReviewHint, 88)

        binding.reviewContent.setPadding(px(100), px(64), px(100), px(54))
        setTextSize(binding.reviewBrand, 28)
        setTopMargin(binding.reviewHeadingRow, 36)
        setTextSize(binding.reviewHeading, 54)
        setTextSize(binding.reviewCount, 32)
        setStartMargin(binding.reviewCount, 28)
        setBottomMargin(binding.reviewCount, 6)
        setTopMargin(binding.reviewBody, 48)
        binding.reviewBody.layoutParams = binding.reviewBody.layoutParams.apply { height = px(706) }
        // 两列瀑布流：列间距 28 设计像素，卡片高度随评论长短变化，仅保留最小高度。
        setStartMargin(binding.reviewColumn1, 28)
        setTextSize(binding.reviewStatus, 36)
        setTextSize(binding.reviewRetry, 28)
        setTopMargin(binding.reviewRetry, 28)
        setTextSize(binding.reviewFooter, 25)

    }

    private fun applyReviewCardMetrics(card: ItemReviewCardBinding) {
        card.root.minimumHeight = px(MIN_REVIEW_CARD_HEIGHT)
        setBottomMargin(card.root, REVIEW_CARD_GAP)
        card.root.setPadding(px(40), px(40), px(40), px(40))
        setTextSize(card.reviewAuthor, 28)
        card.reviewAuthor.maxWidth = px(300)
        setTextSize(card.reviewSource, 22)
        setStartMargin(card.reviewSource, 16)
        setTextSize(card.reviewDate, 24)
        setStartMargin(card.reviewDate, 32)
        setTextSize(card.reviewRating, 28)
        setStartMargin(card.reviewRating, 32)
        setTextSize(card.reviewSummary, 28)
        setTopMargin(card.reviewSummary, 20)
        card.reviewSummary.setLineSpacing(px(10).toFloat(), 1f)
        setTopMargin(card.reviewBottom, 16)
        setTextSize(card.reviewVotes, 24)
    }

    companion object {
        /** 返回首页时回传的当前查看影片 id，首页据此滚动并选中对应海报。 */
        const val RESULT_MEDIA_ID = "result_media_id"
        private const val BACKDROP_TARGET_W = 1920
        private const val BACKDROP_TARGET_H = 1080
        private const val BACKDROP_INTERVAL_MS = 6_000L
        private const val BACKDROP_FADE_MS = 600
        private const val SWITCH_FADE_OUT_MS = 260L
        private const val SWITCH_FADE_IN_MS = 420L
        private const val COVER_VISIBLE_PRIORITY = 1_000_000L
        private const val SCREEN_TRANSITION_MS = 220L
        private const val MIN_REVIEW_CARD_HEIGHT = 220
        private const val REVIEW_CARD_GAP = 26
        private const val REVIEW_PREFETCH_COUNT = 4
        private const val SCREEN_TRANSLATION_DESIGN_PX = 52
        private const val DESIGN_WIDTH_PX = 1920f
        private const val PLAY_START_LOCK_MS = 1_500L
        private const val MAX_ORIGINAL_TITLE_LENGTH = 80
        private const val MAX_CAST = 3
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_CACHE_KEY = "cache_key"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_FILE_NAME = "file_name"
        private const val EXTRA_DURATION_MS = "duration_ms"
        private const val EXTRA_ALBUM_ART_URL = "album_art_url"

        fun createIntent(
            context: Context,
            mediaId: Long,
            cacheKey: String,
            title: String,
            fileName: String,
            durationMs: Long? = null,
            albumArtUrl: String? = null,
        ): Intent = Intent(context, DetailActivity::class.java)
            .putExtra(EXTRA_MEDIA_ID, mediaId)
            .putExtra(EXTRA_CACHE_KEY, cacheKey)
            .putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_FILE_NAME, fileName)
            .putExtra(EXTRA_DURATION_MS, durationMs ?: 0L)
            .putExtra(EXTRA_ALBUM_ART_URL, albumArtUrl)
    }
}
