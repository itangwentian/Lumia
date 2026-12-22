package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubtitleArchiveTest {

    private val srt = "1\n00:00:01,000 --> 00:00:02,000\n你好\n".toByteArray(Charsets.UTF_8)

    @Test
    fun `gzip 解压出 srt`() {
        val gz = gzip("episode.srt", srt)
        val extracted = SubtitleArchive.extract(gz, "episode.srt.gz")
        assertNotNull(extracted)
        assertEquals("episode.srt", extracted!!.fileName)
        assertEquals(String(srt, Charsets.UTF_8), String(extracted.bytes, Charsets.UTF_8))
    }

    @Test
    fun `zip 多字幕取体积最大者`() {
        val zip = zip(
            mapOf(
                "small.srt" to "1\n00:00:01,000 --> 00:00:02,000\n短\n".toByteArray(Charsets.UTF_8),
                "large.srt" to srt + srt,
                "readme.txt" to "说明".toByteArray(Charsets.UTF_8),
            ),
        )
        val all = SubtitleArchive.extractAll(zip, "pack.zip")
        assertEquals(2, all.size)
        val picked = SubtitleArchive.extract(zip, "pack.zip")
        assertEquals("large.srt", picked?.fileName)
    }

    @Test
    fun `拒绝路径穿越条目`() {
        val zip = zip(mapOf("../evil.srt" to srt))
        assertNull(SubtitleArchive.extract(zip, "pack.zip"))
    }

    @Test
    fun `拒绝嵌套压缩包`() {
        val zip = zip(mapOf("inner.zip" to srt))
        assertNull(SubtitleArchive.extract(zip, "pack.zip"))
    }

    @Test
    fun `超过条目数上限拒绝`() {
        val entries = LinkedHashMap<String, ByteArray>()
        repeat(SubtitleArchive.MAX_ENTRIES + 1) { index ->
            entries["part$index.txt"] = "x".toByteArray()
        }
        entries["subtitle.srt"] = srt
        assertNull(SubtitleArchive.extract(zip(entries), "pack.zip"))
    }

    @Test
    fun `拒绝伪装成字幕的 html`() {
        val html = "<!DOCTYPE html><html><body>404</body></html>".toByteArray(Charsets.UTF_8)
        assertNull(SubtitleArchive.extract(html, "movie.srt"))
        val zip = zip(mapOf("movie.srt" to html))
        assertNull(SubtitleArchive.extract(zip, "pack.zip"))
    }

    @Test
    fun `超过单文件上限拒绝`() {
        val huge = ByteArray(SubtitleArchive.MAX_FILE_BYTES + 1)
        assertNull(SubtitleArchive.extract(huge, "huge.srt"))
    }

    @Test
    fun `无扩展名但含时间轴按 srt 兜底`() {
        val extracted = SubtitleArchive.extract(srt, "subtitle")
        assertNotNull(extracted)
        assertTrue(extracted!!.fileName.endsWith(".srt"))
    }

    private fun gzip(name: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
