package com.dlna.tvplayer.playback

import com.dlna.tvplayer.data.SubtitleBinding
import com.dlna.tvplayer.playback.color.ColorModeSource
import com.dlna.tvplayer.playback.color.ColorOutputMode
import com.dlna.tvplayer.playback.color.ColorPathResolver
import com.dlna.tvplayer.playback.color.ColorResolution
import com.dlna.tvplayer.playback.color.CompatibleVariant
import com.dlna.tvplayer.playback.color.DeviceColorCapabilities
import com.dlna.tvplayer.playback.color.EngineId
import com.dlna.tvplayer.playback.color.PlaybackPlan
import com.dlna.tvplayer.playback.color.RequestedColorMode
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** 会话当前所处的播放模式。 */
enum class PlaybackMode { NONE, FULLSCREEN, MINI }

/** 页面渲染所需的播放状态、字幕上下文、色彩方案与诊断上下文。 */
data class PlaybackUiState(
    val mode: PlaybackMode = PlaybackMode.NONE,
    val mediaId: Long = 0L,
    val title: String = "",
    val resourceUrl: String? = null,
    val startPositionMs: Long = 0L,
    val showResumeHint: Boolean = false,
    val subtitle: SubtitleBinding? = null,
    val hasSubtitleBinding: Boolean = false,
    val preparing: Boolean = false,
    val ready: Boolean = false,
    val error: String? = null,
    val playerState: PlayerState = PlayerState.Idle,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val seekable: Boolean = false,
    val subtitleOffsetMs: Long = 0L,
    /** 服务端在媒体元数据中明确声明的外挂字幕。 */
    val declaredSubtitles: List<com.dlna.tvplayer.dlna.DidlDeclaredSubtitle> = emptyList(),
    val tracksVersion: Int = 0,
    // ---- 色彩输出 / 格式探测 / 运行时诊断 ----
    val colorPlan: PlaybackPlan? = null,
    val formatInfo: VideoFormatInfo? = null,
    val deviceCapabilities: DeviceColorCapabilities? = null,
    val colorRequestedMode: ColorOutputMode = ColorOutputMode.AUTO,
    val colorModeSource: ColorModeSource = ColorModeSource.GLOBAL_DEFAULT,
    /** 切换后短暂显示的实际生效路径（如“杜比视界 P5 → SDR”）。 */
    val colorPathNotice: String? = null,
    /** 不可跳转流切换前的确认提示；非空时需要用户确认或取消。 */
    val colorSwitchPrompt: String? = null,
    val colorSwitching: Boolean = false,
    /** 无可用播放方案时展示的精确降级文案。 */
    val blockedMessage: String? = null,
    val compatibleVariants: List<CompatibleVariant> = emptyList(),
    val compatibleVariantsChecked: Boolean = false,
    val decoderFallbackReason: String? = null,
    val runtimeInfo: EngineRuntimeInfo? = null,
    val metrics: PlaybackMetrics = PlaybackMetrics(),
    val probeFailed: Boolean = false,
)

/** 打开影片时从存储读取的媒体上下文快照。 */
data class PlaybackMediaSnapshot(
    val mediaId: Long,
    val title: String,
    val resourceUrl: String?,
    val controlUrl: String?,
    val objectId: String,
    val isContainer: Boolean,
    val startPositionMs: Long,
    val showResumeHint: Boolean,
    val subtitle: SubtitleBinding?,
    val hasSubtitleBinding: Boolean,
    /** 已保存的字幕校时偏移，对任意字幕来源生效。 */
    val subtitleOffsetMs: Long = 0L,
    val declaredSubtitles: List<com.dlna.tvplayer.dlna.DidlDeclaredSubtitle> = emptyList(),
)

/** 会话与数据层/引擎的边界，便于单元测试替换。 */
interface PlaybackSessionDependencies {
    fun createEngine(): PlayerEngine

    suspend fun loadMedia(mediaId: Long): PlaybackMediaSnapshot?
    suspend fun refreshResourceUrl(snapshot: PlaybackMediaSnapshot): String?
    suspend fun saveProgress(mediaId: Long, positionMs: Long, durationMs: Long)
    suspend fun updateSubtitleOffset(mediaId: Long, offsetMs: Long)
    suspend fun disableSubtitle(mediaId: Long)
    suspend fun findSubtitleBinding(mediaId: Long): SubtitleBinding?

    /** 探测 + 设备能力 + 纯决策器；失败/超时由会话兜底为安全未知。 */
    suspend fun resolveColor(snapshot: PlaybackMediaSnapshot, requestedMode: ColorOutputMode): ColorResolution =
        ColorResolution.safeUnknown(requestedMode, "未接入探测与设备能力查询")

    /** 当前请求模式（单片覆盖优先，否则全局默认）。 */
    fun requestedColorMode(mediaId: Long): RequestedColorMode =
        RequestedColorMode(ColorOutputMode.AUTO, ColorModeSource.GLOBAL_DEFAULT)

    /** 设置项：是否允许全屏返回进入小窗。 */
    fun isMiniPlayerEnabled(): Boolean = true

    /** 保存/删除单片覆盖；[mode] 为 null 表示恢复自动（删除覆盖键）。 */
    suspend fun saveColorOverride(mediaId: Long, mode: ColorOutputMode?) {}

    /** 查找同一影片已有的 SDR/HDR10 兼容版本（只识别已有资源，不做转码）。 */
    suspend fun findCompatibleVariants(snapshot: PlaybackMediaSnapshot, excludeUrl: String?): List<CompatibleVariant> =
        emptyList()
}

/**
 * 应用级播放会话：持有唯一引擎、媒体上下文、播放状态、字幕上下文与模式状态。
 *
 * 所有状态变更与引擎回调处理都在 [scope]（应用内为主线程 immediate）上执行，
 * 页面只通过 [state] 渲染、通过本类方法下发操作。
 */
class PlaybackSession(
    private val dependencies: PlaybackSessionDependencies,
    private val scope: CoroutineScope,
) {

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** 鐗囧畬鎴愪簨浠讹紝鐢辩帺瀹堕〉鍐冲畾鏄惁鑷姩鎾斁涓嬩竴闆嗐€?*/
    private val _completedMedia = MutableSharedFlow<Long>(extraBufferCapacity = 2)
    val completedMedia: SharedFlow<Long> = _completedMedia.asSharedFlow()

    private var engine: PlayerEngine? = null

    @Volatile
    private var engineToken: Int = 0

    private var loadJob: Job? = null
    private var generation: Long = 0L

    private var durationMs: Long = 0L
    private var lastSavedPositionMs: Long = 0L

    private var pendingSubtitleRestore: SubtitleBinding? = null
    private var subtitleAutoSelected: Boolean = false
    private var subtitleOffsetMs: Long = 0L

    /**
     * 本片绑定字幕文件丢失、已回退到内嵌中文轨时，记录回退轨的 id，
     * 用户重新下载并挂载字幕后取消该内嵌轨，避免外挂与内嵌同时显示。
     */
    private var fallbackEmbeddedTrackId: Int? = null
    /** 尚无字幕轨、等待轨道事件再补选一次内嵌中文轨。 */
    private var subtitleAutoSelectRetryOnTracks: Boolean = false

    private var outputOwner: Any? = null
    private var outputAttachment: ((PlayerEngine) -> Unit)? = null

    // ---------------- 色彩切换 / 快照 / 诊断内部状态 ----------------
    private var activeSnapshot: PlaybackMediaSnapshot? = null
    private var currentPlan: PlaybackPlan? = null
    private var configuredResourceUrl: String? = null
    private var currentAudioTrack: TrackDescriptor? = null
    private var currentSubtitleSource: SubtitleSourceState = SubtitleSourceState.Off

    private var switchToken: Int = 0
    private var pendingSwitchRequest: RequestedColorMode? = null
    private var pendingRestore: PendingRestore? = null
    private var switchRollback: SwitchRollback? = null
    private var pendingNotice: Boolean = false
    private var pathNoticeJob: Job? = null
    private var variantsJob: Job? = null

    private var firstFrameStartedNs: Long? = null
    private var firstFrameMeasured: Boolean = false

    private class PendingRestore(
        val snapshot: PlaybackStateSnapshot,
        val token: Int,
        var timeoutJob: Job? = null,
        var positionApplied: Boolean = false,
    )

    private data class SwitchRollback(
        val token: Int,
        val fromPlan: PlaybackPlan,
        val requestedBefore: RequestedColorMode,
        val snapshot: PlaybackStateSnapshot,
        val rollingBack: Boolean = false,
    )

    // ---------------- 模式迁移 ----------------

    /**
     * 进入全屏播放。同一 mediaId 且会话可继续时仅切回 FULLSCREEN，
     * 不重新准备、不刷新地址、不重载媒体、不显示续播提示。
     */
    fun openFullscreen(mediaId: Long) {
        val current = _state.value
        val canResume = current.mediaId == mediaId &&
            current.mode != PlaybackMode.NONE &&
            engine != null &&
            current.playerState !is PlayerState.Failed
        if (canResume) {
            _state.update { it.copy(mode = PlaybackMode.FULLSCREEN, showResumeHint = false) }
            return
        }
        if (current.mode != PlaybackMode.NONE || engine != null || loadJob != null) {
            interruptCurrent(resetState = false)
        }
        startNewFullscreen(mediaId)
    }

    /** 全屏返回：保存进度并切换为小窗，不释放引擎、不重载媒体。 */
    fun enterMini(): Boolean {
        if (!dependencies.isMiniPlayerEnabled()) return false
        val current = _state.value
        if (current.mode != PlaybackMode.FULLSCREEN || engine == null) return false
        if (current.playerState is PlayerState.Failed) return false
        saveProgressNow(force = true)
        _state.update { it.copy(mode = PlaybackMode.MINI, showResumeHint = false) }
        return true
    }

    /** 关闭按钮/彻底退出：保存进度、释放引擎并清除会话。 */
    fun exitAndRelease() {
        saveProgressNow(force = true)
        clearSession()
    }

    /**
     * 应用真正退到后台：全屏暂停并保存进度，保留会话与引擎以便返回前台继续观看；
     * 小窗暂停、保存进度后释放引擎并清除会话（返回前台不自动恢复小窗）。
     */
    fun onAppBackgrounded() {
        when (_state.value.mode) {
            PlaybackMode.NONE -> return
            PlaybackMode.FULLSCREEN -> {
                engine?.pause()
                saveProgressNow(force = true)
            }
            PlaybackMode.MINI -> {
                engine?.pause()
                saveProgressNow(force = true)
                clearSession()
            }
        }
    }

    private fun interruptCurrent(resetState: Boolean = true) {
        saveProgressNow(force = true)
        clearSession(resetState)
    }

    private fun startNewFullscreen(mediaId: Long) {
        generation++
        val gen = generation
        resetPlaybackInternals()
        durationMs = 0L
        lastSavedPositionMs = 0L
        pendingSubtitleRestore = null
        subtitleAutoSelected = false
        subtitleAutoSelectRetryOnTracks = false
        subtitleOffsetMs = 0L
        fallbackEmbeddedTrackId = null
        _state.value = PlaybackUiState(mode = PlaybackMode.FULLSCREEN, mediaId = mediaId, preparing = true)

        loadJob = scope.launch {
            val snapshot = dependencies.loadMedia(mediaId)
            if (gen != generation) return@launch
            if (snapshot == null) {
                _state.update {
                    it.copy(preparing = false, error = "影片已不在索引中，请重新扫描媒体库")
                }
                return@launch
            }
            activeSnapshot = snapshot
            pendingSubtitleRestore = snapshot.subtitle
            subtitleAutoSelected = false
            subtitleOffsetMs = snapshot.subtitleOffsetMs
            currentAudioTrack = null
            currentSubtitleSource = SubtitleSourceState.Off
            val requested = dependencies.requestedColorMode(mediaId)
            _state.update {
                it.copy(
                    title = snapshot.title,
                    resourceUrl = snapshot.resourceUrl,
                    startPositionMs = snapshot.startPositionMs,
                    showResumeHint = snapshot.showResumeHint,
                    subtitle = snapshot.subtitle,
                    hasSubtitleBinding = snapshot.hasSubtitleBinding,
                    subtitleOffsetMs = snapshot.subtitleOffsetMs,
                    declaredSubtitles = snapshot.declaredSubtitles,
                    preparing = false,
                    ready = snapshot.resourceUrl != null,
                    positionMs = snapshot.startPositionMs,
                    colorRequestedMode = requested.mode,
                    colorModeSource = requested.source,
                )
            }
            // 起播前有界探测与决策：失败/超时返回安全未知，不阻塞起播。
            val resolution = resolveColorBounded(snapshot, requested.mode)
            if (gen != generation) return@launch
            applyResolution((resolution), requested)
            val playable = isPlanPlayable(resolution.plan)
            if (playable) currentPlan = resolution.plan
            val snapshotUrl = snapshot.resourceUrl
            if (snapshotUrl != null) {
                if (playable) {
                    loadPlayback(
                        url = snapshotUrl,
                        startMs = snapshot.startPositionMs,
                        plan = resolution.plan,
                        mediaId = mediaId,
                        restore = null,
                    )
                } else {
                    handleBlockedPlan(resolution.plan, snapshot, gen)
                }
            }
            val refreshed = dependencies.refreshResourceUrl(snapshot)
            if (gen != generation) return@launch
            if (refreshed != null && refreshed != snapshot.resourceUrl) {
                val alreadyLoaded = engine != null
                _state.update { it.copy(resourceUrl = refreshed, ready = true) }
                activeSnapshot = activeSnapshot?.copy(resourceUrl = refreshed)
                val planNow = currentPlan
                if (!alreadyLoaded && planNow != null && isPlanPlayable(planNow)) {
                    loadPlayback(
                        url = refreshed,
                        startMs = snapshot.startPositionMs,
                        plan = planNow,
                        mediaId = mediaId,
                        restore = null,
                    )
                }
            }
        }
    }

    private fun clearSession(resetState: Boolean = true) {
        loadJob?.cancel()
        loadJob = null
        generation++
        releaseEngine()
        outputOwner = null
        outputAttachment = null
        durationMs = 0L
        lastSavedPositionMs = 0L
        pendingSubtitleRestore = null
        subtitleAutoSelected = false
        subtitleAutoSelectRetryOnTracks = false
        subtitleOffsetMs = 0L
        fallbackEmbeddedTrackId = null
        resetPlaybackInternals()
        // 切换影片时由紧随其后的 startNewFullscreen 直接发布新状态，避免中间 NONE 触发页面关闭。
        if (resetState) _state.value = PlaybackUiState()
    }

    private fun resetPlaybackInternals() {
        switchToken++
        pendingRestore?.timeoutJob?.cancel()
        pendingRestore = null
        switchRollback = null
        pendingSwitchRequest = null
        pendingNotice = false
        pathNoticeJob?.cancel()
        pathNoticeJob = null
        variantsJob?.cancel()
        variantsJob = null
        activeSnapshot = null
        currentPlan = null
        configuredResourceUrl = null
        currentAudioTrack = null
        currentSubtitleSource = SubtitleSourceState.Off
        fallbackEmbeddedTrackId = null
        subtitleAutoSelectRetryOnTracks = false
        firstFrameStartedNs = null
        firstFrameMeasured = false
    }

    // ---------------- 色彩输出：探测与决策 ----------------

    private suspend fun resolveColorBounded(
        snapshot: PlaybackMediaSnapshot,
        mode: ColorOutputMode,
    ): ColorResolution {
        return try {
            withTimeoutOrNull(ColorResolution.RESOLVE_TIMEOUT_MS) {
                dependencies.resolveColor(snapshot, mode)
            } ?: ColorResolution.safeUnknown(mode, "探测/决策超时")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ColorResolution.safeUnknown(mode, "探测/决策异常：${PlaybackLogSanitizer.describeException(e)}")
        }
    }

    private fun applyResolution(resolution: ColorResolution, requested: RequestedColorMode) {
        _state.update {
            it.copy(
                colorPlan = resolution.plan,
                colorRequestedMode = requested.mode,
                colorModeSource = requested.source,
                formatInfo = resolution.info,
                deviceCapabilities = resolution.capabilities,
                probeFailed = resolution.probeFailed,
            )
        }
    }

    private fun isPlanPlayable(plan: PlaybackPlan): Boolean =
        !plan.blocked && plan.candidateEngine == EngineId.LIBVLC

    private fun sameEffectivePath(a: PlaybackPlan, b: PlaybackPlan): Boolean =
        a.processingMethod == b.processingMethod &&
            a.targetOutput == b.targetOutput &&
            a.candidateEngine == b.candidateEngine

    private fun handleBlockedPlan(plan: PlaybackPlan, snapshot: PlaybackMediaSnapshot, gen: Long) {
        val message = if (plan.blocked) plan.userMessage ?: ColorPathResolver.FALLBACK_MESSAGE else ColorPathResolver.FALLBACK_MESSAGE
        _state.update {
            it.copy(
                blockedMessage = message,
                compatibleVariants = emptyList(),
                compatibleVariantsChecked = false,
                ready = false,
                error = null,
            )
        }
        emit(message)
        variantsJob?.cancel()
        variantsJob = scope.launch {
            val variants = try {
                dependencies.findCompatibleVariants(snapshot, snapshot.resourceUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (gen != generation) return@launch
            _state.update {
                it.copy(
                    compatibleVariants = variants,
                    compatibleVariantsChecked = true,
                )
            }
        }
    }

    /**
     * 加载指定方案。若提供了 [restore]（色彩切换/回滚），在起播后恢复位置、
     * 按描述符重匹配轨道并恢复暂停状态。
     */
    private fun loadPlayback(
        url: String,
        startMs: Long,
        plan: PlaybackPlan,
        mediaId: Long,
        restore: PlaybackStateSnapshot?,
        showNotice: Boolean = false,
    ) {
        configuredResourceUrl = url
        val request = PlaybackRequest(
            uri = url,
            startPositionMs = startMs.coerceAtLeast(0L),
            plan = plan,
            decodePolicy = DecodePolicy.HARDWARE_PREFERRED,
            outputMarking = plan.toOutputMarking(),
            mediaId = mediaId,
        )
        pendingRestore = restore?.let { PendingRestore(it, switchToken) }
        pendingNotice = showNotice
        firstFrameStartedNs = System.nanoTime()
        firstFrameMeasured = false
        ensureEngine().load(request)
    }

    // ---------------- 切换入口（串行化、不可跳转流提示） ----------------

    /**
     * 用户选择色彩输出模式：AUTO 视为清除本片覆盖并跟随全局默认，
     * 其余模式作为本片覆盖；覆盖在切换确认并成功后持久化。
     */
    fun selectColorOutputMode(mode: ColorOutputMode) {
        val current = _state.value
        if (current.mode == PlaybackMode.NONE || current.mediaId <= 0) return
        val source = if (mode == ColorOutputMode.AUTO) ColorModeSource.GLOBAL_DEFAULT else ColorModeSource.PER_MEDIA_OVERRIDE
        requestColorSwitchWithPrompt(RequestedColorMode(mode, source))
    }

    /** 恢复自动：删除单片覆盖，回落到全局默认并重新计算方案。 */
    fun restoreAutoColorOutput() {
        val current = _state.value
        if (current.mode == PlaybackMode.NONE || current.mediaId <= 0) return
        val mediaId = current.mediaId
        scope.launch {
            dependencies.saveColorOverride(mediaId, null)
            val fallback = dependencies.requestedColorMode(mediaId)
            requestColorSwitchWithPrompt(RequestedColorMode(fallback.mode, ColorModeSource.GLOBAL_DEFAULT))
        }
    }

    private fun requestColorSwitchWithPrompt(requested: RequestedColorMode) {
        val current = _state.value
        if (current.mode == PlaybackMode.NONE) return
        if (current.colorSwitching) return
        if (activeSnapshot == null) return
        val loaded = engine != null && current.playerState != PlayerState.Idle
        if (loaded && !current.seekable) {
            pendingSwitchRequest = requested
            _state.update { it.copy(colorSwitchPrompt = NON_SEEKABLE_SWITCH_PROMPT) }
            return
        }
        performColorSwitch(requested)
    }

    /** 用户确认不可跳转流从头切换。 */
    fun confirmColorSwitch() {
        val requested = pendingSwitchRequest ?: return
        pendingSwitchRequest = null
        _state.update { it.copy(colorSwitchPrompt = null) }
        performColorSwitch(requested)
    }

    /** 用户取消不可跳转流切换。 */
    fun cancelColorSwitch() {
        pendingSwitchRequest = null
        _state.update { it.copy(colorSwitchPrompt = null) }
    }

    private fun performColorSwitch(requested: RequestedColorMode) {
        val snapshot = activeSnapshot ?: return
        if (_state.value.colorSwitching) return
        val mode = requested.mode
        val token = ++switchToken
        val requestedBefore = RequestedColorMode(_state.value.colorRequestedMode, _state.value.colorModeSource)
        _state.update { it.copy(colorSwitching = true, colorSwitchPrompt = null) }
        scope.launch {
            val resolution = resolveColorBounded(snapshot, mode)
            if (token != switchToken) return@launch
            val currentState = _state.value
            val newPlan = resolution.plan
            val fromPlan = currentPlan
            val requestedAfter = requested
            _state.update {
                it.copy(
                    colorPlan = newPlan,
                    colorRequestedMode = mode,
                    colorModeSource = requestedAfter.source,
                    formatInfo = resolution.info,
                    deviceCapabilities = resolution.capabilities,
                    probeFailed = resolution.probeFailed,
                )
            }
            if (!isPlanPlayable(newPlan)) {
                pendingRestore = null
                switchRollback = null
                if (fromPlan != null && isPlanPlayable(fromPlan)) {
                    // 新方案不可用时不打断当前播放，保持原生效方案
                    currentPlan = fromPlan
                    _state.update {
                        it.copy(
                            colorPlan = fromPlan,
                            colorRequestedMode = requestedBefore.mode,
                            colorModeSource = requestedBefore.source,
                            colorSwitching = false,
                        )
                    }
                    emit("所选模式不可用：${newPlan.userMessage ?: ColorPathResolver.FALLBACK_MESSAGE}")
                } else {
                    currentPlan = newPlan
                    _state.update { it.copy(colorSwitching = false) }
                    handleBlockedPlan(newPlan, snapshot, generation)
                }
                return@launch
            }
            _state.update {
                it.copy(
                    colorSwitching = false,
                    blockedMessage = null,
                    compatibleVariants = emptyList(),
                    compatibleVariantsChecked = false,
                )
            }
            saveOverrideQuietly(
                currentState.mediaId,
                if (requestedAfter.source == ColorModeSource.PER_MEDIA_OVERRIDE) mode else null,
            )
            if (fromPlan != null && isPlanPlayable(fromPlan) && sameEffectivePath(fromPlan, newPlan)) {
                // 实际生效路径相同：只更新请求模式与提示，不重载
                currentPlan = newPlan
                showPathNotice(newPlan.actualPathLabel)
                return@launch
            }
            currentPlan = newPlan
            val captured = if (fromPlan != null && isPlanPlayable(fromPlan) && engine != null) {
                capturePlaybackSnapshot(fromPlan)
            } else {
                null
            }
            if (captured != null) {
                switchRollback = SwitchRollback(
                    token = token,
                    fromPlan = fromPlan!!,
                    requestedBefore = requestedBefore,
                    snapshot = captured,
                    rollingBack = false,
                )
                pendingSubtitleRestore = null
                _state.update { it.copy(colorSwitching = true) }
                val resumePosition = if (captured.seekable) captured.positionMs else 0L
                loadPlayback(
                    url = captured.resourceUrl,
                    startMs = resumePosition,
                    plan = newPlan,
                    mediaId = currentState.mediaId,
                    restore = captured.copy(positionMs = resumePosition),
                    showNotice = true,
                )
            } else {
                // 之前未起播（例如原方案被阻止）或引擎尚未就绪：从头加载新方案
                switchRollback = null
                pendingSubtitleRestore = snapshot.subtitle
                val url = configuredResourceUrl ?: snapshot.resourceUrl
                if (url.isNullOrBlank()) {
                    _state.update { it.copy(colorSwitching = false, error = "影片地址不可用，请重新扫描媒体库") }
                    return@launch
                }
                configuredResourceUrl = url
                loadPlayback(
                    url = url,
                    startMs = snapshot.startPositionMs,
                    plan = newPlan,
                    mediaId = currentState.mediaId,
                    restore = null,
                    showNotice = true,
                )
            }
        }
    }

    /** 持久化单片覆盖；source 为全局默认时清除本片覆盖。 */
    private fun saveOverrideQuietly(mediaId: Long, mode: ColorOutputMode?) {
        if (mediaId <= 0) return
        scope.launch { dependencies.saveColorOverride(mediaId, mode) }
    }

    /** 切换到同一影片已存在的兼容版本（SDR/HDR10），不创建转码。 */
    fun switchToCompatibleVariant(variant: CompatibleVariant) {
        val snapshot = activeSnapshot ?: return
        if (_state.value.colorSwitching) return
        val token = ++switchToken
        switchRollback = null
        pendingRestore = null
        _state.update {
            it.copy(
                colorSwitching = true,
                blockedMessage = null,
                compatibleVariants = emptyList(),
                compatibleVariantsChecked = false,
            )
        }
        scope.launch {
            val base = snapshot.copy(resourceUrl = variant.url, startPositionMs = 0L, showResumeHint = false)
            val resolution = resolveColorBounded(base, _state.value.colorRequestedMode)
            if (token != switchToken) return@launch
            val plan = resolution.plan
            _state.update {
                it.copy(
                    colorPlan = plan,
                    formatInfo = resolution.info,
                    deviceCapabilities = resolution.capabilities,
                    probeFailed = resolution.probeFailed,
                    resourceUrl = variant.url,
                    startPositionMs = 0L,
                    showResumeHint = false,
                )
            }
            if (!isPlanPlayable(plan)) {
                currentPlan = plan
                _state.update { it.copy(colorSwitching = false) }
                handleBlockedPlan(plan, base, generation)
                return@launch
            }
            activeSnapshot = base
            currentPlan = plan
            pendingSubtitleRestore = snapshot.subtitle
            subtitleAutoSelected = false
            subtitleOffsetMs = 0L
            currentSubtitleSource = SubtitleSourceState.Off
            loadPlayback(
                url = variant.url,
                startMs = 0L,
                plan = plan,
                mediaId = _state.value.mediaId,
                restore = null,
                showNotice = true,
            )
        }
    }

    // ---------------- 输出绑定 ----------------

    /** 页面绑定自己的视频输出宿主；会话保证同一时刻只有一个所有者。 */
    fun attachOutput(owner: Any, host: VideoOutputHost) {
        attachOutput(owner) { engine -> engine.attachVideoOutput(host) }
    }

    internal fun attachOutput(owner: Any, attach: (PlayerEngine) -> Unit) {
        if (_state.value.mode == PlaybackMode.NONE) return
        outputOwner = owner
        outputAttachment = attach
        engine?.let(attach)
    }

    /** 页面卸载输出；仅当仍是当前所有者时生效，避免误卸新页面输出。 */
    fun detachOutput(owner: Any) {
        if (outputOwner !== owner) return
        outputOwner = null
        outputAttachment = null
        engine?.detachVideoOutput()
    }

    // ---------------- 引擎与回调 ----------------

    private fun ensureEngine(): PlayerEngine {
        engine?.let { return it }
        engineToken++
        val token = engineToken
        val created = dependencies.createEngine()
        created.setListener(object : PlayerEngine.Listener {
            override fun onState(state: PlayerState) = dispatchIfCurrent(token) { handleState(state) }

            override fun onProgress(positionMs: Long, durationMs: Long) =
                dispatchIfCurrent(token) { handleProgress(positionMs, durationMs) }

            override fun onSeekableChanged(seekable: Boolean) =
                dispatchIfCurrent(token) { handleSeekable(seekable) }

            override fun onTracksChanged() = dispatchIfCurrent(token) { handleTracksChanged() }

            override fun onDecoderFallback(reason: String) =
                dispatchIfCurrent(token) { handleDecoderFallback(reason) }

            override fun onRuntimeInfo(info: EngineRuntimeInfo) =
                dispatchIfCurrent(token) { handleRuntimeInfo(info) }
        })
        engine = created
        outputAttachment?.let { it(created) }
        return created
    }

    private inline fun dispatchIfCurrent(token: Int, crossinline block: () -> Unit) {
        if (token != engineToken) return
        scope.launch {
            if (token != engineToken) return@launch
            block()
        }
    }

    private fun releaseEngine() {
        engineToken++
        val current = engine
        engine = null
        current?.setListener(null)
        current?.release()
    }

    private fun handleState(state: PlayerState) {
        when (state) {
            PlayerState.Playing -> {
                _state.update { it.copy(playerState = state) }
                onPlaying()
            }

            PlayerState.Paused -> {
                _state.update { it.copy(playerState = state) }
                saveProgressNow(force = true)
            }

            PlayerState.Ended -> {
                val completedId = _state.value.mediaId
                _state.update { it.copy(playerState = state) }
                saveProgressNow(force = true, finished = true)
                if (completedId > 0L) _completedMedia.tryEmit(completedId)
                // 全屏播放交给播放页决定是否续播下一集，避免先清空会话导致页面在收到完成事件前退出。
                if (_state.value.mode != PlaybackMode.FULLSCREEN) clearSession()
            }

            is PlayerState.Failed -> handleFailed(state)

            PlayerState.Opening, PlayerState.Idle -> _state.update { it.copy(playerState = state) }
        }
    }

    private fun handleFailed(state: PlayerState.Failed) {
        val rollback = switchRollback
        if (rollback != null && !rollback.rollingBack) {
            // 切换失败：只回滚一次到原方案，不自动重试新方案
            switchRollback = null
            rollbackOnce(rollback, state.message)
            return
        }
        if (rollback != null && rollback.rollingBack) {
            // 回滚也失败：进入明确失败状态
            switchRollback = null
            pendingRestore?.timeoutJob?.cancel()
            pendingRestore = null
            pendingNotice = false
            _state.update { it.copy(playerState = state, error = state.message, colorSwitching = false) }
            if (_state.value.mode == PlaybackMode.MINI) {
                saveProgressNow(force = true)
                clearSession()
                emit("播放失败：${state.message}")
            }
            return
        }
        pendingRestore?.timeoutJob?.cancel()
        pendingRestore = null
        _state.update { it.copy(playerState = state, error = state.message, colorSwitching = false) }
        if (_state.value.mode == PlaybackMode.MINI) {
            saveProgressNow(force = true)
            clearSession()
            emit("播放失败：${state.message}")
        }
    }

    private fun rollbackOnce(rb: SwitchRollback, failureMessage: String) {
        val from = rb.fromPlan
        val usable = isPlanPlayable(from) && rb.snapshot.resourceUrl.isNotBlank()
        if (!usable) {
            pendingRestore?.timeoutJob?.cancel()
            pendingRestore = null
            pendingNotice = false
            _state.update {
                it.copy(
                    playerState = PlayerState.Failed(failureMessage),
                    error = failureMessage,
                    colorSwitching = false,
                )
            }
            if (_state.value.mode == PlaybackMode.MINI) {
                saveProgressNow(force = true)
                clearSession()
                emit("播放失败：$failureMessage")
            }
            return
        }
        switchToken++
        currentPlan = from
        switchRollback = rb.copy(token = switchToken, rollingBack = true)
        pendingSubtitleRestore = null
        // 回滚后单片覆盖同步恢复到切换前的请求来源
        saveOverrideQuietly(
            rb.snapshot.mediaId,
            if (rb.requestedBefore.source == ColorModeSource.PER_MEDIA_OVERRIDE) rb.requestedBefore.mode else null,
        )
        _state.update {
            it.copy(
                colorPlan = from,
                colorRequestedMode = rb.requestedBefore.mode,
                colorModeSource = rb.requestedBefore.source,
                colorSwitching = true,
                error = null,
                blockedMessage = null,
                playerState = PlayerState.Opening,
            )
        }
        emit("色彩输出切换失败，已回滚到原方案")
        val resumePosition = if (rb.snapshot.seekable) rb.snapshot.positionMs else 0L
        loadPlayback(
            url = rb.snapshot.resourceUrl,
            startMs = resumePosition,
            plan = from,
            mediaId = rb.snapshot.mediaId,
            restore = rb.snapshot.copy(positionMs = resumePosition),
            showNotice = true,
        )
    }

    private fun handleProgress(positionMs: Long, durationMs: Long) {
        if (durationMs > 0) this.durationMs = durationMs
        _state.update { it.copy(positionMs = positionMs, durationMs = durationMs.coerceAtLeast(0L)) }
        maybePersist(positionMs)
    }

    private fun handleSeekable(seekable: Boolean) {
        _state.update { it.copy(seekable = seekable) }
    }

    private fun handleDecoderFallback(reason: String) {
        _state.update { it.copy(decoderFallbackReason = reason) }
        emit(reason)
    }

    private fun handleRuntimeInfo(info: EngineRuntimeInfo) {
        _state.update {
            it.copy(
                runtimeInfo = info,
                metrics = it.metrics.copy(
                    droppedFrames = info.droppedFrames,
                    totalFrames = info.totalFrames,
                ),
            )
        }
    }

    private fun handleTracksChanged() {
        _state.update { it.copy(tracksVersion = it.tracksVersion + 1) }
        val restore = pendingRestore
        if (restore != null && restore.token == switchToken && restore.positionApplied) {
            if (tryApplyTracks(restore)) finishRestore(restore)
            return
        }
        if (engine?.isPlaying == true) maybeAutoSelectChineseEmbedded()
        engine?.subtitleTracks()?.let { onSubtitleTracksAvailable(it) }
    }

    private fun onPlaying() {
        measureFirstFrameIfNeeded()
        val restore = pendingRestore
        if (restore != null && restore.token == switchToken) {
            _state.update { it.copy(colorSwitching = false) }
            applyRestoreAtPlaying(restore)
            return
        }
        _state.update { it.copy(colorSwitching = false) }
        if (pendingNotice) {
            // 无快照恢复的切换（如兼容版本或无旧方案）：起播时显示实际生效路径
            pendingNotice = false
            currentPlan?.let { showPathNotice(it.actualPathLabel) }
        }
        pendingSubtitleRestore?.let { binding ->
            pendingSubtitleRestore = null
            val path = binding.storagePath
            if (binding.enabled && path != null && File(path).exists()) {
                applySubtitleFileInternal(path, subtitleOffsetMs, SubtitleSourceState.OnlineCache(path))
            } else if (binding.enabled && path != null && !File(path).exists()) {
                // 文件丢失只影响本次播放：保留绑定记录（不持久化关闭），
                // 回退到内嵌中文轨并提示重新下载，重新下载后仍能恢复到同一绑定。
                subtitleAutoSelected = false
                emit("字幕文件已丢失，请重新下载")
            }
        }
        maybeAutoSelectChineseEmbedded()
    }

    private fun measureFirstFrameIfNeeded() {
        if (firstFrameMeasured) return
        val started = firstFrameStartedNs ?: return
        firstFrameMeasured = true
        val elapsed = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
        _state.update { it.copy(metrics = it.metrics.copy(firstFrameMs = elapsed)) }
    }

    // ---------------- 快照恢复与轨道重匹配 ----------------

    private fun applyRestoreAtPlaying(restore: PendingRestore) {
        val eng = engine
        val snap = restore.snapshot
        if (!restore.positionApplied) {
            restore.positionApplied = true
            if (snap.seekable && snap.positionMs > 0) eng?.seekTo(snap.positionMs)
            if (snap.paused) eng?.pause()
            subtitleOffsetMs = snap.subtitleOffsetMs
            _state.update { it.copy(subtitleOffsetMs = snap.subtitleOffsetMs) }
        }
        if (tryApplyTracks(restore)) {
            finishRestore(restore)
        } else {
            // 轨道尚未就绪：等待 onTracksChanged，超过上限后保留原来源记录且不阻塞播放
            restore.timeoutJob?.cancel()
            restore.timeoutJob = scope.launch {
                delay(REMATCH_TIMEOUT_MS)
                if (pendingRestore === restore) {
                    pendingRestore = null
                    switchRollback = null
                    if (pendingNotice) {
                        pendingNotice = false
                        currentPlan?.let { showPathNotice(it.actualPathLabel) }
                    }
                    emit("轨道重匹配超时，已保留原字幕来源记录并继续播放")
                }
            }
        }
    }

    private fun finishRestore(restore: PendingRestore) {
        restore.timeoutJob?.cancel()
        restore.timeoutJob = null
        if (pendingRestore === restore) pendingRestore = null
        switchRollback = null
        if (pendingNotice) {
            pendingNotice = false
            currentPlan?.let { showPathNotice(it.actualPathLabel) }
        }
    }

    /**
     * 尝试按描述符重匹配音轨与字幕来源。
     * 返回 false 表示轨道列表尚未就绪，需要等待轨道事件；超时后由调用方放弃等待。
     */
    private fun tryApplyTracks(restore: PendingRestore): Boolean {
        val eng = engine ?: return true
        val snap = restore.snapshot
        var complete = true
        // 重匹配会重新应用字幕来源：先清除此前自动回退留下的内嵌轨标记。
        fallbackEmbeddedTrackId = null
        subtitleAutoSelectRetryOnTracks = false
        // 偏移以最新快照为准，避免沿用切换前或上次恢复时的旧值。
        subtitleOffsetMs = snap.subtitleOffsetMs

        val desiredAudio = snap.audioTrack
        if (desiredAudio != null) {
            val tracks = eng.audioTracks()
            if (tracks.isEmpty()) {
                complete = false
            } else {
                val matchedId = TrackRematcher.matchAudio(desiredAudio, tracks)
                if (matchedId != null) {
                    eng.selectAudioTrack(matchedId)
                    val matched = tracks.firstOrNull { it.id == matchedId }
                    currentAudioTrack = matched?.let { describeTrack(it, tracks) } ?: desiredAudio
                } else {
                    emit("音轨重匹配未找到原轨道，已保留默认音轨")
                }
            }
        }

        when (val sub = snap.subtitleSource) {
            is SubtitleSourceState.Off -> {
                eng.selectSubtitleTrack(-1)
                subtitleAutoSelected = true
                currentSubtitleSource = SubtitleSourceState.Off
            }

            is SubtitleSourceState.Embedded -> {
                val tracks = eng.subtitleTracks()
                if (tracks.isEmpty()) {
                    complete = false
                } else {
                    val matchedId = TrackRematcher.matchSubtitle(sub.track, tracks)
                    if (matchedId != null) {
                        eng.selectSubtitleTrack(matchedId)
                        val matched = tracks.firstOrNull { it.id == matchedId }
                        currentSubtitleSource = matched?.let { SubtitleSourceState.Embedded(describeTrack(it, tracks)) } ?: sub
                        subtitleAutoSelected = true
                        fallbackEmbeddedTrackId = matchedId
                    } else {
                        emit("内嵌字幕轨道未匹配到，已保留原字幕来源记录")
                    }
                }
            }

            is SubtitleSourceState.ExternalFile -> restoreSubtitleFile(sub, snap.subtitleOffsetMs)
            is SubtitleSourceState.OnlineCache -> restoreSubtitleFile(sub, snap.subtitleOffsetMs)
        }
        return complete
    }

    private fun restoreSubtitleFile(source: SubtitleSourceState, offsetMs: Long) {
        val path = when (source) {
            is SubtitleSourceState.ExternalFile -> source.path
            is SubtitleSourceState.OnlineCache -> source.path
            else -> return
        }
        val eng = engine ?: return
        if (!File(path).exists()) {
            // 文件丢失只影响本次播放：不持久化关闭字幕绑定，保留记录并回退内嵌中文轨，提示重新下载。
            subtitleAutoSelected = true
            // 保留原字幕来源记录：后续重新搜索失败时仍能按路径恢复这份字幕。
            currentSubtitleSource = when (source) {
                is SubtitleSourceState.ExternalFile -> SubtitleSourceState.ExternalFile(path)
                else -> SubtitleSourceState.OnlineCache(path)
            }
            emit("字幕文件已丢失，请重新下载")
            return
        }
        val ok = eng.addSubtitleFile(path)
        if (ok) {
            val fallback = fallbackEmbeddedTrackId
            if (fallback != null) {
                // 之前因字幕文件丢失回退到内嵌中文轨：外挂字幕恢复后关闭回退轨，避免两层字幕叠加。
                eng.selectSubtitleTrack(-1)
                fallbackEmbeddedTrackId = null
            }
            subtitleAutoSelected = true
            subtitleAutoSelectRetryOnTracks = false
            subtitleOffsetMs = offsetMs
            currentSubtitleSource = when (source) {
                is SubtitleSourceState.ExternalFile -> SubtitleSourceState.ExternalFile(path)
                else -> SubtitleSourceState.OnlineCache(path)
            }
            eng.setSubtitleDelayMs(offsetMs)
            _state.update { it.copy(subtitleOffsetMs = offsetMs) }
        } else {
            emit("字幕恢复失败，已保留原字幕来源记录")
        }
    }

    private fun capturePlaybackSnapshot(plan: PlaybackPlan): PlaybackStateSnapshot? {
        val url = configuredResourceUrl ?: _state.value.resourceUrl ?: activeSnapshot?.resourceUrl ?: return null
        val current = _state.value
        val eng = engine
        val position = if (current.playerState is PlayerState.Failed) {
            _state.value.positionMs
        } else {
            eng?.positionMs ?: current.positionMs
        }
        val seekable = if (eng != null && (current.playerState == PlayerState.Playing || current.playerState == PlayerState.Paused)) {
            eng.isSeekable
        } else {
            current.seekable
        }
        return PlaybackStateSnapshot(
            mediaId = current.mediaId,
            resourceUrl = url,
            positionMs = position.coerceAtLeast(0L),
            paused = current.playerState == PlayerState.Paused,
            audioTrack = currentAudioTrack,
            subtitleSource = currentSubtitleSource,
            subtitleOffsetMs = subtitleOffsetMs,
            cachePath = null,
            seekable = seekable,
            planLabel = plan.actualPathLabel,
            engineId = EngineId.LIBVLC,
        )
    }

    private fun describeTrack(track: TrackInfo, all: List<TrackInfo>): TrackDescriptor {
        val language = TrackRematcher.normalizeLanguage(track.language)
        val ordinal = if (language != null) {
            all.filter { TrackRematcher.normalizeLanguage(it.language) == language }
                .indexOfFirst { it.id == track.id }
                .coerceAtLeast(0)
        } else {
            0
        }
        return TrackDescriptor(
            id = track.id,
            name = track.name,
            language = track.language,
            ordinalInLanguage = ordinal,
        )
    }

    private fun showPathNotice(label: String) {
        if (label.isBlank()) return
        pathNoticeJob?.cancel()
        _state.update { it.copy(colorPathNotice = "当前生效：$label") }
        pathNoticeJob = scope.launch {
            delay(PATH_NOTICE_MS)
            _state.update { it.copy(colorPathNotice = null) }
        }
    }

    /** 没有下载字幕绑定时，优先自动选中中文内嵌字幕轨。 */
    private fun maybeAutoSelectChineseEmbedded() {
        if (subtitleAutoSelected) return
        val tracks = engine?.subtitleTracks().orEmpty()
        val chinese = tracks.firstOrNull { isChineseTrack(it) }
        if (chinese != null) {
            if (hasUsableSubtitleBinding()) return
            selectChineseEmbedded(chinese, tracks)
            return
        }
        if (tracks.isEmpty()) {
            // 轨道尚未就绪：轨道事件首次上报字幕轨时再尝试补选一次。
            subtitleAutoSelectRetryOnTracks = true
        } else {
            // 已有字幕轨但没有中文轨：不再反复重试。
            subtitleAutoSelected = true
        }
    }

    /** 首次上报字幕轨时，再尝试一次自动选中文内嵌轨。 */
    private fun onSubtitleTracksAvailable(available: List<TrackInfo>) {
        if (!subtitleAutoSelectRetryOnTracks) return
        if (available.isEmpty()) return
        subtitleAutoSelectRetryOnTracks = false
        if (subtitleAutoSelected) return
        val chinese = available.firstOrNull { isChineseTrack(it) } ?: return
        if (hasUsableSubtitleBinding()) return
        selectChineseEmbedded(chinese, available)
    }

    private fun isChineseTrack(track: TrackInfo): Boolean {
        val name = track.name.lowercase()
        return CHINESE_TRACK_KEYWORDS.any { name.contains(it) }
    }

    /** 存在已绑定且文件仍在的字幕：不再自动切到内嵌轨。文件丢失的绑定不阻止回退。 */
    private fun hasUsableSubtitleBinding(): Boolean {
        val state = _state.value
        if (!state.hasSubtitleBinding) return false
        val path = state.subtitle?.storagePath
        return state.subtitle?.enabled == true && path != null && File(path).exists()
    }

    private fun selectChineseEmbedded(chinese: TrackInfo, tracks: List<TrackInfo>) {
        subtitleAutoSelected = true
        subtitleAutoSelectRetryOnTracks = false
        if (fallbackEmbeddedTrackId == null) fallbackEmbeddedTrackId = chinese.id
        val current = engine ?: return
        current.selectSubtitleTrack(chinese.id)
        current.setSubtitleDelayMs(subtitleOffsetMs)
        currentSubtitleSource = SubtitleSourceState.Embedded(describeTrack(chinese, tracks))
    }

    // ---------------- 进度保存 ----------------

    fun saveProgress() {
        saveProgressNow(force = true)
    }

    private fun maybePersist(positionMs: Long) {
        if (!PlaybackProgress.shouldPersist(positionMs)) return
        if (kotlin.math.abs(positionMs - lastSavedPositionMs) >= PlaybackProgress.SAVE_INTERVAL_MS) {
            saveProgressNow()
        }
    }

    private fun saveProgressNow(force: Boolean = false, finished: Boolean = false) {
        val current = _state.value
        val mediaId = current.mediaId
        if (mediaId <= 0) return
        val duration = durationMs.takeIf { it > 0 }
            ?: engine?.durationMs?.takeIf { it > 0 }
            ?: 0L
        if (duration <= 0) return
        val position = if (finished) {
            duration
        } else {
            engine?.positionMs ?: current.positionMs
        }
        if (!PlaybackProgress.shouldPersist(position)) return
        if (!force && position == lastSavedPositionMs) return
        lastSavedPositionMs = position
        val saved = if (PlaybackProgress.isFinished(position, duration)) duration else position
        scope.launch { dependencies.saveProgress(mediaId, saved, duration) }
    }

    // ---------------- 播放控制 ----------------

    val positionMs: Long get() = engine?.positionMs ?: _state.value.positionMs

    val isPlaying: Boolean get() = engine?.isPlaying == true

    fun play() {
        engine?.play()
    }

    fun pause() {
        engine?.pause()
    }

    fun togglePlayPause() {
        val current = engine ?: return
        if (current.isPlaying) current.pause() else current.play()
    }

    fun previewSeekTo(positionMs: Long) {
        engine?.previewSeekTo(positionMs)
    }

    fun seekTo(positionMs: Long) {
        engine?.seekTo(positionMs)
    }

    fun audioTracks(): List<TrackInfo> = engine?.audioTracks().orEmpty()

    fun subtitleTracks(): List<TrackInfo> = engine?.subtitleTracks().orEmpty()

    fun selectAudioTrack(trackId: Int) {
        val current = engine ?: return
        current.selectAudioTrack(trackId)
        val tracks = current.audioTracks()
        currentAudioTrack = tracks.firstOrNull { it.id == trackId }?.let { describeTrack(it, tracks) }
    }

    fun selectSubtitleTrack(trackId: Int) {
        val current = engine ?: return
        current.selectSubtitleTrack(trackId)
        val tracks = current.subtitleTracks()
        fallbackEmbeddedTrackId = null
        if (trackId < 0) {
            currentSubtitleSource = SubtitleSourceState.Off
            subtitleAutoSelected = true
        } else {
            tracks.firstOrNull { it.id == trackId }?.let {
                currentSubtitleSource = SubtitleSourceState.Embedded(describeTrack(it, tracks))
                subtitleAutoSelected = true
                // 切换内嵌轨也应用该影片已保存的校时偏移。
                current.setSubtitleDelayMs(subtitleOffsetMs)
            }
        }
    }

    // ---------------- 字幕上下文 ----------------

    /** 挂载本地外挂字幕文件并应用偏移；成功后偏移与轨道选择由会话保留。 */
    fun applySubtitleFile(path: String, offsetMs: Long) {
        applySubtitleFileInternal(path, offsetMs, SubtitleSourceState.ExternalFile(path))
    }

    private fun applySubtitleFileInternal(path: String, offsetMs: Long, source: SubtitleSourceState) {
        subtitleAutoSelected = true
        mountSubtitleFile(path, offsetMs, source)
    }

    /** 真正把字幕文件挂到引擎上；不改变自动选轨标记，供起播恢复与用户操作共用。 */
    private fun mountSubtitleFile(path: String, offsetMs: Long, source: SubtitleSourceState): Boolean {
        val current = engine
        val ok = current != null && current.addSubtitleFile(path)
        if (ok) {
            subtitleAutoSelectRetryOnTracks = false
            val fallback = fallbackEmbeddedTrackId
            if (fallback != null && source !is SubtitleSourceState.Embedded) {
                // 之前因字幕文件丢失回退到内嵌中文轨：外挂字幕恢复后关闭回退轨，避免两层字幕叠加。
                current!!.selectSubtitleTrack(-1)
                fallbackEmbeddedTrackId = null
            }
            subtitleOffsetMs = offsetMs
            currentSubtitleSource = source
            current!!.setSubtitleDelayMs(offsetMs)
            _state.update { it.copy(subtitleOffsetMs = offsetMs) }
            emit("已挂载字幕：${File(path).name}")
        } else {
            emit("字幕挂载失败：${PlaybackLogSanitizer.sanitizeMessage(path)}")
        }
        return ok
    }

    /** 明确关闭字幕并持久化，重进影片不再自动启用。 */
    fun disableSubtitle() {
        disableSubtitleSilently()
        emit("无字幕")
    }

    private fun disableSubtitleSilently() {
        subtitleAutoSelected = true
        subtitleAutoSelectRetryOnTracks = false
        fallbackEmbeddedTrackId = null
        currentSubtitleSource = SubtitleSourceState.Off
        engine?.selectSubtitleTrack(-1)
        val mediaId = _state.value.mediaId
        if (mediaId > 0) scope.launch { dependencies.disableSubtitle(mediaId) }
    }

    /** 挂载服务端声明的外挂字幕（已由数据层下载并写入绑定），沿用该影片已保存的校时偏移。 */
    fun applyImportedSubtitle(binding: SubtitleBinding) {
        val path = binding.storagePath
        if (path == null || !File(path).exists()) {
            emit("外挂字幕文件不存在")
            return
        }
        _state.update {
            it.copy(subtitle = binding.copy(offsetMs = subtitleOffsetMs), hasSubtitleBinding = true)
        }
        applySubtitleFileInternal(path, subtitleOffsetMs, SubtitleSourceState.OnlineCache(path))
    }

    /**
     * 手动关闭字幕后绑定记录仍在（[PlaybackUiState.hasSubtitleBinding] 为 true），
     * 用户在播放页重新在线下载并返回时，即使路径相同也要重新挂载。
     */
    fun reloadSubtitleAfterSearch() {
        scope.launch {
            val mediaId = _state.value.mediaId
            val binding = if (mediaId > 0) dependencies.findSubtitleBinding(mediaId) else null
            val path = binding?.storagePath
            if (binding != null && path != null && File(path).exists()) {
                _state.update { it.copy(subtitle = binding.copy(enabled = true), hasSubtitleBinding = true) }
                mountSubtitleFile(path, binding.offsetMs, SubtitleSourceState.OnlineCache(path))
            } else {
                emit("字幕搜索失败：未保存字幕文件")
                // 未挂载新字幕时沿用原字幕来源，保证返回后字幕不丢失。
                val previous = pendingSubtitleRestore ?: _state.value.subtitle
                when (val source = currentSubtitleSource) {
                    is SubtitleSourceState.Embedded -> Unit
                    is SubtitleSourceState.ExternalFile -> restoreSubtitleFile(source, subtitleOffsetMs)
                    is SubtitleSourceState.OnlineCache -> restoreSubtitleFile(source, subtitleOffsetMs)
                    SubtitleSourceState.Off -> previous
                        ?.takeIf { it.enabled }
                        ?.storagePath
                        ?.takeIf { File(it).exists() }
                        ?.let { restoreSubtitleFile(SubtitleSourceState.OnlineCache(it), previous.offsetMs) }
                }
            }
            engine?.play()
        }
    }

    fun adjustOffset(deltaMs: Long) {
        val newOffset = (subtitleOffsetMs + deltaMs).coerceIn(-MAX_SUBTITLE_OFFSET_MS, MAX_SUBTITLE_OFFSET_MS)
        subtitleOffsetMs = newOffset
        engine?.setSubtitleDelayMs(newOffset)
        _state.update { it.copy(subtitleOffsetMs = newOffset) }
        val mediaId = _state.value.mediaId
        if (mediaId > 0) scope.launch { dependencies.updateSubtitleOffset(mediaId, newOffset) }
    }

    private fun emit(message: String) {
        _messages.tryEmit(message)
    }

    private companion object {
        const val MAX_SUBTITLE_OFFSET_MS = 60_000L
        const val REMATCH_TIMEOUT_MS = 3_000L
        const val PATH_NOTICE_MS = 3_000L
        const val NON_SEEKABLE_SWITCH_PROMPT = "当前为不可跳转的流媒体，切换画面将从头重新播放，是否继续？"
        val CHINESE_TRACK_KEYWORDS = listOf("chi", "zh", "中文", "简体", "繁体", "chinese")
    }
}
