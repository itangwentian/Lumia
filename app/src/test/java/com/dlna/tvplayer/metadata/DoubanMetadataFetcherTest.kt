package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubanMetadataFetcherTest {

    @Test
    fun `解析豆瓣搜索条目并过滤人物`() {
        val json = """
            {"banned":"","subjects":{"items":[
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p1.jpg?sa_cv=1f2e&sa_ct=6b28&imageView2\/0\/q\/80\/w\/9999\/h\/120\/format\/jpg","id":"35267208","title":"流浪地球2","year":"2023"},"target_id":"35267208","target_type":"movie","type_name":"电影"},
              {"layout":"celebrity","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p2.jpg?sa_cv=2","id":"2","title":"郭帆","year":"1980"},"target_id":"2","target_type":"celebrity","type_name":"人物"}
            ]}}
        """.trimIndent()

        val subjects = DoubanMetadataFetcher.parseSubjects(json)

        assertEquals(1, subjects.size)
        assertEquals("35267208", subjects[0].id)
        assertEquals("流浪地球2", subjects[0].title)
        assertEquals(2023, subjects[0].year)
        assertEquals("https://img9.doubanio.com/view/photo/l_ratio_poster/public/p1.jpg", subjects[0].coverUrl)
        assertNull(subjects[0].altTitle)
        assertEquals("movie", subjects[0].type)
    }

    @Test
    fun `解析豆瓣影视搜索接口的根级条目`() {
        val json = """
            {"items":[
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p2924069675.jpg?sa_cv=d9a9&imageView2\/0\/q\/80\/w\/9999\/h\/120\/format\/jpg","id":"36600459","title":"捕风追影","year":"2025"},"target_id":"36600459","target_type":"movie","type_name":"电影"},
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p1.jpg?sa_cv=1","id":"1855494","title":"捕风捉影","year":"2005"},"target_id":"1855494","target_type":"movie","type_name":"电影"},
              {"layout":"celebrity","target":{"id":"1","title":"成龙","year":"1954"},"target_id":"1","target_type":"celebrity","type_name":"人物"}
            ],"total":3}
        """.trimIndent()

        val subjects = DoubanMetadataFetcher.parseMovieSearch(json)

        assertEquals(listOf("36600459", "1855494"), subjects.map { it.id })
        assertEquals(listOf("捕风追影", "捕风捉影"), subjects.map { it.title })
        assertEquals(listOf(2025, 2005), subjects.map { it.year })
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg",
            subjects[0].coverUrl,
        )
        // 错别字检索时先按字面命中旧片，一字之差的新片排在后面，供详情时长校验选择。
        assertEquals(
            listOf("1855494", "36600459"),
            DoubanMetadataFetcher.rankSubjects(subjects, CoverRequest("捕风捉影", durationMinutes = 141)).map { it.id },
        )
        assertTrue(DoubanMetadataFetcher.parseMovieSearch("""{"msg":"need_login","code":103}""").isEmpty())
    }

    @Test
    fun `严格匹配片名与年份并拒绝年份冲突条目`() {
        val request = CoverRequest(title = "流浪地球2", year = 2023, aliases = listOf("The Wandering Earth II"))
        fun item(id: String, title: String, year: String) = """
            {"layout":"subject","target":{"cover_url":"https://a/$id.jpg","id":"$id","title":"$title","year":"$year"},"target_type":"movie"}
        """.trimIndent()

        val subjects = DoubanMetadataFetcher.parseSubjects(
            """{"subjects":{"items":[${item("11", "流浪地球2：再次冒险", "2024")},${item("12", "流浪地球2", "2011")},${item("13", "流浪地球2", "2023")}]}}""",
        )

        val picked = DoubanMetadataFetcher.pickSubject(subjects, request)

        assertEquals("13", picked?.id)
        assertNull(DoubanMetadataFetcher.pickSubject(subjects.filter { it.id != "13" }, request))
        assertNull(DoubanMetadataFetcher.pickSubject(emptyList(), request))
    }

    @Test
    fun `解析豆瓣详情中的评分简介演职员与封面`() {
        val json = """
            {"id":"35267208","title":"流浪地球2","original_title":"The Wandering Earth II","aka":["流浪地球2"],
             "year":"2023","rating":{"value":8.3,"count":1234567},"intro":"太阳即将毁灭。",
             "genres":["科幻","冒险"],"directors":[{"name":"郭帆"}],
             "actors":[{"name":"吴京"},{"name":"刘德华"}],"countries":["中国大陆"],
             "pubdate":["2023-01-22"],"durations":["173分钟"],
             "cover":{"image":{"large":{"url":"https://img1.doubanio.com/p1.jpg"}}}}
        """.trimIndent()

        val detail = DoubanMetadataFetcher.parseDetail(json)

        assertNotNull(detail)
        detail!!
        assertEquals("流浪地球2", detail.title)
        assertEquals(2023, detail.year)
        assertEquals(8.3, detail.rating!!, 0.0001)
        assertEquals(1234567, detail.ratingCount)
        assertEquals("太阳即将毁灭。", detail.intro)
        assertEquals(listOf("科幻", "冒险"), detail.genres)
        assertEquals(listOf("郭帆"), detail.directors)
        assertEquals(listOf("吴京", "刘德华"), detail.actors)
        assertEquals("2023-01-22", detail.pubdate)
        assertEquals("173分钟", detail.durations)
        assertEquals("https://img1.doubanio.com/p1.jpg", detail.coverUrl)
        assertTrue(detail.titles.contains("The Wandering Earth II"))
    }

    @Test
    fun `兼容百分制评分并忽略缺失片名`() {
        val detail = DoubanMetadataFetcher.parseDetail(
            """{"title":"三体","year":2023,"rating":{"value":93},"intro":"  "}""",
        )
        assertEquals(9.3, detail!!.rating!!, 0.0001)
        assertNull(detail.intro)
        assertNull(DoubanMetadataFetcher.parseDetail("""{"intro":"缺少片名"}"""))
    }

    @Test
    fun `解析热门短评并换算星级`() {
        val json = """
            {"interests":[
              {"comment":"非常震撼","create_time":"2023-01-22 10:00:00","vote_count":321,
               "rating":{"value":4},"user":{"name":"影迷A"}},
              {"comment":"  ","user":{"name":"空评论"}},
              {"comment":"二刷依然好看","create_time":"2023-01-23 12:30:00",
               "rating":{"value":10},"user":{"name":"影迷B"}},
              {"comment":"非常震撼","user":{"name":"重复"}}
            ]}
        """.trimIndent()

        val reviews = DoubanMetadataFetcher.parseReviews(json)

        assertEquals(2, reviews.size)
        assertEquals("豆瓣", reviews[0].source)
        assertEquals("影迷A", reviews[0].author)
        assertEquals("非常震撼", reviews[0].content)
        assertEquals(4, reviews[0].stars)
        assertEquals(321, reviews[0].votes)
        assertEquals("2023-01-22", reviews[0].time)
        assertEquals(5, reviews[1].stars)
        assertNull(reviews[1].votes)
        assertTrue(DoubanMetadataFetcher.parseReviews("not json").isEmpty())
    }

    @Test
    fun `解析下拉补全结果并过滤非影视条目`() {
        val json = """
            [
              {"title":"绝命毒师 第一季","img":"https:\/\/img3.doubanio.com\/view\/photo\/s_ratio_poster\/public\/p2886443948.jpg",
               "sub_title":"Breaking Bad Season 1","year":"2008","id":"2373195","type":"tv"},
              {"title":"布莱恩·克兰斯顿","img":"https:\/\/img3.doubanio.com\/view\/photo\/s_ratio_poster\/public\/p1.jpg",
               "sub_title":"Bryan Cranston","year":"1956","id":"1","type":"celebrity"}
            ]
        """.trimIndent()

        val subjects = DoubanMetadataFetcher.parseSuggestions(json)

        assertEquals(1, subjects.size)
        assertEquals("2373195", subjects[0].id)
        assertEquals("绝命毒师 第一季", subjects[0].title)
        assertEquals("Breaking Bad Season 1", subjects[0].altTitle)
        assertEquals(2008, subjects[0].year)
        assertEquals("tv", subjects[0].type)
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2886443948.jpg",
            subjects[0].coverUrl,
        )
        assertTrue(DoubanMetadataFetcher.parseSuggestions("""[]""").isEmpty())
        assertTrue(DoubanMetadataFetcher.parseSuggestions("not json").isEmpty())
    }

    @Test
    fun `解析移动站 HTML 搜索结果并按片名命中度排序候选`() {
        val html = """
            <ul class="search_results_subjects">
              <li><a href="/movie/subject/2373195/">
                <img src="https://img3.doubanio.com/view/photo/s_ratio_poster/public/p2886443948.jpg"/>
                <div class="subject-info"><span class="subject-title">绝命毒师 第一季</span></div>
              </a></li>
              <li><a href="/movie/subject/6952149/">
                <img data-src="https://img3.doubanio.com/view/photo/s_ratio_poster/public/p1579021082.jpg"/>
                <div class="subject-info"><span class="subject-title">绝命毒师 &amp; 第五季</span></div>
              </a></li>
              <li><a href="/movie/subject/99/">
                <img src="https://img3.doubanio.com/view/photo/s_ratio_poster/public/p9.jpg"/>
                <div class="subject-info"><span class="subject-title">绝命毒师 纪录片</span></div>
              </a></li>
            </ul>
        """.trimIndent()

        val subjects = DoubanMetadataFetcher.parseMobileSearchHtml(html)

        assertEquals(listOf("2373195", "6952149", "99"), subjects.map { it.id })
        assertEquals(listOf("绝命毒师 第一季", "绝命毒师 & 第五季", "绝命毒师 纪录片"), subjects.map { it.title })
        assertEquals(null, subjects[0].year)
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2886443948.jpg",
            subjects[0].coverUrl,
        )
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p1579021082.jpg",
            subjects[1].coverUrl,
        )
        val ranked = DoubanMetadataFetcher.rankSubjects(subjects, CoverRequest(title = "绝命毒师", year = 2008))
        // 去季号命中的「第一季/第五季」可进入详情校验，「纪录片」不应误选；详情逐个校验年份后取到正确季度。
        assertEquals(listOf("2373195", "6952149"), ranked.map { it.id })
    }

    @Test
    fun `错别字片名同时命中新旧影片时按时长选择正确条目`() {
        val fetcher = DoubanMetadataFetcher()
        fun detail(title: String, year: Int?, durations: String?) = DoubanDetail(
            id = "36600459",
            title = title,
            titles = emptyList(),
            year = year,
            coverUrl = null,
            intro = null,
            rating = null,
            ratingCount = null,
            genres = emptyList(),
            directors = emptyList(),
            actors = emptyList(),
            countries = emptyList(),
            pubdate = null,
            durations = durations,
        )
        fun subject(id: String, title: String, year: Int?) =
            DoubanSubject(id = id, title = title, year = year, coverUrl = null, altTitle = null, type = "movie")

        val request = CoverRequest("捕风捉影", durationMinutes = 141)
        val old = detail("捕风捉影", 2005, "116分钟")
        val new = detail("捕风追影", 2025, "141分钟")

        // 精确同名的 2005 老片时长不符，降为兜底继续尝试；2025 一字之差新片时长吻合，直接采用。
        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.FALLBACK,
            fetcher.decideCandidate(request, old, subject("1855494", "捕风捉影", 2005)),
        )
        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.ACCEPT,
            fetcher.decideCandidate(request, new, subject("36600459", "捕风追影", 2025)),
        )
        // 同名但缺少时长的未上映条目不能直接采用，降为兜底继续寻找时长吻合的候选。
        val unreleased = detail("捕风捉影", 2030, null)
        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.FALLBACK,
            fetcher.decideCandidate(request, unreleased, subject("35230497", "捕风捉影", 2030)),
        )
        // 没有时长线索时不接收一字之差的近似片名，避免串片。
        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.REJECT,
            fetcher.decideCandidate(CoverRequest("捕风追影"), old, subject("1855494", "捕风捉影", 2005)),
        )
    }

    @Test
    fun `片名自带年份的剧集接受正确条目并拒绝同名电影`() {
        val fetcher = DoubanMetadataFetcher()
        fun detail(title: String, titles: List<String>, year: Int, durations: String?) = DoubanDetail(
            id = "26302614",
            title = title,
            titles = titles,
            year = year,
            coverUrl = null,
            intro = null,
            rating = null,
            ratingCount = null,
            genres = emptyList(),
            directors = emptyList(),
            actors = emptyList(),
            countries = emptyList(),
            pubdate = null,
            durations = durations,
        )
        val request = CoverRequest("Reply", year = 1988, episode = 1, durationMinutes = 88)
        val series = DoubanSubject("26302614", "请回答1988", 2015, null, null, "tv")
        val movie = DoubanSubject("999999", "Reply", 2022, null, null, "movie")

        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.ACCEPT,
            fetcher.decideCandidate(
                request,
                detail("请回答1988", listOf("응답하라 1988", "Reply 1988"), 2015, "90分钟"),
                series,
            ),
        )
        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.REJECT,
            fetcher.decideCandidate(request, detail("Reply", emptyList(), 2022, "95分钟"), movie),
        )

        val chineseRequest = CoverRequest("请回答", year = 1988, episode = 10, durationMinutes = 88)
        assertEquals(
            DoubanMetadataFetcher.CandidateDecision.ACCEPT,
            fetcher.decideCandidate(
                chineseRequest,
                detail("请回答1988", listOf("Reply 1988"), 2015, "90分钟"),
                series,
            ),
        )
    }

    @Test
    fun `近似片名进入豆瓣候选排序并按年份排除冲突条目`() {
        val old = DoubanSubject("1855494", "捕风捉影", 2005, null, null, "movie")
        val new = DoubanSubject("36600459", "捕风追影", 2025, null, null, "movie")

        val ranked = DoubanMetadataFetcher.rankSubjects(
            listOf(old, new),
            CoverRequest("捕风捉影", durationMinutes = 141),
        )
        assertEquals(setOf("1855494", "36600459"), ranked.map { it.id }.toSet())

        val withYear = DoubanMetadataFetcher.rankSubjects(
            listOf(old, new),
            CoverRequest("捕风捉影", year = 2025, durationMinutes = 141),
        )
        assertEquals(listOf("36600459"), withYear.map { it.id })
    }

    @Test
    fun `仅有完整封面简介与影评时才判定为可进入介绍页`() {
        val base = MediaMetadata(
            key = "流浪地球2#2023",
            title = "流浪地球2",
            coverUrl = "https://img1.doubanio.com/p1.jpg",
            intro = "太阳即将毁灭。",
            reviews = listOf(MediaReview(author = "影迷A", content = "非常震撼")),
        )
        assertTrue(base.isComplete)
        assertFalse(base.copy(coverUrl = null).isComplete)
        assertFalse(base.copy(intro = " ").isComplete)
        assertFalse(base.copy(reviews = emptyList()).isComplete)
        assertFalse(base.copy(found = false).isComplete)
    }

    @Test
    fun `有封面与简介无需影评即可进入介绍页且支持本地封面兜底`() {
        val base = MediaMetadata(
            key = "流浪地球2#2023",
            title = "流浪地球2",
            coverUrl = "https://img1.doubanio.com/p1.jpg",
            intro = "太阳即将毁灭。",
            reviews = emptyList(),
        )
        assertTrue(base.isDetailReady())
        assertFalse(base.copy(found = false).isDetailReady())
        assertFalse(base.copy(intro = " ").isDetailReady())
        assertFalse(base.copy(coverUrl = null).isDetailReady())
        assertTrue(base.copy(coverUrl = null).isDetailReady(hasLocalCover = true))
        assertFalse(base.copy(coverUrl = null, found = false).isDetailReady(hasLocalCover = true))
    }
}
