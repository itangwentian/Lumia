package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleQueryPlannerTest {

    @Test
    fun `主查询包含年份与季集且最多三次`() {
        val media = MediaQuery(
            title = "The Stage",
            aliases = listOf("舞台"),
            year = 2025,
            season = 2,
            episode = 3,
        )
        val attempts = SubtitleQueryPlanner.attempts(media)
        assertEquals(3, attempts.size)
        assertEquals("The Stage 2025 S02E03", attempts[0].text)
        assertEquals("The Stage S02E03", attempts[1].text)
        assertEquals("舞台", attempts[2].text)
    }

    @Test
    fun `无年份电影只保留必要查询`() {
        val media = MediaQuery(title = "The Stage")
        val attempts = SubtitleQueryPlanner.attempts(media)
        assertEquals(1, attempts.size)
        assertEquals("The Stage", attempts[0].text)
    }

    @Test
    fun `零召回给出最多三个改词快捷项`() {
        val media = MediaQuery(title = "The Stage", aliases = listOf("舞台"), year = 2025)
        val suggestions = SubtitleQueryPlanner.suggestions(media, currentQuery = "The Stage 2025")
        assertEquals(3, suggestions.size)
        assertEquals(listOf("去掉年份", "使用别名《舞台》", "只搜片名"), suggestions.map { it.label })
        assertTrue(suggestions.all { it.text.isNotBlank() })
    }

    @Test
    fun `当前查询与建议相同则跳过`() {
        val media = MediaQuery(title = "The Stage", year = 2025)
        val suggestions = SubtitleQueryPlanner.suggestions(media, currentQuery = "Stage")
        assertEquals(listOf("The Stage"), suggestions.map { it.text })
    }
}
