package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlePackSelectorTest {

    private fun entry(name: String) = ExtractedSubtitle(name, ByteArray(4))

    @Test
    fun `单条目直接使用`() {
        val result = SubtitlePackSelector.select(listOf(entry("movie.srt")), null, "zh-cn")
        assertFalse(result.needsChoice)
        assertEquals("movie.srt", result.matched.single().fileName)
    }

    @Test
    fun `多语言包按候选语言自动选中`() {
        val entries = listOf(entry("movie.en.srt"), entry("movie.zh.srt"))
        val result = SubtitlePackSelector.select(entries, null, "zh-cn")
        assertFalse(result.needsChoice)
        assertEquals("movie.zh.srt", result.matched.single().fileName)
    }

    @Test
    fun `简繁同包时优先选择简体`() {
        val entries = listOf(entry("movie.cht.srt"), entry("movie.chs.srt"))
        val result = SubtitlePackSelector.select(entries, null, "zh-cn")
        assertFalse(result.needsChoice)
        assertEquals("movie.chs.srt", result.matched.single().fileName)
    }

    @Test
    fun `双语候选优先选择简英文件`() {
        val entries = listOf(entry("movie.cht&eng.srt"), entry("movie.chs&eng.srt"))
        val result = SubtitlePackSelector.select(entries, null, "ze")
        assertFalse(result.needsChoice)
        assertEquals("movie.chs&eng.srt", result.matched.single().fileName)
    }

    @Test
    fun `无简体标记时排除繁体文件`() {
        val entries = listOf(entry("movie.zh-tw.srt"), entry("movie.zh.srt"))
        val result = SubtitlePackSelector.select(entries, null, "zh-cn")
        assertFalse(result.needsChoice)
        assertEquals("movie.zh.srt", result.matched.single().fileName)
    }

    @Test
    fun `无标识多文件需要用户选择`() {
        val entries = listOf(entry("part1.srt"), entry("part2.srt"))
        val result = SubtitlePackSelector.select(entries, null, null)
        assertTrue(result.needsChoice)
        assertEquals(2, result.matched.size)
    }

    @Test
    fun `季集不匹配的条目被过滤`() {
        val entries = listOf(entry("Show.S02E03.zh.srt"), entry("Show.S02E05.zh.srt"))
        val media = MediaQuery(title = "Show", season = 2, episode = 3)
        val result = SubtitlePackSelector.select(entries, media, "zh-cn")
        assertFalse(result.needsChoice)
        assertEquals("Show.S02E03.zh.srt", result.matched.single().fileName)
    }

    @Test
    fun `季集相同仍有多个候选时交给用户`() {
        val entries = listOf(entry("Show.S02E03.1080p.srt"), entry("Show.S02E03.720p.srt"))
        val media = MediaQuery(title = "Show", season = 2, episode = 3)
        val result = SubtitlePackSelector.select(entries, media, null)
        assertTrue(result.needsChoice)
        assertEquals(2, result.matched.size)
    }
}
