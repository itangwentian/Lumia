package com.dlna.tvplayer.playback

import com.dlna.tvplayer.playback.color.ColorCapabilityStatus
import com.dlna.tvplayer.playback.color.ColorModeSource
import com.dlna.tvplayer.playback.color.DecodeCapabilityStatus
import com.dlna.tvplayer.playback.color.TargetOutput
import com.dlna.tvplayer.playback.format.VideoFormatInfo

/** 「播放信息」页的一行展示数据。 */
data class DiagnosticRow(val label: String, val value: String)

/**
 * 「播放信息」纯函数格式化器：所有字段均来自会话状态；
 * 引擎/探测不可得的字段明确显示“未知”，不猜测。
 */
object PlaybackDiagnosticsFormatter {

    private const val UNKNOWN: String = "未知"

    fun rows(state: PlaybackUiState): List<DiagnosticRow> = buildList {
        add(DiagnosticRow("影片", "${state.title.ifBlank { UNKNOWN }}（ID ${state.mediaId}）"))
        val plan = state.colorPlan
        val info = state.formatInfo
        add(DiagnosticRow("输入格式", formatLines(info)))
        add(DiagnosticRow("文件名/标题线索", hintLine(info)))
        add(DiagnosticRow("探测状态", probeStatusLine(state)))
        add(DiagnosticRow("设备能力", deviceLines(state)))
        add(DiagnosticRow("请求模式", requestedModeLine(state)))
        add(DiagnosticRow("实际生效路径", plan?.actualPathLabel ?: UNKNOWN))
        add(DiagnosticRow("生效模式", plan?.effectiveMode?.label ?: UNKNOWN))
        add(DiagnosticRow("处理方式", processingLine(state)))
        add(DiagnosticRow("输出标记", outputMarkingLine(state)))
        add(DiagnosticRow("实际解码器", state.runtimeInfo?.decoderLabel ?: UNKNOWN))
        add(DiagnosticRow("渲染后端", state.runtimeInfo?.rendererLabel ?: UNKNOWN))
        add(DiagnosticRow("引擎", engineLine(state)))
        add(DiagnosticRow("方案原因码", plan?.let { "${it.reason.name}：${it.reasonText}" } ?: UNKNOWN))
        add(DiagnosticRow("回退/降级原因", fallbackLine(state)))
        add(DiagnosticRow("首帧耗时", state.metrics.firstFrameMs?.let { "$it ms" } ?: UNKNOWN))
        add(DiagnosticRow("掉帧数", droppedFramesLine(state.metrics)))
        add(DiagnosticRow("兼容版本", compatibleVariantsLine(state)))
    }

    fun formatLines(info: VideoFormatInfo?): String {
        if (info == null) return "尚未探测"
        return listOf(
            "容器 ${info.container.value()}",
            "编码 ${info.codec.value()}",
            "位深 ${info.bitDepth?.let { "${it} bit" } ?: UNKNOWN}",
            "像素格式 ${info.pixelFormat ?: UNKNOWN}",
            "原色 ${info.primaries.value()}",
            "矩阵 ${info.matrix.value()}",
            "传递函数 ${info.transfer.value()}",
            "范围 ${info.range.value()}",
            "杜比视界 Profile ${info.dvProfile.value()}",
            "DV 兼容基础层 ${info.dvCompatBase.value()}",
            "RPU ${info.rpu.value()}",
            "增强层 ${info.enhancementLayer.value()}",
            "HDR10+ ${info.hdr10Plus.value()}",
            "冲突 ${info.conflicts.takeIf { it.isNotEmpty() }?.joinToString("；") ?: "无"}",
        ).joinToString("\n")
    }

    private fun hintLine(info: VideoFormatInfo?): String {
        val hints = info?.probeHints.orEmpty()
        return if (hints.isEmpty()) "无（仅线索，不参与格式判定）"
        else "${hints.joinToString(" / ")}（仅线索，不参与格式判定）"
    }

    private fun probeStatusLine(state: PlaybackUiState): String {
        val info = state.formatInfo
        return when {
            info == null -> UNKNOWN
            state.probeFailed || info.status.name == "FAILED" ->
                "失败/超时，按未知安全直通（${info.error?.let { PlaybackLogSanitizer.sanitizeMessage(it) } ?: UNKNOWN}）"
            else -> "成功（${info.status.name}）"
        }
    }

    private fun deviceLines(state: PlaybackUiState): String {
        val caps = state.deviceCapabilities ?: return UNKNOWN
        return listOf(
            "Android API ${caps.apiLevel}",
            "HDR10 ${caps.hdr10.text()}",
            "HDR10+ ${caps.hdr10Plus.text()}",
            "HLG ${caps.hlg.text()}",
            "杜比视界 ${caps.dolbyVision.text()}",
            "已验证原生 DV Profile ${caps.verifiedDolbyVisionProfiles.takeIf { it.isNotEmpty() }?.joinToString(",") { it.name } ?: "无"}",
            "HEVC Main10 硬解 ${caps.hevcMain10Decode.value()}",
            "AV1 硬解 ${caps.av1Decode.value()}",
            "显示 ${caps.displaySummary ?: UNKNOWN}",
        ).joinToString("；")
    }

    private fun requestedModeLine(state: PlaybackUiState): String {
        val source = when (state.colorModeSource) {
            ColorModeSource.PER_MEDIA_OVERRIDE -> "本片覆盖"
            ColorModeSource.GLOBAL_DEFAULT -> "全局默认"
        }
        return "${state.colorRequestedMode.label}（来源：$source）"
    }

    private fun processingLine(state: PlaybackUiState): String {
        val plan = state.colorPlan ?: return UNKNOWN
        val target = when (plan.targetOutput) {
            TargetOutput.MATCH_SOURCE -> "保持源标记"
            TargetOutput.SDR_BT709 -> "SDR/BT.709"
            TargetOutput.NATIVE_PASSTHROUGH -> "原生直通"
            TargetOutput.HDR10_BASE -> "HDR10 基础层"
            TargetOutput.HLG_BASE -> "HLG 基础层"
        }
        return "${plan.processingMethod.name} → $target"
    }

    private fun outputMarkingLine(state: PlaybackUiState): String {
        val marking = state.runtimeInfo?.outputMarking
            ?: state.colorPlan?.let { plan ->
                if (plan.targetOutput == TargetOutput.SDR_BT709) OutputMarking.SDR_BT709 else OutputMarking.SOURCE
            }
            ?: return UNKNOWN
        return when (marking) {
            OutputMarking.SDR_BT709 -> "SDR/BT.709"
            OutputMarking.SOURCE -> "保持源标记"
        }
    }

    private fun engineLine(state: PlaybackUiState): String {
        val planEngine = state.colorPlan?.candidateEngine?.name ?: UNKNOWN
        val runtimeEngine = state.runtimeInfo?.engineId?.name
        return if (runtimeEngine != null && runtimeEngine != planEngine) "$planEngine / 运行时 $runtimeEngine" else planEngine
    }

    private fun fallbackLine(state: PlaybackUiState): String {
        val items = buildList {
            state.colorPlan?.takeIf { it.requestedMode != it.effectiveMode }?.let {
                add("${it.requestedMode.label} 不可用，${it.reasonText}")
            }
            state.colorPlan?.takeIf { it.blocked || it.userMessage != null }?.let {
                add("${it.reason.name}：${it.reasonText}")
                it.userMessage?.takeIf { msg -> msg.isNotBlank() }?.let { msg -> add(msg) }
            }
            state.decoderFallbackReason?.let { add(it) }
            state.colorPlan?.notes?.filter { it.isNotBlank() }?.forEach { add(it) }
        }.distinct()
        return if (items.isEmpty()) "无" else items.joinToString("\n")
    }

    fun droppedFramesLine(metrics: PlaybackMetrics): String {
        val dropped = metrics.droppedFrames ?: return UNKNOWN
        val total = metrics.totalFrames
        val ratio = metrics.droppedRatio
        return buildString {
            append(dropped)
            if (total != null) append(" / ").append(total)
            if (ratio != null) append("（").append("%.2f".format(ratio * 100)).append("%）")
        }
    }

    private fun compatibleVariantsLine(state: PlaybackUiState): String {
        if (state.compatibleVariants.isEmpty()) return "未发现"
        return state.compatibleVariants.joinToString("\n") { it.label }
    }
}

private const val UNKNOWN_TEXT = "未知"

private fun Enum<*>.value(): String = if (name == "UNKNOWN" || name == "UNKNOWN_FORMAT") UNKNOWN_TEXT else name

private fun ColorCapabilityStatus.text(): String = when (this) {
    ColorCapabilityStatus.NATIVE -> "原生支持"
    ColorCapabilityStatus.UNSUPPORTED -> "不支持"
    ColorCapabilityStatus.UNKNOWN -> UNKNOWN_TEXT
}

private fun DecodeCapabilityStatus.value(): String = when (this) {
    DecodeCapabilityStatus.SUPPORTED -> "支持"
    DecodeCapabilityStatus.UNSUPPORTED -> "不支持"
    DecodeCapabilityStatus.UNKNOWN -> UNKNOWN_TEXT
}
