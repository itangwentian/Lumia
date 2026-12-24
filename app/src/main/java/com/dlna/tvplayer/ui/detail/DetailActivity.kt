package com.dlna.tvplayer.ui.detail

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import com.dlna.tvplayer.R
import com.dlna.tvplayer.TvPlayerApp
import com.dlna.tvplayer.cover.CoverTarget
import com.dlna.tvplayer.cover.CoverTargets
import com.dlna.tvplayer.databinding.ActivityDetailBinding
import com.dlna.tvplayer.databinding.ItemDetailReviewBinding
import com.dlna.tvplayer.databinding.ViewMiniPlayerBinding
import com.dlna.tvplayer.metadata.MediaMetadata
import com.dlna.tvplayer.metadata.MediaReview
import com.dlna.tvplayer.ui.MediaTitleUi
import com.dlna.tvplayer.ui.MiniPlayerHost
import com.dlna.tvplayer.ui.home.CoverQuery
import com.dlna.tvplayer.ui.home.PosterLoader
import com.dlna.tvplayer.ui.player.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 影视介绍页：封面、年份/类型、豆瓣评分、导演演员、简介与热门影评，醒目“立即播放”按钮。
 * 有封面与简介时从首页进入，影评缺失时显示“暂无影评”；播放由本页“立即播放”按钮开始。
 */
class DetailActivity : ComponentActivity() {

    private lateinit var binding: ActivityDetailBinding
    private lateinit var miniPlayerHost: MiniPlayerHost
    private lateinit var posterLoader: PosterLoader
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container by lazy { (application as TvPlayerApp).container }

    private var mediaId = 0L
    private var cacheKey = ""
    private var rawFileName = ""
    private var rawTitleOnly = false
    private var durationMs: Long? = null
    private var albumArtUrl: String? = null
    private var coverMediaKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveMode()
        posterLoader = PosterLoader(
            cache = container.mediaCache,
            metadataRepository = container.mediaMetadata,
            coverStore = container.coverStore,
        )
        miniPlayerHost = MiniPlayerHost(
            activity = this,
            binding = ViewMiniPlayerBinding.bind(binding.root.findViewById(R.id.mini_player)),
            session = container.playback,
        )
        mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, 0L)
        cacheKey = intent.getStringExtra(EXTRA_CACHE_KEY).orEmpty()
        val fallbackTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        rawFileName = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty()
        rawTitleOnly = intent.getBooleanExtra(EXTRA_RAW_TITLE_ONLY, false)
        durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L).takeIf { it > 0L }
        albumArtUrl = intent.getStringExtra(EXTRA_ALBUM_ART_URL)?.takeIf { it.isNotBlank() }
        val initialTitle = rawFileName.ifBlank { fallbackTitle }
        if (rawTitleOnly) {
            MediaTitleUi.show(binding.detailTitle, binding.detailFile, MediaTitleUi.rawDisplay(initialTitle))
        } else {
            MediaTitleUi.bind(
                binding.detailTitle,
                binding.detailFile,
                initialTitle,
            )
        }
        binding.detailPlayButton.setOnClickListener {
            if (mediaId > 0L) PlayerActivity.start(this, mediaId)
        }
        binding.detailPlayButton.post { binding.detailPlayButton.requestFocus() }
        observeCoverUpdates()
        loadSavedCover()
        loadMetadata(fallbackTitle)
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val step = (resources.displayMetrics.density * 56f).toInt()
        val dy = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> step
            KeyEvent.KEYCODE_DPAD_UP -> -step
            else -> 0
        }
        if (dy != 0) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                binding.detailScroll.scrollBy(0, dy)
                binding.detailPlayButton.requestFocus()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 封面只读本地已保存版本；后台封面完成后通过版本更新事件刷新。 */
    private fun loadSavedCover() {
        uiScope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveCoverTarget() }
            if (resolved == null) {
                binding.detailCover.setImageDrawable(null)
                binding.detailBackdrop.setImageDrawable(null)
                return@launch
            }
            val (mediaKey, target) = resolved
            coverMediaKey = mediaKey
            val record = withContext(Dispatchers.IO) { container.coverStore.record(mediaKey) }
            val version = record?.version ?: 0
            if (version > 0) {
                showSavedCover(mediaKey, version)
            } else {
                binding.detailCover.setImageDrawable(null)
                binding.detailBackdrop.setImageDrawable(null)
                container.coverEngine.enqueueAuto(target, COVER_VISIBLE_PRIORITY)
            }
        }
    }

    private fun observeCoverUpdates() {
        uiScope.launch {
            container.coverEngine.updates.collect { update ->
                if (update.mediaKey == coverMediaKey) showSavedCover(update.mediaKey, update.version)
            }
        }
    }

    private fun showSavedCover(mediaKey: String, version: Int) {
        uiScope.launch {
            val bitmap = posterLoader.loadSaved(mediaKey, version, COVER_TARGET_W, COVER_TARGET_H) ?: return@launch
            if (coverMediaKey != mediaKey) return@launch
            binding.detailCover.setImageBitmap(bitmap)
            binding.detailBackdrop.setImageBitmap(bitmap)
        }
    }

    private fun resolveCoverTarget(): Pair<String, CoverTarget>? {
        val media = container.mediaStore.byId(mediaId) ?: return null
        val device = container.deviceStore.byId(media.deviceId) ?: return null
        val titles = container.mediaStore.directoryTitles(media.deviceId)
        val parents = container.mediaStore.directoryParents(media.deviceId)
        return CoverTargets.resolve(
            coverStore = container.coverStore,
            media = media,
            deviceUdn = device.udn,
            directoryTitles = titles,
            directoryParents = parents,
            controlUrl = device.controlUrl,
        )
    }

    private fun loadMetadata(fallbackTitle: String) {
        uiScope.launch {
            val request = CoverQuery.fromTitle(rawFileName.ifBlank { fallbackTitle }, durationMs)
            val meta = withContext(Dispatchers.IO) {
                val cached = request?.let { container.mediaMetadata.peek(it) }
                cached ?: request?.let { container.mediaMetadata.getOrFetch(it) }
            }
            render(meta, fallbackTitle)
            if (meta != null && meta.found && meta.reviewsRevision < MediaMetadata.REVIEWS_REVISION) {
                uiScope.launch {
                    val refreshed = withContext(Dispatchers.IO) {
                        container.mediaMetadata.refreshReviewsIfStale(request, meta)
                    }
                    if (refreshed != null) render(refreshed, fallbackTitle)
                }
            }
        }
    }

    private fun render(meta: MediaMetadata?, fallbackTitle: String) {
        val raw = rawFileName.ifBlank { fallbackTitle }
        if (rawTitleOnly) {
            MediaTitleUi.show(binding.detailTitle, binding.detailFile, MediaTitleUi.rawDisplay(raw))
        } else {
            val online = meta?.takeIf { it.found }?.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: fallbackTitle.takeIf { it.isNotBlank() && it.trim() != raw }
            MediaTitleUi.bind(binding.detailTitle, binding.detailFile, raw, online)
        }
        val metaParts = buildList {
            meta?.year?.let { add(it.toString()) }
            if (!meta?.genres.isNullOrEmpty()) add(meta.genres.joinToString(" / "))
            meta?.durations?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (!meta?.countries.isNullOrEmpty()) add(meta.countries.joinToString(" / "))
        }
        binding.detailMeta.text = metaParts.joinToString(" · ")
        binding.detailMeta.visibility = if (metaParts.isEmpty()) View.GONE else View.VISIBLE

        val rating = meta?.rating
        binding.detailRatingRow.visibility = if (rating == null) View.GONE else View.VISIBLE
        if (rating != null) {
            binding.detailRatingValue.text = String.format(java.util.Locale.US, "%.1f", rating)
            binding.detailRatingCount.text = meta.ratingCount?.takeIf { it > 0 }
                ?.let { getString(R.string.detail_rating_count, formatCount(it)) }
                .orEmpty()
        }

        val credits = buildList {
            meta?.directors?.takeIf { it.isNotEmpty() }?.let {
                add(getString(R.string.detail_director, it.take(3).joinToString(" / ")))
            }
            meta?.actors?.takeIf { it.isNotEmpty() }?.let {
                add(getString(R.string.detail_actors, it.take(5).joinToString(" / ")))
            }
        }
        binding.detailCredits.text = credits.joinToString("\n")
        binding.detailCredits.visibility = if (credits.isEmpty()) View.GONE else View.VISIBLE

        val intro = meta?.intro?.trim().orEmpty()
        binding.detailIntro.text = intro.ifBlank { getString(R.string.detail_no_intro) }

        val reviews = meta?.reviews.orEmpty().filter { it.content.isNotBlank() }
        binding.detailReviewsContainer.removeAllViews()
        reviews.forEach { addReviewView(it) }
        binding.detailNoReviews.visibility = if (reviews.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun addReviewView(review: MediaReview) {
        val item = ItemDetailReviewBinding.inflate(layoutInflater, binding.detailReviewsContainer, false)
        val header = buildList {
            review.source.takeIf { it.isNotBlank() }?.let { add(it) }
            review.stars?.takeIf { it > 0 }?.let { add("★".repeat(it.coerceIn(0, 5))) }
            if (review.author.isNotBlank()) add(review.author)
            review.votes?.takeIf { it > 0 }?.let { add(getString(R.string.detail_review_votes, it)) }
            review.time?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString("  ")
        item.reviewHeader.text = header
        item.reviewContent.text = review.content
        binding.detailReviewsContainer.addView(item.root)
    }

    private fun formatCount(count: Int): String {
        if (count < 10000) return count.toString()
        val value = count / 10000.0
        return if (value >= 10) {
            String.format(java.util.Locale.US, "%.0f万", value)
        } else {
            String.format(java.util.Locale.US, "%.1f万", value)
        }
    }

    override fun onStart() {
        super.onStart()
        miniPlayerHost.onStart()
    }

    override fun onResume() {
        super.onResume()
        miniPlayerHost.onResume()
    }

    override fun onPause() {
        super.onPause()
        miniPlayerHost.onPause()
    }

    override fun onStop() {
        super.onStop()
        miniPlayerHost.onStop()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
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

    companion object {
        private const val COVER_TARGET_W = 480
        private const val COVER_TARGET_H = 720
        private const val COVER_VISIBLE_PRIORITY = 1_000_000L
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_CACHE_KEY = "cache_key"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_FILE_NAME = "file_name"
        private const val EXTRA_DURATION_MS = "duration_ms"
        private const val EXTRA_ALBUM_ART_URL = "album_art_url"
        private const val EXTRA_RAW_TITLE_ONLY = "raw_title_only"

        fun start(
            context: Context,
            mediaId: Long,
            cacheKey: String,
            title: String,
            fileName: String,
            durationMs: Long? = null,
            albumArtUrl: String? = null,
            rawTitleOnly: Boolean = false,
        ) {
            context.startActivity(
                Intent(context, DetailActivity::class.java)
                    .putExtra(EXTRA_MEDIA_ID, mediaId)
                    .putExtra(EXTRA_CACHE_KEY, cacheKey)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_FILE_NAME, fileName)
                    .putExtra(EXTRA_DURATION_MS, durationMs ?: 0L)
                    .putExtra(EXTRA_ALBUM_ART_URL, albumArtUrl)
                    .putExtra(EXTRA_RAW_TITLE_ONLY, rawTitleOnly),
            )
        }
    }
}
