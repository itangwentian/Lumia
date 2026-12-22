package com.dlna.tvplayer.playback

/** 播放性能指标；引擎无法提供的字段保持 null，界面与报告显示“未知”。 */
data class PlaybackMetrics(
    val firstFrameMs: Long? = null,
    val droppedFrames: Long? = null,
    val totalFrames: Long? = null,
) {
    val droppedRatio: Double?
        get() {
            val dropped = droppedFrames ?: return null
            val total = totalFrames ?: return null
            if (total <= 0) return null
            return dropped.toDouble() / total.toDouble()
        }
}
