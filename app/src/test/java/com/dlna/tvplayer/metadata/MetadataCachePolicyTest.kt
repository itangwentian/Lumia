package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.cover.sha256Hex
import com.dlna.tvplayer.data.CacheMissStore
import com.dlna.tvplayer.ui.home.CoverRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MetadataCachePolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeMissStore : CacheMissStore {
        val counts = LinkedHashMap<String, Int>()
        var scans = 0

        override fun increment(titleKey: String, now: Long): Int {
            val next = (counts[titleKey] ?: 0) + 1
            counts[titleKey] = next
            return next
        }

        override fun reset(titleKey: String) {
            counts.remove(titleKey)
        }

        override fun count(titleKey: String): Int = counts[titleKey] ?: 0

        override fun keysAtLeast(threshold: Int): List<String> {
            scans++
            return counts.filterValues { it >= threshold }.keys.toList()
        }

        override fun delete(titleKey: String) {
            counts.remove(titleKey)
        }
    }

    private class SlowMissStore : CacheMissStore {
        private val delegate = FakeMissStore()
        val started = CountDownLatch(1)
        var scans = 0

        override fun increment(titleKey: String, now: Long): Int = delegate.increment(titleKey, now)
        override fun reset(titleKey: String) = delegate.reset(titleKey)
        override fun count(titleKey: String): Int = delegate.count(titleKey)

        override fun keysAtLeast(threshold: Int): List<String> {
            scans++
            started.countDown()
            Thread.sleep(60)
            return delegate.keysAtLeast(threshold)
        }

        override fun delete(titleKey: String) = delegate.delete(titleKey)

        fun seed(titleKey: String, count: Int) {
            repeat(count) { delegate.increment(titleKey, 0L) }
        }
    }

    private class FakeFetcher(var result: MetadataFetchResult) : MetadataFetcher {
        var calls = 0

        override suspend fun fetchBasicDetailed(request: CoverRequest): MetadataFetchResult {
            calls++
            return result
        }

        override suspend fun fetchAdditionalReviews(meta: MediaMetadata, request: CoverRequest?): ReviewFetchResult? = null

        override suspend fun fetchMoreReviews(
            meta: MediaMetadata,
            request: CoverRequest?,
            doubanStart: Int,
            maoyanOffset: Int,
        ): ReviewFetchResult? = null
    }

    private fun cache() = MediaCache(tempFolder.newFolder("media_cache"))

    private fun request(title: String = "捕风追影", year: Int? = 2025) = CoverRequest(title, year = year)

    @Test
    fun `连续未命中累加且成功匹配后归零`() {
        val store = FakeMissStore()
        val tracker = CacheMissTracker(store, threshold = 50, clock = { 1L })
        val key = request().cacheKey

        assertEquals(1, tracker.recordMiss(key))
        tracker.recordMiss(key)
        assertEquals(3, tracker.recordMiss(key))

        tracker.reset(key)
        assertEquals(0, tracker.count(key))

        // 同一持久化存储上重建跟踪器等价于进程重启，计数应保持一致。
        tracker.recordMiss(key)
        assertEquals(1, CacheMissTracker(store, threshold = 50).count(key))
    }

    @Test
    fun `达到阈值才触发清理回调`() {
        val store = FakeMissStore()
        var triggered = 0
        val tracker = CacheMissTracker(store, threshold = 50, clock = { 0L }, onThresholdReached = { triggered++ })
        val key = request().cacheKey

        repeat(49) { tracker.recordMiss(key) }
        assertEquals(0, triggered)

        tracker.recordMiss(key)
        assertEquals(1, triggered)
    }

    @Test
    fun `未达阈值不清理负缓存`() {
        val cache = cache()
        val store = FakeMissStore()
        val key = request("未知电影", null).cacheKey
        cache.writeMeta(MediaMetadata.failure(key, "未知电影", null, 1L))
        repeat(49) { store.increment(key, 1L) }

        val report = runBlocking { CacheMaintenance(cache, store).run() }

        assertNotNull(report)
        assertEquals(0, report!!.removed.size)
        assertNotNull(cache.readMeta(key))
    }

    @Test
    fun `达到阈值清理负缓存并重置计数`() {
        val cache = cache()
        val store = FakeMissStore()
        val key = request("未知电影", null).cacheKey
        cache.writeMeta(MediaMetadata.failure(key, "未知电影", null, 1L))
        repeat(50) { store.increment(key, 1L) }

        val report = runBlocking { CacheMaintenance(cache, store).run() }

        assertEquals(listOf(key), report!!.removed)
        assertNull(cache.readMeta(key))
        assertEquals(0, store.count(key))
    }

    @Test
    fun `已缓存在线封面视为成功匹配不被清理`() {
        val cache = cache()
        val store = FakeMissStore()
        val key = request("未知电影", null).cacheKey
        cache.writeMeta(MediaMetadata.failure(key, "未知电影", null, 1L))
        cache.writeCover("online:$key", byteArrayOf(9))
        repeat(50) { store.increment(key, 1L) }

        val report = runBlocking { CacheMaintenance(cache, store).run() }

        assertTrue(report!!.removed.isEmpty())
        assertNotNull(cache.readCover("online:$key"))
        assertEquals(0, store.count(key))
    }

    @Test
    fun `曾经成功匹配的条目满阈值仍保留并归零`() {
        val cache = cache()
        val store = FakeMissStore()
        val req = request()
        cache.writeMeta(
            MediaMetadata(
                key = req.cacheKey,
                title = "捕风追影",
                year = 2025,
                intro = "简介",
                coverUrl = "https://img/x.jpg",
                found = true,
            ),
        )
        repeat(60) { store.increment(req.cacheKey, 1L) }

        val report = runBlocking { CacheMaintenance(cache, store).run() }

        assertTrue(report!!.removed.isEmpty())
        assertNotNull(cache.readMeta(req.cacheKey))
        assertEquals(0, store.count(req.cacheKey))
    }

    @Test
    fun `并发触发清理时只执行一次`() {
        val cache = cache()
        val store = SlowMissStore()
        val key = request("未知电影", null).cacheKey
        cache.writeMeta(MediaMetadata.failure(key, "未知电影", null, 1L))
        store.seed(key, 50)
        val maintenance = CacheMaintenance(cache, store)

        val results = runBlocking {
            val first = async(Dispatchers.IO) { maintenance.run() }
            assertTrue(store.started.await(2, TimeUnit.SECONDS))
            val second = async(Dispatchers.IO) { maintenance.run() }
            listOf(first.await(), second.await())
        }

        assertEquals(1, results.count { it != null })
        assertEquals(1, store.scans)
    }

    @Test
    fun `清理日志只含键哈希与阈值不含片名与地址`() {
        val cache = cache()
        val store = FakeMissStore()
        val logs = ArrayList<String>()
        val req = request("秘密片名", 2025)
        cache.writeMeta(MediaMetadata.failure(req.cacheKey, "秘密片名", 2025, 1L))
        repeat(50) { store.increment(req.cacheKey, 1L) }

        val report = runBlocking {
            CacheMaintenance(cache, store, logger = { logs += it }).run()
        }

        assertEquals(listOf(req.cacheKey), report!!.removed)
        assertEquals(1, logs.size)
        val log = logs.single()
        assertTrue(log.contains("key=${sha256Hex(req.cacheKey).take(12)}"))
        assertTrue(log.contains("threshold=50"))
        assertFalse(log.contains("秘密片名"))
        assertFalse(log.contains("http"))
        assertFalse(log.contains(req.cacheKey))
    }

    @Test
    fun `临时网络故障时保留旧元数据与在线封面`() {
        val cache = cache()
        val req = request()
        val existing = MediaMetadata(
            key = req.cacheKey,
            title = "捕风追影",
            year = 2025,
            coverUrl = "https://img/x.jpg",
            intro = "旧简介",
            actors = listOf("演员"),
            found = true,
        )
        cache.writeMeta(existing)
        cache.writeCover("online:${req.cacheKey}", byteArrayOf(7))
        val store = FakeMissStore()
        val repository = MediaMetadataRepository(
            cache = cache,
            fetcher = FakeFetcher(MetadataFetchResult.transient()),
            clock = { 100L },
            missTracker = CacheMissTracker(store),
        )

        runBlocking { repository.refresh(req) }

        assertEquals(existing, cache.readMeta(req.cacheKey))
        assertArrayEquals(byteArrayOf(7), cache.readCover("online:${req.cacheKey}"))
        assertEquals(0, store.count(req.cacheKey))
    }

    @Test
    fun `无匹配时保留旧元数据与在线封面并计数`() {
        val cache = cache()
        val req = request()
        val existing = MediaMetadata(
            key = req.cacheKey,
            title = "捕风追影",
            year = 2025,
            coverUrl = "https://img/x.jpg",
            intro = "旧简介",
            actors = listOf("演员"),
            found = true,
        )
        cache.writeMeta(existing)
        cache.writeCover("online:${req.cacheKey}", byteArrayOf(7))
        val store = FakeMissStore()
        val fetcher = FakeFetcher(MetadataFetchResult.noMatch())
        val repository = MediaMetadataRepository(
            cache = cache,
            fetcher = fetcher,
            clock = { 100L },
            negativeTtlMs = 0L,
            missTracker = CacheMissTracker(store),
        )

        runBlocking { repository.refresh(req) }

        assertEquals(existing, cache.readMeta(req.cacheKey))
        assertArrayEquals(byteArrayOf(7), cache.readCover("online:${req.cacheKey}"))
        assertEquals(1, store.count(req.cacheKey))
    }

    @Test
    fun `临时网络故障不计数且不写负缓存`() {
        val cache = cache()
        val req = request("断网影片", null)
        val store = FakeMissStore()
        val repository = MediaMetadataRepository(
            cache = cache,
            fetcher = FakeFetcher(MetadataFetchResult.transient()),
            clock = { 100L },
            missTracker = CacheMissTracker(store),
        )

        runBlocking { repository.getOrFetch(req) }

        assertEquals(0, store.count(req.cacheKey))
        assertNull(cache.readMeta(req.cacheKey))
    }

    @Test
    fun `无匹配且本地无数据时写入负缓存`() {
        val cache = cache()
        val req = request("未知电影", null)
        val store = FakeMissStore()
        val repository = MediaMetadataRepository(
            cache = cache,
            fetcher = FakeFetcher(MetadataFetchResult.noMatch()),
            clock = { 100L },
            missTracker = CacheMissTracker(store),
        )

        runBlocking { repository.getOrFetch(req) }

        val stored = cache.readMeta(req.cacheKey)
        assertNotNull(stored)
        assertFalse(stored!!.found)
        assertEquals(1, store.count(req.cacheKey))
    }

    @Test
    fun `抓取成功才替换旧缓存并归零计数`() {
        val cache = cache()
        val req = request()
        cache.writeMeta(
            MediaMetadata(key = req.cacheKey, title = "捕风追影", intro = "旧简介", found = true),
        )
        val store = FakeMissStore()
        repeat(5) { store.increment(req.cacheKey, 1L) }
        val updated = MediaMetadata(key = req.cacheKey, title = "捕风追影", intro = "新简介", found = true)
        val repository = MediaMetadataRepository(
            cache = cache,
            fetcher = FakeFetcher(MetadataFetchResult.matched(updated)),
            clock = { 100L },
            missTracker = CacheMissTracker(store),
        )

        runBlocking { repository.refresh(req) }

        assertEquals("新简介", cache.readMeta(req.cacheKey)?.intro)
        assertEquals(0, store.count(req.cacheKey))
    }

    @Test
    fun `抓取结果按无匹配与临时故障分类`() {
        val matched = MediaMetadata(key = "x#", title = "x", found = true)

        assertEquals(MetadataFetchStatus.MATCHED, classifyFetch(matched, FetchErrorSignal()))
        assertEquals(MetadataFetchStatus.NO_MATCH, classifyFetch(null, FetchErrorSignal()))

        val signal = FetchErrorSignal()
        signal.markFailed()
        assertEquals(MetadataFetchStatus.TRANSIENT_ERROR, classifyFetch(null, signal))
    }
}
