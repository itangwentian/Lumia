package com.dlna.tvplayer.playback

import com.dlna.tvplayer.playback.color.ColorCapabilityStatus
import com.dlna.tvplayer.playback.color.DecodeCapabilityStatus
import com.dlna.tvplayer.playback.color.DeviceColorCapabilities
import com.dlna.tvplayer.playback.color.EngineId
import com.dlna.tvplayer.playback.color.PlaybackPlan
import com.dlna.tvplayer.playback.format.ColorPrimaries
import com.dlna.tvplayer.playback.format.DolbyVisionCompatBase
import com.dlna.tvplayer.playback.format.DolbyVisionProfile
import com.dlna.tvplayer.playback.format.MatrixCoefficients
import com.dlna.tvplayer.playback.format.TransferCharacteristics
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDiagnosticsFormatterTest {

    @Test
    fun `不可得字段明确显示未知`() {
        val rows = PlaybackDiagnosticsFormatter.rows(PlaybackUiState(mediaId = 3, title = "样片"))
        assertEquals(18, rows.size)
        fun valueOf(label: String) = rows.first { it.label == label }.value
        assertTrue(valueOf("输入格式").contains("尚未探测"))
        assertTrue(valueOf("文件名/标题线索").contains("仅线索，不参与格式判定"))
        assertEquals("未知", valueOf("实际解码器"))
        assertEquals("未知", valueOf("渲染后端"))
        assertEquals("未知", valueOf("首帧耗时"))
        assertEquals("未知", valueOf("掉帧数"))
        assertEquals("无", valueOf("回退/降级原因"))
    }

    @Test
    fun `展示探测格式 线索 与运行时诊断`() {
        val info = VideoFormatInfo(
            primaries = ColorPrimaries.BT2020,
            matrix = MatrixCoefficients.BT2020_NCL,
            transfer = TransferCharacteristics.PQ,
            dvProfile = DolbyVisionProfile.P5,
            dvCompatBase = DolbyVisionCompatBase.NONE,
            probeHints = listOf("DV", "HEVC_MAIN10"),
        )
        val caps = DeviceColorCapabilities(
            apiLevel = 22,
            hdr10 = ColorCapabilityStatus.UNSUPPORTED,
            hevcMain10Decode = DecodeCapabilityStatus.UNKNOWN,
        )
        val plan = PlaybackPlan(
            requestedMode = com.dlna.tvplayer.playback.color.ColorOutputMode.HDR10_COMPAT,
            effectiveMode = com.dlna.tvplayer.playback.color.ColorOutputMode.AUTO,
            targetOutput = com.dlna.tvplayer.playback.color.TargetOutput.SDR_BT709,
            processingMethod = com.dlna.tvplayer.playback.color.ProcessingMethod.BLOCKED,
            candidateEngine = EngineId.NONE,
            reason = com.dlna.tvplayer.playback.color.PlanReason.BLOCKED_DV_P5_NO_VERIFIED_PATH,
            reasonText = "缺少经过验证的 DV P5 重建路径",
            optionAvailability = emptyMap(),
            notes = emptyList(),
            actualPathLabel = "不可用",
            userMessage = "当前设备无法正确显示此片源，请选择 SDR 或 HDR10 兼容版本",
            formatKind = com.dlna.tvplayer.playback.format.VideoFormatKind.DV_P5,
        )
        val state = PlaybackUiState(
            mediaId = 9,
            title = "样片",
            formatInfo = info,
            colorPlan = plan,
            deviceCapabilities = caps,
            colorRequestedMode = com.dlna.tvplayer.playback.color.ColorOutputMode.HDR10_COMPAT,
            runtimeInfo = EngineRuntimeInfo(
                engineId = EngineId.LIBVLC,
                decoderLabel = "硬件解码（MediaCodec，具体解码器未知）",
                rendererLabel = "LibVLC 3.7.8 · Android SurfaceView（SDR 输出）",
                outputMarking = OutputMarking.SDR_BT709,
            ),
            metrics = PlaybackMetrics(firstFrameMs = 850, droppedFrames = 3, totalFrames = 600),
            decoderFallbackReason = "硬件解码失败，已对本片源回退一次软件解码",
        )
        val rows = PlaybackDiagnosticsFormatter.rows(state)
        fun valueOf(label: String) = rows.first { it.label == label }.value
        assertTrue(valueOf("输入格式").contains("杜比视界 Profile P5"))
        assertTrue(valueOf("输入格式").contains("传递函数 PQ"))
        assertTrue(valueOf("文件名/标题线索").startsWith("DV / HEVC_MAIN10"))
        assertTrue(valueOf("设备能力").contains("Android API 22"))
        assertTrue(valueOf("设备能力").contains("HDR10 不支持"))
        assertEquals("850 ms", valueOf("首帧耗时"))
        assertEquals("3 / 600（0.50%）", valueOf("掉帧数"))
        assertEquals("硬件解码（MediaCodec，具体解码器未知）", valueOf("实际解码器"))
        assertEquals("SDR/BT.709", valueOf("输出标记"))
        assertEquals(
            "HDR10 兼容模式（来源：全局默认）",
            valueOf("请求模式"),
        )
        assertTrue(valueOf("回退/降级原因").contains("硬件解码失败"))
        assertTrue(valueOf("回退/降级原因").contains("当前设备无法正确显示此片源"))
        assertTrue(valueOf("方案原因码").startsWith("BLOCKED_DV_P5_NO_VERIFIED_PATH"))
    }

    @Test
    fun `掉帧行在缺少数据时显示未知且有总数时省略比例`() {
        assertEquals("未知", PlaybackDiagnosticsFormatter.droppedFramesLine(PlaybackMetrics()))
        assertEquals("5", PlaybackDiagnosticsFormatter.droppedFramesLine(PlaybackMetrics(droppedFrames = 5)))
        assertEquals("0 / 0", PlaybackDiagnosticsFormatter.droppedFramesLine(PlaybackMetrics(droppedFrames = 0, totalFrames = 0)))
    }
}
