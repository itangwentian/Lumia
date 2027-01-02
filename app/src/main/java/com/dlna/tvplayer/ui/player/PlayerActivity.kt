package com.dlna.tvplayer.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.cover.CoverTargets
import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.databinding.ActivityPlayerBinding
import com.dlna.tvplayer.playback.HoldSeekPolicy
import com.dlna.tvplayer.playback.PlaybackMode
import com.dlna.tvplayer.playback.PlaybackProgress
import com.dlna.tvplayer.playback.PlaybackSession
import com.dlna.tvplayer.playback.PlaybackUiState
import com.dlna.tvplayer.playback.PlayerCommand
import com.dlna.tvplayer.playback.PlayerState
import com.dlna.tvplayer.playback.RemoteKeyMap
import com.dlna.tvplayer.playback.SeekPreviewThrottle
import com.dlna.tvplayer.playback.color.ColorModeSource
import com.dlna.tvplayer.playback.color.ColorOutputMode
import com.dlna.tvplayer.subtitle.SubtitleDownloadResult
import com.dlna.tvplayer.ui.MediaTitleResolver
import com.dlna.tvplayer.ui.MediaTitleUi
import com.dlna.tvplayer.ui.home.CoverQuery
import com.dlna.tvplayer.ui.home.HomeListBuilder
import com.dlna.tvplayer.ui.home.MediaFormat
import com.dlna.tvplayer.ui.home.PosterLoader
import com.dlna.tvplayer.ui.subtitle.SubtitleSearchActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer

/**
 * 全屏播放页（任务 5.x）。
 * 遥控器映射见 [RemoteKeyMap]；左右键长按按 [HoldSeekPolicy] 逐级加速，按住期间节流提交预览跳转实时刷新画面，抬起时提交最终目标（5.3）。
 * 有续播进度时提示“按左，从头播放”，5 秒内按左键立即从头播放。
 *
 * 页面不持有引擎，仅渲染应用级 [PlaybackSession] 的状态并转发操作；
 * 底部仅保留进度条与时间；按下键横向展示同分组可播放视频并默认选中当前播放项，菜单键打开字幕与音轨面板；
 * 返回键在面板/播放列表与控制栏均关闭时切换为小窗并关闭页面。
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val CONTROLS_TIMEOUT_MS = 5_000L
        private const val RESUME_HINT_TIMEOUT_MS = 5_000L
        private const val SEEK_HOLD_TICK_MS = 100L
        private const val SEEK_HUD_LINGER_MS = 700L
        private const val SEEK_HUD_FADE_MS = 160L
        private const val PANEL_WIDTH_RATIO = 0.38f
        private const val OFFSET_STEP_MS = 500L
        private const val MEDIA_KEY_DEBOUNCE_MS = 300L
        private const val PAUSE_BADGE_SHOW_MS = 180L
        private const val PAUSE_BADGE_HIDE_MS = 120L
        private const val PAUSE_BADGE_SCALE_FROM = 0.82f
        const val RESULT_MEDIA_ID = "player_result_media_id"

        fun start(context: Context, mediaId: Long) {
            context.startActivity(createIntent(context, mediaId))
        }

        fun createIntent(context: Context, mediaId: Long): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(EXTRA_MEDIA_ID, mediaId)
    }

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var session: PlaybackSession
    private lateinit var posterLoader: PosterLoader
    private lateinit var titleResolver: MediaTitleResolver
    private val container by lazy { (application as TvPlayerApp).container }

    private var mediaId = 0L
    private var controlsVisible = false
    private var panelVisible = false
    private var durationMs = 0L
    private var seekable = false
    private var seekTracking = false
    private var seekBarDragging = false
    private var seekBaseMs = 0L
    private var seekDirection = 0
    private var seekHoldStartMs = 0L
    private var resumeHintShown = false
    private var resumeHintActive = false
    private var resumeHintDeadlineMs = 0L
    private var lastMediaKeyAt = 0L
    private var lastTracksVersion = -1
    private var lastShownError: String? = null
    private var previousState: PlaybackUiState? = null
    private var playlistVisible = false
    private var colorPanelVisible = false
    private var colorPanelSignature: String? = null
    private var switchPromptDialog: android.app.AlertDialog? = null
    private var pauseBadgeVisible = false
    private var playlistLoadJob: Job? = null
    private lateinit var playlistAdapter: PlaylistAdapter
    private var playerTitleRaw: String? = null
    private var playerTitleDurationMs: Long? = null
    private var playerTitleDisplay: MediaTitleUi.Display? = null
    private var playerTitleJob: Job? = null
    private val seekPreviewThrottle = SeekPreviewThrottle()

    private val hideHandler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable {
        if (session.isPlaying && !panelVisible && !playlistVisible && !colorPanelVisible && !seekTracking) hideControls()
    }

    /** 长按期间定时刷新跳转预览，按住越久目标移动越快。 */
    private val seekHoldTickRunnable = object : Runnable {
        override fun run() {
            if (!seekTracking) return
            updateSeekHoldPreview()
            hideHandler.postDelayed(this, SEEK_HOLD_TICK_MS)
        }
    }

    /** 松手后 HUD 停留一段时间再淡出，避免单击的跳转提示一闪而过。 */
    private val hideSeekHudRunnable = Runnable { hideSeekHud() }

    private val hideResumeHintRunnable = Runnable { dismissResumeHint() }

    /** 字幕搜索页返回：成功则由会话重新读取绑定并挂载（任务 6.4/7.1）。 */
    private val subtitleSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            session.reloadSubtitleAfterSearch()
        } else {
            session.play()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, 0L)
        session = container.playback
        posterLoader = PosterLoader(
            cache = container.mediaCache,
            metadataRepository = container.mediaMetadata,
            coverStore = container.coverStore,
        )
        titleResolver = MediaTitleResolver(container.mediaMetadata)

        applyImmersiveMode()
        setupPanelSize()
        setupActions()
        setupSeekBar()
        setupPlaylist()
        session.openFullscreen(mediaId)
        observeSession()
    }

    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun setupPanelSize() {
        val width = (resources.displayMetrics.widthPixels * PANEL_WIDTH_RATIO).toInt()
        binding.playerSubtitlePanel.layoutParams = binding.playerSubtitlePanel.layoutParams.apply {
            this.width = width
        }
        binding.playerColorPanel.layoutParams = binding.playerColorPanel.layoutParams.apply {
            this.width = width
        }
    }

    private fun setupActions() {
        binding.playerColorNotice.setOnClickListener {
            if (session.state.value.blockedMessage != null) openColorPanel()
        }
        binding.playerColorEntry.setOnClickListener { openColorPanel() }
        binding.playerInfoEntry.setOnClickListener { openPlaybackInfo() }
        // 字幕校时单项：选中后左右键调整偏移，确定键重置。
        binding.playerOffsetControl.setOnClickListener {
            session.adjustOffset(-session.state.value.subtitleOffsetMs)
            updateOffsetLabel()
        }
        binding.playerOffsetControl.setOnFocusChangeListener { _, hasFocus ->
            binding.playerOffsetHint.visibility = if (hasFocus) View.VISIBLE else View.GONE
        }
        binding.playerRoot.setOnClickListener { if (!controlsVisible) showControls() }
    }

    private fun setupPlaylist() {
        playlistAdapter = PlaylistAdapter(
            posterLoader = posterLoader,
            titleResolver = titleResolver,
            scope = lifecycleScope,
            onClick = { media -> switchToMedia(media.id) },
            isAdultMedia = ::isAdultMedia,
            coverResolver = { media -> resolveSavedCover(media) },
        )
        binding.playerPlaylistList.layoutManager =
            LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        binding.playerPlaylistList.adapter = playlistAdapter
        binding.playerPlaylistList.itemAnimator = null
    }

    private fun setupSeekBar() {
        binding.playerSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.playerTimeCurrent.text =
                        PlaybackProgress.formatTime(PlaybackProgress.positionAtProgress(progress, durationMs))
                }
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar) {
                seekBarDragging = true
            }

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar) {
                seekBarDragging = false
                if (seekable) {
                    session.seekTo(PlaybackProgress.positionAtProgress(seekBar.progress, durationMs))
                } else {
                    notify(getString(R.string.player_seek_disabled))
                }
                updateProgressUi()
                scheduleHide()
            }
        })
    }

    private fun observeSession() {
        lifecycleScope.launch {
            session.state.collect { state -> renderState(state) }
        }
        lifecycleScope.launch {
            session.messages.collect { message ->
                Toast.makeText(this@PlayerActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
        lifecycleScope.launch {
            session.completedMedia.collect { completedId ->
                if (completedId == mediaId && !isFinishing) playNextRelatedEpisode(completedId)
            }
        }
    }

    /** 仅对能从文件名明确解析出同一剧名和集数的电视剧自动续播，避免把普通影片串起来。 */
    private fun playNextRelatedEpisode(completedId: Long) {
        lifecycleScope.launch {
            val nextId = withContext(Dispatchers.IO) {
                val current = container.mediaStore.byId(completedId) ?: return@withContext null
                val group = HomeListBuilder.groupVideosOf(container.mediaStore, current)
                val currentRequest = CoverQuery.fromTitle(current.title, current.durationMs)
                    ?: return@withContext null
                val currentMeta = runCatching {
                    container.mediaMetadata.getOrFetch(currentRequest)
                }.getOrNull()
                val currentEpisode = currentMeta?.episodeNumber ?: currentRequest.episode
                    ?: return@withContext null
                val currentSeason = currentMeta?.seasonNumber ?: currentRequest.season ?: 1
                val currentSeriesKeys = seriesKeys(currentRequest.title, currentMeta)
                val currentTmdbId = currentMeta?.tmdbId
                val related = mutableListOf<Triple<StoredMedia, Int, Int>>()
                for (media in group) {
                    val request = CoverQuery.fromTitle(media.title, media.durationMs) ?: continue
                    val meta = runCatching {
                        container.mediaMetadata.getOrFetch(request)
                    }
                        .getOrNull()
                    if (meta?.tmdbType == "movie") continue
                    val episode = meta?.episodeNumber ?: request.episode ?: continue
                    val season = meta?.seasonNumber ?: request.season ?: 1
                    val sameTmdbSeries = currentTmdbId != null && meta?.tmdbId == currentTmdbId
                    val sameTitle = seriesKeys(request.title, meta).any(currentSeriesKeys::contains)
                    if (sameTmdbSeries || sameTitle) related += Triple(media, season, episode)
                }
                related.asSequence().filter { (_, season, episode) ->
                        season > currentSeason || (season == currentSeason && episode > currentEpisode)
                    }
                    .sortedWith(compareBy<Triple<StoredMedia, Int, Int>> { it.second }
                        .thenBy { it.third }
                        .thenBy { it.first.title.lowercase() })
                    .firstOrNull()?.first?.id
            }
            if (nextId != null && !isFinishing && mediaId == completedId) {
                mediaId = nextId
                resumeHintShown = false
                dismissResumeHint()
                lastShownError = null
                lastTracksVersion = -1
                session.openFullscreen(nextId)
                attachIfFullscreen()
            } else if (!isFinishing && mediaId == completedId) {
                // 没有后续集时才结束全屏会话，保留“无缝续播”的结束事件窗口。
                session.exitAndRelease()
                finish()
            }
        }
    }

    private fun normalizeSeriesTitle(title: String): String =
        Normalizer.normalize(title, Normalizer.Form.NFKC)
            .lowercase()
            .filter(Char::isLetterOrDigit)

    private fun seriesKeys(title: String, meta: com.dlna.tvplayer.metadata.MediaMetadata?): Set<String> =
        buildSet {
            add(normalizeSeriesTitle(title))
            meta?.title?.takeIf { it.isNotBlank() }?.let { add(normalizeSeriesTitle(it)) }
            meta?.aliases.orEmpty().forEach { alias ->
                if (alias.isNotBlank()) add(normalizeSeriesTitle(alias))
            }
        }.filter(String::isNotBlank).toSet()

    // ---------------- 会话状态渲染 ----------------

    /** 顶栏片名：先显示本地解析结果，网络元数据返回后替换为交叉对比后的最优中文名。 */
    private suspend fun isAdultMedia(id: Long): Boolean = withContext(Dispatchers.IO) {
        val media = container.mediaStore.byId(id) ?: return@withContext false
        val (titles, parents) = container.mediaStore.directoryMaps(media.deviceId)
        CoverTargets.dirPathOf(media, titles, parents)?.split('/')
            ?.any(com.dlna.tvplayer.data.AdultDirectory::isAdultTitle) == true
    }

    private fun renderTitle(rawTitle: String, durationMs: Long?) {
        if (playerTitleRaw != rawTitle || playerTitleDurationMs != durationMs) {
            playerTitleRaw = rawTitle
            playerTitleDurationMs = durationMs
            playerTitleJob?.cancel()
            playerTitleJob = null
            val local = titleResolver.local(rawTitle)
            playerTitleDisplay = local
            MediaTitleUi.show(binding.playerTitle, binding.playerFile, local)
            val currentId = mediaId
            playerTitleJob = lifecycleScope.launch {
                val display = titleResolver.resolve(rawTitle, allowFetch = true, durationMs = durationMs, adult = isAdultMedia(currentId))
                if (mediaId == currentId && playerTitleRaw == rawTitle && playerTitleDurationMs == durationMs) {
                    playerTitleDisplay = display
                    MediaTitleUi.show(binding.playerTitle, binding.playerFile, display)
                }
            }
        } else {
            playerTitleDisplay?.let { MediaTitleUi.show(binding.playerTitle, binding.playerFile, it) }
        }
    }

    private fun renderState(state: PlaybackUiState) {
        val previous = previousState
        previousState = state
        if (state.mode == PlaybackMode.NONE) {
            if (previous != null && !isFinishing) finish()
            return
        }
        if (state.mode != PlaybackMode.FULLSCREEN) return

        renderTitle(state.title, state.durationMs.takeIf { it > 0L })
        binding.playerStatus.text = statusText(state)
        updateOffsetLabel()

        seekable = state.seekable
        durationMs = state.durationMs
        // 长按跳转预览或拖动进度条时不覆盖预览位置，只同步总时长。
        if (seekTracking || seekBarDragging) {
            updateDurationUi()
        } else {
            updateProgressUi()
        }

        if (panelVisible && state.tracksVersion != lastTracksVersion) {
            lastTracksVersion = state.tracksVersion
            buildSubtitleOptions()
        }

        val error = state.error
        if (error != null) {
            if (error != lastShownError) {
                lastShownError = error
                showControls()
            }
        } else {
            lastShownError = null
        }

        val previousPlayerState = previous?.playerState
        when (state.playerState) {
            PlayerState.Playing -> {
                if (previousPlayerState != PlayerState.Playing) onPlaying(state)
            }

            PlayerState.Paused -> {
                if (previousPlayerState != PlayerState.Paused) {
                    showControls()
                    hideHandler.removeCallbacks(hideControlsRunnable)
                }
            }

            else -> Unit
        }

        renderColorUi(state)
        syncPauseBadge(state)
    }

    // ---------------- 画面 · 色彩输出 ----------------

    private fun renderColorUi(state: PlaybackUiState) {
        // 短暂生效路径提示优先；被阻止时持续显示精确降级文案
        val notice = state.colorPathNotice ?: state.blockedMessage
        if (notice.isNullOrBlank()) {
            binding.playerColorNotice.visibility = View.GONE
        } else {
            binding.playerColorNotice.text = notice
            binding.playerColorNotice.visibility = View.VISIBLE
            binding.playerColorNotice.isClickable = state.colorPathNotice == null && state.blockedMessage != null
        }
        // 不可跳转流切换确认
        val prompt = state.colorSwitchPrompt
        if (prompt == null) {
            switchPromptDialog?.let { dialog ->
                if (dialog.isShowing) dialog.dismiss()
            }
            switchPromptDialog = null
        } else if (switchPromptDialog?.isShowing != true) {
            switchPromptDialog = android.app.AlertDialog.Builder(this)
                .setMessage(prompt)
                .setPositiveButton(R.string.player_color_switch_confirm) { _, _ -> session.confirmColorSwitch() }
                .setNegativeButton(R.string.player_color_switch_cancel) { _, _ -> session.cancelColorSwitch() }
                .setOnCancelListener { session.cancelColorSwitch() }
                .show()
        }
        if (colorPanelVisible) {
            val signature = colorPanelSignatureOf(state)
            if (signature != colorPanelSignature) {
                colorPanelSignature = signature
                buildColorOptions(state)
            }
        }
    }

    private fun colorPanelSignatureOf(state: PlaybackUiState): String = buildString {
        append(state.colorPlan?.hashCode()).append('|')
        append(state.colorRequestedMode).append('|')
        append(state.colorModeSource).append('|')
        append(state.blockedMessage).append('|')
        append(state.colorPlan?.actualPathLabel).append('|')
        append(state.compatibleVariantsChecked).append('|')
        state.compatibleVariants.forEach { append(it.url).append(',') }
    }

    private fun openColorPanel() {
        if (panelVisible) closeSubtitlePanel()
        if (playlistVisible) closePlaylist()
        if (seekTracking) finishSeekHold()
        colorPanelVisible = true
        colorPanelSignature = null
        hideHandler.removeCallbacks(hideControlsRunnable)
        binding.playerColorPanel.visibility = View.VISIBLE
        buildColorOptions(session.state.value)
        binding.playerColorOptions.getChildAt(0)?.requestFocus()
    }

    private fun closeColorPanel() {
        if (!colorPanelVisible) return
        colorPanelVisible = false
        binding.playerColorPanel.visibility = View.GONE
        if (controlsVisible) binding.playerSeek.requestFocus() else binding.playerRoot.requestFocus()
        scheduleHide()
    }

    private fun buildColorOptions(state: PlaybackUiState) {
        val container = binding.playerColorOptions
        container.removeAllViews()
        val source = when (state.colorModeSource) {
            ColorModeSource.PER_MEDIA_OVERRIDE -> getString(R.string.player_color_source_override)
            ColorModeSource.GLOBAL_DEFAULT -> getString(R.string.player_color_source_global)
        }
        binding.playerColorCurrent.text = getString(
            R.string.player_color_current,
            state.colorRequestedMode.label,
            source,
        )
        val activeLabel = state.colorPlan?.actualPathLabel
        binding.playerColorActive.text = if (activeLabel.isNullOrBlank()) {
            getString(R.string.player_color_active_unknown)
        } else {
            getString(R.string.player_color_active, activeLabel)
        }

        val plan = state.colorPlan
        listOf(
            ColorOutputMode.AUTO,
            ColorOutputMode.NATIVE,
            ColorOutputMode.FORCE_SDR,
            ColorOutputMode.HDR10_COMPAT,
            ColorOutputMode.DV_COMPAT,
        ).forEach { mode ->
            val availability = plan?.optionAvailability?.get(mode)
            val available = availability?.available ?: (mode == ColorOutputMode.AUTO)
            val reason = availability?.reason
            val label = mode.label + if (available) "" else getString(R.string.player_color_unavailable_suffix)
            addColorOption(
                container = container,
                title = label,
                subtitle = if (available) null else reason,
                enabled = available,
                onClick = {
                    if (available) {
                        session.selectColorOutputMode(mode)
                        closeColorPanel()
                    } else {
                        notify(reason ?: getString(R.string.player_color_blocked_message))
                    }
                },
            )
        }
        addColorOption(
            container = container,
            title = getString(R.string.player_color_restore_auto),
            subtitle = null,
            enabled = true,
            onClick = {
                session.restoreAutoColorOutput()
                closeColorPanel()
            },
        )
        addColorOption(
            container = container,
            title = getString(R.string.player_color_open_info),
            subtitle = null,
            enabled = true,
            onClick = {
                closeColorPanel()
                openPlaybackInfo()
            },
        )

        // 被阻止时：展示精确降级文案与同目录兼容版本
        val blocked = state.blockedMessage
        if (!blocked.isNullOrBlank()) {
            addColorSection(container, blocked)
        }
        if (!blocked.isNullOrBlank() || state.compatibleVariantsChecked || state.compatibleVariants.isNotEmpty()) {
            addColorSection(container, getString(R.string.player_color_variants_title))
            when {
                state.compatibleVariants.isNotEmpty() -> state.compatibleVariants.forEach { variant ->
                    addColorOption(
                        container = container,
                        title = variant.label,
                        subtitle = variant.protocolInfo,
                        enabled = true,
                        onClick = {
                            session.switchToCompatibleVariant(variant)
                            closeColorPanel()
                        },
                    )
                }

                state.compatibleVariantsChecked ->
                    addColorSection(container, getString(R.string.player_color_variants_empty))

                else -> addColorSection(container, getString(R.string.player_color_variants_checking))
            }
        }
    }

    private fun addColorSection(container: android.widget.LinearLayout, text: String) {
        val view = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(androidx.core.content.ContextCompat.getColor(this@PlayerActivity, R.color.text_secondary))
            setPadding(8, 14, 8, 8)
        }
        container.addView(view)
    }

    /** 色彩输出选项行：不可用项仍可聚焦以便查看禁用原因，但确认不会切换。 */
    private fun addColorOption(
        container: android.widget.LinearLayout,
        title: String,
        subtitle: String?,
        enabled: Boolean,
        onClick: () -> Unit,
    ) {
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            setBackgroundResource(R.drawable.top_bar_button_bg)
            setPadding(24, 16, 24, 16)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 10 }
            setOnClickListener { onClick() }
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(
                androidx.core.content.ContextCompat.getColor(
                    this@PlayerActivity,
                    if (enabled) R.color.text_primary else R.color.text_secondary,
                ),
            )
        }
        row.addView(titleView)
        if (!subtitle.isNullOrBlank()) {
            val subtitleView = TextView(this).apply {
                text = subtitle
                textSize = 12f
                setTextColor(androidx.core.content.ContextCompat.getColor(this@PlayerActivity, R.color.text_secondary))
                setPadding(0, 4, 0, 0)
            }
            row.addView(subtitleView)
        }
        container.addView(row)
        // 默认焦点落在第一项可用选项上
        if (container.childCount == 1 && enabled) row.requestFocus()
    }

    private fun openPlaybackInfo() {
        startActivity(PlaybackInfoActivity.intent(this))
    }

    /**
     * 暂停时在画面中央显示醒目的暂停标识（参考主流影视网站的大图标提示）：
     * 恢复播放、退出全屏或长按跳转预览（中央由跳转提示占用）时收起。
     */
    private fun syncPauseBadge(state: PlaybackUiState) {
        val shouldShow = state.mode == PlaybackMode.FULLSCREEN &&
            state.playerState == PlayerState.Paused &&
            !seekTracking
        if (shouldShow == pauseBadgeVisible) return
        pauseBadgeVisible = shouldShow
        val badge = binding.playerPauseBadge
        badge.animate().cancel()
        if (shouldShow) {
            badge.visibility = View.VISIBLE
            badge.alpha = 0f
            badge.scaleX = PAUSE_BADGE_SCALE_FROM
            badge.scaleY = PAUSE_BADGE_SCALE_FROM
            badge.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(PAUSE_BADGE_SHOW_MS)
                .start()
        } else {
            badge.animate()
                .alpha(0f)
                .setDuration(PAUSE_BADGE_HIDE_MS)
                .withEndAction {
                    if (!pauseBadgeVisible) badge.visibility = View.GONE
                }
                .start()
        }
    }

    private fun statusText(state: PlaybackUiState): String = when {
        state.error != null -> getString(R.string.player_error, state.error)
        state.preparing -> getString(R.string.player_loading)
        state.playerState == PlayerState.Opening -> getString(R.string.player_loading)
        state.ready && state.playerState == PlayerState.Idle -> getString(R.string.player_loading)
        state.playerState == PlayerState.Playing ||
            state.playerState == PlayerState.Paused ||
            state.playerState == PlayerState.Ended -> ""

        // 被色彩策略阻止时 ready 会置 false，但这不是"缺少资源地址"，提示由降级文案承担
        state.mediaId > 0 && !state.ready && state.blockedMessage == null -> getString(R.string.player_no_resource)
        else -> ""
    }

    private fun onPlaying(state: PlaybackUiState) {
        if (!resumeHintShown && state.showResumeHint) {
            resumeHintShown = true
            showResumeHint()
        }
        scheduleHide()
    }

    // ---------------- UI 状态 ----------------

    private fun updateProgressUi() {
        val position = if (seekTracking) currentSeekHoldTarget() else session.positionMs
        val duration = durationMs.coerceAtLeast(0)
        binding.playerSeek.isEnabled = seekable
        binding.playerSeek.progress = PlaybackProgress.progressOf(position, duration)
        binding.playerTimeCurrent.text = PlaybackProgress.formatTime(position)
        if (binding.playerSeekHud.visibility == View.VISIBLE) {
            binding.playerSeekTarget.text = PlaybackProgress.formatTime(position)
            binding.playerSeekDelta.text = formatSeekDelta(position - seekBaseMs)
            binding.playerSeekBar.setRatios(
                targetRatio = PlaybackProgress.progressOf(position, duration) / PlaybackProgress.SEEK_PROGRESS_MAX.toFloat(),
                baseRatio = PlaybackProgress.progressOf(seekBaseMs, duration) / PlaybackProgress.SEEK_PROGRESS_MAX.toFloat(),
            )
        }
        binding.playerTimeTotal.text = PlaybackProgress.formatTime(duration)
        updateBottomProgress(PlaybackProgress.progressOf(position, duration).toFloat() / PlaybackProgress.SEEK_PROGRESS_MAX)
    }

    private fun updateBottomProgress(ratio: Float) {
        binding.playerBottomProgress.setProgress(ratio)
    }

    private fun updateDurationUi() {
        val duration = durationMs.coerceAtLeast(0)
        binding.playerSeek.isEnabled = seekable
        binding.playerTimeTotal.text = PlaybackProgress.formatTime(duration)
    }

    private fun showControls(focusSeek: Boolean = true) {
        if (playlistVisible) return
        val firstReveal = !controlsVisible
        controlsVisible = true
        binding.playerTop.visibility = View.VISIBLE
        binding.playerControls.visibility = View.VISIBLE
        // 控件首次出现时把焦点放到进度条；已有焦点在控件内时保持，避免媒体键抢走焦点。
        if (!panelVisible && focusSeek && (firstReveal || !focusInControls())) {
            binding.playerSeek.requestFocus()
        }
        scheduleHide()
    }

    private fun hideControls() {
        controlsVisible = false
        binding.playerTop.visibility = View.GONE
        binding.playerControls.visibility = View.GONE
        binding.playerRoot.requestFocus()
    }

    private fun scheduleHide() {
        hideHandler.removeCallbacks(hideControlsRunnable)
        if (session.isPlaying && !panelVisible && !playlistVisible && !colorPanelVisible) {
            hideHandler.postDelayed(hideControlsRunnable, CONTROLS_TIMEOUT_MS)
        }
    }

    private fun notify(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ---------------- 播放控制 ----------------

    private fun togglePlayPause() {
        session.togglePlayPause()
        showControls()
    }

    private fun seekBy(deltaMs: Long) {
        if (!seekable) {
            notify(getString(R.string.player_seek_disabled))
            return
        }
        // session.positionMs 在跳转生效前返回待生效目标，连续快进/快退才能正确累加。
        val target = PlaybackProgress.clampSeek(session.positionMs + deltaMs, durationMs)
        session.seekTo(target)
        updateProgressUi()
        scheduleHide()
    }

    private fun showAudioTracks() {
        val tracks = session.audioTracks()
        if (tracks.isEmpty()) {
            notify(getString(R.string.player_audio_none))
            return
        }
        val names = tracks.map { it.name.ifBlank { "音轨 ${it.id}" } }
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.player_audio_track)
            .setItems(names.toTypedArray()) { _, index ->
                session.selectAudioTrack(tracks[index].id)
            }
            .show()
    }

    // ---------------- 字幕面板 ----------------

    private fun openSubtitlePanel() {
        if (playlistVisible) closePlaylist()
        if (colorPanelVisible) closeColorPanel()
        if (seekTracking) finishSeekHold()
        panelVisible = true
        hideHandler.removeCallbacks(hideControlsRunnable)
        lastTracksVersion = session.state.value.tracksVersion
        buildSubtitleOptions()
        binding.playerSubtitlePanel.visibility = View.VISIBLE
        binding.playerOffsetHint.visibility = View.GONE
        (binding.playerSubtitleOptions.getChildAt(0) ?: binding.playerOffsetControl).requestFocus()
    }

    private fun toggleSubtitlePanel() {
        if (panelVisible) closeSubtitlePanel() else openSubtitlePanel()
    }

    private fun closeSubtitlePanel() {
        panelVisible = false
        binding.playerSubtitlePanel.visibility = View.GONE
        if (controlsVisible) binding.playerSeek.requestFocus() else binding.playerRoot.requestFocus()
        scheduleHide()
    }

    private fun buildSubtitleOptions() {
        val container = binding.playerSubtitleOptions
        container.removeAllViews()
        val state = session.state.value
        val saved = state.subtitle

        addOption(container, getString(R.string.player_subtitle_off)) {
            session.disableSubtitle()
            closeSubtitlePanel()
        }
        addOption(container, getString(R.string.player_subtitle_online)) {
            closeSubtitlePanel()
            session.pause()
            subtitleSearchLauncher.launch(
                SubtitleSearchActivity.intent(this, mediaId, state.title),
            )
        }
        val localPath = saved?.storagePath?.takeIf { it.isNotBlank() && File(it).exists() }
        if (localPath != null) {
            val name = saved.displayName ?: File(localPath).name
            addOption(container, getString(R.string.player_subtitle_local) + "：" + name) {
                session.applySubtitleFile(localPath, saved.offsetMs)
                closeSubtitlePanel()
            }
        } else if (state.hasSubtitleBinding && saved?.storagePath != null) {
            // 绑定记录还在但字幕文件已不在：提供直接重新搜索/下载的入口，而不是让字幕"丢失"。
            val name = saved.displayName ?: File(saved.storagePath).name
            addOption(container, getString(R.string.player_subtitle_local_missing, name)) {
                closeSubtitlePanel()
                session.pause()
                subtitleSearchLauncher.launch(
                    SubtitleSearchActivity.intent(this, mediaId, state.title),
                )
            }
        }
        state.declaredSubtitles.forEach { subtitle ->
            val name = declaredSubtitleName(subtitle.url)
            addOption(container, getString(R.string.player_subtitle_external) + "：" + name) {
                closeSubtitlePanel()
                val targetMediaId = mediaId
                notify(getString(R.string.player_subtitle_external_loading))
                lifecycleScope.launch {
                    val repository = (application as TvPlayerApp).container.subtitleRepository
                    val result = withContext(Dispatchers.IO) {
                        repository.importDeclared(targetMediaId, subtitle)
                    }
                    if (mediaId != targetMediaId || isFinishing) return@launch
                    when (result) {
                        is SubtitleDownloadResult.Success -> session.applyImportedSubtitle(result.binding)
                        is SubtitleDownloadResult.Failure ->
                            notify(getString(R.string.player_subtitle_external_failed, result.message))
                        else ->
                            notify(getString(R.string.player_subtitle_external_failed, "字幕文件格式不支持"))
                    }
                }
            }
        }
        session.subtitleTracks().forEach { track ->
            addOption(container, getString(R.string.player_subtitle_embedded) + "：" + track.name) {
                session.selectSubtitleTrack(track.id)
                closeSubtitlePanel()
            }
        }
        // 底部按钮已隐藏，音轨入口并入菜单键打开的面板。
        addOption(container, getString(R.string.player_audio_track)) {
            showAudioTracks()
        }
        updateOffsetLabel()
    }

    private fun addOption(container: android.widget.LinearLayout, label: String, onClick: () -> Unit) {
        val view = android.widget.TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(androidx.core.content.ContextCompat.getColor(this@PlayerActivity, R.color.text_primary))
            setBackgroundResource(R.drawable.top_bar_button_bg)
            isFocusable = true
            isClickable = true
            setPadding(24, 20, 24, 20)
            setOnClickListener { onClick() }
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 12 }
        }
        container.addView(view)
    }

    private fun declaredSubtitleName(url: String): String {
        val raw = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val decoded = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return decoded.takeIf { it.isNotBlank() } ?: getString(R.string.player_subtitle_external)
    }

    private fun adjustOffset(deltaMs: Long) {
        session.adjustOffset(deltaMs)
        updateOffsetLabel()
    }

    private fun updateOffsetLabel() {
        binding.playerOffsetControl.text =
            getString(R.string.player_offset_item, session.state.value.subtitleOffsetMs)
    }

    // ---------------- 同分组播放列表 ----------------

    private fun togglePlaylist() {
        if (playlistVisible) closePlaylist() else openPlaylist()
    }

    private fun openPlaylist() {
        if (seekTracking) finishSeekHold()
        if (panelVisible) closeSubtitlePanel()
        if (colorPanelVisible) closeColorPanel()
        hideHandler.removeCallbacks(hideControlsRunnable)
        playlistLoadJob?.cancel()
        val currentId = mediaId
        playlistLoadJob = lifecycleScope.launch {
            val items = loadPlaylistItems(currentId)
            if (mediaId != currentId || isFinishing) return@launch
            if (items.isEmpty()) {
                notify(getString(R.string.player_playlist_empty))
                scheduleHide()
                return@launch
            }
            showPlaylist(items)
        }
    }

    private suspend fun loadPlaylistItems(currentId: Long): List<StoredMedia> {
        val mediaStore = (application as TvPlayerApp).container.mediaStore
        return withContext(Dispatchers.IO) {
            HomeListBuilder.groupVideosOf(mediaStore, currentId)
        }
    }

    private fun showPlaylist(items: List<StoredMedia>) {
        playlistVisible = true
        controlsVisible = false
        binding.playerTop.visibility = View.GONE
        binding.playerControls.visibility = View.GONE
        val currentIndex = items.indexOfFirst { it.id == mediaId }.coerceAtLeast(0)
        playlistAdapter.submit(items, currentId = mediaId)
        binding.playerPlaylist.visibility = View.VISIBLE
        binding.playerPlaylistList.scrollToPosition(currentIndex)
        binding.playerPlaylistList.post { focusPlaylistItem(currentIndex) }
    }

    private fun focusPlaylistItem(position: Int, attempt: Int = 0) {
        if (!playlistVisible) return
        val holder = binding.playerPlaylistList.findViewHolderForAdapterPosition(position)
        if (holder != null) {
            holder.itemView.requestFocus()
            return
        }
        if (attempt < 4) {
            binding.playerPlaylistList.postDelayed({
                focusPlaylistItem(position, attempt + 1)
            }, 50L)
        }
    }

    private fun closePlaylist() {
        if (!playlistVisible) return
        playlistVisible = false
        playlistLoadJob?.cancel()
        binding.playerPlaylist.visibility = View.GONE
        binding.playerRoot.requestFocus()
        scheduleHide()
    }

    private fun switchToMedia(targetId: Long) {
        if (targetId == mediaId) {
            closePlaylist()
            return
        }
        closePlaylist()
        dismissResumeHint()
        resumeHintShown = false
        lastShownError = null
        lastTracksVersion = -1
        mediaId = targetId
        session.openFullscreen(targetId)
        // 页内切换时旧输出已在清理阶段解绑，需要重新绑定到新引擎。
        attachIfFullscreen()
    }

    /** 播放列表封面只读本地已保存版本，解析稳定 mediaKey 与本地文件版本（无则显示占位）。 */
    private suspend fun resolveSavedCover(media: StoredMedia): Pair<String, Int>? = withContext(Dispatchers.IO) {
        val store = container.coverStore
        val device = container.deviceStore.byId(media.deviceId) ?: return@withContext null
        val titles = container.mediaStore.directoryTitles(media.deviceId)
        val parents = container.mediaStore.directoryParents(media.deviceId)
        val resolved = CoverTargets.resolve(
            coverStore = store,
            media = media,
            deviceUdn = device.udn,
            directoryTitles = titles,
            directoryParents = parents,
            controlUrl = device.controlUrl,
            titleKey = CoverQuery.fromTitle(media.title, media.durationMs)?.cacheKey,
        ) ?: return@withContext null
        val record = store.record(resolved.first) ?: return@withContext null
        if (record.version > 0) resolved.first to record.version else null
    }

    private class PlaylistAdapter(
        private val posterLoader: PosterLoader,
        private val titleResolver: MediaTitleResolver,
        private val scope: CoroutineScope,
        private val onClick: (StoredMedia) -> Unit,
        private val isAdultMedia: suspend (Long) -> Boolean,
        private val coverResolver: suspend (StoredMedia) -> Pair<String, Int>?,
    ) : RecyclerView.Adapter<PlaylistAdapter.Holder>() {

        private val items = mutableListOf<StoredMedia>()
        private var currentId: Long = 0L

        @SuppressLint("NotifyDataSetChanged")
        fun submit(newItems: List<StoredMedia>, currentId: Long) {
            items.clear()
            items.addAll(newItems)
            this.currentId = currentId
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_playlist_card, parent, false)
            return Holder(posterLoader, titleResolver, scope, onClick, coverResolver, view)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val media = items[position]
            holder.bind(media, isCurrent = media.id == currentId)
        }

        override fun onViewRecycled(holder: Holder) {
            holder.cancel()
        }

        inner class Holder(
            private val posterLoader: PosterLoader,
            private val titleResolver: MediaTitleResolver,
            private val scope: CoroutineScope,
            private val onClick: (StoredMedia) -> Unit,
            private val coverResolver: suspend (StoredMedia) -> Pair<String, Int>?,
            view: View,
        ) : RecyclerView.ViewHolder(view) {
            private val cover: ImageView = view.findViewById(R.id.playlist_card_cover)
            private val title: TextView = view.findViewById(R.id.playlist_card_title)
            private val file: TextView = view.findViewById(R.id.playlist_card_file)
            private val meta: TextView = view.findViewById(R.id.playlist_card_meta)
            private val currentBadge: TextView = view.findViewById(R.id.playlist_card_current)
            private var loadedKey: String? = null
            private var loadJob: Job? = null

            fun bind(media: StoredMedia, isCurrent: Boolean) {
                meta.text = MediaFormat.metaLine(media.date, media.durationMs, media.resolution)
                currentBadge.visibility = if (isCurrent) View.VISIBLE else View.GONE
                itemView.setOnClickListener { onClick(media) }
                val key = "${media.id}|${media.albumArtUrl.orEmpty()}|${media.title}"
                if (key == loadedKey) return
                loadedKey = key
                MediaTitleUi.show(title, file, titleResolver.local(media.title))
                loadJob?.cancel()
                cover.setImageDrawable(null)
                loadJob = scope.launch {
                    val saved = coverResolver(media)
                    val bitmap = saved?.let {
                        posterLoader.loadSaved(it.first, it.second, COVER_TARGET_W, COVER_TARGET_H)
                    }
                    if (loadedKey == key && bitmap != null) cover.setImageBitmap(bitmap)
                    // 网络元数据返回后再把中文名替换为交叉对比后的最优结果。
                    val display = titleResolver.resolve(media.title, allowFetch = true, durationMs = media.durationMs, adult = isAdultMedia(media.id))
                    if (loadedKey == key) MediaTitleUi.show(title, file, display)
                }
            }

            fun cancel() {
                loadJob?.cancel()
                loadJob = null
                loadedKey = null
                cover.setImageDrawable(null)
            }
        }

        private companion object {
            const val COVER_TARGET_W = 160
            const val COVER_TARGET_H = 240
        }
    }

    // ---------------- 按键 ----------------

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode

        // 菜单键打开/收起字幕与音轨面板（底部按钮已隐藏）。
        if (code == KeyEvent.KEYCODE_MENU) {
            if (colorPanelVisible) {
                if (event.action == KeyEvent.ACTION_DOWN) closeColorPanel()
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggleSubtitlePanel()
            return true
        }

        // 色彩输出面板：交给焦点系统处理方向键与确认键，仅拦截返回键。
        if (colorPanelVisible) {
            return when (code) {
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP) closeColorPanel()
                    true
                }

                else -> super.dispatchKeyEvent(event)
            }
        }

        if (panelVisible) {
            return when (code) {
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP) closeSubtitlePanel()
                    true
                }

                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (currentFocus?.id == R.id.player_offset_control) {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            adjustOffset(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -OFFSET_STEP_MS else OFFSET_STEP_MS)
                        }
                        true
                    } else {
                        super.dispatchKeyEvent(event)
                    }
                }

                else -> super.dispatchKeyEvent(event)
            }
        }

        RemoteKeyMap.mapMediaKey(code)?.let { command ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastMediaKeyAt >= MEDIA_KEY_DEBOUNCE_MS) {
                    lastMediaKeyAt = now
                    executeCommand(command)
                }
                return true
            }
            return false
        }

        if (playlistVisible) {
            return when (code) {
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP) closePlaylist()
                    true
                }

                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) closePlaylist()
                    true
                }

                else -> super.dispatchKeyEvent(event)
            }
        }

        // 续播提示有效期内按左键：立即从头播放并消费本次按键，不进入普通快退。
        if (code == KeyEvent.KEYCODE_DPAD_LEFT && isResumeHintActive()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                restartFromBeginning()
            }
            return true
        }

        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> return handleDirectionKey(event, -RemoteKeyMap.SEEK_STEP_MS)
            KeyEvent.KEYCODE_DPAD_RIGHT -> return handleDirectionKey(event, RemoteKeyMap.SEEK_STEP_MS)

            KeyEvent.KEYCODE_BACK -> {
                if (event.action == KeyEvent.ACTION_UP) handleBackPressed()
                return true
            }

            KeyEvent.KEYCODE_DPAD_UP -> return handleUpKey(event)

            KeyEvent.KEYCODE_DPAD_DOWN -> return handleDownKey(event)

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                return handleConfirmKey(event)
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * 左右键：
     * - 控制栏隐藏、跳转进行中、焦点不在控件内或焦点在进度条上：±10 秒跳转；
     * - 控制栏可见且焦点在进度条上：±10 秒跳转；其余控件（如字幕面板按钮）按 View 默认焦点处理。
     */
    @SuppressLint("RestrictedApi")
    private fun handleDirectionKey(event: KeyEvent, deltaMs: Long): Boolean {
        if (seekTracking || !controlsVisible || !focusInControls()) {
            return handleSeekKey(event, deltaMs)
        }
        if (currentFocus?.id == R.id.player_seek) {
            return handleSeekKey(event, deltaMs)
        }
        if (event.action == KeyEvent.ACTION_DOWN) scheduleHide()
        return super.dispatchKeyEvent(event)
    }

    @SuppressLint("RestrictedApi")
    private fun handleUpKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (!controlsVisible) {
                showControls()
                return true
            }
            if (!focusInControls()) {
                binding.playerSeek.requestFocus()
                scheduleHide()
                return true
            }
            scheduleHide()
        }
        return super.dispatchKeyEvent(event)
    }

    @SuppressLint("RestrictedApi")
    private fun handleDownKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // 焦点在底部入口按钮上时先回到进度条，其余情况按下键打开播放列表。
        val focused = currentFocus?.id
        if (focused == R.id.player_color_entry || focused == R.id.player_info_entry) {
            return super.dispatchKeyEvent(event)
        }
        if (event.repeatCount == 0) togglePlaylist()
        return true
    }

    @SuppressLint("RestrictedApi")
    private fun handleConfirmKey(event: KeyEvent): Boolean {
        if (!controlsVisible) {
            if (event.action == KeyEvent.ACTION_DOWN) showControls()
            return true
        }
        val focused = currentFocus
        val activatePlayer = focused == null || !focusInControls() || focused.id == R.id.player_seek
        if (activatePlayer) {
            if (event.action == KeyEvent.ACTION_DOWN) togglePlayPause()
            return true
        }
        // 焦点在按钮上时交给 View 自行处理按下与点击，激活当前焦点项。
        return super.dispatchKeyEvent(event)
    }

    /**
     * 左右键：单击 ±10 秒；按住超过 0.3 秒后按 [HoldSeekPolicy] 逐级加速，
     * 按住期间按 [SeekPreviewThrottle] 节流预览画面与目标位置，抬起时提交最终目标，
     * 避免每个刷新周期都 seek 造成服务端压力。
     */
    private fun handleSeekKey(event: KeyEvent, deltaMs: Long): Boolean {
        val direction = if (deltaMs >= 0) 1 else -1
        if (!seekable) {
            if (event.action == KeyEvent.ACTION_UP) notify(getString(R.string.player_seek_disabled))
            return true
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (!seekTracking) {
                    startSeekHold(direction, session.positionMs)
                } else if (direction != seekDirection) {
                    // 按住期间换向：以当前预览目标为新起点重新计时。
                    startSeekHold(direction, currentSeekHoldTarget())
                }
            }

            KeyEvent.ACTION_UP -> {
                if (seekTracking) finishSeekHold()
            }
        }
        return true
    }

    private fun startSeekHold(direction: Int, baseMs: Long) {
        seekTracking = true
        seekDirection = direction
        syncPauseBadge(session.state.value)
        seekBaseMs = baseMs
        seekHoldStartMs = SystemClock.elapsedRealtime()
        seekPreviewThrottle.reset()
        // 隐藏态左右键跳转只显示居中 HUD，不呼出控制栏、不夺走焦点，便于连续点按继续跳转。
        hideHandler.removeCallbacks(hideControlsRunnable)
        hideHandler.removeCallbacks(hideSeekHudRunnable)
        binding.playerSeekHud.animate().cancel()
        binding.playerSeekHud.alpha = 1f
        binding.playerSeekHud.visibility = View.VISIBLE
        updateSeekHoldPreview()
        hideHandler.removeCallbacks(seekHoldTickRunnable)
        hideHandler.postDelayed(seekHoldTickRunnable, SEEK_HOLD_TICK_MS)
    }

    private fun currentSeekHoldTarget(heldMs: Long = SystemClock.elapsedRealtime() - seekHoldStartMs): Long {
        val distance = HoldSeekPolicy.distanceMs(heldMs) * seekDirection
        return PlaybackProgress.clampSeek(seekBaseMs + distance, durationMs)
    }

    private fun updateSeekHoldPreview() {
        val now = SystemClock.elapsedRealtime()
        val heldMs = (now - seekHoldStartMs).coerceAtLeast(0L)
        val target = currentSeekHoldTarget(heldMs)
        val time = PlaybackProgress.formatTime(target)
        binding.playerTimeCurrent.text = time
        binding.playerSeek.progress = PlaybackProgress.progressOf(target, durationMs)
        updateBottomProgress(PlaybackProgress.progressOf(target, durationMs).toFloat() / PlaybackProgress.SEEK_PROGRESS_MAX)

        val multiplier = HoldSeekPolicy.multiplierFor(heldMs)
        binding.playerSeekDirection.scaleX = if (seekDirection >= 0) 1f else -1f
        binding.playerSeekLabel.text = getString(
            if (seekDirection >= 0) R.string.player_seek_forward_short else R.string.player_seek_rewind_short,
        )
        binding.playerSeekSpeed.text = getString(R.string.player_seek_speed, multiplier)
        binding.playerSeekSpeed.visibility = if (multiplier > 1) View.VISIBLE else View.GONE
        binding.playerSeekTarget.text = time
        binding.playerSeekDuration.text = getString(
            R.string.player_seek_duration_of,
            PlaybackProgress.formatTime(durationMs),
        )
        binding.playerSeekDelta.text = formatSeekDelta(target - seekBaseMs)
        binding.playerSeekBar.setRatios(
            targetRatio = PlaybackProgress.progressOf(target, durationMs) / PlaybackProgress.SEEK_PROGRESS_MAX.toFloat(),
            baseRatio = PlaybackProgress.progressOf(seekBaseMs, durationMs) / PlaybackProgress.SEEK_PROGRESS_MAX.toFloat(),
        )
        // 按住期间节流提交预览跳转，让画面随快进/快退目标实时刷新，而不是只在松开时跳一次。
        seekPreviewThrottle.requestTarget(target, heldMs, now)?.let { session.previewSeekTo(it) }
    }

    /** 位移量：相对起跳位置的有符号差值，例如 +1:30 / -0:10。 */
    private fun formatSeekDelta(deltaMs: Long): String {
        val sign = when {
            deltaMs > 0 -> "+"
            deltaMs < 0 -> "-"
            else -> ""
        }
        return sign + PlaybackProgress.formatTime(kotlin.math.abs(deltaMs))
    }

    private fun finishSeekHold() {
        val target = if (SystemClock.elapsedRealtime() - seekHoldStartMs < 300L) {
            PlaybackProgress.clampSeek(seekBaseMs + HoldSeekPolicy.TAP_DISTANCE_MS * seekDirection, durationMs)
        } else currentSeekHoldTarget()
        stopSeekHoldState()
        session.seekTo(target)
        updateProgressUi()
        scheduleHide()
        syncPauseBadge(session.state.value)
    }

    private fun stopSeekHoldState() {
        hideHandler.removeCallbacks(seekHoldTickRunnable)
        seekTracking = false
        seekDirection = 0
        seekPreviewThrottle.reset()
        hideHandler.removeCallbacks(hideSeekHudRunnable)
        hideHandler.postDelayed(hideSeekHudRunnable, SEEK_HUD_LINGER_MS)
    }

    private fun hideSeekHud() {
        binding.playerSeekHud.animate()
            .alpha(0f)
            .setDuration(SEEK_HUD_FADE_MS)
            .withEndAction {
                binding.playerSeekHud.visibility = View.GONE
                binding.playerSeekHud.alpha = 1f
            }
            .start()
    }

    // ---------------- 续播提示 ----------------

    private fun showResumeHint() {
        resumeHintActive = true
        resumeHintDeadlineMs = SystemClock.elapsedRealtime() + RESUME_HINT_TIMEOUT_MS
        binding.playerResumeHint.visibility = View.VISIBLE
        hideHandler.removeCallbacks(hideResumeHintRunnable)
        hideHandler.postDelayed(hideResumeHintRunnable, RESUME_HINT_TIMEOUT_MS)
    }

    private fun dismissResumeHint() {
        if (!resumeHintActive && binding.playerResumeHint.visibility != View.VISIBLE) return
        resumeHintActive = false
        resumeHintDeadlineMs = 0L
        hideHandler.removeCallbacks(hideResumeHintRunnable)
        binding.playerResumeHint.visibility = View.GONE
    }

    private fun isResumeHintActive(): Boolean =
        resumeHintActive && SystemClock.elapsedRealtime() <= resumeHintDeadlineMs

    /** 续播提示有效期内按左键：跳回开头继续播放，并关闭提示。 */
    private fun restartFromBeginning() {
        dismissResumeHint()
        if (!seekable) {
            notify(getString(R.string.player_seek_disabled))
            return
        }
        if (seekTracking) stopSeekHoldState()
        session.seekTo(0L)
        updateProgressUi()
        if (controlsVisible) scheduleHide()
    }

    private fun executeCommand(command: PlayerCommand) {
        when (command) {
            PlayerCommand.TogglePlayPause -> togglePlayPause()
            is PlayerCommand.SeekBy -> seekBy(command.deltaMs)
            PlayerCommand.ShowControls -> showControls()
            PlayerCommand.OpenPlaylist -> togglePlaylist()
            PlayerCommand.OpenSubtitlePanel -> toggleSubtitlePanel()
            PlayerCommand.Back -> handleBackPressed()
        }
    }

    private fun handleBackPressed() {
        if (colorPanelVisible) {
            closeColorPanel()
        } else if (panelVisible) {
            closeSubtitlePanel()
        } else if (playlistVisible) {
            closePlaylist()
        } else if (session.state.value.playerState == PlayerState.Paused) {
            // 暂停状态返回不进入小窗，保存进度后直接结束播放。
            session.exitAndRelease()
            finish()
        } else if (controlsVisible) {
            hideControls()
        } else if (session.enterMini()) {
            finish()
        } else {
            session.exitAndRelease()
            finish()
        }
    }

    /** 当前焦点是否位于播放控制栏内（进度条或底部入口按钮）。 */
    private fun focusInControls(): Boolean {
        val id = currentFocus?.id
        return id == R.id.player_seek || id == R.id.player_color_entry || id == R.id.player_info_entry
    }

    // ---------------- 生命周期 ----------------

    override fun onStart() {
        super.onStart()
        attachIfFullscreen()
    }

    override fun onResume() {
        super.onResume()
        attachIfFullscreen()
    }

    private fun attachIfFullscreen() {
        if (session.state.value.mode == PlaybackMode.FULLSCREEN) {
            session.attachOutput(this, binding.playerVideo)
        }
    }

    private fun saveProgressIfFullscreen() {
        val state = session.state.value
        if (state.mode == PlaybackMode.FULLSCREEN && state.mediaId == mediaId) {
            session.saveProgress()
        }
    }

    override fun onPause() {
        super.onPause()
        if (seekTracking) finishSeekHold()
        dismissResumeHint()
        saveProgressIfFullscreen()
        session.detachOutput(this)
    }

    override fun onStop() {
        super.onStop()
        saveProgressIfFullscreen()
        session.detachOutput(this)
    }

    override fun onDestroy() {
        switchPromptDialog?.dismiss()
        switchPromptDialog = null
        playlistLoadJob?.cancel()
        hideHandler.removeCallbacks(hideControlsRunnable)
        hideHandler.removeCallbacks(seekHoldTickRunnable)
        hideHandler.removeCallbacks(hideSeekHudRunnable)
        hideHandler.removeCallbacks(hideResumeHintRunnable)
        session.detachOutput(this)
        super.onDestroy()
    }

    override fun finish() {
        if (mediaId > 0L) {
            setResult(RESULT_OK, Intent().putExtra(RESULT_MEDIA_ID, mediaId))
        }
        super.finish()
    }
}
