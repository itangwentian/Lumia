package com.dlna.tvplayer.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleRankerTest {

    private val preferred = listOf("zh-cn", "zh-tw", "en")

    @Test
    fun `同片名年份一致且中文优先排第一`() {
        val media = MediaQuery(title = "The Stage", year = 2025)
        val candidates = listOf(
            SubtitleCandidate("1", "en", "The.Stage.2025.1080p.srt", null, 10),
            SubtitleCandidate("2", "zh-cn", "The.Stage.2025.1080p.srt", null, 5),
            SubtitleCandidate("3", "zh-cn", "The.Stage.2024.1080p.srt", null, 99),
        )
        val ranked = SubtitleRanker.rank(media, candidates, preferred)
        assertEquals("2", ranked.first().candidate.fileId)
        val conflict = ranked.first { it.candidate.fileId == "3" }
        assertTrue(conflict.yearConflict)
        assertFalse(ranked.first().yearConflict)
        assertTrue(ranked.first().score > conflict.score)
    }

    @Test
    fun `季集冲突候选被排除`() {
        val media = MediaQuery(title = "Breaking Bad", season = 2, episode = 3)
        val candidates = listOf(
            SubtitleCandidate("1", "zh-cn", "Breaking.Bad.S02E03.1080p.srt", null, 10),
            SubtitleCandidate("2", "zh-cn", "Breaking.Bad.S02E04.1080p.srt", null, 10),
            SubtitleCandidate("3", "zh-cn", "Breaking.Bad.S03E03.1080p.srt", null, 10),
        )
        val ranked = SubtitleRanker.rank(media, candidates, preferred)
        assertEquals(listOf("1"), ranked.map { it.candidate.fileId })
    }

    @Test
    fun `重复候选按来源去重保留高分`() {
        val media = MediaQuery(title = "The Stage", year = 2025)
        val candidates = listOf(
            SubtitleCandidate("42", "zh-cn", "The.Stage.2025.1080p.srt", null, 1),
            SubtitleCandidate("42", "zh-cn", "The.Stage.2025.1080p.srt", null, 100),
        )
        val ranked = SubtitleRanker.rank(media, candidates, preferred)
        assertEquals(1, ranked.size)
        assertEquals(100, ranked.first().candidate.downloads)
    }

    @Test
    fun `中文相似度用二元组计算`() {
        assertEquals(1.0, SubtitleRanker.similarity("绝命毒师", "绝命毒师"), 0.001)
        assertTrue(SubtitleRanker.similarity("绝命毒师", "绝命毒师第一季") > 0.5)
        assertTrue(SubtitleRanker.similarity("绝命毒师", "权力的游戏") < 0.2)
    }

    @Test
    fun `英文相似度容忍少量差异`() {
        assertTrue(SubtitleRanker.similarity("The Stage", "The Stage 2025") > 0.5)
        assertEquals(0.0, SubtitleRanker.similarity("The Stage", "Another Movie"), 0.001)
    }
}
