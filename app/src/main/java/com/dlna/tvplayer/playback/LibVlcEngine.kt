package com.dlna.tvplayer.playback

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import com.dlna.tvplayer.playback.color.EngineId

/**
 * LibVLC 适配层（libvlc-all 3.7.8）。
 *
 * 已核对的 API 与单位（任务 1.6 风险记录）：
 * - `MediaPlayer.time` / `length` 单位为毫秒，与 [PlayerEngine] 一致，不需要换算；
 * - `MediaPlayer.setTime(long)` 入参毫秒，返回实际跳转到的毫秒值；
 * - `MediaPlayer.setSpuDelay(long)` 入参微秒，正值为字幕更晚出现，适配层由毫秒换算；
 * - `MediaPlayer.addSlave(int type, Uri uri, boolean select)` 的 type 取
 *   [IMedia.Slave.Type.Subtitle]，动态挂载字幕并在当前播放会话内立即生效；
 * - 字幕轨枚举 `getSpuTracks()` 返回 [MediaPlayer.TrackDescription]（id + name），
 *   id 为 -1 的条目表示“关闭字幕”；
 * - 硬解通过 `Media.setHWDecoderEnabled(true, false)` 打开，失败后以软解重建一次
 *   （调用方需保证时间单位一致，软解重建从记录的毫秒位置恢复）。
 *
 * 线程模型：LibVLC 的事件（TimeChanged/ESAdded/EncounteredError 等）由内部 Handler 投递到主线程；
 * 而 stop / release / 媒体释放 / seek 都是同步的 native 调用，会等待解码与
 * 输出线程退出（网络源上可达数百毫秒到数秒）。这些调用统一投递到 [engineThread] 串行执行，
 * 否则会在主线程上造成 UI 卡死，甚至 ANR。
 */
class LibVlcEngine(
    context: Context,
) : PlayerEngine {

    private companion object {
        /**
         * 多声道下混方案：使用默认的 "stereo" 输出设备，并通过 `--stereo-mode=6`（Headphones）让
         * VLC core 在滤镜链中自动插入 spatialaudio 的 binauralizer，把 5.1/7.1 按 HRTF 渲染为 2ch。
         *
         * 不能依赖另外两条路径：
         * - 默认 stereo 设备的内置 simple 混音器在 3.7.8 armeabi-v7a 上 NEON 系数异常（中心声道 1.0、
         *   前置仅 0.5），下混声场塌缩、人声过重发糊；
         * - 强制 "pcm" 设备把 7.1 PCM 交给 Android 后，系统的固定系数下混（环绕与前置同增益相加、
         *   LFE 以 0.707 混入）会让环绕/混响过强，声音混浊。
         *
         * 2ch 立体声内容不会触发 binauralizer，保持原样输出。
         */
        const val STEREO_MODE_HEADPHONES = 6
        const val MICROS_PER_MS = 1000L

        /** 输出视图重建后等待 Surface 完成切换，再触发暂停帧刷新。 */
        const val PAUSED_FRAME_REFRESH_DELAY_MS = 120L

        /** libvlc-all AAR 自带的 HRTF 文件；应用默认数据目录无法定位到它，需要复制到私有目录后显式指定。 */
        const val HRTF_ASSET_PATH = "hrtfs/dodeca_and_7channel_3DSL_HRTF.sofa"
        const val HRTF_FILE_NAME = "dodeca_and_7channel_3DSL_HRTF.sofa"

        fun createLibVlc(context: Context): LibVLC {
            val options = mutableListOf(
                "--stereo-mode=$STEREO_MODE_HEADPHONES",
                "--verbose=2",
            )
            prepareHrtfFile(context)?.let { options += "--hrtf-file=$it" }
            return LibVLC(context, options)
        }

        private fun prepareHrtfFile(context: Context): String? = runCatching {
            val target = File(context.filesDir, HRTF_FILE_NAME)
            if (!target.exists() || target.length() == 0L) {
                context.assets.open(HRTF_ASSET_PATH).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
            target.absolutePath
        }.getOrNull()
    }

    private val appContext = context.applicationContext
    private val libVlc = createLibVlc(appContext)
    private val player = MediaPlayer(libVlc)

    /** 所有阻塞 native 调用的串行执行线程。 */
    private val engineThread = HandlerThread("vlc-engine").apply { start() }
    private val engineHandler = Handler(engineThread.looper)

    @Volatile
    private var released = false

    /** 本次加载的请求；不再保留跨影片的粘性解码开关。 */
    @Volatile
    private var currentRequest: PlaybackRequest? = null

    /** 仅对本次加载生效的软解回退标记。 */
    @Volatile
    private var softwareFallbackUsed = false

    @Volatile
    private var pendingStartMs = 0L

    /** 待执行的跳转目标，由 [seekLock] 保护；同一时间只保留最新目标。 */
    private val seekLock = Any()
    private var pendingSeekMs: Long? = null
    private var pendingSeekFast = false

    /** 最近一次由 LibVLC 事件上报的位置/时长，避免主线程同步 JNI 读取时被 seek 阻塞。 */
    @Volatile
    private var lastReportedPositionMs = 0L

    @Volatile
    private var lastKnownDurationMs = 0L

    private val seekRunnable = Runnable {
        if (released) return@Runnable
        val pending = synchronized(seekLock) {
            val target = pendingSeekMs
            val fast = pendingSeekFast
            pendingSeekMs = null
            target?.let { it to fast }
        } ?: return@Runnable
        val (target, fast) = pending
        runCatching { player.setTime(target, fast) }
    }

    private var listener: PlayerEngine.Listener? = null
    private var attachedHost: VideoOutputHost? = null
    private var attachedLayout: VLCVideoLayout? = null

    /** 新挂载输出后，若播放器处于暂停状态需在 Surface 就绪时补渲染一帧当前画面。 */
    private var pausedFrameRefreshPending = false
    @Volatile
    private var preferredVideoTrackId = -1
    private val observedSurfaceHolders = mutableListOf<SurfaceHolder>()
    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            ensureVideoTrackEnabled()
            refreshPausedFrameIfNeeded()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            ensureVideoTrackEnabled()
            refreshPausedFrameIfNeeded()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
    }
    private var currentMedia: Media? = null

    @Volatile
    private var mediaUri: String? = null
    private val seekTracker = SeekTracker()

    private val eventListener = MediaPlayer.EventListener { event ->
        when (event.type) {
            MediaPlayer.Event.Opening -> dispatchState(PlayerState.Opening)
            MediaPlayer.Event.Playing -> {
                // 先恢复续播/软解回退位置，再通知推流状态，保证后续进度读取拿到目标位置。
                if (pendingStartMs > 0) {
                    val target = pendingStartMs
                    pendingStartMs = 0L
                    applySeek(target)
                }
                dispatchState(PlayerState.Playing)
            }
            MediaPlayer.Event.Paused -> dispatchState(PlayerState.Paused)
            MediaPlayer.Event.Stopped -> dispatchState(PlayerState.Idle)
            MediaPlayer.Event.EndReached -> {
                seekTracker.reset()
                clearPendingSeek()
                dispatchState(PlayerState.Ended)
            }
            MediaPlayer.Event.EncounteredError -> onPlaybackError()
            MediaPlayer.Event.TimeChanged -> {
                // LibVLC 的 seek 是异步的，生效前会继续上报跳转前的位置，交由 seekTracker 屏蔽。
                // 直接使用事件携带的位置/时长，避免主线程在 seek 期间同步调用 JNI 造成卡顿。
                val reported = event.timeChanged.coerceAtLeast(0L)
                lastReportedPositionMs = reported
                listener?.onProgress(seekTracker.acceptReported(reported), lastKnownDurationMs)
            }
            MediaPlayer.Event.LengthChanged -> {
                val length = event.lengthChanged.coerceAtLeast(0L)
                lastKnownDurationMs = length
                listener?.onProgress(seekTracker.acceptReported(lastReportedPositionMs), length)
            }
            MediaPlayer.Event.SeekableChanged ->
                listener?.onSeekableChanged(event.seekable)
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted ->
                listener?.onTracksChanged()
        }
    }

    init {
        player.setEventListener(eventListener)
        postEngine { player.volume = 100 }
    }

    private fun postEngine(block: () -> Unit) {
        engineHandler.post {
            if (released) return@post
            runCatching(block)
        }
    }

    override fun setListener(listener: PlayerEngine.Listener?) {
        this.listener = listener
    }

    override fun attachVideoOutput(host: VideoOutputHost) {
        if (released || attachedHost === host) return
        if (attachedHost != null) {
            detachCurrentViews()
        }
        // 必须使用宿主（Activity）上下文创建输出视图：LibVLC 的 VideoHelper 依赖
        // AndroidUtil.resolveActivity 获取窗口尺寸并计算画面布局，传入 Application Context
        // 会导致其提前返回、不设置窗口尺寸，画面按原始分辨率贴在 Surface 左下角。
        val layout = VLCVideoLayout(host.context)
        host.setOutputView(layout)
        runCatching { player.attachViews(layout, null, true, false) }
            .onSuccess {
                attachedHost = host
                attachedLayout = layout
                pausedFrameRefreshPending = true
                observeSurfaceHolders(layout)
                ensureVideoTrackEnabled()
            }
            .onFailure { host.setOutputView(null) }
    }

    override fun detachVideoOutput() {
        if (attachedHost == null && attachedLayout == null) return
        detachCurrentViews()
    }

    private fun detachCurrentViews() {
        // detachViews 内部会禁用视频轨（setVideoTrack(-1)），记录当前轨道便于重新挂载后恢复。
        val currentTrack = runCatching { player.videoTrack }.getOrDefault(-1)
        if (currentTrack >= 0) preferredVideoTrackId = currentTrack
        engineHandler.removeCallbacks(pausedFrameRefreshRunnable)
        unregisterSurfaceCallbacks()
        runCatching { player.detachViews() }
        attachedHost?.setOutputView(null)
        attachedHost = null
        attachedLayout = null
        pausedFrameRefreshPending = false
    }

    /**
     * LibVLC 的 attachViews 会在 Surface 尚未就绪时调用 setVideoTrackEnabled(true)，
     * 此时底层会跳过视频轨恢复，导致热切换输出后无画面。这里在 Surface 就绪后补一次恢复。
     */
    private fun ensureVideoTrackEnabled() {
        if (released || attachedLayout == null) return
        if (runCatching { player.videoTrack }.getOrDefault(-1) >= 0) return
        runCatching { player.setVideoTrackEnabled(true) }
        if (runCatching { player.videoTrack }.getOrDefault(-1) < 0 && preferredVideoTrackId >= 0) {
            runCatching { player.setVideoTrack(preferredVideoTrackId) }
        }
    }

    private val pausedFrameRefreshRunnable = Runnable {
        if (released || attachedLayout == null) return@Runnable
        if (player.playerState != IMedia.State.Paused) return@Runnable
        val current = player.time.takeIf { it > 0 } ?: lastReportedPositionMs
        if (current <= 0) return@Runnable
        player.setTime(current, false)
    }

    /**
     * LibVLC 在暂停状态下重建输出视图后不会主动推出新帧，新 Surface 会停在空白画面。
     * 这里在 Surface 就绪后稍作等待，再精确跳转到当前位置，促使解码输出重新渲染当前帧，同时保持暂停状态不变。
     */
    private fun refreshPausedFrameIfNeeded() {
        if (!pausedFrameRefreshPending || attachedLayout == null) return
        pausedFrameRefreshPending = false
        engineHandler.removeCallbacks(pausedFrameRefreshRunnable)
        engineHandler.postDelayed(pausedFrameRefreshRunnable, PAUSED_FRAME_REFRESH_DELAY_MS)
    }

    private fun observeSurfaceHolders(layout: VLCVideoLayout) {
        val holders = mutableListOf<SurfaceHolder>()
        collectSurfaceHolders(layout, holders)
        for (holder in holders) {
            holder.addCallback(surfaceCallback)
            observedSurfaceHolders += holder
            if (holder.surface?.isValid == true) {
                ensureVideoTrackEnabled()
                refreshPausedFrameIfNeeded()
            }
        }
    }

    private fun collectSurfaceHolders(view: View, out: MutableList<SurfaceHolder>) {
        if (view is SurfaceView) {
            out += view.holder
            return
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                collectSurfaceHolders(view.getChildAt(index), out)
            }
        }
    }

    private fun unregisterSurfaceCallbacks() {
        for (holder in observedSurfaceHolders) {
            runCatching { holder.removeCallback(surfaceCallback) }
        }
        observedSurfaceHolders.clear()
    }

    override fun load(request: PlaybackRequest) {
        if (released) return
        currentRequest = request
        softwareFallbackUsed = false
        mediaUri = request.uri
        clearPendingSeek()
        lastReportedPositionMs = 0L
        lastKnownDurationMs = 0L
        val start = request.startPositionMs.coerceAtLeast(0L)
        if (start > 0) seekTracker.start(start)
        postEngine { loadOnEngineThread(request, start) }
    }

    private fun loadOnEngineThread(request: PlaybackRequest, startMs: Long) {
        releaseCurrentMedia()
        pendingStartMs = startMs
        if (startMs > 0) seekTracker.start(startMs)
        val useHardware = LibVlcLoadPolicy.hardwareDecoderEnabled(request)
        val media = Media(libVlc, Uri.parse(request.uri)).apply {
            setHWDecoderEnabled(useHardware, false)
            applyPlanMapping(this, request)
        }
        currentMedia = media
        player.media = media
        player.play()
        reportRuntimeInfo(request, useHardware)
    }

    /**
     * 仅映射已验证的 LibVLC 选项。G0 未通过前不拼接任何未经验证的滤镜/色调映射参数：
     * LibVLC 3.x 在 Android 上输出 SDR Surface，应用层不再声明 HDR 元数据，避免系统二次映射；
     * 输出标记记录在请求与运行时诊断中用于核对。杜比视界重建方案在决策层为 BLOCKED 或指向第二内核。
     */
    private fun applyPlanMapping(@Suppress("UNUSED_PARAMETER") media: Media, @Suppress("UNUSED_PARAMETER") request: PlaybackRequest) = Unit

    private fun reportRuntimeInfo(request: PlaybackRequest, hardware: Boolean) {
        listener?.onRuntimeInfo(
            EngineRuntimeInfo(
                engineId = EngineId.LIBVLC,
                decoderLabel = if (hardware) {
                    "硬件解码（MediaCodec，具体解码器未知）"
                } else {
                    "软件解码（LibVLC avcodec）"
                },
                rendererLabel = "LibVLC 3.7.8 · Android SurfaceView（SDR 输出）",
                droppedFrames = null,
                totalFrames = null,
                outputMarking = request.outputMarking,
            ),
        )
    }

    override fun play() {
        if (released) return
        postEngine {
            if (player.isPlaying) return@postEngine
            player.play()
        }
    }

    override fun pause() {
        if (released) return
        postEngine { player.pause() }
    }

    override fun stop() {
        if (released) return
        clearPendingSeek()
        postEngine {
            seekTracker.reset()
            pendingStartMs = 0L
            player.stop()
        }
    }

    override fun seekTo(positionMs: Long) {
        if (released) return
        val duration = durationMs
        val target = if (duration > 0) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        // 用户快进/快退使用快速跳转（keyframe 定位），避免每次精确 seek 重启解码器造成长时间卡顿。
        applySeek(target, fast = true)
    }

    /**
     * 记录待生效跳转目标并交给 LibVLC；跳转生效前由 [seekTracker] 对外提供目标位置。
     * 新目标会覆盖并移除排队中的旧跳转；正在执行的 native seek 无法中断，结束后只会再执行最新目标，
     * 避免连按/长按产生的 seek 在引擎线程堆积。
     */
    private fun applySeek(targetMs: Long, fast: Boolean = false) {
        val target = seekTracker.start(targetMs)
        synchronized(seekLock) {
            pendingSeekMs = target
            pendingSeekFast = fast
            engineHandler.removeCallbacks(seekRunnable)
            engineHandler.post(seekRunnable)
        }
    }

    /** 取消尚未执行的跳转（换片、停止、结束、释放时）。 */
    private fun clearPendingSeek() {
        synchronized(seekLock) {
            pendingSeekMs = null
            engineHandler.removeCallbacks(seekRunnable)
        }
    }

    override fun setSpeed(speed: Float) {
        if (released) return
        postEngine { player.rate = speed }
    }

    override val positionMs: Long
        get() {
            if (released) return 0L
            return seekTracker.currentPosition(lastReportedPositionMs.coerceAtLeast(0L))
        }

    override val durationMs: Long
        get() = if (released) 0L else lastKnownDurationMs.coerceAtLeast(0L)

    override val isPlaying: Boolean
        get() = !released && player.isPlaying

    override val isSeekable: Boolean
        get() = !released && player.isSeekable

    override fun audioTracks(): List<TrackInfo> {
        if (released) return emptyList()
        return player.audioTracks.orEmpty()
            .filter { it.id >= 0 }
            .map { TrackInfo(it.id, it.name) }
    }

    override fun subtitleTracks(): List<TrackInfo> {
        if (released) return emptyList()
        return player.spuTracks.orEmpty()
            .filter { it.id >= 0 }
            .map { TrackInfo(it.id, it.name) }
    }

    override fun selectAudioTrack(trackId: Int) {
        if (released) return
        postEngine { player.setAudioTrack(trackId) }
    }

    override fun selectSubtitleTrack(trackId: Int) {
        if (released) return
        postEngine { player.setSpuTrack(trackId) }
    }

    override fun addSubtitleFile(path: String): Boolean {
        if (released) return false
        val uri = Uri.fromFile(java.io.File(path))
        return runCatching {
            player.addSlave(IMedia.Slave.Type.Subtitle, uri, true)
        }.getOrDefault(false).also { ok ->
            if (ok) listener?.onTracksChanged()
        }
    }

    override fun setSubtitleDelayMs(delayMs: Long) {
        if (released) return
        // LibVLC 字幕延迟单位为微秒，直接传毫秒会缩小 1000 倍导致调节几乎不可见。
        val delayUs = delayMs * MICROS_PER_MS
        postEngine { player.setSpuDelay(delayUs) }
    }

    /**
     * 硬解失败时仅对本次加载以软解重建一次，沿用同一色彩方案；
     * 不形成跨影片的粘性状态，仍失败则进入现有错误流程。
     */
    private fun onPlaybackError() {
        val request = currentRequest
        val uri = mediaUri
        if (request != null && uri != null &&
            LibVlcLoadPolicy.shouldRetryWithSoftware(request, softwareFallbackUsed)
        ) {
            softwareFallbackUsed = true
            val resume = positionMs
            listener?.onDecoderFallback("硬件解码失败，已对本片源回退一次软件解码")
            postEngine { restartWithSoftwareDecoder(request, uri, resume) }
        } else {
            val message = if (request?.decodePolicy == DecodePolicy.HARDWARE_ONLY) {
                "当前方案仅允许硬件解码，硬件解码失败，请尝试其他资源"
            } else {
                "视频无法解码，请尝试其他资源"
            }
            dispatchState(PlayerState.Failed(message))
        }
    }

    private fun restartWithSoftwareDecoder(request: PlaybackRequest, uri: String, resumeMs: Long) {
        releaseCurrentMedia()
        pendingStartMs = resumeMs
        seekTracker.start(resumeMs)
        val media = Media(libVlc, Uri.parse(uri)).apply {
            setHWDecoderEnabled(false, false)
            applyPlanMapping(this, request)
        }
        currentMedia = media
        player.media = media
        player.play()
        reportRuntimeInfo(request, hardware = false)
    }

    private fun releaseCurrentMedia() {
        clearPendingSeek()
        seekTracker.reset()
        lastReportedPositionMs = 0L
        lastKnownDurationMs = 0L
        pendingStartMs = 0L
        preferredVideoTrackId = -1
        runCatching { player.stop() }
        player.media = null
        currentMedia?.release()
        currentMedia = null
    }

    private fun dispatchState(state: PlayerState) {
        listener?.onState(state)
    }

    override fun release() {
        if (released) return
        detachVideoOutput()
        released = true
        clearPendingSeek()
        engineHandler.post {
            runCatching { player.stop() }
            runCatching { player.setEventListener(null) }
            seekTracker.reset()
            pendingStartMs = 0L
            runCatching {
                player.media = null
                currentMedia?.release()
                currentMedia = null
            }
            runCatching { player.release() }
            runCatching { libVlc.release() }
            engineThread.quitSafely()
        }
    }
}
