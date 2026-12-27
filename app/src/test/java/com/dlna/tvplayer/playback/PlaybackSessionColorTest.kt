package com.dlna.tvplayer.playback

import com.dlna.tvplayer.data.SubtitleBinding
import com.dlna.tvplayer.playback.color.ColorCapabilityStatus
import com.dlna.tvplayer.playback.color.ColorModeSource
import com.dlna.tvplayer.playback.color.ColorOutputMode
import com.dlna.tvplayer.playback.color.ColorPathResolver
import com.dlna.tvplayer.playback.color.ColorResolution
import com.dlna.tvplayer.playback.color.CompatibleVariant
import com.dlna.tvplayer.playback.color.DeviceColorCapabilities
import com.dlna.tvplayer.playback.color.EngineId
import com.dlna.tvplayer.playback.color.PlanReason
import com.dlna.tvplayer.playback.color.ProcessingMethod
import com.dlna.tvplayer.playback.color.RequestedColorMode
import com.dlna.tvplayer.playback.color.TargetOutput
import com.dlna.tvplayer.playback.color.VerifiedEngineCapabilities
import com.dlna.tvplayer.playback.format.ColorPrimaries
import com.dlna.tvplayer.playback.format.ColorRange
import com.dlna.tvplayer.playback.format.ContainerFormat
import com.dlna.tvplayer.playback.format.DolbyVisionCompatBase
import com.dlna.tvplayer.playback.format.DolbyVisionProfile
import com.dlna.tvplayer.playback.format.MatrixCoefficients
import com.dlna.tvplayer.playback.format.ProbeStatus
import com.dlna.tvplayer.playback.format.TransferCharacteristics
import com.dlna.tvplayer.playback.format.VideoCodec
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import com.dlna.tvplayer.playback.format.VideoFormatKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSessionColorTest {

    private val deps = FakeColorDependencies()
    private val scope = CoroutineScope(UnconfinedTestDispatcher())
    private val session = PlaybackSession(deps, scope)

    // ---------- 测试替身 ----------

    private class FakeEngine : PlayerEngine {
        private var engineListener: PlayerEngine.Listener? = null
        var loadRequests = mutableListOf<PlaybackRequest>()
        val seekCalls = mutableListOf<Long>()
        val selectedAudioTracks = mutableListOf<Int>()
        val selectedSubtitleTracks = mutableListOf<Int>()
        val addedSubtitleFiles = mutableListOf<String>()
        val subtitleDelays = mutableListOf<Long>()
        var audioTrackList: List<TrackInfo> = emptyList()
        var subtitleTrackList: List<TrackInfo> = emptyList()
        var released = false
        var pauseCalls = 0
        override var positionMs: Long = 0L
        override var durationMs: Long = 0L
        override var isPlaying: Boolean = false
        override var isSeekable: Boolean = true

        override fun setListener(listener: PlayerEngine.Listener?) {
            engineListener = listener
        }

        override fun attachVideoOutput(host: VideoOutputHost) = Unit

        override fun detachVideoOutput() = Unit

        override fun load(request: PlaybackRequest) {
            loadRequests += request
            positionMs = request.startPositionMs
        }

        override fun play() {
            isPlaying = true
        }

        override fun pause() {
            pauseCalls++
            isPlaying = false
        }

        override fun stop() {
            isPlaying = false
        }

        override fun seekTo(positionMs: Long) {
            seekCalls += positionMs
            this.positionMs = positionMs
        }

        override fun setSpeed(speed: Float) = Unit

        override fun audioTracks(): List<TrackInfo> = audioTrackList

        override fun subtitleTracks(): List<TrackInfo> = subtitleTrackList

        override fun selectAudioTrack(trackId: Int) {
            selectedAudioTracks += trackId
        }

        override fun selectSubtitleTrack(trackId: Int) {
            selectedSubtitleTracks += trackId
        }

        override fun addSubtitleFile(path: String): Boolean {
            addedSubtitleFiles += path
            return true
        }

        override fun setSubtitleDelayMs(delayMs: Long) {
            subtitleDelays += delayMs
        }

        override fun release() {
            released = true
            engineListener = null
        }

        fun emitState(state: PlayerState) {
            engineListener?.onState(state)
        }

        fun emitProgress(positionMs: Long, durationMs: Long) {
            this.positionMs = positionMs
            this.durationMs = durationMs
            engineListener?.onProgress(positionMs, durationMs)
        }

        fun emitSeekable(seekable: Boolean) {
            isSeekable = seekable
            engineListener?.onSeekableChanged(seekable)
        }

        fun emitTracksChanged() {
            engineListener?.onTracksChanged()
        }
    }

    private class FakeColorDependencies : PlaybackSessionDependencies {
        val engines = mutableListOf<FakeEngine>()
        val snapshots = mutableMapOf<Long, PlaybackMediaSnapshot>()
        val infos = mutableMapOf<String, VideoFormatInfo>()
        val resolveCalls = mutableListOf<Pair<String, ColorOutputMode>>()
        val savedOverrides = mutableListOf<Pair<Long, ColorOutputMode?>>()
        val overrideStore = mutableMapOf<Long, ColorOutputMode>()
        val findVariantCalls = mutableListOf<Pair<String?, String?>>()
        var caps = DeviceColorCapabilities(apiLevel = 22)
        var engineCaps = VerifiedEngineCapabilities()
        var defaultMode = ColorOutputMode.AUTO
        var failProbe = false
        var variants: List<CompatibleVariant> = emptyList()
        var resolveTransform: ((PlaybackMediaSnapshot, ColorOutputMode) -> ColorResolution?)? = null
        val disabledSubtitles = mutableListOf<Long>()
        val updatedOffsets = mutableListOf<Pair<Long, Long>>()
        var subtitleBinding: SubtitleBinding? = null

        override fun createEngine(): PlayerEngine {
            val engine = FakeEngine()
            engines += engine
            return engine
        }

        override suspend fun loadMedia(mediaId: Long): PlaybackMediaSnapshot? = snapshots[mediaId]

        override suspend fun refreshResourceUrl(snapshot: PlaybackMediaSnapshot): String? = null

        override suspend fun saveProgress(mediaId: Long, positionMs: Long, durationMs: Long) = Unit

        override suspend fun updateSubtitleOffset(mediaId: Long, offsetMs: Long) {
            updatedOffsets += mediaId to offsetMs
        }

        override suspend fun disableSubtitle(mediaId: Long) {
            disabledSubtitles += mediaId
        }

        override suspend fun findSubtitleBinding(mediaId: Long): SubtitleBinding? = subtitleBinding

        override suspend fun resolveColor(
            snapshot: PlaybackMediaSnapshot,
            requestedMode: ColorOutputMode,
        ): ColorResolution {
            resolveCalls += (snapshot.resourceUrl ?: "") to requestedMode
            if (failProbe) throw IllegalStateException("探测失败")
            resolveTransform?.invoke(snapshot, requestedMode)?.let { return it }
            val info = infos[snapshot.resourceUrl] ?: VideoFormatInfo()
            return ColorResolution(
                info = info,
                plan = ColorPathResolver.resolve(info, caps, engineCaps, requestedMode),
                capabilities = caps,
            )
        }

        override fun requestedColorMode(mediaId: Long): RequestedColorMode =
            overrideStore[mediaId]?.let { RequestedColorMode(it, ColorModeSource.PER_MEDIA_OVERRIDE) }
                ?: RequestedColorMode(defaultMode, ColorModeSource.GLOBAL_DEFAULT)

        override suspend fun saveColorOverride(mediaId: Long, mode: ColorOutputMode?) {
            savedOverrides += mediaId to mode
            if (mode == null) overrideStore.remove(mediaId) else overrideStore[mediaId] = mode
        }

        override suspend fun findCompatibleVariants(
            snapshot: PlaybackMediaSnapshot,
            excludeUrl: String?,
        ): List<CompatibleVariant> {
            findVariantCalls += snapshot.resourceUrl to excludeUrl
            return variants
        }
    }

    // ---------- 测试数据 ----------

    private val hdr10Info = VideoFormatInfo(
        container = ContainerFormat.MP4,
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        matrix = MatrixCoefficients.BT2020_NCL,
        transfer = TransferCharacteristics.PQ,
        range = ColorRange.LIMITED,
    )

    private val sdrInfo = VideoFormatInfo(
        container = ContainerFormat.MP4,
        codec = VideoCodec.H264,
        bitDepth = 8,
        primaries = ColorPrimaries.BT709,
        matrix = MatrixCoefficients.BT709,
        transfer = TransferCharacteristics.BT709,
        range = ColorRange.LIMITED,
    )

    private val dvP5Info = VideoFormatInfo(
        container = ContainerFormat.MP4,
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        matrix = MatrixCoefficients.BT2020_NCL,
        transfer = TransferCharacteristics.PQ,
        dvProfile = DolbyVisionProfile.P5,
        dvCompatBase = DolbyVisionCompatBase.NONE,
    )

    private fun snapshot(mediaId: Long, title: String, url: String = "http://example.com/$mediaId.mp4") =
        PlaybackMediaSnapshot(
            mediaId = mediaId,
            title = title,
            resourceUrl = url,
            controlUrl = "http://example.com/control",
            objectId = "object-$mediaId",
            isContainer = false,
            startPositionMs = 0L,
            showResumeHint = false,
            subtitle = null,
            hasSubtitleBinding = false,
        )

    private fun collectMessages(): MutableList<String> {
        val list = mutableListOf<String>()
        scope.launch { session.messages.collect { list += it } }
        return list
    }

    // ---------- 探测兜底 ----------

    @Test
    fun `探测异常时按安全未知继续起播`() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        deps.failProbe = true

        session.openFullscreen(1L)

        val state = session.state.value
        assertTrue(state.ready)
        assertTrue(state.probeFailed)
        assertNull(state.error)
        assertEquals(ProbeStatus.FAILED, state.formatInfo?.status)
        assertEquals(PlanReason.OK_UNKNOWN_SAFE, state.colorPlan?.reason)
        assertEquals(1, deps.engines.size)
        assertEquals(1, deps.engines[0].loadRequests.size)
    }

    // ---------- 可跳转流切换：快照恢复与轨道重匹配 ----------

    @Test
    fun `可跳转流切换色彩模式重载并恢复位置与轨道`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)
        val messages = collectMessages()

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.audioTrackList = listOf(
            TrackInfo(5, "English", "eng"),
            TrackInfo(6, "Deutsch", "ger"),
        )
        engine.subtitleTrackList = listOf(TrackInfo(7, "简体中文", "chi"))
        engine.emitSeekable(true)
        engine.emitProgress(42_000L, 100_000L)
        engine.emitState(PlayerState.Playing)
        session.selectAudioTrack(5)
        session.selectSubtitleTrack(7)
        // 清空切换前记录，仅验证重载后的轨道重匹配结果
        engine.selectedAudioTracks.clear()
        engine.selectedSubtitleTracks.clear()
        val autoPlan = session.state.value.colorPlan
        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, autoPlan?.targetOutput)

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

        // 切换立即发起第二次加载，使用 SDR 色调映射方案并从原位置起播
        assertEquals(2, engine.loadRequests.size)
        val switched = engine.loadRequests[1]
        assertEquals(url, switched.uri)
        assertEquals(42_000L, switched.startPositionMs)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, switched.plan?.processingMethod)
        assertEquals(TargetOutput.SDR_BT709, switched.plan?.targetOutput)
        assertEquals(OutputMarking.SDR_BT709, switched.outputMarking)
        assertEquals(listOf(1L to ColorOutputMode.FORCE_SDR), deps.savedOverrides)
        assertEquals(ColorOutputMode.FORCE_SDR, deps.overrideStore[1L])
        assertTrue(session.state.value.colorSwitching)

        // 新加载的轨道 id 改变，按描述符重匹配
        engine.audioTrackList = listOf(
            TrackInfo(15, "English", "eng"),
            TrackInfo(16, "Deutsch", "ger"),
        )
        engine.subtitleTrackList = listOf(TrackInfo(17, "简体中文", "chi"))
        engine.emitState(PlayerState.Playing)

        assertEquals(listOf(15), engine.selectedAudioTracks)
        assertEquals(listOf(17), engine.selectedSubtitleTracks)
        assertEquals(listOf(42_000L), engine.seekCalls)
        val state = session.state.value
        assertEquals(ColorOutputMode.FORCE_SDR, state.colorRequestedMode)
        assertEquals(ColorModeSource.PER_MEDIA_OVERRIDE, state.colorModeSource)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, state.colorPlan?.processingMethod)
        assertEquals(TargetOutput.SDR_BT709, state.colorPlan?.targetOutput)
        assertFalse(state.colorSwitching)
        assertEquals("当前生效：HDR10 → SDR", state.colorPathNotice)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `暂停状态与字幕偏移在切换后恢复`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.subtitleTrackList = listOf(TrackInfo(7, "简体中文", "chi"))
        engine.emitSeekable(true)
        engine.emitProgress(30_000L, 100_000L)
        engine.emitState(PlayerState.Playing)
        session.selectSubtitleTrack(7)
        session.adjustOffset(500L)
        engine.emitState(PlayerState.Paused)
        assertEquals(500L, session.state.value.subtitleOffsetMs)

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

        assertEquals(2, engine.loadRequests.size)
        assertEquals(30_000L, engine.loadRequests[1].startPositionMs)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, engine.loadRequests[1].plan?.processingMethod)

        engine.emitState(PlayerState.Playing)

        assertEquals(listOf(30_000L), engine.seekCalls)
        assertEquals(1, engine.pauseCalls)
        assertEquals(500L, session.state.value.subtitleOffsetMs)
    }

    @Test
    fun `外挂字幕在切换后重新挂载并恢复偏移`() {
        val url = "http://example.com/1.mp4"
        val subtitleFile = java.io.File.createTempFile("tvplayer-sub", ".srt")
        try {
            deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
            deps.infos[url] = hdr10Info
            deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)

            session.openFullscreen(1L)
            val engine = deps.engines[0]
            engine.emitSeekable(true)
            engine.emitProgress(12_000L, 100_000L)
            engine.emitState(PlayerState.Playing)
            session.applySubtitleFile(subtitleFile.absolutePath, 300L)

            session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

            assertEquals(2, engine.loadRequests.size)
            assertEquals(12_000L, engine.loadRequests[1].startPositionMs)

            engine.emitState(PlayerState.Playing)

            assertEquals(
                listOf(subtitleFile.absolutePath, subtitleFile.absolutePath),
                engine.addedSubtitleFiles,
            )
            assertEquals(300L, engine.subtitleDelays.last())
            assertEquals(300L, session.state.value.subtitleOffsetMs)
        } finally {
            subtitleFile.delete()
        }
    }

    @Test
    fun `重开影片后加载已保存的字幕偏移并应用到内嵌字幕`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "影片", url).copy(subtitleOffsetMs = 400L)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.subtitleTrackList = listOf(TrackInfo(7, "简体中文", "chi"))
        engine.emitState(PlayerState.Playing)

        assertEquals(400L, session.state.value.subtitleOffsetMs)
        session.selectSubtitleTrack(7)
        assertEquals(400L, engine.subtitleDelays.last())
    }

    @Test
    fun `无单片覆盖时使用全局默认并标记来源全局默认`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)
        deps.defaultMode = ColorOutputMode.HDR10_COMPAT

        session.openFullscreen(1L)

        val state = session.state.value
        assertEquals(ColorOutputMode.HDR10_COMPAT, state.colorRequestedMode)
        assertEquals(ColorModeSource.GLOBAL_DEFAULT, state.colorModeSource)
        val request = deps.engines[0].loadRequests.single()
        assertEquals(TargetOutput.HDR10_BASE, request.plan?.targetOutput)
        assertEquals(ProcessingMethod.HDR10_BASE_PASSTHROUGH, request.plan?.processingMethod)
        assertEquals(OutputMarking.SOURCE, request.outputMarking)
    }

    // ---------- 不可跳转流：切换前确认 ----------

    @Test
    fun `不可跳转流切换前提示并在确认后才重载`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(42_000L, 100_000L)
        engine.emitSeekable(false)
        engine.emitState(PlayerState.Playing)

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

        assertNotNull(session.state.value.colorSwitchPrompt)
        assertEquals(1, engine.loadRequests.size)
        assertEquals(1, deps.resolveCalls.size)
        assertTrue(deps.savedOverrides.isEmpty())

        session.cancelColorSwitch()
        assertNull(session.state.value.colorSwitchPrompt)
        assertEquals(1, engine.loadRequests.size)
        assertEquals(1, deps.resolveCalls.size)

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)
        assertNotNull(session.state.value.colorSwitchPrompt)
        session.confirmColorSwitch()

        assertNull(session.state.value.colorSwitchPrompt)
        assertEquals(2, engine.loadRequests.size)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, engine.loadRequests[1].plan?.processingMethod)
        // 不可跳转流从头开始，不从原位置续播
        assertEquals(0L, engine.loadRequests[1].startPositionMs)
        assertEquals(listOf(1L to ColorOutputMode.FORCE_SDR), deps.savedOverrides)
        assertEquals(ColorOutputMode.FORCE_SDR, session.state.value.colorRequestedMode)
    }

    // ---------- 相同生效路径与恢复自动 ----------

    @Test
    fun `实际生效路径相同的模式切换不重载只更新请求并持久化覆盖`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "SDR 影片", url)
        deps.infos[url] = sdrInfo

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitSeekable(true)
        engine.emitState(PlayerState.Playing)
        val initialPlan = session.state.value.colorPlan

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

        assertEquals(1, engine.loadRequests.size)
        val state = session.state.value
        assertEquals(ColorOutputMode.FORCE_SDR, state.colorRequestedMode)
        assertEquals(ColorModeSource.PER_MEDIA_OVERRIDE, state.colorModeSource)
        assertEquals(initialPlan?.processingMethod, state.colorPlan?.processingMethod)
        assertEquals(initialPlan?.targetOutput, state.colorPlan?.targetOutput)
        assertEquals("当前生效：SDR → 直通", state.colorPathNotice)
        assertEquals(listOf(1L to ColorOutputMode.FORCE_SDR), deps.savedOverrides)
        assertNull(state.blockedMessage)
    }

    @Test
    fun `恢复自动清除本片覆盖并回落到全局默认`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "SDR 影片", url)
        deps.infos[url] = sdrInfo
        deps.overrideStore[1L] = ColorOutputMode.FORCE_SDR

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitSeekable(true)
        engine.emitState(PlayerState.Playing)
        assertEquals(ColorOutputMode.FORCE_SDR, session.state.value.colorRequestedMode)
        assertEquals(ColorModeSource.PER_MEDIA_OVERRIDE, session.state.value.colorModeSource)

        session.restoreAutoColorOutput()

        val state = session.state.value
        assertEquals(ColorOutputMode.AUTO, state.colorRequestedMode)
        assertEquals(ColorModeSource.GLOBAL_DEFAULT, state.colorModeSource)
        assertTrue(deps.overrideStore.isEmpty())
        assertEquals(1, engine.loadRequests.size)
        assertTrue(deps.savedOverrides.isNotEmpty())
        assertTrue(deps.savedOverrides.all { it.second == null })
    }

    // ---------- 新方案不可用时保持原播放 ----------

    @Test
    fun `新方案不可用时保持原播放方案并提示`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)
        deps.resolveTransform = { _, mode ->
            if (mode == ColorOutputMode.FORCE_SDR) {
                ColorResolution(
                    info = dvP5Info,
                    plan = ColorPathResolver.resolve(dvP5Info, deps.caps, deps.engineCaps, mode),
                    capabilities = deps.caps,
                )
            } else {
                null
            }
        }
        val messages = collectMessages()

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitSeekable(true)
        engine.emitState(PlayerState.Playing)
        val originalPlan = session.state.value.colorPlan
        assertEquals(TargetOutput.NATIVE_PASSTHROUGH, originalPlan?.targetOutput)

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

        val state = session.state.value
        assertEquals(1, engine.loadRequests.size)
        assertEquals(originalPlan, state.colorPlan)
        assertEquals(ColorOutputMode.AUTO, state.colorRequestedMode)
        assertEquals(ColorModeSource.GLOBAL_DEFAULT, state.colorModeSource)
        assertFalse(state.colorSwitching)
        assertNull(state.blockedMessage)
        assertTrue(deps.savedOverrides.isEmpty())
        assertEquals(
            listOf("所选模式不可用：${ColorPathResolver.FALLBACK_MESSAGE}"),
            messages,
        )
    }

    // ---------- 切换失败只回滚一次 ----------

    @Test
    fun `切换失败只回滚一次并恢复原方案与覆盖`() {
        val url = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "HDR 影片", url)
        deps.infos[url] = hdr10Info
        deps.caps = DeviceColorCapabilities(apiLevel = 30, hdr10 = ColorCapabilityStatus.NATIVE)
        val messages = collectMessages()

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitSeekable(true)
        engine.emitProgress(42_000L, 100_000L)
        engine.emitState(PlayerState.Playing)
        val originalPlan = session.state.value.colorPlan
        assertEquals(ProcessingMethod.DIRECT, originalPlan?.processingMethod)
        assertEquals(1, engine.loadRequests.size)

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)
        assertEquals(2, engine.loadRequests.size)
        assertEquals(ProcessingMethod.PQ_TO_SDR_TONEMAP, engine.loadRequests[1].plan?.processingMethod)
        assertEquals(ColorOutputMode.FORCE_SDR, deps.overrideStore[1L])

        // 新方案加载失败：回滚到原方案一次
        engine.emitState(PlayerState.Failed("切换后解码失败"))

        assertEquals(3, engine.loadRequests.size)
        val rollback = engine.loadRequests[2]
        assertEquals(url, rollback.uri)
        assertEquals(originalPlan, rollback.plan)
        assertEquals(42_000L, rollback.startPositionMs)
        assertEquals(OutputMarking.SOURCE, rollback.outputMarking)
        assertEquals(ColorOutputMode.AUTO, session.state.value.colorRequestedMode)
        assertEquals(ColorModeSource.GLOBAL_DEFAULT, session.state.value.colorModeSource)
        assertTrue(deps.overrideStore.isEmpty())
        assertEquals(1L to null, deps.savedOverrides.last())
        assertTrue(messages.contains("色彩输出切换失败，已回滚到原方案"))

        // 回滚也失败：进入明确失败状态，不再尝试加载
        engine.emitState(PlayerState.Failed("回滚后仍失败"))

        assertEquals(3, engine.loadRequests.size)
        val state = session.state.value
        assertEquals(PlayerState.Failed("回滚后仍失败"), state.playerState)
        assertEquals("回滚后仍失败", state.error)
        assertFalse(state.colorSwitching)
    }

    // ---------- 被阻止片源与兼容版本 ----------

    @Test
    fun `被阻止的杜比视界P5起播展示精确降级文案并列出兼容版本`() {
        val dvUrl = "http://example.com/1.mp4"
        val sdrUrl = "http://example.com/1_sdr.mp4"
        deps.snapshots[1L] = snapshot(1, "杜比视界 P5 影片", dvUrl)
        deps.infos[dvUrl] = dvP5Info
        deps.infos[sdrUrl] = sdrInfo
        deps.variants = listOf(
            CompatibleVariant(
                url = sdrUrl,
                label = "SDR 兼容版本 · 1920x1080 · 8000 kbps",
                kind = VideoFormatKind.SDR_BT709,
                resolution = "1920x1080",
                bitrate = 8_000_000L,
            ),
        )
        val messages = collectMessages()

        session.openFullscreen(1L)

        val blockedState = session.state.value
        assertEquals(ColorPathResolver.FALLBACK_MESSAGE, blockedState.blockedMessage)
        assertFalse(blockedState.ready)
        assertNull(blockedState.error)
        assertTrue(blockedState.compatibleVariantsChecked)
        assertEquals(1, blockedState.compatibleVariants.size)
        assertEquals(sdrUrl, blockedState.compatibleVariants[0].url)
        assertEquals(ProcessingMethod.BLOCKED, blockedState.colorPlan?.processingMethod)
        assertTrue(deps.engines.isEmpty())
        assertTrue(messages.contains(ColorPathResolver.FALLBACK_MESSAGE))
        assertEquals(listOf(dvUrl to dvUrl), deps.findVariantCalls)

        session.switchToCompatibleVariant(blockedState.compatibleVariants[0])

        val engine = deps.engines[0]
        assertEquals(1, engine.loadRequests.size)
        assertEquals(sdrUrl, engine.loadRequests[0].uri)
        assertEquals(0L, engine.loadRequests[0].startPositionMs)
        assertEquals(ProcessingMethod.DIRECT, engine.loadRequests[0].plan?.processingMethod)
        assertNull(session.state.value.blockedMessage)
        assertEquals(sdrUrl, session.state.value.resourceUrl)
        assertTrue(session.state.value.compatibleVariants.isEmpty())
        assertFalse(session.state.value.compatibleVariantsChecked)

        engine.emitState(PlayerState.Playing)
        assertEquals("当前生效：SDR → 直通", session.state.value.colorPathNotice)
    }

    @Test
    fun `被阻止片源选择其他模式仍不可用时不加载媒体`() {
        val dvUrl = "http://example.com/1.mp4"
        deps.snapshots[1L] = snapshot(1, "杜比视界 P5 影片", dvUrl)
        deps.infos[dvUrl] = dvP5Info
        val messages = collectMessages()

        session.openFullscreen(1L)
        assertTrue(deps.engines.isEmpty())

        session.selectColorOutputMode(ColorOutputMode.FORCE_SDR)

        val state = session.state.value
        assertTrue(deps.engines.isEmpty())
        assertTrue(deps.savedOverrides.isEmpty())
        assertEquals(ColorPathResolver.FALLBACK_MESSAGE, state.blockedMessage)
        assertEquals(ProcessingMethod.BLOCKED, state.colorPlan?.processingMethod)
        assertEquals(ColorOutputMode.FORCE_SDR, state.colorRequestedMode)
        assertEquals(ColorModeSource.PER_MEDIA_OVERRIDE, state.colorModeSource)
        assertFalse(state.colorSwitching)
        assertEquals(2, deps.resolveCalls.size)
        assertEquals(ColorOutputMode.FORCE_SDR, deps.resolveCalls[1].second)
        assertTrue(messages.count { it == ColorPathResolver.FALLBACK_MESSAGE } >= 2)
    }

    // ---------- 已下载字幕文件丢失 ----------

    private fun binding(
        mediaId: Long = 1L,
        url: String = "http://example.com/$mediaId.mp4",
        path: String?,
        enabled: Boolean = true,
        offsetMs: Long = 0L,
    ) = SubtitleBinding(
        mediaKey = "url:$url",
        mediaId = mediaId,
        provider = "opensubtitles",
        subtitleFileId = "file-$mediaId",
        language = "zh-cn",
        displayName = "中文字幕.srt",
        storagePath = path,
        offsetMs = offsetMs,
        enabled = enabled,
        updatedAt = 100L,
    )

    private fun snapshotWithBinding(mediaId: Long, url: String, binding: SubtitleBinding) =
        snapshot(mediaId, "影片", url).copy(
            subtitle = binding.takeIf { it.enabled },
            hasSubtitleBinding = true,
        )

    @Test
    fun `已下载字幕文件丢失时不持久化关闭绑定并回退内嵌中文轨`() {
        val url = "http://example.com/1.mp4"
        val missing = java.io.File(System.getProperty("java.io.tmpdir"), "tvplayer-missing-${System.nanoTime()}.srt")
        assertFalse(missing.exists())
        deps.snapshots[1L] = snapshotWithBinding(1L, url, binding(1L, url, missing.absolutePath))
        val messages = collectMessages()

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.subtitleTrackList = listOf(
            TrackInfo(3, "English", "eng"),
            TrackInfo(7, "简体中文", "chi"),
        )
        engine.emitState(PlayerState.Playing)

        // 绑定未被持久化关闭：下次进入影片仍会尝试恢复这条字幕
        assertTrue(deps.disabledSubtitles.isEmpty())
        assertTrue(session.state.value.hasSubtitleBinding)
        assertTrue(messages.contains("字幕文件已丢失，请重新下载"))
        assertTrue(engine.addedSubtitleFiles.isEmpty())
        // 回退到内嵌中文轨
        assertEquals(listOf(7), engine.selectedSubtitleTracks)
    }

    @Test
    fun `内嵌字幕轨晚到也会在字幕文件丢失后补选中文字幕`() {
        val url = "http://example.com/1.mp4"
        val missing = java.io.File(System.getProperty("java.io.tmpdir"), "tvplayer-missing-${System.nanoTime()}.srt")
        deps.snapshots[1L] = snapshotWithBinding(1L, url, binding(1L, url, missing.absolutePath))

        session.openFullscreen(1L)
        val engine = deps.engines[0]
        // 起播时轨道还没上报
        engine.emitState(PlayerState.Playing)
        assertTrue(engine.selectedSubtitleTracks.isEmpty())

        // 轨道就绪后补选中文内嵌轨
        engine.subtitleTrackList = listOf(TrackInfo(9, "中文", "chi"))
        engine.emitTracksChanged()

        assertEquals(listOf(9), engine.selectedSubtitleTracks)
    }

    @Test
    fun `字幕文件仍在时不再自动切到内嵌中文轨`() {
        val url = "http://example.com/1.mp4"
        val file = java.io.File.createTempFile("tvplayer-sub", ".srt")
        try {
            deps.snapshots[1L] = snapshotWithBinding(1L, url, binding(1L, url, file.absolutePath))
            session.openFullscreen(1L)
            val engine = deps.engines[0]
            engine.subtitleTrackList = listOf(TrackInfo(7, "简体中文", "chi"))
            engine.emitState(PlayerState.Playing)

            assertEquals(listOf(file.absolutePath), engine.addedSubtitleFiles)
            assertTrue(engine.selectedSubtitleTracks.isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `回退内嵌轨后重新下载字幕后关闭回退轨并挂载外挂字幕`() {
        val url = "http://example.com/1.mp4"
        val missing = java.io.File(System.getProperty("java.io.tmpdir"), "tvplayer-missing-${System.nanoTime()}.srt")
        val downloaded = java.io.File.createTempFile("tvplayer-sub", ".srt")
        try {
            val initial = binding(1L, url, missing.absolutePath, offsetMs = 250L)
            deps.snapshots[1L] = snapshotWithBinding(1L, url, initial)
            session.openFullscreen(1L)
            val engine = deps.engines[0]
            engine.subtitleTrackList = listOf(TrackInfo(7, "简体中文", "chi"))
            engine.emitState(PlayerState.Playing)
            assertEquals(listOf(7), engine.selectedSubtitleTracks)
            engine.selectedSubtitleTracks.clear()

            // 用户重新搜索下载后返回播放页，绑定指向新的字幕文件
            deps.subtitleBinding = initial.copy(storagePath = downloaded.absolutePath)
            session.reloadSubtitleAfterSearch()

            assertEquals(listOf(downloaded.absolutePath), engine.addedSubtitleFiles)
            // 先关闭回退的内嵌轨，再挂载外挂字幕，避免两层字幕叠加
            assertEquals(listOf(-1), engine.selectedSubtitleTracks)
            assertTrue(engine.isPlaying)
            val state = session.state.value
            assertTrue(state.subtitle?.enabled == true)
            assertEquals(downloaded.absolutePath, state.subtitle?.storagePath)
            assertEquals(250L, state.subtitleOffsetMs)
        } finally {
            downloaded.delete()
        }
    }

    @Test
    fun `手动关闭字幕后重新下载相同路径的字幕会重新挂载并启用`() {
        val url = "http://example.com/1.mp4"
        val file = java.io.File.createTempFile("tvplayer-sub", ".srt")
        try {
            val saved = binding(1L, url, file.absolutePath, offsetMs = 0L)
            deps.snapshots[1L] = snapshotWithBinding(1L, url, saved)
            session.openFullscreen(1L)
            val engine = deps.engines[0]
            engine.emitState(PlayerState.Playing)
            session.disableSubtitle()
            assertEquals(listOf(1L), deps.disabledSubtitles)
            engine.addedSubtitleFiles.clear()

            deps.subtitleBinding = saved.copy(updatedAt = 200L)
            session.reloadSubtitleAfterSearch()

            assertEquals(listOf(file.absolutePath), engine.addedSubtitleFiles)
            assertTrue(session.state.value.subtitle?.enabled == true)
            assertTrue(engine.isPlaying)
            // 用户明确关闭的那次保持持久化关闭
            assertEquals(listOf(1L), deps.disabledSubtitles)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `重新搜索失败时保留原有外挂字幕不丢失`() {
        val url = "http://example.com/1.mp4"
        val file = java.io.File.createTempFile("tvplayer-sub", ".srt")
        try {
            val saved = binding(1L, url, file.absolutePath, offsetMs = 600L)
            deps.snapshots[1L] = snapshotWithBinding(1L, url, saved).copy(subtitleOffsetMs = 600L)
            val messages = collectMessages()
            session.openFullscreen(1L)
            val engine = deps.engines[0]
            engine.emitState(PlayerState.Playing)
            engine.addedSubtitleFiles.clear()

            deps.subtitleBinding = null
            session.reloadSubtitleAfterSearch()

            assertEquals(listOf(file.absolutePath), engine.addedSubtitleFiles)
            assertEquals(600L, engine.subtitleDelays.last())
            assertTrue(messages.contains("字幕搜索失败：未保存字幕文件"))
        } finally {
            file.delete()
        }
    }

}
