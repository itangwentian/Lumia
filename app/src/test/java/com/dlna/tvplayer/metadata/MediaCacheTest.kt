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
    fun `旧版本缓存键迁移为稳定键后仍可读并清理旧文件`() {
        val cache = cache()
        val legacyKey = "v12:捕风追影#2025"
        val stableKey = "捕风追影#2025"
        assertTrue(
            cache.writeMeta(
                MediaMetadata(key = legacyKey, title = "捕风追影", year = 2025, intro = "旧简介", found = true),
            ),
        )
        assertTrue(cache.writeCover("online:$legacyKey", byteArrayOf(1, 2, 3)))

        val migrated = cache.readMeta(stableKey)

        assertNotNull(migrated)
        assertEquals(stableKey, migrated!!.key)
        assertEquals("旧简介", migrated.intro)
        assertArrayEquals(byteArrayOf(1, 2, 3), cache.readCover("online:$stableKey"))
        val metaDir = java.io.File(tempFolder.root, "media_cache/meta")
        val coverDir = java.io.File(tempFolder.root, "media_cache/covers")
        assertEquals(1, metaDir.listFiles().orEmpty().count { it.name.endsWith(".json") })
        assertEquals(1, coverDir.listFiles().orEmpty().size)
    }

    @Test
    fun `迁移目标写入失败时保留旧文件并在下次重试`() {
        val cache = cache()
        val legacyKey = "v12:测试片#2020"
        val stableKey = "测试片#2020"
        assertTrue(cache.writeMeta(MediaMetadata(key = legacyKey, title = "测试片", intro = "旧数据", found = true)))
        // 用同名目录占住临时文件路径，模拟写入失败。
        val target = java.io.File(java.io.File(tempFolder.root, "media_cache/meta"), fileNameOf(stableKey) + ".json.tmp")
        assertTrue(target.mkdirs())

        val first = cache.readMeta(stableKey)

        assertNotNull(first)
        assertEquals("旧数据", first!!.intro)
        val legacyFiles = java.io.File(tempFolder.root, "media_cache/meta").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }
        assertEquals(1, legacyFiles.size)

        // 移除占位目录后再次读取即可完成迁移。
        assertTrue(target.delete())
        assertEquals(stableKey, cache.readMeta(stableKey)?.key)
        assertTrue(java.io.File(tempFolder.root, "media_cache/meta").listFiles().orEmpty().any { it.name.endsWith(".json") })
    }

    @Test
    fun `同一片名有多个旧版本时优先迁移最近写入的一条`() {
        val cache = cache()
        val metaDir = java.io.File(tempFolder.root, "media_cache/meta").apply { mkdirs() }
        assertTrue(
            cache.writeMeta(MediaMetadata(key = "v11:多版本#2021", title = "多版本", intro = "旧", found = true)),
        )
        java.io.File(metaDir, fileNameOf("v11:多版本#2021") + ".json").setLastModified(1_000L)
        assertTrue(
            cache.writeMeta(MediaMetadata(key = "v12:多版本#2021", title = "多版本", intro = "新", found = true)),
        )

        assertEquals("新", cache.readMeta("多版本#2021")?.intro)
    }

    private fun fileNameOf(key: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (byte in digest) append("%02x".format(byte.toInt() and 0xFF))
        }
        return hex.take(40)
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
    fun `片名自带年份的剧集缓存接受正确剧集并淘汰误配的同名电影`() {
        val request = CoverRequest("Reply", year = 1988, episode = 1)
        val wrongMovie = MediaMetadata(
            key = request.cacheKey,
            title = "Reply",
            year = 2022,
            tmdbId = 929303,
            tmdbType = "movie",
            found = true,
        )
        val correctSeries = MediaMetadata(
            key = request.cacheKey,
            title = "请回答1988",
            aliases = listOf("응답하라 1988", "Reply 1988"),
            year = 2015,
            tmdbId = 64010,
            tmdbType = "tv",
            found = true,
        )

        assertTrue(!wrongMovie.isAccurateForRequest(request))
        assertTrue(correctSeries.isAccurateForRequest(request))
        val chineseRequest = CoverRequest("请回答", year = 1988, episode = 10)
        assertTrue(correctSeries.isAccurateForRequest(chineseRequest))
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
