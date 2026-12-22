package com.dlna.tvplayer.playback

import com.dlna.tvplayer.playback.color.EngineId
import com.dlna.tvplayer.playback.color.PlaybackPlan

/** 本次加载的解码策略；每次加载独立决定，不形成跨影片的粘性状态。 */
enum class DecodePolicy {
    /** 优先硬件解码，失败时按当前方案以软件解码重载一次。 */
    HARDWARE_PREFERRED,

    /** 强制软件解码。 */
    SOFTWARE_FORCED,

    /** 仅允许硬件解码，失败不自动回退。 */
    HARDWARE_ONLY,
}

/** 应用/引擎输出给显示链路的色彩标记，用于避免系统二次映射。 */
enum class OutputMarking {
    /** 保持源标记（原生输出）。 */
    SOURCE,

    /** 输出为 SDR/BT.709（与实际像素一致）。 */
    SDR_BT709,
}

/** 引擎单次加载的完整规格。 */
data class PlaybackRequest(
    val uri: String,
    val startPositionMs: Long = 0L,
    val plan: PlaybackPlan? = null,
    val decodePolicy: DecodePolicy = DecodePolicy.HARDWARE_PREFERRED,
    val outputMarking: OutputMarking = OutputMarking.SOURCE,
    val mediaId: Long = 0L,
)

/** 引擎运行时诊断信息；不可得的字段保持 null，由界面显示“未知”。 */
data class EngineRuntimeInfo(
    val engineId: EngineId = EngineId.LIBVLC,
    val decoderLabel: String? = null,
    val rendererLabel: String? = null,
    val droppedFrames: Long? = null,
    val totalFrames: Long? = null,
    val outputMarking: OutputMarking = OutputMarking.SOURCE,
)

/** 依据色彩方案推导本次加载的输出标记。 */
fun PlaybackPlan.toOutputMarking(): OutputMarking =
    if (targetOutput == com.dlna.tvplayer.playback.color.TargetOutput.SDR_BT709) {
        OutputMarking.SDR_BT709
    } else {
        OutputMarking.SOURCE
    }
