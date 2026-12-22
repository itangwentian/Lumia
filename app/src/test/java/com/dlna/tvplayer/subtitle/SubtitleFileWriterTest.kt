package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubtitleFileWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val validSrt = "1\n00:00:01,000 --> 00:00:02,000\n你好\n".toByteArray(Charsets.UTF_8)

    @Test
    fun `校验各字幕格式`() {
        assertTrue(SubtitleFileWriter.validate(validSrt, "movie.srt"))
        assertFalse(SubtitleFileWriter.validate("随便一段没有时间轴的文本".toByteArray(), "movie.srt"))
        assertFalse(SubtitleFileWriter.validate(ByteArray(0), "movie.srt"))
        assertTrue(SubtitleFileWriter.validate("[Script Info]\nTitle: x".toByteArray(), "a.ass"))
        assertTrue(SubtitleFileWriter.validate("WEBVTT\n\n00:01.000 --> 00:02.000\nHi".toByteArray(), "a.vtt"))
        assertTrue(SubtitleFileWriter.validate("{10}{20}Hi".toByteArray(), "a.sub"))
    }

    @Test
    fun `原子写入替换旧文件`() {
        val target = tempFolder.newFile("subtitle.srt")
        target.writeBytes("old".toByteArray())
        val result = SubtitleFileWriter.writeAtomic(target, validSrt)
        assertTrue(result.isSuccess)
        assertEquals(String(validSrt, Charsets.UTF_8), target.readText(Charsets.UTF_8))
        assertEquals(listOf("subtitle.srt"), target.parentFile!!.list()!!.toList())
    }

    @Test
    fun `写入失败时保留原目标`() {
        val target = tempFolder.newFolder("subtitle.srt")
        val inside = java.io.File(target, "keep.txt").apply { writeText("keep") }
        val result = SubtitleFileWriter.writeAtomic(target, validSrt)
        assertTrue(result.isFailure)
        assertEquals("keep", inside.readText())
    }
}
