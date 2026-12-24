package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetadataCandidateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeCandidateFetcher : MetadataFetcher {
        var basicCalls = 0
        var candidateCalls = 0
        var candidateMeta: MediaMetadata? = null
        val candidates = mutableListOf<MetadataCandidate>()

        override suspend fun fetchBasicDetailed(request: CoverRequest): MetadataFetchResult {
            basicCalls++
            return MetadataFetchResult.noMatch()
        }

        override suspend fun fetchAdditionalReviews(meta: MediaMetadata, request: CoverRequest?): ReviewFetchResult? = null

        override suspend fun fetchMoreReviews(
            meta: MediaMetadata,
            request: CoverRequest?,
            doubanStart: Int,
            maoyanOffset: Int,
        ): ReviewFetchResult? = null

        override suspend fun searchCandidates(request: CoverRequest): List<MetadataCandidate> = candidates

        override suspend fun fetchCandidate(request: CoverRequest, candidate: MetadataCandidate): MediaMetadata? {
            candidateCalls++
            return candidateMeta
        }
    }

    private fun pinnedMeta(title: String, year: Int, coverUrl: String = "https://img/poster.jpg") = MediaMetadata(
        key = "ignored",
        title = title,
        year = year,
        coverUrl = coverUrl,
        intro = "简介",
        found = true,
        fetchedAt = 1L,
        pinned = true,
    )

    @Test
    fun `菜单文案展示片名英文名与年份`() {
        val film = MetadataCandidate(
            title = "录取通知",
            originalTitle = "Accepted",
            year = 2006,
            doubanId = "1815638",
            tmdbId = 9788,
            tmdbType = "movie",
        )
        assertEquals("《录取通知》（Accepted） 2006", film.displayLabel())

        val sameName = MetadataCandidate(title = "Accepted", originalTitle = "Accepted", year = 2022)
        assertEquals("《Accepted》 2022", sameName.displayLabel())
    }

    @Test
    fun `跨来源同名同年合并而不同年份的纪录片不合并`() {
        val douban = listOf(
            MetadataCandidate("录取通知", "Accepted", 2006, doubanId = "1815638", rank = 1005.0),
            MetadataCandidate("Accepted", null, 2022, doubanId = "35447496", rank = 1000.0),
        )
        val tmdb = listOf(
            MetadataCandidate("录取通知", "Accepted", 2006, tmdbId = 9788, tmdbType = "movie", rank = 1004.5),
            MetadataCandidate("Accepted", null, 2022, tmdbId = 821516, tmdbType = "movie", rank = 1000.2),
        )

        val merged = MetadataCandidateMerger.merge(douban, tmdb)

        assertEquals(2, merged.size)
        val first = merged[0]
        assertEquals("录取通知", first.title)
        assertEquals("Accepted", first.originalTitle)
        assertEquals(2006, first.year)
        assertEquals("1815638", first.doubanId)
        assertEquals(9788, first.tmdbId)
        val second = merged[1]
        assertEquals("Accepted", second.title)
        assertEquals(2022, second.year)
        assertEquals("35447496", second.doubanId)
        assertEquals(821516, second.tmdbId)
    }

    @Test
    fun `用户选定候选后固定缓存且不再被自动抓取或强制刷新覆盖`() = runBlocking {
        val fetcher = FakeCandidateFetcher()
        val cache = MediaCache(tempFolder.newFolder("media_cache"))
        val repository = MediaMetadataRepository(cache = cache, fetcher = fetcher, clock = { 10L })
        // 文件名带错误年份 2022，用户手动选定 2006 年的《录取通知》后固定使用该结果。
        val request = CoverRequest("Accepted", year = 2022, durationMinutes = 93)
        val chosen = MetadataCandidate(
            title = "录取通知",
            originalTitle = "Accepted",
            year = 2006,
            doubanId = "1815638",
            tmdbId = 9788,
            tmdbType = "movie",
        )
        fetcher.candidateMeta = MediaMetadata(
            key = request.cacheKey,
            title = "录取通知",
            aliases = listOf("Accepted"),
            year = 2006,
            coverUrl = "https://img/accepted-2006.jpg",
            intro = "两个高中毕业生创办假大学",
            found = true,
            fetchedAt = 10L,
        )

        val applied = repository.applyCandidate(request, chosen)
        assertNotNull(applied)
        assertTrue(applied!!.pinned)
        assertTrue(cache.readMeta(request.cacheKey)?.pinned == true)

        // 固定后即使文件名/年份与所选影片不一致也允许命中，且不再触发自动补全。
        val peeked = repository.peek(request)
        assertEquals("录取通知", peeked?.title)
        assertFalse(repository.needsFetch(request, hasLocalCover = true))
        assertFalse(repository.fetchIfMissing(request, hasLocalCover = true))

        // 自动获取与旧的强制刷新都不能覆盖固定结果。
        repository.getOrFetch(request)
        repository.refresh(request)
        assertEquals("录取通知", repository.peek(request)?.title)
        assertEquals(0, fetcher.basicCalls)

        // 用户再次手动选择时允许替换固定结果。
        val next = chosen.copy(title = "Accepted", originalTitle = null, year = 2022, doubanId = "35447496", tmdbId = 821516)
        fetcher.candidateMeta = MediaMetadata(
            key = request.cacheKey,
            title = "Accepted",
            year = 2022,
            coverUrl = "https://img/accepted-2022.jpg",
            found = true,
            fetchedAt = 20L,
        )
        val replaced = repository.applyCandidate(request, next)
        assertEquals("Accepted", replaced?.title)
        assertEquals(2022, repository.peek(request)?.year)
        assertEquals(2, fetcher.candidateCalls)
    }

    @Test
    fun `候选抓取失败保留原有缓存`() = runBlocking {
        val fetcher = FakeCandidateFetcher()
        val cache = MediaCache(tempFolder.newFolder("media_cache"))
        val repository = MediaMetadataRepository(cache = cache, fetcher = fetcher, clock = { 10L })
        val request = CoverRequest("Accepted")
        fetcher.candidateMeta = pinnedMeta("录取通知", 2006)
        val first = repository.applyCandidate(
            request,
            MetadataCandidate("录取通知", "Accepted", 2006, doubanId = "1815638"),
        )
        assertNotNull(first)

        fetcher.candidateMeta = null
        val failed = repository.applyCandidate(request, MetadataCandidate("Accepted", null, 2022))
        assertNull(failed)
        assertEquals("录取通知", repository.peek(request)?.title)
    }
}
