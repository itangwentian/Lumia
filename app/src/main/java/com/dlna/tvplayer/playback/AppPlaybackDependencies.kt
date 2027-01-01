package com.dlna.tvplayer.playback

import android.content.Context
import android.util.Log
import com.dlna.tvplayer.data.DeviceStore
import com.dlna.tvplayer.data.MediaStore
import com.dlna.tvplayer.data.SubtitleBinding
import com.dlna.tvplayer.data.SubtitleMediaKey
import com.dlna.tvplayer.data.SubtitleOffsetStore
import com.dlna.tvplayer.data.SubtitleStore
import com.dlna.tvplayer.data.WatchStore
import com.dlna.tvplayer.dlna.ContentDirectoryClient
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.dlna.ResourceSelector
import com.dlna.tvplayer.playback.color.AndroidDeviceSystemQuery
import com.dlna.tvplayer.playback.color.ColorModeSource
import com.dlna.tvplayer.playback.color.ColorOutputMode
import com.dlna.tvplayer.playback.color.ColorPathResolver
import com.dlna.tvplayer.playback.color.ColorResolution
import com.dlna.tvplayer.playback.color.CompatibleVariant
import com.dlna.tvplayer.playback.color.CompatibleVariantSelector
import com.dlna.tvplayer.playback.color.DeviceCapabilitiesDetector
import com.dlna.tvplayer.playback.color.RequestedColorMode
import com.dlna.tvplayer.playback.color.VerifiedEngineCapabilities
import com.dlna.tvplayer.playback.format.MediaFormatProber
import com.dlna.tvplayer.playback.format.ProbeHintExtractor
import com.dlna.tvplayer.playback.format.ProbeOutcome
import com.dlna.tvplayer.playback.format.ProbeStatus
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import com.dlna.tvplayer.playback.format.VideoFormatProber
import com.dlna.tvplayer.settings.AppSettings
import com.dlna.tvplayer.settings.ColorOutputOverrideStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** 真实运行环境下的会话依赖：SQLite 存储、DLNA 内容目录、格式探测与 LibVLC 引擎。 */
class AppPlaybackDependencies(
    context: Context,
    private val mediaStore: MediaStore,
    private val deviceStore: DeviceStore,
    private val watchStore: WatchStore,
    private val subtitleStore: SubtitleStore,
    private val subtitleOffsetStore: SubtitleOffsetStore,
    private val contentDirectory: ContentDirectoryClient,
    private val settings: AppSettings,
    private val colorOverrides: ColorOutputOverrideStore,
    private val prober: VideoFormatProber = MediaFormatProber.forLanHttp(LanHttpClient()),
    private val engineCapabilities: VerifiedEngineCapabilities? = null,
) : PlaybackSessionDependencies {

    private val appContext = context.applicationContext

    private val resolvedCapabilities: VerifiedEngineCapabilities =
        engineCapabilities ?: VerifiedEngineCapabilities()
    private val capabilitiesDetector = DeviceCapabilitiesDetector(AndroidDeviceSystemQuery(appContext))
    /** 记录载入时的真实资源地址，避免播放期间媒体行被扫描原地改成别的文件后把进度写错。 */
    private val loadedResourceUrls = ConcurrentHashMap<Long, String>()

    /** 进度写入串行化，避免快速切集或退出时的多个并发保存相互覆盖。 */
    private val progressWriteMutex = Mutex()

    override fun createEngine(): PlayerEngine = LibVlcEngine(appContext)

    override suspend fun loadMedia(mediaId: Long): PlaybackMediaSnapshot? = withContext(Dispatchers.IO) {
        val media = mediaStore.byId(mediaId) ?: return@withContext null
        media.resourceUrl?.takeIf { it.isNotBlank() }?.let { loadedResourceUrls[mediaId] = it }
        val device = deviceStore.byId(media.deviceId)
        val watch = watchStore.find(mediaId)
        val binding = subtitleStore.find(media.id, media.resourceUrl)
        val mediaKey = SubtitleMediaKey.of(media.id, media.resourceUrl)
        val subtitleOffsetMs = subtitleOffsetStore.find(mediaKey) ?: binding?.offsetMs ?: 0L
        val resumePositionMs = watch?.positionMs ?: 0L
        val showResumeHint = watch != null &&
            PlaybackProgress.shouldShowResumeHint(resumePositionMs, watch.durationMs)
        PlaybackMediaSnapshot(
            mediaId = media.id,
            title = media.title,
            resourceUrl = media.resourceUrl,
            controlUrl = device?.controlUrl,
            objectId = media.objectId,
            isContainer = media.isContainer,
            startPositionMs = if (showResumeHint) resumePositionMs else 0L,
            showResumeHint = showResumeHint,
            subtitle = binding?.takeIf { it.enabled }?.copy(offsetMs = subtitleOffsetMs),
            hasSubtitleBinding = binding != null,
            subtitleOffsetMs = subtitleOffsetMs,
            declaredSubtitles = media.declaredSubtitles,
        )
    }

    override suspend fun refreshResourceUrl(snapshot: PlaybackMediaSnapshot): String? {
        val controlUrl = snapshot.controlUrl
        if (controlUrl.isNullOrBlank() || snapshot.isContainer) return null
        val entry = withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            runCatching { contentDirectory.browseMetadata(controlUrl, snapshot.objectId) }.getOrNull()
        } ?: return null
        val best = ResourceSelector.selectBest(entry.resources) ?: return null
        if (best.url == snapshot.resourceUrl) return null
        return best.url
    }

    override suspend fun saveProgress(mediaId: Long, positionMs: Long, durationMs: Long) {
        if (mediaId <= 0) return
        withContext(Dispatchers.IO) {
            progressWriteMutex.withLock {
                watchStore.save(
                    mediaId,
                    positionMs,
                    durationMs,
                    System.currentTimeMillis(),
                    loadedResourceUrls[mediaId],
                )
            }
        }
    }

    override suspend fun updateSubtitleOffset(mediaId: Long, offsetMs: Long) {
        withContext(Dispatchers.IO) {
            if (mediaId <= 0) return@withContext
            val now = System.currentTimeMillis()
            val url = subtitleResourceUrl(mediaId)
            // 独立偏移表对所有字幕来源生效；同步更新已有绑定保持旧数据兼容。
            subtitleOffsetStore.save(SubtitleMediaKey.of(mediaId, url), offsetMs, now)
            subtitleStore.updateOffset(mediaId, url, offsetMs, now)
        }
    }

    override suspend fun disableSubtitle(mediaId: Long) {
        withContext(Dispatchers.IO) {
            if (mediaId <= 0) return@withContext
            subtitleStore.disable(mediaId, subtitleResourceUrl(mediaId), System.currentTimeMillis())
        }
    }

    override suspend fun findSubtitleBinding(mediaId: Long): SubtitleBinding? =
        withContext(Dispatchers.IO) {
            if (mediaId <= 0) return@withContext null
            val url = subtitleResourceUrl(mediaId)
            val binding = subtitleStore.find(mediaId, url) ?: return@withContext null
            val offset = subtitleOffsetStore.find(SubtitleMediaKey.of(mediaId, url)) ?: binding.offsetMs
            binding.copy(offsetMs = offset)
        }

    /** 刷新后地址可能变化，优先用载入时记录的真实资源地址定位稳定字幕键。 */
    private fun subtitleResourceUrl(mediaId: Long): String? =
        loadedResourceUrls[mediaId] ?: mediaStore.byId(mediaId)?.resourceUrl

    // ---------------- 色彩输出：探测 + 设备能力 + 决策 ----------------

    override suspend fun resolveColor(
        snapshot: PlaybackMediaSnapshot,
        requestedMode: ColorOutputMode,
    ): ColorResolution = withContext(Dispatchers.IO) {
        val hints = ProbeHintExtractor.extract(snapshot.title, snapshot.resourceUrl)
        val url = snapshot.resourceUrl
        val outcome: ProbeOutcome = if (url.isNullOrBlank()) {
            ProbeOutcome(
                info = VideoFormatInfo(status = ProbeStatus.FAILED, error = "缺少播放地址"),
                failed = true,
                error = "缺少播放地址",
            )
        } else {
            try {
                prober.probe(url, hints)
            } catch (e: Exception) {
                Log.w(TAG, PlaybackLogSanitizer.event(snapshot.mediaId, "probe_exception", PlaybackLogSanitizer.describeException(e)))
                ProbeOutcome(
                    info = VideoFormatInfo(status = ProbeStatus.FAILED, error = PlaybackLogSanitizer.describeException(e)),
                    failed = true,
                    error = PlaybackLogSanitizer.describeException(e),
                )
            }
        }
        val info = if (outcome.info.probeHints.isEmpty() && hints.isNotEmpty()) {
            outcome.info.copy(probeHints = hints)
        } else {
            outcome.info
        }
        val capabilities = capabilitiesDetector.detect()
        val plan = ColorPathResolver.resolve(info, capabilities, resolvedCapabilities, requestedMode)
        Log.i(
            TAG,
            PlaybackLogSanitizer.event(
                snapshot.mediaId,
                "color_plan",
                "${PlaybackLogSanitizer.formatSummary(info)} ${PlaybackLogSanitizer.planSummary(plan)} probeFailed=${outcome.failed}",
            ),
        )
        ColorResolution(
            info = info,
            plan = plan,
            capabilities = capabilities,
            probeFailed = outcome.failed || info.status == ProbeStatus.FAILED,
        )
    }

    override fun isMiniPlayerEnabled(): Boolean = settings.miniPlayerEnabled

    override fun requestedColorMode(mediaId: Long): RequestedColorMode {
        val override = colorOverrides.overrideFor(mediaId)
        return if (override != null) {
            RequestedColorMode(override, ColorModeSource.PER_MEDIA_OVERRIDE)
        } else {
            RequestedColorMode(settings.colorOutputDefault, ColorModeSource.GLOBAL_DEFAULT)
        }
    }

    override suspend fun saveColorOverride(mediaId: Long, mode: ColorOutputMode?) {
        withContext(Dispatchers.IO) {
            if (mediaId <= 0) return@withContext
            if (mode == null) colorOverrides.restoreAuto(mediaId) else colorOverrides.setOverride(mediaId, mode)
        }
    }

    override suspend fun findCompatibleVariants(
        snapshot: PlaybackMediaSnapshot,
        excludeUrl: String?,
    ): List<CompatibleVariant> = withContext(Dispatchers.IO) {
        val controlUrl = snapshot.controlUrl
        if (controlUrl.isNullOrBlank() || snapshot.isContainer) return@withContext emptyList()
        val entry = withTimeoutOrNull(REFRESH_TIMEOUT_MS) {
            runCatching { contentDirectory.browseMetadata(controlUrl, snapshot.objectId) }.getOrNull()
        } ?: return@withContext emptyList()
        val candidates = entry.resources
            .filter { it.isHttp && it.url != excludeUrl && it.url != snapshot.resourceUrl }
            .take(MAX_VARIANT_CANDIDATES)
        val probed = mutableMapOf<String, VideoFormatInfo>()
        for (resource in candidates) {
            val outcome = try {
                prober.probe(resource.url, ProbeHintExtractor.extract(resource.resolution, resource.protocolInfo))
            } catch (_: Exception) {
                continue
            }
            if (!outcome.failed) probed[resource.url] = outcome.info
        }
        CompatibleVariantSelector.select(entry.resources, excludeUrl ?: snapshot.resourceUrl, probed)
    }

    private companion object {
        const val TAG = "PlaybackDeps"
        const val REFRESH_TIMEOUT_MS = 5000L
        const val MAX_VARIANT_CANDIDATES = 6
    }
}
