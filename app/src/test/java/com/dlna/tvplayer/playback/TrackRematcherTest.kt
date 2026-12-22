package com.dlna.tvplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackRematcherTest {

    @Test
    fun `语言别名归并为同一规范语言`() {
        assertEquals("zh", TrackRematcher.normalizeLanguage("chi"))
        assertEquals("zh", TrackRematcher.normalizeLanguage("zho"))
        assertEquals("zh", TrackRematcher.normalizeLanguage("CHS"))
        assertEquals("zh", TrackRematcher.normalizeLanguage("中文"))
        assertEquals("en", TrackRematcher.normalizeLanguage("en-US"))
        assertEquals("en", TrackRematcher.normalizeLanguage("eng"))
        assertNull(TrackRematcher.normalizeLanguage("  "))
        assertNull(TrackRematcher.normalizeLanguage(null))
    }

    @Test
    fun `同语言优先精确名称匹配`() {
        val desired = TrackDescriptor(id = 3, name = "English 5.1", language = "eng", ordinalInLanguage = 1)
        val tracks = listOf(
            TrackInfo(id = 10, name = "Chinese", language = "chi"),
            TrackInfo(id = 11, name = "English 2.0", language = "eng"),
            TrackInfo(id = 12, name = "English  5.1", language = "en"),
        )
        assertEquals(12, TrackRematcher.matchAudio(desired, tracks))
    }

    @Test
    fun `名称不一致时按同语言序号兜底`() {
        val desired = TrackDescriptor(id = 3, name = "Track 1", language = "eng", ordinalInLanguage = 1)
        val tracks = listOf(
            TrackInfo(id = 20, name = "A", language = "en"),
            TrackInfo(id = 21, name = "B", language = "eng"),
        )
        assertEquals(21, TrackRematcher.matchAudio(desired, tracks))
    }

    @Test
    fun `序号越界时回退该语言第一条`() {
        val desired = TrackDescriptor(id = 3, name = "Track", language = "eng", ordinalInLanguage = 5)
        val tracks = listOf(
            TrackInfo(id = 20, name = "A", language = "en"),
            TrackInfo(id = 21, name = "B", language = "eng"),
        )
        assertEquals(20, TrackRematcher.matchAudio(desired, tracks))
    }

    @Test
    fun `语言未命中时按名称全局匹配`() {
        val desired = TrackDescriptor(id = 3, name = "Commentary", language = "jpn", ordinalInLanguage = 0)
        val tracks = listOf(
            TrackInfo(id = 30, name = "Stereo", language = "eng"),
            TrackInfo(id = 31, name = "commentary", language = null),
        )
        assertEquals(31, TrackRematcher.matchSubtitle(desired, tracks))
    }

    @Test
    fun `无语言无名称或轨道列表为空时不匹配`() {
        val desired = TrackDescriptor(id = 1, name = "unknown", language = null, ordinalInLanguage = 0)
        assertEquals(TrackRematcher.matchSubtitle(desired, listOf(TrackInfo(id = 5, name = "字幕"))), null)
        assertNull(TrackRematcher.matchAudio(desired, emptyList()))
    }
}
