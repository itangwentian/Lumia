package com.dlna.tvplayer.playback

/** 播放器对外暴露的轨道信息（音轨/字幕轨）。 */
data class TrackInfo(
    val id: Int,
    val name: String,
    val language: String? = null,
)

sealed class PlayerState {
    data object Idle : PlayerState()
    data object Opening : PlayerState()
    data object Playing : PlayerState()
    data object Paused : PlayerState()
    data object Ended : PlayerState()
    data class Failed(val message: String) : PlayerState()
}

/**
 * 播放引擎抽象：所有时间单位为毫秒，负值表示未知。
 * 界面层只依赖该接口，LibVLC 特有的 API 差异由适配层吸收（任务 5.1）。
 */
interface PlayerEngine {

    interface Listener {
        fun onState(state: PlayerState)
        fun onProgress(positionMs: Long, durationMs: Long)
        fun onSeekableChanged(seekable: Boolean)
        fun onTracksChanged()

        /** 硬件解码失败并按当前方案回退软件解码时回调一次。 */
        fun onDecoderFallback(reason: String) {}

        /** 引擎运行时诊断信息（解码器/渲染后端/掉帧统计），不可得字段为 null。 */
        fun onRuntimeInfo(info: EngineRuntimeInfo) {}
    }

    fun setListener(listener: Listener?)

    /** 挂载或切换视频输出宿主；不停止播放，不释放当前媒体。 */
    fun attachVideoOutput(host: VideoOutputHost)

    /** 解除当前视频输出宿主；不停止播放，不释放当前媒体。 */
    fun detachVideoOutput()

    /** 按加载规格加载媒体：解码策略与色彩方案每次加载生效。 */
    fun load(request: PlaybackRequest)
    fun play()
    fun pause()
    fun stop()
    fun previewSeekTo(positionMs: Long) = seekTo(positionMs)

    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)

    val positionMs: Long
    val durationMs: Long
    val isPlaying: Boolean
    val isSeekable: Boolean

    fun audioTracks(): List<TrackInfo>
    fun subtitleTracks(): List<TrackInfo>
    fun selectAudioTrack(trackId: Int)
    /** [trackId] 为 -1 表示关闭字幕。 */
    fun selectSubtitleTrack(trackId: Int)
    fun addSubtitleFile(path: String): Boolean
    /** 正值为字幕更晚出现，负值为更早。 */
    fun setSubtitleDelayMs(delayMs: Long)

    fun release()
}
