package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbMetadataFetcherTest {

    @Test
    fun `解析 TMDB 电影搜索与详情并生成扩充元数据`() {
        val searchJson = """
            {"page":1,"results":[
              {"id":157336,"title":"星际穿越","original_title":"Interstellar","release_date":"2014-11-05","overview":"一支探险队穿越虫洞……","poster_path":"\/poster.jpg","backdrop_path":"\/backdrop.jpg","vote_average":8.4,"vote_count":35000,"popularity":120.0},
              {"id":1,"title":"无关电影","original_title":"Other","release_date":"2014-01-01","poster_path":null}
            ]}
        """.trimIndent()
        val items = TmdbSearchParsing.parseSearch(searchJson, "movie")
        assertEquals(2, items.size)
        assertEquals("星际穿越", items[0].title)
        assertEquals("Interstellar", items[0].originalTitle)
        assertEquals(2014, items[0].year)
        assertEquals(8.4, items[0].rating ?: 0.0, 0.001)

        val detailJson = """
            {"id":157336,"title":"星际穿越","original_title":"Interstellar","tagline":"爱是唯一可以超越时间与空间的事物。","overview":"一支探险队穿越虫洞……","release_date":"2014-11-05","runtime":169,"vote_average":8.4,"vote_count":35000,"poster_path":"\/poster.jpg","backdrop_path":"\/backdrop.jpg",
             "genres":[{"name":"科幻"},{"name":"冒险"}],
             "production_countries":[{"name":"美国"},{"name":"英国"}],
             "spoken_languages":[{"name":"英语","english_name":"English"}],
             "alternative_titles":{"titles":[{"iso_3166_1":"HK","title":"星际启示录"},{"iso_3166_1":"CN","title":"星际穿越"}]},
             "credits":{"cast":[{"name":"马修·麦康纳"},{"name":"安妮·海瑟薇"}],"crew":[{"name":"克里斯托弗·诺兰","job":"Director"},{"name":"艾玛·托马斯","job":"Producer"}]}}
        """.trimIndent()
        val detail = TmdbSearchParsing.parseDetail(detailJson, "movie", 157336)
        assertNotNull(detail)
        detail!!
        assertEquals("星际穿越", detail.title)
        assertEquals("Interstellar", detail.originalTitle)
        assertEquals("爱是唯一可以超越时间与空间的事物。", detail.tagline)
        assertEquals(169, detail.runtimeMinutes)
        assertEquals(listOf("科幻", "冒险"), detail.genres)
        assertEquals(listOf("克里斯托弗·诺兰"), detail.directors)
        assertEquals(listOf("马修·麦康纳", "安妮·海瑟薇"), detail.actors)
        assertEquals(listOf("美国", "英国"), detail.countries)
        assertEquals(listOf("英语"), detail.languages)
        assertTrue(detail.aliases.contains("星际启示录"))

        val request = CoverRequest("Interstellar", year = 2014, durationMinutes = 169)
        assertEquals(TmdbCandidateDecision.ACCEPT, decideTmdbCandidate(request, detail))
        val meta = buildTmdbMetadata(request, detail, TmdbImageConfig.FALLBACK, fetchedAt = 100L)
        assertEquals("星际穿越", meta.title)
        assertEquals("Interstellar", meta.originalTitle)
        assertTrue(meta.aliases.contains("Interstellar"))
        assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", meta.coverUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/backdrop.jpg", meta.backdropUrl)
        assertEquals(35000, meta.ratingCount)
        assertEquals("TMDB", meta.ratingSource)
        assertEquals("169分钟", meta.durations)
        assertEquals("2014-11-05", meta.pubdate)
        assertEquals(157336, meta.tmdbId)
        assertEquals("movie", meta.tmdbType)
        assertEquals(0, meta.reviewsRevision)
    }

    @Test
    fun `解析 TMDB 剧集详情与海外国家映射`() {
        val json = """
            {"id":1396,"name":"绝命毒师","original_name":"Breaking Bad","first_air_date":"2008-01-20","episode_run_time":[47],"overview":"一名化学老师……",
             "poster_path":"\/tv.jpg","backdrop_path":"\/tv-backdrop.jpg","vote_average":8.9,"vote_count":12000,
             "genres":[{"name":"剧情"}],"origin_country":["US"],
             "spoken_languages":[{"english_name":"English"}],
             "status":"Ended","number_of_seasons":5,"number_of_episodes":62,
             "production_companies":[{"name":"Sony Pictures Television"}],
             "external_ids":{"imdb_id":"tt0903747"},
             "created_by":[{"name":"文斯·吉里根"}],
             "alternative_titles":{"results":[{"title":"绝命毒师"}]},
             "credits":{"cast":[{"name":"布莱恩·科兰斯顿"}],"crew":[]}}
        """.trimIndent()
        val detail = TmdbSearchParsing.parseDetail(json, "tv", 1396)
        assertNotNull(detail)
        detail!!
        assertEquals("绝命毒师", detail.title)
        assertEquals(2008, detail.year)
        assertEquals(47, detail.runtimeMinutes)
        assertEquals(listOf("美国"), detail.countries)
        assertEquals(listOf("文斯·吉里根"), detail.directors)
        assertEquals(listOf("English"), detail.languages)
        assertEquals("Ended", detail.status)
        assertEquals(5, detail.seasonCount)
        assertEquals(62, detail.episodeCount)
        assertEquals(listOf("Sony Pictures Television"), detail.companies)
        assertEquals("tt0903747", detail.imdbId)

        val request = CoverRequest("Breaking Bad", year = 2012, season = 5, episode = 1)
        assertEquals(TmdbCandidateDecision.ACCEPT, decideTmdbCandidate(request, detail))

        val episode = TmdbSearchParsing.parseEpisode(
            """{"name":"试播集","overview":"本集剧情","still_path":"\/still.jpg","air_date":"2008-01-20","runtime":58}""",
        )
        assertNotNull(episode)
        episode!!
        assertEquals("试播集", episode.title)
        assertEquals("本集剧情", episode.overview)
        assertEquals("/still.jpg", episode.stillPath)
        assertEquals("2008-01-20", episode.airDate)
        assertEquals(58, episode.runtimeMinutes)

        val episodeRequest = CoverRequest("Breaking Bad", season = 1, episode = 1)
        val episodeMeta = buildTmdbMetadata(
            episodeRequest,
            detail.copy(
                episodeTitle = episode.title,
                episodeOverview = episode.overview,
                episodeStillPath = episode.stillPath,
                episodeAirDate = episode.airDate,
                seasonNumber = 1,
                episodeNumber = 1,
                episodeRuntimeMinutes = episode.runtimeMinutes,
            ),
            TmdbImageConfig.FALLBACK,
            1L,
        )
        assertEquals("试播集", episodeMeta.episodeTitle)
        assertEquals("本集剧情", episodeMeta.episodeOverview)
        assertEquals("https://image.tmdb.org/t/p/w780/still.jpg", episodeMeta.episodeStillUrl)
        assertEquals("2008-01-20", episodeMeta.episodeAirDate)
        assertEquals(1, episodeMeta.seasonNumber)
        assertEquals(1, episodeMeta.episodeNumber)
        assertEquals("58分钟", episodeMeta.durations)
        assertEquals("Ended", episodeMeta.status)
        assertEquals("tt0903747", episodeMeta.imdbId)
        assertTrue(episodeMeta.key.contains("#tv1e1"))
    }

    @Test
    fun `详情保留靠后的英文别名以匹配本地化片名`() {
        val aliases = (1..15).map { "别名$it" } + "Amelie"
        val altJson = aliases.joinToString(",") { """{"title":"$it"}""" }
        val json = """
            {"id":194,"title":"天使爱美丽","original_title":"Le Fabuleux Destin d'Amélie Poulain",
             "release_date":"2001-04-25","overview":"一个年轻女孩的异想世界。","runtime":122,
             "alternative_titles":{"titles":[$altJson]}}
        """.trimIndent()
        val detail = TmdbSearchParsing.parseDetail(json, "movie", 194)
        assertNotNull(detail)
        detail!!
        assertTrue(detail.aliases.contains("Amelie"))
        assertEquals(
            TmdbCandidateDecision.ACCEPT,
            decideTmdbCandidate(CoverRequest("Amelie", year = 2001), detail),
        )
    }

    @Test
    fun `解析多张背景图并按语言与评分排序`() {
        val json = """
            {"id":99,"title":"测试影片","backdrop_path":"\/root.jpg",
             "images":{"backdrops":[
               {"file_path":"\/en.jpg","iso_639_1":"en","vote_average":9.0,"width":1920,"height":1080},
               {"file_path":"\/neutral.jpg","iso_639_1":null,"vote_average":8.0,"width":1920,"height":1080},
               {"file_path":"\/zh.jpg","iso_639_1":"zh","vote_average":7.0,"width":1920,"height":1080},
               {"file_path":"\/ja.jpg","iso_639_1":"ja","vote_average":10.0,"width":1920,"height":1080},
               {"file_path":"\/vertical.jpg","iso_639_1":null,"vote_average":10.0,"width":800,"height":1200}
             ]}}
        """.trimIndent()
        val detail = TmdbSearchParsing.parseDetail(json, "movie", 99)
        assertNotNull(detail)
        detail!!
        assertEquals(listOf("/neutral.jpg", "/zh.jpg", "/en.jpg", "/ja.jpg"), detail.backdropPaths)

        val meta = buildTmdbMetadata(CoverRequest("测试影片", year = 2024), detail, TmdbImageConfig.FALLBACK, 1L)
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/w1280/neutral.jpg",
                "https://image.tmdb.org/t/p/w1280/zh.jpg",
                "https://image.tmdb.org/t/p/w1280/en.jpg",
                "https://image.tmdb.org/t/p/w1280/ja.jpg",
                "https://image.tmdb.org/t/p/w1280/root.jpg",
            ),
            meta.backdropUrls,
        )
        assertEquals(meta.backdropUrls.first(), meta.backdropUrl)
    }

    @Test
    fun `TMDB 图片配置读取安全地址与合适尺寸`() {
        val config = TmdbImageConfig.parse(
            """{"images":{"secure_base_url":"https://image.tmdb.org/t/p/","poster_sizes":["w92","w342","w500","original"],"backdrop_sizes":["w300","w780","w1280","original"],"still_sizes":["w300","w780","original"]}}""",
        )
        assertNotNull(config)
        assertEquals("w500", config!!.posterSize)
        assertEquals("w1280", config.backdropSize)
        assertEquals("w780", config.stillSize)
        assertEquals("https://image.tmdb.org/t/p/w500/a.jpg", config.posterUrl("/a.jpg"))
        assertEquals("https://image.tmdb.org/t/p/w780/s.jpg", config.stillUrl("/s.jpg"))
        assertNull(config.posterUrl(""))

        // 非 HTTPS 或缺少 images 的异常响应回退固定官方地址。
        assertNull(TmdbImageConfig.parse("""{"images":{"secure_base_url":"http://evil.example/","poster_sizes":["w500"],"backdrop_sizes":["w1280"]}}"""))
        assertEquals("https://image.tmdb.org/t/p/w500/a.jpg", TmdbImageConfig.FALLBACK.posterUrl("/a.jpg"))
    }

    @Test
    fun `候选校验拒绝年份冲突与时长不符误匹配`() {
        fun detail(year: Int?, runtime: Int?, title: String = "流浪地球2", original: String? = null) = TmdbDetail(
            id = 1,
            mediaType = "movie",
            title = title,
            originalTitle = original,
            aliases = emptyList(),
            year = year,
            overview = "简介",
            tagline = null,
            posterPath = null,
            backdropPath = null,
            rating = null,
            ratingCount = null,
            genres = emptyList(),
            directors = emptyList(),
            actors = emptyList(),
            countries = emptyList(),
            languages = emptyList(),
            releaseDate = null,
            runtimeMinutes = runtime,
        )

        assertEquals(
            TmdbCandidateDecision.REJECT,
            decideTmdbCandidate(CoverRequest("流浪地球2", year = 2023, durationMinutes = 173), detail(2019, 125)),
        )
        assertEquals(
            TmdbCandidateDecision.FALLBACK,
            decideTmdbCandidate(CoverRequest("流浪地球2", year = 2023, durationMinutes = 173), detail(2023, 125)),
        )
        assertEquals(
            TmdbCandidateDecision.ACCEPT,
            decideTmdbCandidate(CoverRequest("流浪地球2", year = 2023, durationMinutes = 173), detail(2023, null)),
        )
        assertEquals(
            TmdbCandidateDecision.REJECT,
            decideTmdbCandidate(CoverRequest("捕风捉影", year = 2025), detail(2005, 110, title = "捕风追影", original = null)),
        )
    }

    @Test
    fun `片名自带年份的剧集匹配正确剧集并拒绝同名电影`() {
        fun detail(mediaType: String, title: String, original: String?, aliases: List<String>, year: Int) = TmdbDetail(
            id = 1,
            mediaType = mediaType,
            title = title,
            originalTitle = original,
            aliases = aliases,
            year = year,
            overview = "简介",
            tagline = null,
            posterPath = null,
            backdropPath = null,
            rating = null,
            ratingCount = null,
            genres = emptyList(),
            directors = emptyList(),
            actors = emptyList(),
            countries = emptyList(),
            languages = emptyList(),
            releaseDate = null,
            runtimeMinutes = null,
        )

        val request = CoverRequest("Reply", year = 1988, episode = 1)
        assertEquals(
            TmdbCandidateDecision.ACCEPT,
            decideTmdbCandidate(
                request,
                detail("tv", "请回答1988", "응답하라 1988", listOf("Reply 1988"), 2015),
            ),
        )
        // 同名电影不能借助剧集年份兜底通过，避免把《Reply》电影误配成剧集。
        assertEquals(
            TmdbCandidateDecision.REJECT,
            decideTmdbCandidate(
                request,
                detail("movie", "Reply", null, emptyList(), 2022),
            ),
        )
    }

    @Test
    fun `多来源合并保留豆瓣评分并补齐 TMDB 简介与背景图`() {
        val request = CoverRequest("Interstellar", year = 2014)
        val douban = MediaMetadata(
            key = request.cacheKey,
            title = "星际穿越",
            aliases = listOf("Interstellar"),
            year = 2014,
            coverUrl = "https://douban.example/poster.jpg",
            intro = "豆瓣简介",
            rating = 9.4,
            ratingCount = 1_800_000,
            genres = listOf("科幻"),
            directors = listOf("克里斯托弗·诺兰"),
            actors = listOf("马修·麦康纳"),
            countries = listOf("美国"),
            durations = "169分钟",
            doubanId = "35267208",
        )
        val tmdb = MediaMetadata(
            key = request.cacheKey,
            title = "星际穿越",
            aliases = listOf("Interstellar"),
            originalTitle = "Interstellar",
            year = 2014,
            coverUrl = "https://image.tmdb.org/t/p/w500/poster.jpg",
            backdropUrl = "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
            backdropUrls = listOf(
                "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
                "https://image.tmdb.org/t/p/w1280/backdrop2.jpg",
            ),
            intro = "TMDB 中文简介",
            tagline = "爱是唯一可以超越时间与空间的事物。",
            rating = 8.4,
            ratingCount = 35_000,
            ratingSource = "TMDB",
            genres = listOf("科幻", "冒险"),
            actors = listOf("马修·麦康纳", "安妮·海瑟薇"),
            countries = listOf("美国", "英国"),
            languages = listOf("英语"),
            durations = "169分钟",
            companies = listOf("Paramount Pictures", "Warner Bros."),
            status = "Released",
            collection = "星际穿越系列",
            imdbId = "tt0816692",
            tmdbId = 157336,
            tmdbType = "movie",
        )

        val merged = MetadataMerger.merge(request, douban, tmdb, fetchedAt = 9L)
        assertNotNull(merged)
        merged!!
        assertEquals("豆瓣", merged.ratingSource)
        assertEquals(9.4, merged.rating ?: 0.0, 0.001)
        assertEquals("https://douban.example/poster.jpg", merged.coverUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/backdrop.jpg", merged.backdropUrl)
        assertEquals(
            listOf(
                "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
                "https://image.tmdb.org/t/p/w1280/backdrop2.jpg",
            ),
            merged.backdropUrls,
        )
        assertEquals("豆瓣简介", merged.intro)
        assertEquals("爱是唯一可以超越时间与空间的事物。", merged.tagline)
        assertEquals("Interstellar", merged.originalTitle)
        assertEquals(listOf("英语"), merged.languages)
        assertEquals(listOf("科幻"), merged.genres)
        assertEquals(listOf("Paramount Pictures", "Warner Bros."), merged.companies)
        assertEquals("Released", merged.status)
        assertEquals("星际穿越系列", merged.collection)
        assertEquals("tt0816692", merged.imdbId)
        assertEquals(157336, merged.tmdbId)
        assertEquals("35267208", merged.doubanId)
        assertEquals(0, merged.reviewsRevision)
        assertEquals(9L, merged.fetchedAt)

        // 豆瓣缺失评分时采用 TMDB 评分并标注来源，不跨平台平均。
        val doubanNoRating = douban.copy(rating = null, ratingCount = null)
        val fallbackRating = MetadataMerger.merge(request, doubanNoRating, tmdb, fetchedAt = 9L)!!
        assertEquals("TMDB", fallbackRating.ratingSource)
        assertEquals(8.4, fallbackRating.rating ?: 0.0, 0.001)

        // 仅 TMDB 命中时也可进入介绍页。
        val onlyTmdb = MetadataMerger.merge(request, null, tmdb, fetchedAt = 9L)!!
        assertEquals("TMDB", onlyTmdb.ratingSource)
        assertEquals("https://image.tmdb.org/t/p/w1280/backdrop.jpg", onlyTmdb.backdropUrl)
        assertTrue(onlyTmdb.isDetailReady())
        // TMDB 来源同样视为确定的精确匹配条目（影评补齐后）。
        val confirmed = onlyTmdb.copy(reviews = listOf(MediaReview(content = "不错", source = "猫眼")), reviewsRevision = 2)
        assertTrue(confirmed.isConfirmedExactMatch(CoverRequest("星际穿越", year = 2014)))
    }

    @Test
    fun `无年份同名影片优先票数与热度更高的正确电影`() {
        fun searchItem(
            id: Int,
            title: String,
            original: String?,
            year: Int,
            ratingCount: Int,
            popularity: Double,
            rating: Double,
        ) = TmdbSearchItem(
            id = id,
            mediaType = "movie",
            title = title,
            originalTitle = original,
            year = year,
            overview = null,
            posterPath = null,
            backdropPath = null,
            rating = rating,
            ratingCount = ratingCount,
            popularity = popularity,
        )

        fun detail(id: Int, title: String, original: String?, year: Int, runtime: Int, ratingCount: Int, rating: Double) =
            TmdbDetail(
                id = id,
                mediaType = "movie",
                title = title,
                originalTitle = original,
                aliases = emptyList(),
                year = year,
                overview = "简介",
                tagline = null,
                posterPath = null,
                backdropPath = null,
                rating = rating,
                ratingCount = ratingCount,
                genres = emptyList(),
                directors = emptyList(),
                actors = emptyList(),
                countries = emptyList(),
                languages = emptyList(),
                releaseDate = null,
                runtimeMinutes = runtime,
            )

        val movie2006 = searchItem(9788, "录取通知", "Accepted", 2006, ratingCount = 1913, popularity = 4.32, rating = 6.47)
        val documentary2022 = searchItem(821516, "Accepted", null, 2022, ratingCount = 4, popularity = 0.38, rating = 5.25)
        val request = CoverRequest("Accepted", durationMinutes = 93)

        // 主标题译名不同但原名精确一致，两者片名同权，再由票数与热度分出先后。
        assertEquals(10, tmdbTitleStrength(movie2006, request))
        assertEquals(10, tmdbTitleStrength(documentary2022, request))
        val ranked = rankTmdbSearchItems(listOf(documentary2022, movie2006), request)
        assertEquals(listOf(9788, 821516), ranked.map { it.item.id })

        // 无年份且存在多个同名精确候选时需要比较后再接受，首个候选本身也能通过校验。
        assertTrue(shouldCompareTmdbCandidates(request, ranked.map { it.item }))
        val movieDetail = detail(9788, "录取通知", "Accepted", 2006, 93, 1913, 6.47)
        val documentaryDetail = detail(821516, "Accepted", "Accepted", 2022, 92, 4, 5.25)
        assertEquals(TmdbCandidateDecision.ACCEPT, decideTmdbCandidate(request, movieDetail))
        assertEquals(TmdbCandidateDecision.ACCEPT, decideTmdbCandidate(request, documentaryDetail))
        assertTrue(
            tmdbCandidateConfidence(movie2006, movieDetail) >
                tmdbCandidateConfidence(documentary2022, documentaryDetail),
        )

        // 带年份或仅一个精确同名候选时保持原有直接接受流程。
        assertEquals(
            listOf(9788, 821516),
            rankTmdbSearchItems(listOf(documentary2022, movie2006), CoverRequest("Accepted", year = 2006))
                .map { it.item.id },
        )
        assertTrue(!shouldCompareTmdbCandidates(CoverRequest("Accepted", year = 2006), ranked.map { it.item }))
        assertTrue(!shouldCompareTmdbCandidates(request, listOf(documentary2022)))
    }

    @Test
    fun `扩展字段可随元数据 JSON 往返持久化`() {
        val original = MediaMetadata(
            key = "v8:test#2024",
            title = "测试影片",
            originalTitle = "Test Movie",
            backdropUrl = "https://image.tmdb.org/t/p/w1280/b.jpg",
            backdropUrls = listOf("https://image.tmdb.org/t/p/w1280/b.jpg", "https://image.tmdb.org/t/p/w1280/b2.jpg"),
            tagline = "标语",
            ratingSource = "TMDB",
            languages = listOf("英语", "法语"),
            episodeTitle = "试播集",
            episodeOverview = "本集剧情",
            episodeStillUrl = "https://image.tmdb.org/t/p/w780/still.jpg",
            episodeAirDate = "2024-01-01",
            seasonNumber = 1,
            episodeNumber = 2,
            companies = listOf("测试影业"),
            status = "Released",
            collection = "测试系列",
            seasonCount = 2,
            episodeCount = 16,
            imdbId = "tt0000001",
            tmdbId = 123,
            tmdbType = "movie",
        )
        val parsed = MiniJson.parse(original.toJson()).asJsonMap()
        assertNotNull(parsed)
        assertEquals("Test Movie", parsed!!.jsonString("originalTitle"))
        assertEquals("标语", parsed.jsonString("tagline"))
        assertEquals(123, parsed.jsonInt("tmdbId"))
        assertEquals(listOf("英语", "法语"), parsed.jsonStringList("languages"))
        assertEquals("TMDB", parsed.jsonString("ratingSource"))
        assertEquals(
            listOf("https://image.tmdb.org/t/p/w1280/b.jpg", "https://image.tmdb.org/t/p/w1280/b2.jpg"),
            parsed.jsonStringList("backdropUrls"),
        )
        assertEquals("试播集", parsed.jsonString("episodeTitle"))
        assertEquals("本集剧情", parsed.jsonString("episodeOverview"))
        assertEquals(2, parsed.jsonInt("episodeNumber"))
        assertEquals(listOf("测试影业"), parsed.jsonStringList("companies"))
        assertEquals(16, parsed.jsonInt("episodeCount"))
        assertEquals("tt0000001", parsed.jsonString("imdbId"))
    }
}
