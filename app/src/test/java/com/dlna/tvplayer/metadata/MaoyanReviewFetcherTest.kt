package com.dlna.tvplayer.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaoyanReviewFetcherTest {

    @Test
    fun `解析猫眼搜索结果中的片名别名与年份`() {
        val json = """
            {"movies":{"list":[
              {"id":1378903,"nm":"疯狂动物城+","enm":"Zootopia+","rt":"2022-11-09 09:00","movieAlias":"疯狂动物城衍生剧"},
              {"id":246286,"nm":"疯狂动物城","enm":"ZOOTOPIA","rt":"2016-03-04 09:00","movieAlias":""}
            ]}}
        """.trimIndent()

        val movies = MaoyanReviewFetcher.parseSearch(json)

        assertEquals(2, movies.size)
        assertEquals("1378903", movies[0].id)
        assertEquals("疯狂动物城+", movies[0].title)
        assertEquals(2022, movies[0].year)
        assertTrue("Zootopia+" in movies[0].aliases)
        assertTrue("疯狂动物城衍生剧" in movies[0].aliases)
        assertEquals("246286", movies[1].id)
        assertEquals(2016, movies[1].year)
        assertTrue(MaoyanReviewFetcher.parseSearch("not json").isEmpty())
    }

    @Test
    fun `严格匹配片名与年份避免猫眼串片`() {
        val candidates = listOf(
            MaoyanMovie("1505571", "捕风追影", listOf("The Shadow's Edge"), 2025),
            MaoyanMovie("224809", "捕风捉影", emptyList(), 2005),
        )

        assertEquals(
            "224809",
            MaoyanReviewFetcher.pickMovie(candidates, title = "捕风捉影", year = 2005)?.id,
        )
        assertEquals(
            "1505571",
            MaoyanReviewFetcher.pickMovie(candidates, title = "捕风追影", year = 2025)?.id,
        )
        assertNull(MaoyanReviewFetcher.pickMovie(candidates, title = "捕风捉影", year = 2024))
    }

    @Test
    fun `英文名可命中猫眼条目并优先年份一致项`() {
        val candidates = listOf(
            MaoyanMovie("1142033", "疯狂动物城2", listOf("ZOOTOPIA 2"), 2025),
            MaoyanMovie("246286", "疯狂动物城", listOf("ZOOTOPIA"), 2016),
        )

        assertEquals(
            "246286",
            MaoyanReviewFetcher.pickMovie(candidates, title = "Zootopia", year = 2016)?.id,
        )
        assertEquals(
            "246286",
            MaoyanReviewFetcher.pickMovie(candidates, title = "Zootopia", year = null)?.id,
        )
    }

    @Test
    fun `解析猫眼短评并跳过剧透与空内容`() {
        val json = """
            {"cmts":[
              {"nick":"影迷A","content":"非常好看","score":5,"approve":12,"time":"2026-12-05 18:27","spoiler":0},
              {"nick":"剧透党","content":"凶手是司机","score":3,"approve":1,"time":"2026-12-04 10:00","spoiler":1},
              {"nick":"影迷B","content":"  ","score":4,"time":"2026-12-03 09:00"},
              {"nick":"影迷C","content":"还不错","score":4.5,"time":"2026-11-08 14:43"},
              {"nick":"影迷A","content":"非常好看","score":5,"time":"2026-12-05 18:27"}
            ]}
        """.trimIndent()

        val reviews = MaoyanReviewFetcher.parseComments(json)

        assertEquals(2, reviews.size)
        assertEquals("猫眼", reviews[0].source)
        assertEquals("影迷A", reviews[0].author)
        assertEquals("非常好看", reviews[0].content)
        assertEquals(5, reviews[0].stars)
        assertEquals(12, reviews[0].votes)
        assertEquals("2026-12-05", reviews[0].time)
        assertEquals(5, reviews[1].stars)
        assertNull(reviews[1].votes)
        assertTrue(MaoyanReviewFetcher.parseComments("not json").isEmpty())
    }
}
