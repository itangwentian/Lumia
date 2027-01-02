package com.dlna.tvplayer.playback

import com.dlna.tvplayer.data.SubtitleBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionTest {

    private val deps = FakePlaybackDependencies()
    private val scope = CoroutineScope(UnconfinedTestDispatcher())
    private val session = PlaybackSession(deps, scope)

    // ---------- 测试替身 ----------

    private data class SavedProgress(val mediaId: Long, val positionMs: Long, val durationMs: Long)

    private class FakeEngine : PlayerEngine {
        private var engineListener: PlayerEngine.Listener? = null
        val loadCalls = mutableListOf<Pair<String, Long>>()
        val delayCalls = mutableListOf<Long>()
        val selectedTracks = mutableListOf<Int>()
        var released = false
        var paused = false
        var detachedCount = 0
        override var positionMs: Long = 0L
        override var durationMs: Long = 0L
        override var isPlaying: Boolean = false
        override var isSeekable: Boolean = true

        override fun setListener(listener: PlayerEngine.Listener?) {
            engineListener = listener
        }

        val loadRequests = mutableListOf<PlaybackRequest>()

        override fun attachVideoOutput(host: VideoOutputHost) = Unit

        override fun detachVideoOutput() {
            detachedCount++
        }

        override fun load(request: PlaybackRequest) {
            loadRequests += request
            loadCalls += request.uri to request.startPositionMs
            positionMs = request.startPositionMs
        }

        override fun play() {
            isPlaying = true
        }

        override fun pause() {
            paused = true
            isPlaying = false
        }

        override fun stop() {
            isPlaying = false
        }

        override fun seekTo(positionMs: Long) {
            this.positionMs = positionMs
        }

        override fun setSpeed(speed: Float) = Unit

        override fun audioTracks(): List<TrackInfo> = emptyList()

        override fun subtitleTracks(): List<TrackInfo> = emptyList()

        override fun selectAudioTrack(trackId: Int) = Unit

        override fun selectSubtitleTrack(trackId: Int) {
            selectedTracks += trackId
        }

        override fun addSubtitleFile(path: String): Boolean = true

        override fun setSubtitleDelayMs(delayMs: Long) {
            delayCalls += delayMs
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
    }

    private class FakePlaybackDependencies : PlaybackSessionDependencies {
        val engines = mutableListOf<FakeEngine>()
        val loadMediaCalls = mutableListOf<Long>()
        val snapshots = mutableMapOf<Long, PlaybackMediaSnapshot>()
        val saved = mutableListOf<SavedProgress>()
        val offsets = mutableListOf<Pair<Long, Long>>()
        val disabled = mutableListOf<Long>()
        var refreshedUrl: String? = null
        var binding: SubtitleBinding? = null
        var miniPlayerEnabled: Boolean = true

        override fun isMiniPlayerEnabled(): Boolean = miniPlayerEnabled

        override fun createEngine(): PlayerEngine = FakeEngine().also { engines += it }

        override suspend fun loadMedia(mediaId: Long): PlaybackMediaSnapshot? {
            loadMediaCalls += mediaId
            return snapshots[mediaId]
        }

        override suspend fun refreshResourceUrl(snapshot: PlaybackMediaSnapshot): String? = refreshedUrl

        override suspend fun saveProgress(mediaId: Long, positionMs: Long, durationMs: Long) {
            saved += SavedProgress(mediaId, positionMs, durationMs)
        }

        override suspend fun updateSubtitleOffset(mediaId: Long, offsetMs: Long) {
            offsets += mediaId to offsetMs
        }

        override suspend fun disableSubtitle(mediaId: Long) {
            disabled += mediaId
        }

        override suspend fun findSubtitleBinding(mediaId: Long): SubtitleBinding? = binding
    }

    private fun snapshot(
        mediaId: Long,
        title: String,
        url: String? = "http://example.com/$mediaId.mp4",
        startPositionMs: Long = 0L,
        showResumeHint: Boolean = false,
        subtitle: SubtitleBinding? = null,
        hasSubtitleBinding: Boolean = subtitle != null,
    ) = PlaybackMediaSnapshot(
        mediaId = mediaId,
        title = title,
        resourceUrl = url,
        controlUrl = "http://example.com/control",
        objectId = "object-$mediaId",
        isContainer = false,
        startPositionMs = startPositionMs,
        showResumeHint = showResumeHint,
        subtitle = subtitle,
        hasSubtitleBinding = hasSubtitleBinding,
    )

    // ---------- 模式迁移与同 mediaId 复用 ----------

    @Test
    fun openFullscreenPreparesAndLoadsMedia() {
        deps.snapshots[1L] = snapshot(1, "影片 A")

        session.openFullscreen(1L)

        val state = session.state.value
        assertEquals(PlaybackMode.FULLSCREEN, state.mode)
        assertEquals(1L, state.mediaId)
        assertEquals("影片 A", state.title)
        assertTrue(state.ready)
        assertFalse(state.preparing)
        assertEquals(listOf(1L), deps.loadMediaCalls)
        assertEquals(1, deps.engines.size)
        assertEquals(listOf("http://example.com/1.mp4" to 0L), deps.engines[0].loadCalls)
    }

    @Test
    fun enterMiniSavesProgressAndKeepsEngineWithoutReload() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(60_000L, 100_000L)

        assertTrue(session.enterMini())

        val state = session.state.value
        assertEquals(PlaybackMode.MINI, state.mode)
        assertEquals(1L, state.mediaId)
        assertFalse(engine.released)
        assertEquals(1, engine.loadCalls.size)
        assertEquals(1, deps.engines.size)
        assertEquals(SavedProgress(1L, 60_000L, 100_000L), deps.saved.last())
    }

    @Test
    fun enterMiniDisabledFallsBackWithoutSwitchingMode() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(60_000L, 100_000L)
        deps.miniPlayerEnabled = false

        assertFalse(session.enterMini())
        assertEquals(PlaybackMode.FULLSCREEN, session.state.value.mode)
        assertFalse(engine.released)
    }

    @Test
    fun pausedEnterMiniKeepsPausedState() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(60_000L, 100_000L)
        engine.emitState(PlayerState.Paused)

        assertTrue(session.enterMini())
        assertEquals(PlayerState.Paused, session.state.value.playerState)
        assertFalse(engine.isPlaying)
        assertFalse(engine.released)
    }

    @Test
    fun selectingAnotherMediaInterruptsOldSessionAndLoadsNewMedia() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        deps.snapshots[2L] = snapshot(2, "影片 B", startPositionMs = 30_000L, showResumeHint = true)
        session.openFullscreen(1L)
        val engineA = deps.engines[0]
        engineA.emitProgress(60_000L, 100_000L)
        assertTrue(session.enterMini())

        session.openFullscreen(2L)

        assertTrue(engineA.released)
        assertEquals(2, deps.engines.size)
        val engineB = deps.engines[1]
        assertEquals(listOf("http://example.com/2.mp4" to 30_000L), engineB.loadCalls)
        assertEquals(SavedProgress(1L, 60_000L, 100_000L), deps.saved.last())
        val state = session.state.value
        assertEquals(PlaybackMode.FULLSCREEN, state.mode)
        assertEquals(2L, state.mediaId)
        assertEquals("影片 B", state.title)
        assertTrue(state.showResumeHint)
        assertEquals(listOf(1L, 2L), deps.loadMediaCalls)
    }

    @Test
    fun switchingFromFullscreenToAnotherMediaDoesNotEmitNone() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        deps.snapshots[2L] = snapshot(2, "影片 B")
        session.openFullscreen(1L)
        val engineA = deps.engines[0]
        engineA.emitProgress(60_000L, 100_000L)
        val states = mutableListOf<PlaybackUiState>()
        val collector = scope.launch { session.state.collect { states += it } }

        session.openFullscreen(2L)
        collector.cancel()

        assertTrue(states.none { it.mode == PlaybackMode.NONE })
        assertEquals(PlaybackMode.FULLSCREEN, session.state.value.mode)
        assertEquals(2L, session.state.value.mediaId)
        assertTrue(engineA.released)
        assertEquals(SavedProgress(1L, 60_000L, 100_000L), deps.saved.last())
        assertEquals(listOf(1L, 2L), deps.loadMediaCalls)
    }

    @Test
    fun reselectingCurrentMiniMediaResumesFullscreenWithoutPrepareReloadOrHint() {
        deps.snapshots[1L] = snapshot(1, "影片 A", startPositionMs = 50_000L, showResumeHint = true)
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(60_000L, 100_000L)
        session.adjustOffset(500L)
        assertTrue(session.enterMini())

        session.openFullscreen(1L)

        val state = session.state.value
        assertEquals(PlaybackMode.FULLSCREEN, state.mode)
        assertEquals(1L, state.mediaId)
        assertFalse(state.showResumeHint)
        assertEquals(500L, state.subtitleOffsetMs)
        assertEquals(60_000L, session.positionMs)
        assertEquals(listOf(1L), deps.loadMediaCalls)
        assertEquals(1, deps.engines.size)
        assertEquals(1, engine.loadCalls.size)
        assertEquals(listOf(50_000L), engine.loadCalls.map { it.second })
        assertFalse(engine.released)
        assertEquals(500L, engine.delayCalls.last())
    }

    @Test
    fun reselectingPausedCurrentMediaKeepsPausedState() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(40_000L, 100_000L)
        engine.emitState(PlayerState.Paused)
        assertTrue(session.enterMini())

        session.openFullscreen(1L)

        val state = session.state.value
        assertEquals(PlaybackMode.FULLSCREEN, state.mode)
        assertEquals(PlayerState.Paused, state.playerState)
        assertEquals(1, engine.loadCalls.size)
        assertFalse(engine.released)
    }

    // ---------- 退出、结束、失败与后台回收 ----------

    @Test
    fun exitAndReleaseSavesProgressAndReleasesEngine() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(60_000L, 100_000L)

        session.exitAndRelease()

        assertTrue(engine.released)
        assertEquals(SavedProgress(1L, 60_000L, 100_000L), deps.saved.last())
        assertEquals(PlaybackMode.NONE, session.state.value.mode)
        assertEquals(0L, session.state.value.mediaId)
    }

    @Test
    fun playingEndedInFullscreenSavesWatchedDurationAndEmitsCompletion() {
        val completed = mutableListOf<Long>()
        scope.launch { session.completedMedia.collect { completed += it } }
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(100_000L, 100_000L)

        engine.emitState(PlayerState.Ended)

        // 全屏播放完成时保留会话等待播放页判断是否自动续播下一集。
        assertFalse(engine.released)
        assertEquals(SavedProgress(1L, 100_000L, 100_000L), deps.saved.last())
        assertEquals(listOf(1L), completed)
        assertEquals(PlaybackMode.FULLSCREEN, session.state.value.mode)
        assertEquals(1L, session.state.value.mediaId)
    }

    @Test
    fun miniEndedSavesWatchedDurationAndReleases() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(40_000L, 100_000L)
        assertTrue(session.enterMini())

        engine.emitProgress(100_000L, 100_000L)
        engine.emitState(PlayerState.Ended)

        assertTrue(engine.released)
        assertEquals(SavedProgress(1L, 100_000L, 100_000L), deps.saved.last())
        assertEquals(PlaybackMode.NONE, session.state.value.mode)
        assertEquals(0L, session.state.value.mediaId)
    }

    @Test
    fun miniFailedSavesProgressReleasesEmitsMessageAndCloses() {
        val messages = mutableListOf<String>()
        scope.launch { session.messages.collect { messages += it } }
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(40_000L, 100_000L)
        assertTrue(session.enterMini())

        engine.emitState(PlayerState.Failed("解码失败"))

        assertTrue(engine.released)
        assertEquals(SavedProgress(1L, 40_000L, 100_000L), deps.saved.last())
        assertEquals(PlaybackMode.NONE, session.state.value.mode)
        assertTrue(messages.contains("播放失败：解码失败"))
    }

    @Test
    fun fullscreenFailedKeepsErrorDisplayAndCannotEnterMini() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]

        engine.emitState(PlayerState.Failed("解码失败"))

        val state = session.state.value
        assertEquals(PlaybackMode.FULLSCREEN, state.mode)
        assertEquals("解码失败", state.error)
        assertFalse(engine.released)
        assertFalse(session.enterMini())
    }

    @Test
    fun appBackgroundedPausesFullscreenAndReleasesMiniSession() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        engine.emitProgress(40_000L, 100_000L)

        session.onAppBackgrounded()

        assertTrue(engine.paused)
        assertFalse(engine.released)
        assertEquals(PlaybackMode.FULLSCREEN, session.state.value.mode)
        assertEquals(1L, session.state.value.mediaId)
        assertEquals(SavedProgress(1L, 40_000L, 100_000L), deps.saved.last())

        assertTrue(session.enterMini())
        session.onAppBackgrounded()

        assertTrue(engine.released)
        assertEquals(PlaybackMode.NONE, session.state.value.mode)
        assertEquals(SavedProgress(1L, 40_000L, 100_000L), deps.saved.last())
    }

    @Test
    fun progressPersistsAtConfiguredInterval() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]

        engine.emitProgress(10_000L, 100_000L)
        assertTrue(deps.saved.isEmpty())

        engine.emitProgress(20_000L, 100_000L)
        assertEquals(listOf(SavedProgress(1L, 20_000L, 100_000L)), deps.saved)

        engine.emitProgress(25_000L, 100_000L)
        assertEquals(1, deps.saved.size)

        engine.emitProgress(35_000L, 100_000L)
        assertEquals(2, deps.saved.size)
        assertEquals(SavedProgress(1L, 35_000L, 100_000L), deps.saved.last())
    }

    // ---------- 输出所有者互斥 ----------

    @Test
    fun outputOwnerIsExclusiveAndStaleDetachIsIgnored() {
        deps.snapshots[1L] = snapshot(1, "影片 A")
        session.openFullscreen(1L)
        val engine = deps.engines[0]
        val ownerA = Any()
        val ownerB = Any()
        var attachedOwner: Any? = null

        session.attachOutput(ownerA) { attachedOwner = ownerA }
        assertEquals(ownerA, attachedOwner)
        session.attachOutput(ownerB) { attachedOwner = ownerB }
        assertEquals(ownerB, attachedOwner)

        session.detachOutput(ownerA)
        assertEquals(0, engine.detachedCount)

        session.detachOutput(ownerB)
        assertEquals(1, engine.detachedCount)
    }
}
