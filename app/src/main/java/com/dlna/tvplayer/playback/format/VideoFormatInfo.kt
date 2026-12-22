package com.dlna.tvplayer.playback.format

/** 视频编码（未知保持 UNKNOWN，不根据文件名推断）。 */
enum class VideoCodec { H264, HEVC, AV1, VP9, MPEG2, OTHER, UNKNOWN }

enum class ColorPrimaries { BT709, BT2020, DCI_P3, UNKNOWN }

enum class TransferCharacteristics { BT709, PQ, HLG, UNKNOWN }

enum class MatrixCoefficients { BT709, BT2020_NCL, BT2020_CL, UNKNOWN }

enum class ColorRange { LIMITED, FULL, UNKNOWN }

enum class DolbyVisionProfile { P5, P7, P8_1, P8_4, P8_OTHER, OTHER, UNKNOWN }

/** DV 兼容基础层标记（来自 dvcC/dvvC 的 bl_signal_compatibility_id）。 */
enum class DolbyVisionCompatBase { NONE, HDR10, HLG, SDR, UNKNOWN }

enum class Presence { PRESENT, ABSENT, UNKNOWN }

enum class ContainerFormat { MP4, MKV, UNKNOWN }

enum class ProbeStatus { OK, UNKNOWN_FORMAT, FAILED }

/** 探测来源，便于诊断；不参与格式判定。 */
enum class ProbeSource { MP4_BOXES, MKV_EBML, RANGE_SCAN, NONE }

/**
 * 基于容器/码流元数据得到的视频格式信息。
 *
 * 所有无法从元数据确认的字段保持 UNKNOWN / null；[conflicts] 保存互相矛盾的原始声明，
 * [probeHints] 只保存文件名/标题线索，绝不写入格式字段或参与分类。
 */
data class VideoFormatInfo(
    val container: ContainerFormat = ContainerFormat.UNKNOWN,
    val codec: VideoCodec = VideoCodec.UNKNOWN,
    /** 位深；null 表示未知。 */
    val bitDepth: Int? = null,
    val pixelFormat: String? = null,
    val primaries: ColorPrimaries = ColorPrimaries.UNKNOWN,
    val matrix: MatrixCoefficients = MatrixCoefficients.UNKNOWN,
    val transfer: TransferCharacteristics = TransferCharacteristics.UNKNOWN,
    val range: ColorRange = ColorRange.UNKNOWN,
    val dvProfile: DolbyVisionProfile = DolbyVisionProfile.UNKNOWN,
    val dvCompatBase: DolbyVisionCompatBase = DolbyVisionCompatBase.UNKNOWN,
    val rpu: Presence = Presence.UNKNOWN,
    val enhancementLayer: Presence = Presence.UNKNOWN,
    val hdr10Plus: Presence = Presence.UNKNOWN,
    /** 来自 DV 配置的基础层兼容标记（兼容保留字段，值等同于基于 dvCompatBase 的确认结果）。 */
    val hdr10CompatibleBase: Boolean? = null,
    val conflicts: List<String> = emptyList(),
    val probeHints: List<String> = emptyList(),
    val sources: Set<ProbeSource> = emptySet(),
    val status: ProbeStatus = ProbeStatus.OK,
    val error: String? = null,
) {
    val isDolbyVision: Boolean
        get() = dvProfile != DolbyVisionProfile.UNKNOWN
}

/** 文件名/标题线索只用于触发更积极探测与诊断展示，不参与格式判定。 */
object ProbeHintExtractor {

    fun extract(vararg texts: String?): List<String> {
        val joined = texts.filterNotNull().joinToString(" ")
        if (joined.isBlank()) return emptyList()
        val hints = linkedSetOf<String>()
        if (Regex("(?i)\\bdo?vi\\b|\\bdolby[ ._-]?vision\\b|(?<![a-z])dv(?![a-z])").containsMatchIn(joined)) {
            hints += "DV"
        }
        if (Regex("(?i)hevc[ ._-]?main[ ._-]?10|main[ ._-]?10").containsMatchIn(joined)) {
            hints += "HEVC_MAIN10"
        }
        if (Regex("(?i)hdr10\\+").containsMatchIn(joined)) hints += "HDR10_PLUS"
        if (Regex("(?i)\\bhdr10\\b").containsMatchIn(joined)) hints += "HDR10"
        if (Regex("(?i)\\bhlg\\b").containsMatchIn(joined)) hints += "HLG"
        return hints.toList()
    }
}
