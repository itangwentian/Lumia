package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 影视元数据仓库：内存 + 磁盘缓存、同一片名请求去重、抓取失败写入短期负缓存，
 * 避免首页每次启动或滚动都重复请求。手动“更新封面等meta信息”时只清除不稳定项，保留豆瓣完全匹配项。
 */
class MediaMetadataRepository(
    private val cache: MediaCache,
    private val fetcher: CompositeMetadataFetcher = CompositeMetadataFetcher(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val negativeTtlMs: Long = DEFAULT_NEGATIVE_TTL_MS,
) {

    private val memory = ConcurrentHashMap<String, MediaMetadata>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** 同步读取本地缓存（内存优先，其次磁盘），不发起网络请求；用于点击时判断是否进入介绍页。 */
    fun peek(key: String): MediaMetadata? {
        if (key.isBlank()) return null
        memory[key]?.let { if (isUsable(it)) return it }
        val disk = cache.readMeta(key) ?: return null
        memory[key] = disk
        return disk.takeIf { isUsable(it) }
    }

    /** 读取本地缓存并校验片名/年份与当前请求一致，避免旧版本串片条目继续命中。 */
    fun peek(request: CoverRequest): MediaMetadata? {
        val meta = peek(request.cacheKey) ?: return null
        if (isUsableForRequest(meta, request)) return meta
        memory.remove(request.cacheKey)
        return null
    }

    /** 仅查内存缓存（不读磁盘、不发网络），供列表绑定同步取展示标题。 */
    fun peekMemory(request: CoverRequest): MediaMetadata? {
        val meta = memory[request.cacheKey] ?: return null
        if (!isUsable(meta)) return null
        if (isUsableForRequest(meta, request)) return meta
        memory.remove(request.cacheKey)
        return null
    }

    /** 获取元数据：本地缓存命中直接返回；未命中时抓取并持久化（失败也写入负缓存）。 */
    suspend fun getOrFetch(request: CoverRequest): MediaMetadata? {
        peek(request)?.let { return it.takeIf { meta -> meta.found } }
        val mutex = locks.getOrPut(request.cacheKey) { Mutex() }
        return mutex.withLock {
            val cached = memory[request.cacheKey] ?: cache.readMeta(request.cacheKey)?.also {
                memory[request.cacheKey] = it
            }
            if (cached != null && isUsable(cached) && isUsableForRequest(cached, request)) {
                return@withLock cached.takeIf { it.found }
            }
            val fetched = attempt { fetcher.fetchBasic(request) }
            val stored = fetched ?: MediaMetadata.failure(
                key = request.cacheKey,
                title = request.title,
                year = request.year,
                fetchedAt = clock(),
            )
            cache.writeMeta(stored)
            memory[request.cacheKey] = stored
            fetched
        }
    }

    /**
     * 旧缓存补全多来源影评：仅当 [MediaMetadata.reviewsRevision] 低于当前版本时抓取，
     * 成功后将合并结果写回缓存；抓取失败返回 null，保留原有影评。
     */
    suspend fun refreshReviewsIfStale(request: CoverRequest?, meta: MediaMetadata): MediaMetadata? {
        if (!meta.found || meta.reviewsRevision >= MediaMetadata.REVIEWS_REVISION) return null
        val mutex = locks.getOrPut(meta.key) { Mutex() }
        return mutex.withLock {
            val current = memory[meta.key] ?: cache.readMeta(meta.key) ?: meta
            if (!current.found || current.reviewsRevision >= MediaMetadata.REVIEWS_REVISION) {
                return@withLock null
            }
            val result = attempt { fetcher.fetchAdditionalReviews(current, request) }
                ?: return@withLock null
            val updated = current.copy(
                reviews = result.reviews,
                reviewsRevision = MediaMetadata.REVIEWS_REVISION,
                doubanReviewCursor = result.doubanCursor,
                doubanReviewsExhausted = result.doubanExhausted,
                maoyanId = result.maoyanId,
                maoyanReviewCursor = result.maoyanCursor,
                maoyanReviewsExhausted = result.maoyanExhausted,
                reviewsExhausted = result.exhausted,
            )
            cache.writeMeta(updated)
            memory[updated.key] = updated
            updated
        }
    }

    /**
     * 增量抓取下一页影评：豆瓣与猫眼分别按各自游标续抓，新条目追加到已有列表末尾并写回缓存，
     * 不影响已展示与已选中的旧条目。无更多结果、整页重复或达到上限时写入 exhausted 标记，
     * 避免重复请求；请求失败返回 null。
     */
    suspend fun loadMoreReviews(request: CoverRequest?, meta: MediaMetadata): MediaMetadata? {
        if (!meta.found || meta.reviewsExhausted) return null
        val mutex = locks.getOrPut(meta.key) { Mutex() }
        return mutex.withLock {
            val current = memory[meta.key] ?: cache.readMeta(meta.key) ?: meta
            if (!current.found || current.reviewsExhausted) return@withLock null
            val doubanStart = current.doubanReviewCursor.takeIf { it > 0 }
                ?: DoubanMetadataFetcher.REVIEW_COUNT
            val maoyanOffset = current.maoyanReviewCursor.takeIf { it > 0 }
                ?: MaoyanReviewFetcher.REVIEW_COUNT
            val result = attempt {
                fetcher.fetchMoreReviews(current, request, doubanStart, maoyanOffset)
            } ?: return@withLock null
            val merged = appendReviews(current.reviews, result.reviews)
            val noProgress = result.reviews.isNotEmpty() && merged.size == current.reviews.size
            val updated = current.copy(
                reviews = merged,
                doubanReviewCursor = result.doubanCursor,
                doubanReviewsExhausted = result.doubanExhausted,
                maoyanId = result.maoyanId ?: current.maoyanId,
                maoyanReviewCursor = result.maoyanCursor,
                maoyanReviewsExhausted = result.maoyanExhausted,
                reviewsExhausted = result.exhausted ||
                    noProgress ||
                    merged.size >= MediaMetadata.MAX_REVIEWS,
            )
            cache.writeMeta(updated)
            memory[updated.key] = updated
            updated
        }
    }

    /** 后台补齐元数据，不阻塞封面显示。 */
    fun prefetch(request: CoverRequest) {
        if (peek(request) != null) return
        scope.launch { getOrFetch(request) }
    }

    /** 本地是否缺少封面或简介：没有可用条目或尚未达到进入介绍页条件时需要重新抓取。 */
    fun needsFetch(request: CoverRequest, hasLocalCover: Boolean = false): Boolean {
        val meta = peek(request) ?: return true
        return !meta.isDetailReady(hasLocalCover)
    }

    /**
     * 后台补全元数据：只处理缺少封面或简介的条目，
     * 已有封面与简介的元数据保持不变；缺少的条目清除旧失败缓存后重新抓取。
     * 返回本次是否真的发起了抓取。
     */
    suspend fun fetchIfMissing(request: CoverRequest, hasLocalCover: Boolean = false): Boolean {
        if (!needsFetch(request, hasLocalCover)) return false
        invalidate(request)
        getOrFetch(request)
        return true
    }

    /** 手动“更新当前视频元数据”：清除该影片的本地缓存后重新抓取。 */
    suspend fun refresh(request: CoverRequest) {
        invalidate(request)
        getOrFetch(request)
    }

    /** 丢弃单个条目的内存与磁盘缓存，供下次重新抓取。 */
    private fun invalidate(request: CoverRequest) {
        memory.remove(request.cacheKey)
        cache.removeMeta(request.cacheKey)
        cache.removeCover("online:${request.cacheKey}")
    }

    /** 清空内存与磁盘的封面/元数据缓存。 */
    fun clear() {
        memory.clear()
        cache.clear()
    }

    /**
     * 手动“更新封面等meta信息”：只保留与当前请求完全匹配的豆瓣元数据及其封面，
     * 其余（负缓存、非豆瓣来源、片名/年份不完全一致、不完整条目）的封面与元数据全部清除，
     * 供后续重新拉取。
     */
    fun clearUnstable(requests: List<CoverRequest>) {
        memory.clear()
        val requestsByKey = requests.associateBy { it.cacheKey }
        val keepMeta = mutableSetOf<String>()
        val keepCovers = mutableSetOf<String>()
        cache.readAllMeta().forEach { meta ->
            val request = requestsByKey[meta.key] ?: return@forEach
            if (!meta.isConfirmedExactMatch(request)) return@forEach
            keepMeta += meta.key
            val coverUrl = meta.coverUrl?.takeIf { it.isNotBlank() } ?: return@forEach
            val coverKey = "url:$coverUrl"
            if (cache.readCover(coverKey) != null) {
                keepCovers += coverKey
                keepCovers += "online:${meta.key}"
            }
        }
        cache.prune(keepMeta, keepCovers)
    }

    private fun isUsable(meta: MediaMetadata): Boolean =
        meta.found || (clock() - meta.fetchedAt) < negativeTtlMs

    private fun isUsableForRequest(meta: MediaMetadata, request: CoverRequest): Boolean {
        if (!meta.found) return true
        return meta.isAccurateForRequest(request)
    }

    private suspend fun <T : Any> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val DEFAULT_NEGATIVE_TTL_MS = 6 * 60 * 60 * 1000L
    }
}

/**
 * 缓存条目是否与请求片名（或元数据原名/别名）规范化一致且年份不冲突；
 * 一字之差的近似片名（文件名错别字命中正确影片）还要求双方时长吻合，避免旧同名影片误命中；
 * 外文片名与豆瓣本地化片名语言不同（如 Zootopia/疯狂动物城）时，按豆瓣来源与时长校验兜底。
 */
internal fun MediaMetadata.isAccurateForRequest(request: CoverRequest): Boolean {
    val level = (listOf(title) + aliases)
        .maxOfOrNull { CoverMatcher.matchLevel(it, request) }
        ?: CoverMatcher.MATCH_NONE
    if (request.year != null && year != null && kotlin.math.abs(year - request.year) > 1) {
        // 剧集文件名年份可能是单集播出年份，片名精确一致时不以年份拒绝。
        val seriesExact = request.isSeriesRequest && level == CoverMatcher.MATCH_EXACT
        if (!seriesExact) return false
    }
    if (level == CoverMatcher.MATCH_EXACT) return true
    if (level == CoverMatcher.MATCH_NEAR) {
        return CoverMatcher.durationStatus(request.durationMinutes, durations) == true
    }
    // 外文文件名抓取到本地化片名（如 Zootopia → 疯狂动物城）时字面无法匹配；
    // 豆瓣/TMDB 来源且标题语言不同，再用时长校验兜底，避免旧缓存命中错误影片。
    if (level == CoverMatcher.MATCH_NONE &&
        (!doubanId.isNullOrBlank() || tmdbId != null) &&
        isCrossLanguage(request)
    ) {
        return CoverMatcher.durationStatus(request.durationMinutes, durations) != false
    }
    return false
}

private fun MediaMetadata.isCrossLanguage(request: CoverRequest): Boolean {
    val metaHasCjk = (listOf(title) + aliases).any { name -> name.any { it.isCjkIdeograph() } }
    val requestHasCjk = (listOf(request.title) + request.aliases)
        .any { name -> name.any { it.isCjkIdeograph() } }
    return metaHasCjk != requestHasCjk
}

private fun Char.isCjkIdeograph(): Boolean = this in '\u4E00'..'\u9FFF'

/**
 * 是否为确定正确的豆瓣完全匹配元数据：来源为豆瓣、内容完整，且请求片名（或别名）规范化后
 * 与豆瓣片名/原名/又名之一精确一致；请求带年份时豆瓣年份必须与之相同。
 */
internal fun MediaMetadata.isConfirmedExactMatch(request: CoverRequest): Boolean {
    if (!found || !isComplete || (doubanId.isNullOrBlank() && tmdbId == null)) return false
    val metaTitles = (listOf(title) + aliases)
        .map { CoverMatcher.normalizeTitle(it) }
        .filter { it.isNotEmpty() }
        .toSet()
    if (metaTitles.isEmpty()) return false
    val targets = (listOf(request.title) + request.aliases)
        .map { CoverMatcher.normalizeTitle(it) }
        .filter { it.isNotEmpty() }
        .toSet()
    if (metaTitles.none { it in targets }) return false
    if (request.year != null && year != request.year) return false
    return true
}
