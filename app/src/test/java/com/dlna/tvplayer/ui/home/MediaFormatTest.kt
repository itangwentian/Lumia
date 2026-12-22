package com.dlna.tvplayer.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaFormatTest {

    @Test
    fun `年份从 dc-date 提取`() {
        assertEquals("2024", MediaFormat.year("2024-05-01"))
        assertEquals("2019", MediaFormat.year("2019"))
        assertNull(MediaFormat.year(null))
        assertNull(MediaFormat.year("未知"))
    }

    @Test
    fun `时长格式化`() {
        assertEquals("1:23:45", MediaFormat.duration(5_025_000L))
        assertEquals("23:45", MediaFormat.duration(1_425_000L))
        assertNull(MediaFormat.duration(null))
        assertNull(MediaFormat.duration(0L))
    }

    @Test
    fun `剩余时长与进度`() {
        assertEquals("30:00", MediaFormat.remaining(1_800_000L, 3_600_000L))
        assertEquals("0:00", MediaFormat.remaining(3_900_000L, 3_600_000L))
        assertEquals(50, MediaFormat.progressPercent(1_800_000L, 3_600_000L))
        assertEquals(0, MediaFormat.progressPercent(1000L, 0L))
    }

    @Test
    fun `元信息拼接`() {
        assertEquals("2024 · 1:00:00 · 1920x1080", MediaFormat.metaLine("2024-01-01", 3_600_000L, "1920x1080"))
        assertEquals("1920x1080", MediaFormat.metaLine(null, null, "1920x1080"))
    }
}
