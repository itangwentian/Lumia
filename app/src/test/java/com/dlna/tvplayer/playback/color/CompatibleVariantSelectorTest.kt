package com.dlna.tvplayer.playback.color

import com.dlna.tvplayer.dlna.DidlResource
import com.dlna.tvplayer.playback.format.MatrixCoefficients
import com.dlna.tvplayer.playback.format.ColorPrimaries
import com.dlna.tvplayer.playback.format.ColorRange
import com.dlna.tvplayer.playback.format.ContainerFormat
import com.dlna.tvplayer.playback.format.DolbyVisionCompatBase
import com.dlna.tvplayer.playback.format.DolbyVisionProfile
import com.dlna.tvplayer.playback.format.TransferCharacteristics
import com.dlna.tvplayer.playback.format.VideoCodec
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import com.dlna.tvplayer.playback.format.VideoFormatKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibleVariantSelectorTest {

    private fun resource(
        url: String,
        resolution: String? = null,
        bitrate: Int? = null,
        protocolInfo: String? = null,
    ) = DidlResource(
        url = url,
        protocolInfo = protocolInfo,
        durationMs = null,
        sizeBytes = null,
        resolution = resolution,
        bitrate = bitrate,
    )

    private fun sdr() = VideoFormatInfo(
        container = ContainerFormat.MP4,
        codec = VideoCodec.H264,
        bitDepth = 8,
        primaries = ColorPrimaries.BT709,
        matrix = MatrixCoefficients.BT709,
        transfer = TransferCharacteristics.BT709,
        range = ColorRange.LIMITED,
    )

    private fun hdr10() = VideoFormatInfo(
        container = ContainerFormat.MP4,
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        matrix = MatrixCoefficients.BT2020_NCL,
        transfer = TransferCharacteristics.PQ,
        range = ColorRange.LIMITED,
    )

    private fun dvP5() = VideoFormatInfo(
        container = ContainerFormat.MP4,
        codec = VideoCodec.HEVC,
        bitDepth = 10,
        primaries = ColorPrimaries.BT2020,
        matrix = MatrixCoefficients.BT2020_NCL,
        transfer = TransferCharacteristics.PQ,
        dvProfile = DolbyVisionProfile.P5,
        dvCompatBase = DolbyVisionCompatBase.NONE,
    )

    @Test
    fun `只纳入探测为兼容格式的资源并按 SDR 优先与码率排序`() {
        val resources = listOf(
            resource("http://nas/a_hdr10_4k.mkv", resolution = "3840x2160", bitrate = 20_000_000),
            resource("http://nas/a_sdr_720.mkv", resolution = "1280x720", bitrate = 3_000_000),
            resource("http://nas/a_sdr_1080.mkv", resolution = "1920x1080", bitrate = 8_000_000, protocolInfo = "video/mp4"),
            resource("http://nas/a_dv.mp4", resolution = "3840x2160"),
            resource("http://nas/a_unknown.mp4"),
            resource("file:///sdcard/local.mp4"),
        )
        val probed = mapOf(
            "http://nas/a_hdr10_4k.mkv" to hdr10(),
            "http://nas/a_sdr_720.mkv" to sdr(),
            "http://nas/a_sdr_1080.mkv" to sdr(),
            "http://nas/a_dv.mp4" to dvP5(),
            "http://nas/a_unknown.mp4" to VideoFormatInfo(container = ContainerFormat.UNKNOWN),
            "file:///sdcard/local.mp4" to sdr(),
        )
        val result = CompatibleVariantSelector.select(resources, excludeUrl = null, probed = probed)

        assertEquals(3, result.size)
        assertEquals(VideoFormatKind.SDR_BT709, result[0].kind)
        assertEquals("http://nas/a_sdr_1080.mkv", result[0].url)
        assertEquals(VideoFormatKind.SDR_BT709, result[1].kind)
        assertEquals("http://nas/a_sdr_720.mkv", result[1].url)
        assertEquals(VideoFormatKind.HDR10, result[2].kind)
        assertTrue(result[0].label.contains("SDR"))
        assertTrue(result[0].label.contains("1920x1080"))
        assertTrue(result[0].label.contains("8000 kbps"))
        assertEquals("video/mp4", result[0].protocolInfo)
    }

    @Test
    fun `排除当前正在播放资源`() {
        val current = "http://nas/current.mp4"
        val resources = listOf(resource(current), resource("http://nas/alt.mp4"))
        val probed = mapOf(current to sdr(), "http://nas/alt.mp4" to hdr10())
        val result = CompatibleVariantSelector.select(resources, excludeUrl = current, probed = probed)
        assertEquals(1, result.size)
        assertEquals("http://nas/alt.mp4", result[0].url)
    }

    @Test
    fun `未探测资源不会被误列为兼容版本`() {
        val result = CompatibleVariantSelector.select(
            listOf(resource("http://nas/a.mp4")),
            excludeUrl = null,
            probed = emptyMap(),
        )
        assertTrue(result.isEmpty())
    }
}
