package com.dlna.tvplayer.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineCoverFetcherTest {

    @Test
    fun `清洗文件名生成封面检索词与别名`() {
        assertEquals(
            CoverRequest(title = "示例", year = 2024),
            CoverQuery.fromTitle("示例.2024.1080p.BluRay.x264.mkv"),
        )
        assertEquals(
            CoverRequest(title = "三体", year = null, season = 1, episode = 1),
            CoverQuery.fromTitle("三体.S01E01.2160p.WEB-DL.H265.mkv"),
        )
        assertEquals(
            CoverRequest(title = "流浪地球2", year = 2023),
            CoverQuery.fromTitle("[字幕组] 流浪地球2 2023 4K.mkv"),
        )
        assertEquals(
            CoverRequest(title = "流浪地球2", year = 2023),
            CoverQuery.fromTitle("《流浪地球2》.2023.1080p.mkv"),
        )
        val withAlias = CoverQuery.fromTitle("流浪地球2.The.Wandering.Earth.II.2023.1080p.BluRay.mkv")
        assertEquals("流浪地球2", withAlias?.title)
        assertEquals(2023, withAlias?.year)
        assertEquals(listOf("The Wandering Earth II"), withAlias?.aliases)
        assertEquals(
            CoverRequest(title = "1917", year = null),
            CoverQuery.fromTitle("1917.mkv"),
        )
        assertNull(CoverQuery.fromTitle("01.mp4"))
        assertNull(CoverQuery.fromTitle("   "))
    }

    @Test
    fun `集数缩写与全方括号日剧命名都能识别片名与季集`() {
        val firstSeason = CoverQuery.fromTitle("胜者即是正义 Legal.High.Ep01")
        assertEquals("胜者即是正义", firstSeason?.title)
        assertEquals(listOf("Legal High"), firstSeason?.aliases)
        assertEquals(1, firstSeason?.season)
        assertEquals(1, firstSeason?.episode)
        assertEquals("胜者即是正义##tv1e1", firstSeason?.cacheKey)

        val secondSeason = CoverQuery.fromTitle(
            "[APPLE51320&KUNO-DIY][RAW][リーガル.ハイ2 2013 BD-BOX(Legal High2)][TV-ep01][BDRIP][1080P][X264-10bit_FLAC]",
        )
        assertEquals("リーガル ハイ", secondSeason?.title)
        assertEquals(2013, secondSeason?.year)
        assertEquals(2, secondSeason?.season)
        assertEquals(1, secondSeason?.episode)
        assertEquals("リーガル ハイ#2013#tv2e1", secondSeason?.cacheKey)

        val bracketWithExtension = CoverQuery.fromTitle("[字幕组][流浪地球2][2023][1080p].mkv")
        assertEquals("流浪地球2", bracketWithExtension?.title)
        assertEquals(2023, bracketWithExtension?.year)
    }

    @Test
    fun `缓存键为不含版本前缀的稳定键`() {
        val movie = CoverRequest(title = "捕风追影", year = 2025)
        assertEquals("捕风追影#2025", movie.cacheKey)
        assertFalse(movie.cacheKey.startsWith("v"))

        val noYear = CoverRequest(title = "1917")
        assertEquals("1917#", noYear.cacheKey)

        val series = CoverRequest(title = "三体", season = 1, episode = 2)
        assertEquals("三体##tv1e2", series.cacheKey)

        val parsed = CoverQuery.fromTitle("三体.S01E02.2160p.WEB-DL.H265.mkv")
        assertEquals("三体##tv1e2", parsed?.cacheKey)
        assertTrue(Regex("^v\\d+:").find(parsed?.cacheKey.orEmpty()) == null)
    }

    @Test
    fun `清洗英文发行文件名中的发布组与音轨标签`() {
        assertEquals(
            CoverRequest(title = "Zootopia", year = 2016),
            CoverQuery.fromTitle("Zootopia.2016.2160p.BluRay.x264.8bit.SDR.TrueHD.7.1.Atmos-SWTYBLZ.mkv"),
        )
        assertEquals(
            CoverRequest(title = "New World", year = 2013),
            CoverQuery.fromTitle("New.World.2013.BluRay.1080p.x265.10bit.MNHD-FRDS.mkv"),
        )
        assertEquals(
            CoverRequest(title = "The Man From Earth", year = 2007),
            CoverQuery.fromTitle("The.Man.From.Earth.2007.1080p.BluRay.x264-THUGLiNE.mkv"),
        )
        assertEquals(
            CoverRequest(title = "Mission Impossible The Final Reckoning", year = 2025),
            CoverQuery.fromTitle(
                "Mission.Impossible.The.Final.Reckoning.2025.2160p.AMZN.WEB-DL.DDP5.1.HDR.H.265-RDNYB.mkv",
            ),
        )
        assertEquals(
            CoverRequest(title = "F1", year = 2025),
            CoverQuery.fromTitle("F1.2025.2160p.iTunes.WEB-DL.H265.DV.HDR.DDP5.1.Atmos.mkv"),
        )
        assertEquals(
            CoverRequest(title = "The Graduate", year = 1967),
            CoverQuery.fromTitle("The.Graduate.1967.REMASTERED.1080p.BluRay.X264-AMIABLE.mkv"),
        )
    }

    @Test
    fun `解析豆瓣搜索条目过滤话题人物与片单并升级大尺寸海报`() {
        val json = """
            {"banned":"","contents":{"count":1,"items":[
              {"layout":"content","target":{"title":"《捕风追影》成本仅2000万美金"},"target_id":"9","target_type":"topic","type_name":"讨论"}
            ]},"subjects":{"items":[
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p2248627938.jpg?sa_cv=1f2e924f&sa_ct=6b28ad66&imageView2\/0\/q\/80\/w\/9999\/h\/120\/format\/jpg","id":"21335171","title":"三体","year":"2030"},"target_id":"21335171","target_type":"movie","type_name":"电影"},
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p2886492021.jpg?sa_cv=290e1bd8","id":"26647087","title":"三体","year":"2023"},"target_id":"26647087","target_type":"tv","type_name":"电视剧"},
              {"layout":"celebrity","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p1.jpg?sa_cv=1","id":"1","title":"刘慈欣","year":"1963"},"target_id":"1","target_type":"celebrity","type_name":"人物"},
              {"layout":"chart","target":{"cover_url":"https:\/\/nenya.doubanio.com\/dae\/merged_cover\/img_handler\/chart_cover\/round_rec\/x","id":"ECE472UNY","title":"豆瓣2025评分最高华语电影"},"target_id":"ECE472UNY","target_type":"chart","type_name":"片单"}
            ]}}
        """.trimIndent()

        val candidates = DoubanMovieSearch.parse(json)

        assertEquals(
            listOf(
                "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2248627938.jpg",
                "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2886492021.jpg",
            ),
            candidates.map { it.url },
        )
        assertEquals(listOf(2030, 2023), candidates.map { it.year })
        assertEquals(listOf("21335171", "26647087"), candidates.map { it.sourceId })
        assertTrue(DoubanMovieSearch.parse("""{"request":"GET /v2/search/subjects","msg":"need_login","code":103}""").isEmpty())
    }

    @Test
    fun `解析豆瓣影视搜索接口根级条目并还原大尺寸海报`() {
        val json = """
            {"items":[
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p2924069675.jpg?sa_cv=d9a9d58f105fb0e29610f4b6d74ed7bf&sa_ct=6b28ae7a&imageView2\/0\/q\/80\/w\/9999\/h\/120\/format\/jpg","id":"36600459","title":"捕风追影","year":"2025"},"target_id":"36600459","target_type":"movie","type_name":"电影"},
              {"layout":"subject","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p1.jpg?sa_cv=1","id":"1855494","title":"捕风捉影","year":"2005"},"target_id":"1855494","target_type":"movie","type_name":"电影"},
              {"layout":"celebrity","target":{"cover_url":"https:\/\/qnmob3-sign.doubanio.com\/view\/photo\/large\/public\/p2.jpg?sa_cv=2","id":"1","title":"成龙","year":"1954"},"target_id":"1","target_type":"celebrity","type_name":"人物"}
            ]}
        """.trimIndent()

        val candidates = DoubanMovieSearch.parseMovieSearch(json)

        assertEquals(listOf("捕风追影", "捕风捉影"), candidates.map { it.title })
        assertEquals(listOf(2025, 2005), candidates.map { it.year })
        assertEquals(listOf("36600459", "1855494"), candidates.map { it.sourceId })
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg",
            candidates[0].url,
        )
        assertTrue(DoubanMovieSearch.parseMovieSearch("""{"msg":"need_login","code":103}""").isEmpty())
    }

    @Test
    fun `豆瓣海报签名缩略图还原为 HTTPS 大尺寸直链`() {
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg",
            DoubanMovieSearch.posterUrl(
                "https://qnmob3-sign.doubanio.com/view/photo/large/public/p2924069675.jpg" +
                    "?sa_cv=d9a9d58f105fb0e29610f4b6d74ed7bf&sa_ct=6b28ae7a" +
                    "&imageView2/0/q/80/w/9999/h/120/format/jpg",
            ),
        )
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2248627938.jpg",
            DoubanMovieSearch.posterUrl("http://img3.doubanio.com/view/photo/s_ratio_poster/public/p2248627938.jpg"),
        )
        assertEquals(
            "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p1.webp",
            DoubanMovieSearch.posterUrl("https://img1.doubanio.com/view/photo/m_ratio_poster/public/p1.webp"),
        )
        assertNull(DoubanMovieSearch.posterUrl(null))
        assertNull(DoubanMovieSearch.posterUrl(""))
    }

    @Test
    fun `豆瓣搜索解析解码 Unicode 转义片名`() {
        val json = """
            {"subjects":{"items":[{"layout":"subject","target":{"cover_url":"https:\/\/img9.doubanio.com\/view\/photo\/large\/public\/p2.jpg?sa_cv=1","id":"2","title":"\u6d41\u6d6a\u5730\u74032","year":"2023"},"target_id":"2","target_type":"movie"}]}}
        """.trimIndent()

        assertEquals("流浪地球2", DoubanMovieSearch.parse(json).single().title)
        assertTrue(DoubanMovieSearch.parse(json).single().url.startsWith("https://"))
    }

    @Test
    fun `解析猫眼移动版搜索结果`() {
        val html = """
            <div class="movie cell " data-id="1">
              <img class="poster" src="https://p0.pipi.cn/mmdb/a.jpg?imageMogr2/thumbnail/2500x2500%3E@128w_180h">
              <div class="info"><span class="one-line title">流浪地球2</span>
              <p class="ename one-line">The Wandering Earth II</p>
              <p class="release">2023-01-22 09:00</p></div>
            </div>
            <div class="movie cell " data-id="2">
              <img class="poster" src="http://p0.pipi.cn/mmdb/b.jpg?x=1&amp;y=2">
              <span class="one-line title">三体</span><p class="release">暂无</p>
            </div>
        """.trimIndent()

        val candidates = MaoyanMovieSearch.parse(html)

        assertEquals(2, candidates.size)
        assertEquals("流浪地球2", candidates[0].title)
        assertEquals(2023, candidates[0].year)
        assertEquals("The Wandering Earth II", candidates[0].altTitle)
        assertEquals("https://p0.pipi.cn/mmdb/a.jpg?imageMogr2/thumbnail/2500x2500%3E@128w_180h", candidates[0].url)
        assertEquals("三体", candidates[1].title)
        assertNull(candidates[1].year)
        assertEquals("https://p0.pipi.cn/mmdb/b.jpg?x=1&y=2", candidates[1].url)
    }

    @Test
    fun `解析爱奇艺搜索结果并升级大尺寸 jpg 海报`() {
        val json = """
            {"data":{"templates":[
              {"template":103,"albumInfo":{"title":"流浪地球2","img":"https://pic9.iqiyipic.com/image/x/v_1_260_360.avif","channel":"电影,1","duration":6251000,"tags":[{"text":"科幻"}],"year":{"key":"年份","value":"2023"},"rating":9.0}},
              {"template":108,"albumInfo":{"title":"流浪地球2预告","img":"https://pic9.iqiyipic.com/image/y.avif","channel":"片花,10","year":{"key":"年份","value":"2023"}}}
            ]}}
        """.trimIndent()

        val candidates = IqiyiVideoSearch.parse(json)

        assertEquals(1, candidates.size)
        assertEquals("流浪地球2", candidates.single().title)
        assertEquals(2023, candidates.single().year)
        assertEquals("https://pic9.iqiyipic.com/image/x/v_1_1200_1600.jpg", candidates.single().url)
        // 电影条目带回毫秒总时长，用于排除同名旧片。
        assertEquals(104, candidates.single().durationMinutes)
    }

    @Test
    fun `解析 B 站番剧影视结果与指纹 Cookie`() {
        val json = """
            {"code":0,"data":{"result":[
              {"type":"media_ft","title":"\u003cem class=\"keyword\"\u003e流浪地球2\u003c/em\u003e","org_title":"\u003cem class=\"keyword\"\u003eThe Wandering Earth II\u003c/em\u003e","season_type_name":"电影","pubtime":1672502400,"cover":"http://i0.hdslb.com/bfs/bangumi/image/a.png","eps":[{"cover":"https://i0.hdslb.com/bfs/bangumi/image/ignore.jpg"}]},
              {"type":"media_ft","title":"无关视频","season_type_name":"娱乐","pubtime":1672502400,"cover":"https://i0.hdslb.com/bfs/bangumi/image/b.png"}
            ]}}
        """.trimIndent()

        val candidates = BilibiliVideoSearch.parse(json)

        assertEquals(1, candidates.size)
        assertEquals("流浪地球2", candidates.single().title)
        assertEquals("The Wandering Earth II", candidates.single().altTitle)
        assertEquals(2023, candidates.single().year)
        assertEquals("https://i0.hdslb.com/bfs/bangumi/image/a.png", candidates.single().url)
        assertEquals(
            "buvid3=abc; buvid4=def",
            BilibiliVideoSearch.parseCookie("""{"code":0,"data":{"b_3":"abc","b_4":"def"}}"""),
        )
        assertTrue(BilibiliVideoSearch.parse("""{"code":-412,"message":"request was banned"}""").isEmpty())
    }

    @Test
    fun `解析优酷搜索结果并过滤非影视内容`() {
        val json = """
            {"pageComponentList":[
              {"data":{"commonData":{"feature":"2030 · 电影 · 中国","sourceImg":"http://r1.ykimg.com/05100000placeholder","posterDTO":{"vThumbUrl":"http://r1.ykimg.com/0526000064old"},"titleDTO":{"displayName":"三体"}}}},
              {"data":{"commonData":{"feature":"2023 · 电视剧 · 中国 · 共30集","sourceImg":"http://youku-search-console.youku.com/1606","posterDTO":{"vThumbUrl":"http://r1.ykimg.com/0526000064new"},"titleDTO":{"displayName":"三体"}}}},
              {"data":{"commonData":{"feature":"2024 · 娱乐 · 中国","posterDTO":{"vThumbUrl":"http://r1.ykimg.com/0526000064clip"},"titleDTO":{"displayName":"三体花絮"}}}}
            ]}
        """.trimIndent()

        val candidates = YoukuVideoSearch.parse(json)

        assertEquals(2, candidates.size)
        assertEquals("三体", candidates[0].title)
        assertEquals(2030, candidates[0].year)
        assertEquals("https://r1.ykimg.com/0526000064old", candidates[0].url)
        assertEquals(2023, candidates[1].year)
        assertEquals("https://r1.ykimg.com/0526000064new", candidates[1].url)
    }

    @Test
    fun `多站候选按片名年份与一致性排序并拒绝无关图片`() {
        val request = CoverRequest(title = "三体", year = 2023)
        val ranked = CoverMatcher.rank(
            listOf(
                CoverCandidate("三体", 2030, "https://img.example.com/2030.jpg", source = "youku"),
                CoverCandidate("三体与刘慈欣", 2015, "https://img.example.com/doc.jpg", source = "douban"),
                CoverCandidate("三体", 2023, "https://img.example.com/maoyan.jpg", source = "maoyan"),
                CoverCandidate("三体", 2023, "https://img.example.com/iqiyi.jpg", source = "iqiyi"),
                CoverCandidate("无关图片", 2023, "https://img.example.com/random.jpg", source = "youku"),
            ),
            request,
        )

        assertEquals(
            listOf(
                "https://img.example.com/maoyan.jpg",
                "https://img.example.com/iqiyi.jpg",
            ),
            ranked.map { it.url },
        )
        assertTrue(ranked.none { it.url.contains("random") || it.url.contains("doc") || it.url.contains("2030") })
    }

    @Test
    fun `未提供年份时由多站一致结果决定同名作品`() {
        val request = CoverRequest(title = "三体", year = null)
        val ranked = CoverMatcher.rank(
            listOf(
                CoverCandidate("三体", 2030, "https://img.example.com/2030.jpg", source = "youku"),
                CoverCandidate("三体", 2023, "https://img.example.com/maoyan.jpg", source = "maoyan"),
                CoverCandidate("三体", 2023, "https://img.example.com/iqiyi.jpg", source = "iqiyi"),
                CoverCandidate("三体", 2022, "https://img.example.com/bilibili.jpg", source = "bilibili"),
            ),
            request,
        )

        assertEquals(2023, ranked.first().year)
        assertEquals("https://img.example.com/maoyan.jpg", ranked.first().url)
    }

    @Test
    fun `支持别名与去季号片名匹配`() {
        val aliasRequest = CoverRequest(
            title = "流浪地球2",
            year = 2023,
            aliases = listOf("The Wandering Earth II"),
        )
        assertEquals(
            9,
            CoverMatcher.titleStrength(
                CoverCandidate("The Wandering Earth Ⅱ", 2023, "https://img.example.com/a.jpg"),
                aliasRequest,
            ),
        )

        val seasonRequest = CoverRequest(title = "三体 第二季", year = 2024)
        val ranked = CoverMatcher.rank(
            listOf(CoverCandidate("三体", 2024, "https://img.example.com/season.jpg")),
            seasonRequest,
        )
        assertEquals(listOf("https://img.example.com/season.jpg"), ranked.map { it.url })
    }

    @Test
    fun `英文片名忽略重音连接符与上下分部后缀`() {
        assertEquals("jokerfolieadeux", CoverMatcher.normalizeTitle("Joker: Folie à Deux"))
        assertEquals("deadpoolandwolverine", CoverMatcher.normalizeTitle("Deadpool & Wolverine"))
        assertEquals("amelie", CoverMatcher.normalizeTitle("Amélie"))
        assertEquals("灿烂人生", CoverMatcher.baseTitle("灿烂人生 上"))
        assertEquals("灿烂人生", CoverMatcher.baseTitle("灿烂人生（下）"))
        // 非分部语义的“上”不应被误删。
        assertEquals("云上", CoverMatcher.baseTitle("云上"))
        assertEquals(
            10,
            CoverMatcher.titleStrength(
                CoverCandidate("Deadpool & Wolverine", 2024, "https://img.example.com/a.jpg"),
                CoverRequest("Deadpool and Wolverine", year = 2024),
            ),
        )
    }

    @Test
    fun `等长一字之差的汉字片名按近似匹配给 8 分`() {
        assertEquals(
            8,
            CoverMatcher.titleStrength(
                CoverCandidate("捕风追影", 2025, "https://img.example.com/new.jpg"),
                CoverRequest("捕风捉影"),
            ),
        )
        assertTrue(CoverMatcher.isNearTitle("捕风捉影", "捕风追影"))
        assertTrue(CoverMatcher.isNearTitle("这杀手不太冷静", "这个杀手不太冷静"))
        assertFalse(CoverMatcher.isNearTitle("捕风捉影", "捕风追影记"))
        assertFalse(CoverMatcher.isNearTitle("流浪地球", "流浪地球2"))
        assertFalse(CoverMatcher.isNearTitle("捕风捉影", "捕风捉影"))
        // 数字等差不算近似片名，避免同名系列误判。
        assertEquals(
            0,
            CoverMatcher.titleStrength(
                CoverCandidate("流浪地球1", 2019, "https://img.example.com/a.jpg"),
                CoverRequest("流浪地球2"),
            ),
        )
    }

    @Test
    fun `解析时长文本并按分钟容差校验`() {
        assertEquals(141, CoverMatcher.parseDurationMinutes("141分钟"))
        assertEquals(143, CoverMatcher.parseDurationMinutes("2小时23分钟"))
        assertNull(CoverMatcher.parseDurationMinutes(null))
        assertEquals(true, CoverMatcher.durationStatus(141, "141分钟"))
        assertEquals(false, CoverMatcher.durationStatus(141, "116分钟"))
        assertNull(CoverMatcher.durationStatus(null, "141分钟"))
        assertNull(CoverMatcher.durationStatus(141, null))
        assertEquals(
            CoverRequest(title = "捕风捉影", durationMinutes = 141),
            CoverQuery.fromTitle("捕风捉影.mkv", durationMs = 8_505_423L),
        )
    }

    @Test
    fun `同名旧片按时长剔除并连带排除其他站点条目`() {
        val request = CoverRequest(title = "捕风捉影", durationMinutes = 141)
        val ranked = CoverMatcher.rank(
            listOf(
                CoverCandidate(
                    "捕风捉影", 2005, "https://img.example.com/iqiyi-old.jpg",
                    source = "iqiyi", durationMinutes = 116,
                ),
                CoverCandidate("捕风捉影", 2005, "https://img.example.com/youku-old.jpg", source = "youku"),
                CoverCandidate("捕风捉影", 2005, "https://img.example.com/maoyan-old.jpg", source = "maoyan"),
                CoverCandidate("捕风追影", 2025, "https://img.example.com/douban-new.jpg", source = "douban"),
            ),
            request,
        )

        // 爱奇艺条目 116 分钟与本地 141 分钟冲突，判为同名旧片；优酷/猫眼的同名同片条目一并排除。
        assertEquals(listOf("https://img.example.com/douban-new.jpg"), ranked.map { it.url })
    }

    @Test
    fun `片名自带年份的剧集按完整片名匹配且年份不参与冲突`() {
        val request = CoverQuery.fromTitle("Reply.1988.E01.Bluray.1080p.HEVC.10bit.AC3-ENL@FRDS")!!
        assertEquals("Reply", request.title)
        assertEquals(1988, request.year)
        assertEquals(1, request.episode)
        assertTrue(CoverMatcher.matchesTitleWithYear("Reply 1988", request))
        assertEquals(CoverMatcher.MATCH_EXACT, CoverMatcher.matchLevel("Reply 1988", request))
        assertEquals(
            10,
            CoverMatcher.titleStrength(CoverCandidate("Reply 1988", 2015, "https://img.example.com/a.jpg"), request),
        )
        assertEquals(
            0,
            CoverMatcher.yearStrength(CoverCandidate("Reply 1988", 2015, "https://img.example.com/a.jpg"), request),
        )
        // 同名电影（片名不含年份）仍按年份冲突处理，避免误配同名电影。
        assertEquals(
            CoverMatcher.MATCH_EXACT,
            CoverMatcher.matchLevel("Reply", request),
        )
        assertEquals(-6, CoverMatcher.yearStrength(CoverCandidate("Reply", 2022, "https://img.example.com/b.jpg"), request))

        val chinese = CoverQuery.fromTitle("请回答.1988.第10集.mp4")!!
        assertEquals("请回答", chinese.title)
        assertEquals(1988, chinese.year)
        assertEquals(10, chinese.episode)
        assertEquals(CoverMatcher.MATCH_EXACT, CoverMatcher.matchLevel("请回答1988", chinese))
        assertEquals(
            10,
            CoverMatcher.titleStrength(CoverCandidate("请回答1988", 2015, "https://img.example.com/c.jpg"), chinese),
        )
        assertEquals(
            0,
            CoverMatcher.yearStrength(CoverCandidate("请回答1988", 2015, "https://img.example.com/c.jpg"), chinese),
        )
    }

    @Test
    fun `搜索地址对中文检索词编码`() {
        val encoded = "%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%832"
        val douban = DoubanMovieSearch.searchUrl("流浪地球2")
        assertTrue(douban.contains("rexxar/api/v2/search/subjects?q="))
        assertTrue(douban.contains(encoded))
        assertTrue(DoubanMovieSearch.movieSearchUrl("流浪地球2").contains("rexxar/api/v2/search/movie?q="))
        assertTrue(DoubanMovieSearch.movieSearchUrl("流浪地球2").contains(encoded))
        assertTrue(DoubanMovieSearch.suggestUrl("流浪地球2").contains(encoded))
        assertTrue(DoubanMovieSearch.mobileSearchUrl("流浪地球2").contains(encoded))
        assertTrue(MaoyanMovieSearch.searchUrl("流浪地球2").contains(encoded))
        assertTrue(IqiyiVideoSearch.searchUrl("流浪地球2").contains(encoded))
        assertTrue(BilibiliVideoSearch.searchUrl("流浪地球2", BilibiliVideoSearch.TYPE_FILM).contains(encoded))
        assertTrue(YoukuVideoSearch.searchUrl("流浪地球2").contains(encoded))
    }
}
