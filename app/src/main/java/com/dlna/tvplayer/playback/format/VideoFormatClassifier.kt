package com.dlna.tvplayer.playback.format

/** 分类后的输入格式类别。 */
enum class VideoFormatKind {
    SDR_BT709,
    HDR10,
    HDR10_PLUS,
    HLG,
    DV_P5,
    DV_P7,
    DV_P8_1,
    DV_P8_4,
    DV_OTHER,
    UNKNOWN,
    CONFLICT,
}

data class FormatClassification(
    val kind: VideoFormatKind,
    val conflicts: List<String>,
    val notes: List<String> = emptyList(),
)

/**
 * 仅依据 [VideoFormatInfo] 中的容器/码流元数据分类。
 * [VideoFormatInfo.probeHints] 与文件名不得改变分类结果。
 */
object VideoFormatClassifier {

    fun classify(info: VideoFormatInfo): FormatClassification {
        if (info.status == ProbeStatus.FAILED) {
            return FormatClassification(VideoFormatKind.UNKNOWN, info.conflicts, listOf("元数据探测失败，格式按未知处理"))
        }
        val conflicts = info.conflicts.toMutableList()
        val notes = mutableListOf<String>()

        val dvProfile = info.dvProfile
        if (dvProfile != DolbyVisionProfile.UNKNOWN) {
            if (info.codec != VideoCodec.UNKNOWN && info.codec != VideoCodec.HEVC) {
                conflicts += "杜比视界要求 HEVC 编码，但元数据声明为 ${info.codec}"
            }
            when (dvProfile) {
                DolbyVisionProfile.P5 -> {
                    if (info.dvCompatBase != DolbyVisionCompatBase.NONE && info.dvCompatBase != DolbyVisionCompatBase.UNKNOWN) {
                        conflicts += "Dolby Vision P5 不应声明兼容基础层（${info.dvCompatBase}）"
                    }
                }
                DolbyVisionProfile.P7 -> checkBase(info, DolbyVisionCompatBase.HDR10, "P7", conflicts, notes)
                DolbyVisionProfile.P8_1 -> {
                    checkBase(info, DolbyVisionCompatBase.HDR10, "P8.1", conflicts, notes)
                    checkTransfer(info, TransferCharacteristics.PQ, "P8.1", conflicts)
                }
                DolbyVisionProfile.P8_4 -> {
                    checkBase(info, DolbyVisionCompatBase.HLG, "P8.4", conflicts, notes)
                    checkTransfer(info, TransferCharacteristics.HLG, "P8.4", conflicts)
                }
                else -> Unit
            }
            if (conflicts.isNotEmpty()) {
                return FormatClassification(VideoFormatKind.CONFLICT, conflicts.distinct(), notes)
            }
            val kind = when (dvProfile) {
                DolbyVisionProfile.P5 -> VideoFormatKind.DV_P5
                DolbyVisionProfile.P7 -> VideoFormatKind.DV_P7
                DolbyVisionProfile.P8_1 -> VideoFormatKind.DV_P8_1
                DolbyVisionProfile.P8_4 -> VideoFormatKind.DV_P8_4
                else -> VideoFormatKind.DV_OTHER
            }
            return FormatClassification(kind, emptyList(), notes)
        }

        if (info.rpu == Presence.PRESENT) {
            // 仅在码流中检测到 RPU 信号但缺少 dvcC/dvvC：按其他杜比视界处理，绝不当作普通 HDR10/SDR
            return FormatClassification(
                VideoFormatKind.DV_OTHER,
                conflicts.distinct(),
                notes + "检测到杜比视界 RPU 信号，但缺少 Profile/兼容基础层配置",
            )
        }

        if (info.hdr10Plus == Presence.PRESENT) {
            if (info.transfer != TransferCharacteristics.PQ && info.transfer != TransferCharacteristics.UNKNOWN) {
                conflicts += "HDR10+ 动态元数据与传递函数 ${info.transfer} 矛盾"
            }
            checkHdr10BitDepth(info, conflicts)
            if (conflicts.isNotEmpty()) {
                return FormatClassification(VideoFormatKind.CONFLICT, conflicts.distinct(), notes)
            }
            return FormatClassification(VideoFormatKind.HDR10_PLUS, emptyList(), notes)
        }

        return when (info.transfer) {
            TransferCharacteristics.PQ -> {
                checkHdr10BitDepth(info, conflicts)
                if (conflicts.isNotEmpty()) {
                    FormatClassification(VideoFormatKind.CONFLICT, conflicts.distinct(), notes)
                } else {
                    FormatClassification(VideoFormatKind.HDR10, emptyList(), notes)
                }
            }

            TransferCharacteristics.HLG -> FormatClassification(VideoFormatKind.HLG, conflicts.distinct(), notes)

            TransferCharacteristics.BT709 -> {
                if (info.primaries == ColorPrimaries.BT2020) {
                    notes += "BT.709 传递函数与 BT.2020 原色组合，按 BT.709 SDR 保留原路径"
                }
                FormatClassification(VideoFormatKind.SDR_BT709, conflicts.distinct(), notes)
            }

            TransferCharacteristics.UNKNOWN ->
                FormatClassification(VideoFormatKind.UNKNOWN, conflicts.distinct(), notes + "传递函数未知")
        }
    }

    private fun checkBase(
        info: VideoFormatInfo,
        expected: DolbyVisionCompatBase,
        profileName: String,
        conflicts: MutableList<String>,
        notes: MutableList<String>,
    ) {
        val actual = info.dvCompatBase
        if (actual == expected) return
        if (actual == DolbyVisionCompatBase.UNKNOWN) {
            notes += "Dolby Vision $profileName 兼容基础层标记未知"
            return
        }
        if (actual == DolbyVisionCompatBase.NONE) {
            conflicts += "Dolby Vision $profileName 未声明 $expected 兼容基础层"
            return
        }
        conflicts += "Dolby Vision $profileName 期望 $expected 兼容基础层，实际为 $actual"
    }

    private fun checkTransfer(
        info: VideoFormatInfo,
        expected: TransferCharacteristics,
        profileName: String,
        conflicts: MutableList<String>,
    ) {
        if (info.transfer != TransferCharacteristics.UNKNOWN && info.transfer != expected) {
            conflicts += "Dolby Vision $profileName 兼容基础层应为 $expected 传递函数，实际为 ${info.transfer}"
        }
    }

    private fun checkHdr10BitDepth(info: VideoFormatInfo, conflicts: MutableList<String>) {
        val bitDepth = info.bitDepth ?: return
        if (bitDepth < 10) {
            conflicts += "PQ/HDR10 要求至少 10-bit，但元数据声明为 $bitDepth-bit"
        }
    }
}
