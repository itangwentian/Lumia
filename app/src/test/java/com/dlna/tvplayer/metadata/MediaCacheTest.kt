package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun cache() = MediaCache(tempFolder.newFolder("media_cache"))

    @Test
    fun `封面字节写入后可从磁盘命中`() {
        val cache = cache()
        val bytes = byteArrayOf(1, 2, 3, 4, 5)

        assertTrue(cache.writeCover("url:https://a/1.jpg", bytes))
        assertArrayEquals(bytes, cache.readCover("url:https://a/1.jpg"))
        assertNull(cache.readCover("url:https://a/2.jpg"))
        assertTrue(!cache.writeCover("empty", ByteArray(0)))
    }

    @Test
    fun `元数据JSON往返保持全部字段`() {
        val cache = cache()
        val meta = MediaMetadata(
            key = "流浪地球2#2023",
            title = "流浪地球2",
            aliases = listOf("The Wandering Earth II"),
            year = 2023,
            coverUrl = "https://img1.doubanio.com/p1.jpg",
            intro = "太阳即将毁灭。",
            rating = 8.3,
            ratingCount = 1234567,
            genres = listOf("科幻", "冒险"),
            directors = listOf("郭帆"),
            actors = listOf("吴京", "刘德华"),
            countries = listOf("中国大陆"),
            pubdate = "2023-01-22",
            durations = "173分钟",
            doubanId = "35267208",
            reviews = listOf(
                MediaReview(author = "影迷A", content = "非常震撼", stars = 4, votes = 321, time = "2023-01-22"),
            ),
            fetchedAt = 1_700_000_000_000L,
            found = true,
        )

        assertTrue(cache.writeMeta(meta))
        assertEquals(meta, cache.readMeta(meta.key))
    }

    @Test
    fun `负缓存条目标记为未找到`() {
        val cache = cache()
        val failure = MediaMetadata.failure("未知电影#", "未知电影", null, 123L)

        assertTrue(cache.writeMeta(failure))
        val loaded = cache.readMeta("未知电影#")
        assertNotNull(loaded)
        assertEquals(false, loaded!!.found)
        assertEquals(123L, loaded.fetchedAt)
        assertNull(cache.readMeta("其他#"))
    }

    @Test
    fun `清空缓存后封面与元数据均不再命中`() {
        val cache = cache()
        cache.writeCover("url:x", byteArrayOf(9, 8, 7))
        cache.writeMeta(
            MediaMetadata(key = "x#", title = "x", coverUrl = "https://a/x.jpg", intro = "i", found = true),
        )

        cache.clear()

        assertNull(cache.readCover("url:x"))
        assertNull(cache.readMeta("x#"))
    }

    @Test
    fun `按保留键裁剪缓存只删除未保留的封面与元数据`() {
        val cache = cache()
        val keepMeta = MediaMetadata(key = "v2:保留#", title = "保留", coverUrl = "https://a/keep.jpg", found = true)
        val dropMeta = MediaMetadata(key = "v2:清除#", title = "清除", coverUrl = "https://a/drop.jpg", found = true)
        cache.writeCover("url:https://a/keep.jpg", byteArrayOf(1))
        cache.writeCover("online:v2:保留#", byteArrayOf(2))
        cache.writeCover("online:v2:清除#", byteArrayOf(3))
        cache.writeMeta(keepMeta)
        cache.writeMeta(dropMeta)

        cache.prune(setOf(keepMeta.key), setOf("url:https://a/keep.jpg", "online:${keepMeta.key}"))

        assertEquals(keepMeta, cache.readMeta(keepMeta.key))
        assertNull(cache.readMeta(dropMeta.key))
        assertNotNull(cache.readCover("url:https://a/keep.jpg"))
        assertNotNull(cache.readCover("online:${keepMeta.key}"))
        assertNull(cache.readCover("online:${dropMeta.key}"))
        assertEquals(listOf(keepMeta), cache.readAllMeta())
    }

    @Test
    fun `更新时保留豆瓣完全匹配项并清除失败与非豆瓣项`() {
        val cache = cache()
        val confirmedRequest = CoverRequest("捕风追影")
        val doubanUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg"
        val confirmed = MediaMetadata(
            key = confirmedRequest.cacheKey,
            title = "捕风追影",
            year = 2025,
            coverUrl = doubanUrl,
            intro = "澳门司警重组跟踪队。",
            reviews = listOf(MediaReview(author = "影迷", content = "好看")),
            doubanId = "36600459",
            found = true,
        )
        val fallbackRequest = CoverRequest("流浪地球2", year = 2023)
        val fallback = MediaMetadata(
            key = fallbackRequest.cacheKey,
            title = "流浪地球2",
            year = 2023,
            coverUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2886492021.jpg",
            intro = "太阳即将毁灭。",
            reviews = listOf(MediaReview(content = "震撼")),
            doubanId = null,
            found = true,
        )
        val failureRequest = CoverRequest("未知电影")
        val failure = MediaMetadata.failure(failureRequest.cacheKey, "未知电影", null, 123L)
        listOf(confirmed, fallback, failure).forEach { cache.writeMeta(it) }
        cache.writeCover("url:$doubanUrl", byteArrayOf(4))
        cache.writeCover("online:${confirmedRequest.cacheKey}", byteArrayOf(4))
        cache.writeCover("online:${fallbackRequest.cacheKey}", byteArrayOf(5))
        cache.writeCover("online:${failureRequest.cacheKey}", byteArrayOf(6))
        cache.writeCover("url:https://dlna.local/art.jpg", byteArrayOf(7))
        val repository = MediaMetadataRepository(cache)

        repository.clearUnstable(listOf(confirmedRequest, fallbackRequest, failureRequest))

        assertEquals(confirmed, cache.readMeta(confirmedRequest.cacheKey))
        assertNotNull(cache.readCover("url:$doubanUrl"))
        assertNotNull(cache.readCover("online:${confirmedRequest.cacheKey}"))
        assertNull(cache.readMeta(fallbackRequest.cacheKey))
        assertNull(cache.readMeta(failureRequest.cacheKey))
        assertNull(cache.readCover("online:${fallbackRequest.cacheKey}"))
        assertNull(cache.readCover("online:${failureRequest.cacheKey}"))
        assertNull(cache.readCover("url:https://dlna.local/art.jpg"))
    }

    @Test
    fun `确认项缺少豆瓣封面字节时清除旧兜底封面但保留元数据`() {
        val cache = cache()
        val request = CoverRequest("捕风追影")
        val confirmed = MediaMetadata(
            key = request.cacheKey,
            title = "捕风追影",
            year = 2025,
            coverUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg",
            intro = "简介",
            reviews = listOf(MediaReview(content = "短评")),
            doubanId = "36600459",
            found = true,
        )
        cache.writeMeta(confirmed)
        cache.writeCover("online:${request.cacheKey}", byteArrayOf(9))

        MediaMetadataRepository(cache).clearUnstable(listOf(request))

        assertEquals(confirmed, cache.readMeta(request.cacheKey))
        assertNull(cache.readCover("online:${request.cacheKey}"))
    }

    @Test
    fun `豆瓣完全匹配要求片名精确且年份一致`() {
        val meta = MediaMetadata(
            key = "v2:捕风追影#",
            title = "捕风追影",
            year = 2025,
            coverUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg",
            intro = "简介",
            reviews = listOf(MediaReview(content = "短评")),
            doubanId = "36600459",
            found = true,
        )

        assertTrue(meta.isConfirmedExactMatch(CoverRequest("捕风追影")))
        assertTrue(meta.isConfirmedExactMatch(CoverRequest("捕风追影", year = 2025)))
        assertTrue(meta.isConfirmedExactMatch(CoverRequest("The Shadow's Edge", aliases = listOf("捕风追影"))))
        assertTrue(!meta.isConfirmedExactMatch(CoverRequest("捕风追影", year = 2024)))
        assertTrue(!meta.isConfirmedExactMatch(CoverRequest("捕风捉影")))
        assertTrue(!meta.copy(doubanId = null).isConfirmedExactMatch(CoverRequest("捕风追影")))
        assertTrue(!meta.copy(intro = null).isConfirmedExactMatch(CoverRequest("捕风追影")))
        assertTrue(!meta.copy(found = false).isConfirmedExactMatch(CoverRequest("捕风追影")))
    }

    @Test
    fun `缓存中串片的旧元数据不会命中当前请求`() {
        val cache = cache()
        val request = CoverRequest("捕风追影", year = 2025)
        val noYearRequest = CoverRequest("捕风追影")
        val wrong = MediaMetadata(
            key = request.cacheKey,
            title = "捕风捉影",
            year = 2005,
            coverUrl = "https://img1.doubanio.com/wrong.jpg",
            intro = "2005 年美国俄罗斯电影",
            doubanId = "1300000",
            found = true,
        )
        cache.writeMeta(wrong)
        cache.writeMeta(wrong.copy(key = noYearRequest.cacheKey))
        val repository = MediaMetadataRepository(cache)

        assertNull(repository.peek(request))
        assertNull(repository.peek(noYearRequest))

        val right = wrong.copy(title = "捕风追影", year = 2025)
        cache.writeMeta(right)
        cache.writeMeta(right.copy(key = noYearRequest.cacheKey))
        assertEquals(right, repository.peek(request))
        assertEquals(right.copy(key = noYearRequest.cacheKey), repository.peek(noYearRequest))
    }

    @Test
    fun `近似片名元数据需请求时长吻合才命中缓存`() {
        val cache = cache()
        val matchedRequest = CoverRequest("捕风捉影", durationMinutes = 141)
        val mismatchRequest = CoverRequest("捕风捉影", durationMinutes = 160)
        val noDurationRequest = CoverRequest("捕风捉影")
        val meta = MediaMetadata(
            key = matchedRequest.cacheKey,
            title = "捕风追影",
            year = 2025,
            coverUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2924069675.jpg",
            intro = "简介",
            durations = "141分钟",
            doubanId = "36600459",
            found = true,
        )
        cache.writeMeta(meta)
        val repository = MediaMetadataRepository(cache)

        assertEquals(meta, repository.peek(matchedRequest))
        assertNull(repository.peek(mismatchRequest))
        assertNull(repository.peek(noDurationRequest))
    }

    @Test
    fun `外文文件名通过元数据原名或又名命中本地化标题`() {
        val cache = cache()
        val request = CoverRequest("Zootopia", year = 2016, durationMinutes = 109)
        val meta = MediaMetadata(
            key = request.cacheKey,
            title = "疯狂动物城",
            aliases = listOf("Zootopia", "优兽大都会"),
            year = 2016,
            coverUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2315672647.jpg",
            intro = "简介",
            rating = 9.2,
            durations = "109分钟",
            doubanId = "25662329",
            reviews = listOf(MediaReview(content = "短评")),
            found = true,
        )
        cache.writeMeta(meta)
        val repository = MediaMetadataRepository(cache)

        assertEquals(meta, repository.peek(request))
        assertTrue(meta.isDetailReady())
        assertTrue(meta.isConfirmedExactMatch(request))
        assertTrue(!meta.copy(aliases = emptyList()).isConfirmedExactMatch(request))
    }

    @Test
    fun `旧缓存外文片名与本地化片名语言不同且时长吻合时可命中`() {
        val request = CoverRequest("Zootopia", year = 2016, durationMinutes = 109)
        val legacy = MediaMetadata(
            key = request.cacheKey,
            title = "疯狂动物城",
            year = 2016,
            coverUrl = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/p2315672647.jpg",
            intro = "简介",
            durations = "109分钟",
            doubanId = "25662329",
            found = true,
        )

        assertTrue(legacy.isAccurateForRequest(request))
        assertTrue(!legacy.copy(doubanId = null).isAccurateForRequest(request))
        assertTrue(!legacy.copy(durations = "90分钟").isAccurateForRequest(request))
        // 同语言片名不一致仍视为串片，不能靠跨语言兜底放行。
        assertTrue(
            !legacy.isAccurateForRequest(
                CoverRequest("流浪地球", year = 2016, durationMinutes = 109),
            ),
        )
    }
}
