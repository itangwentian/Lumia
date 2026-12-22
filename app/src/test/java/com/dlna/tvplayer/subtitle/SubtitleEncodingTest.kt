package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class SubtitleEncodingTest {

    @Test
    fun `UTF-8 BOM 去除并识别`() {
        val body = "1\n00:00:01,000 --> 00:00:02,000\n你好\n"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body.toByteArray(Charsets.UTF_8)
        val decoded = SubtitleEncoding.decode(bytes)
        assertEquals("UTF-8", decoded.charset)
        assertTrue(decoded.hadBom)
        assertEquals(body, decoded.text)
    }

    @Test
    fun `GB18030 识别为简体`() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\n简体中文字幕测试\n"
        val bytes = text.toByteArray(Charset.forName("GB18030"))
        val decoded = SubtitleEncoding.decode(bytes)
        assertEquals("GB18030", decoded.charset)
        assertEquals(text, decoded.text)
    }

    @Test
    fun `Big5 识别为繁体`() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\n繁體中文字幕測試檔案\n"
        val bytes = text.toByteArray(Charset.forName("Big5"))
        val decoded = SubtitleEncoding.decode(bytes)
        assertEquals("Big5", decoded.charset)
        assertEquals(text, decoded.text)
    }

    @Test
    fun `ISO-8859-1 兜底`() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\nCaf\u00e9\n"
        val bytes = text.toByteArray(Charset.forName("ISO-8859-1"))
        val decoded = SubtitleEncoding.decode(bytes)
        assertEquals("ISO-8859-1", decoded.charset)
    }

    @Test
    fun `normalizeToUtf8 输出统一为 UTF-8`() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\n简体中文\n"
        val gb = text.toByteArray(Charset.forName("GB18030"))
        val (bytes, charset) = SubtitleEncoding.normalizeToUtf8(gb)
        assertEquals("GB18030", charset)
        assertEquals(text, String(bytes, Charsets.UTF_8))
    }
}
