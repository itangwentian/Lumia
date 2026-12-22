package com.dlna.tvplayer.playback

/**
 * LibVLC 加载策略纯函数：按单次请求决定硬解开关与是否允许一次软解回退。
 * 不保留跨影片的粘性解码状态，便于单测覆盖请求映射与回退边界。
 */
object LibVlcLoadPolicy {

    /** 本次加载是否启用硬件解码；仅 SOFTWARE_FORCED 关闭。 */
    fun hardwareDecoderEnabled(request: PlaybackRequest): Boolean =
        request.decodePolicy != DecodePolicy.SOFTWARE_FORCED

    /**
     * 硬解失败时是否回退软件解码：仅 HARDWARE_PREFERRED 且本次加载尚未回退时允许一次；
     * HARDWARE_ONLY 与 SOFTWARE_FORCED 不重试，避免无限循环。
     */
    fun shouldRetryWithSoftware(request: PlaybackRequest, fallbackUsed: Boolean): Boolean =
        !fallbackUsed && request.decodePolicy == DecodePolicy.HARDWARE_PREFERRED
}
