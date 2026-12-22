package com.dlna.tvplayer.playback

import com.dlna.tvplayer.playback.color.ColorOutputMode
import com.dlna.tvplayer.playback.format.ColorPrimaries
import com.dlna.tvplayer.playback.format.DolbyVisionCompatBase
import com.dlna.tvplayer.playback.format.DolbyVisionProfile
import com.dlna.tvplayer.playback.format.MatrixCoefficients
import com.dlna.tvplayer.playback.format.Presence
import com.dlna.tvplayer.playback.format.TransferCharacteristics
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLogSanitizerTest {

    @Test
    fun `sanitizeUrl 仅保留协议 主机与散列指纹`() {
        val url = "http://alice:secret@192.168.1.20:8080/dlna/private/Movie%20DV.mkv?token=abcdef123"
        val sanitized = PlaybackLogSanitizer.sanitizeUrl(url)
        assertEquals("http://192.168.1.20#${PlaybackLogSanitizer.fingerprint("192.168.1.20")}", sanitized)
        assertFalse(sanitized.contains("alice"))
        assertFalse(sanitized.contains("secret"))
        assertFalse(sanitized.contains("Movie"))
        assertFalse(sanitized.contains("token"))
        assertFalse(sanitized.contains("8080"))
        assertEquals("地址(空)", PlaybackLogSanitizer.sanitizeUrl(null))
    }

    @Test
    fun `sanitizeMessage 去除 URL 认证头 与凭据键值`() {
        val raw = "probe http://nas.local:5005/a/b.mkv?x=1 failed; Authorization: Bearer abc.def.ghi; " +
            "api_key=sk-live-12345 password=123456"
        val sanitized = PlaybackLogSanitizer.sanitizeMessage(raw)
        assertFalse(sanitized.contains("/a/b.mkv"))
        assertFalse(sanitized.contains("x=1"))
        assertFalse(sanitized.contains("abc.def.ghi"))
        assertFalse(sanitized.contains("sk-live-12345"))
        assertFalse(sanitized.contains("123456"))
        assertTrue(sanitized.contains("http://nas.local#"))
        assertTrue(sanitized.contains("[已脱敏]"))
    }

    @Test
    fun `describeException 仅保留异常类型与脱敏消息`() {
        val described = PlaybackLogSanitizer.describeException(
            IllegalStateException("timeout http://192.168.1.9:8080/a.mkv?sig=zzz"),
        )
        assertTrue(described.startsWith("IllegalStateException: "))
        assertFalse(described.contains("a.mkv"))
        assertFalse(described.contains("sig=zzz"))
        assertEquals("无异常", PlaybackLogSanitizer.describeException(null))
    }

    @Test
    fun `event 始终以 mediaId 开头且明细脱敏`() {
        val line = PlaybackLogSanitizer.event(12, "probe_failed", "http://user:pw@10.0.0.2/secret/file.mkv")
        assertTrue(line.startsWith("mediaId=12 probe_failed "))
        assertFalse(line.contains("secret"))
        assertFalse(line.contains("pw"))
        assertEquals("mediaId=12 started", PlaybackLogSanitizer.event(12, "started", null))
    }

    @Test
    fun `formatSummary 不含地址与文件名`() {
        val info = VideoFormatInfo(
            primaries = ColorPrimaries.BT2020,
            matrix = MatrixCoefficients.BT2020_NCL,
            transfer = TransferCharacteristics.PQ,
            dvProfile = DolbyVisionProfile.P5,
            dvCompatBase = DolbyVisionCompatBase.NONE,
            rpu = Presence.PRESENT,
        )
        val summary = PlaybackLogSanitizer.formatSummary(info)
        assertTrue(summary.contains("dvProfile=P5"))
        assertTrue(summary.contains("rpu=PRESENT"))
        assertFalse(summary.contains("http"))
        assertEquals("尚未探测", PlaybackLogSanitizer.formatSummary(null))
    }

    @Test
    fun `色彩输出模式存储键可往返且未知键保持自动`() {
        ColorOutputMode.entries.forEach { mode ->
            assertEquals(mode, ColorOutputMode.fromStorageKey(mode.storageKey))
        }
        assertEquals(ColorOutputMode.AUTO, ColorOutputMode.fromStorageKey(null))
        assertEquals(ColorOutputMode.AUTO, ColorOutputMode.fromStorageKey("not_a_mode"))
        assertEquals(5, ColorOutputMode.entries.size)
    }
}
