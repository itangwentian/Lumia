package com.dlna.tvplayer.playback.color

import com.dlna.tvplayer.playback.format.ProbeStatus
import com.dlna.tvplayer.playback.format.VideoFormatInfo

/** 请求模式的来源：全局默认或本片覆盖。 */
enum class ColorModeSource { GLOBAL_DEFAULT, PER_MEDIA_OVERRIDE }

/** 影片当前生效的请求模式及来源（实际生效计划仍需重新计算）。 */
data class RequestedColorMode(
    val mode: ColorOutputMode = ColorOutputMode.AUTO,
    val source: ColorModeSource = ColorModeSource.GLOBAL_DEFAULT,
)

/** 探测 + 决策的结果组合，包含用于诊断的设备能力快照。 */
data class ColorResolution(
    val info: VideoFormatInfo,
    val plan: PlaybackPlan,
    val capabilities: DeviceColorCapabilities,
    val probeFailed: Boolean = false,
) {
    companion object {
        /** 探测/决策总超时上限（探测自身超时 2.5s + 余量），超时按安全未知处理，不阻塞起播。 */
        const val RESOLVE_TIMEOUT_MS = 3500L

        fun safeUnknown(
            requestedMode: ColorOutputMode = ColorOutputMode.AUTO,
            error: String? = null,
        ): ColorResolution {
            val info = VideoFormatInfo(status = ProbeStatus.FAILED, error = error)
            val caps = DeviceColorCapabilities()
            val engine = VerifiedEngineCapabilities()
            return ColorResolution(
                info = info,
                plan = ColorPathResolver.resolve(info, caps, engine, requestedMode),
                capabilities = caps,
                probeFailed = true,
            )
        }
    }
}
