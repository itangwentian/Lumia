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
 * 影视元数据仓库：内存 + 磁盘缓存、同一片名请求去重。
 *
 * 持久化约定：
 * - 抓取成功才写入/替换缓存；失败不得删除或覆盖已有可用数据。
 * - 只有"确定性无匹配"才累加连续未命中计数，网络故障不计入；任一来源匹配成功即归零。
 * - 本地缓存只在累计未命中达到阈值且从未成功匹配时由 [CacheMaintenance] 回收。
 */
class MediaMetadataRepository(
    private val cache: MediaCache,
    private val fetcher: MetadataFetcher = CompositeMetadataFetcher(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val negativeTtlMs: Long = DEFAULT_NEGATIVE_TTL_MS,
    private val missTracker: CacheMissTracker? = null,
) {

    private val memory = ConcurrentHashMap<String, MediaMetadata>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    internal suspend fun saveFingerprintMatch(request: CoverRequest, match: MediaMetadata) {
        require(request.adult)
        locks.getOrPut(request.cacheKey) { Mutex() }.withLock {
            if (peek(request)?.pinned == true) return@withLock
            val value = match.copy(key = request.cacheKey, aliases = (match.aliases + request.title).distinct())
            cache.writeMeta(value)
            memory[request.cacheKey] = value
        }
    }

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

    /** 获取元数据：本地缓存命中直接返回；未命中时抓取并持久化。 */
    suspend fun getOrFetch(request: CoverRequest): MediaMetadata? = fetch(request, force = false)

    /** 强制重新抓取：成功才替换本地数据；失败保留旧数据并只记录未命中。 */
    private suspend fun fetch(request: CoverRequest, force: Boolean): MediaMetadata? {
        if (!force) peek(request)?.let { return it.takeIf { meta -> meta.found } }
        val mutex = locks.getOrPut(request.cacheKey) { Mutex() }
        return mutex.withLock {
            val cached = memory[request.cacheKey] ?: cache.readMeta(request.cacheKey)?.also {
                memory[request.cacheKey] = it
            }
            if (!force && cached != null && isUsable(cached) && isUsableForRequest(cached, request)) {
                return@withLock cached.takeIf { it.found }
            }
            // 固定选择只能被新的手动选择替换，强制刷新/自动补全都不能覆盖。
            if (cached != null && cached.pinned && isUsable(cached)) {
                return@withLock cached.takeIf { it.found }
            }
            val result = try {
                fetcher.fetchBasicDetailed(request)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                MetadataFetchResult.transient()
            }
            when (result.status) {
                MetadataFetchStatus.MATCHED -> {
                    val matched = result.meta ?: return@withLock null
                    cache.writeMeta(matched)
                    memory[request.cacheKey] = matched
                    missTracker?.reset(request.cacheKey)
                    matched
                }

                MetadataFetchStatus.NO_MATCH -> {
                    missTracker?.recordMiss(request.cacheKey)
                    // 已有可用数据时保留原样，只有本地没有任何可用条目才写负缓存。
                    if (cached == null || !cached.found) {
                        val negative = MediaMetadata.failure(
                            key = request.cacheKey,
                            title = request.title,
                            year = request.year,
                            fetchedAt = clock(),
                        )
                        cache.writeMeta(negative)
                        memory[request.cacheKey] = negative
                    }
                    null
                }

                // 断网、超时等临时故障：不写负缓存、不计数，保留旧数据等待下次重试。
                MetadataFetchStatus.TRANSIENT_ERROR -> null
            }
        }
    }

    /**
     * 旧缓存补全多来源影评：仅当 [MediaMetadata.reviewsRevision] 低于当前版本时抓取，
     * 成功后将合并结果写回缓存；抓取失败返回 null，保留原有影评。
     */
    suspend fun refreshReviewsIfStale(request: CoverRequest?, meta: MediaMetadata): MediaMetadata? {
        if (!meta.needsReviews) return null
        val mutex = locks.getOrPut(meta.key) { Mutex() }
        return mutex.withLock {
            val current = memory[meta.key] ?: cache.readMeta(meta.key) ?: meta
            if (!current.needsReviews) {
                return@withLock null
            }
            val result = attempt { fetcher.fetchAdditionalReviews(current, request) }
                ?: return@withLock null
            val updated = current.copy(
                reviews = result.reviews,
                reviewsRevision = current.requiredReviewsRevision,
                tmdbId = result.tmdbId ?: current.tmdbId,
                tmdbType = result.tmdbType ?: current.tmdbType,
                tmdbReviewPage = result.tmdbPage,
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
        if (meta.usesTmdbReviews && meta.needsReviews) return refreshReviewsIfStale(request, meta)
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
                tmdbId = result.tmdbId ?: current.tmdbId,
                tmdbType = result.tmdbType ?: current.tmdbType,
                tmdbReviewPage = result.tmdbPage,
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
        // 用户手动固定的选择不再被自动补全覆盖，只有再次手动更新才会更换。
        if (meta.pinned) return false
        return !meta.isDetailReady(hasLocalCover)
    }

    /** 本地是否存在与当前请求片名/年份不符的旧缓存（用于修正旧串片条目后同步刷新封面）。 */
    fun hasInaccurateCache(request: CoverRequest): Boolean {
        val meta = peek(request.cacheKey) ?: return false
        return meta.found && !isUsableForRequest(meta, request)
    }

    /** 手动更新时搜索可选的同名候选（合并豆瓣与 TMDB）；失败时返回空列表。 */
    suspend fun findCandidates(request: CoverRequest): List<MetadataCandidate> = try {
        fetcher.searchCandidates(request)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * 应用用户手动选定的候选：抓取其元数据并写入固定标记，替换本地缓存。
     * 失败返回 null 并保留原有缓存；成功后自动抓取不会再覆盖该条目。
     */
    suspend fun applyCandidate(request: CoverRequest, candidate: MetadataCandidate): MediaMetadata? {
        val mutex = locks.getOrPut(request.cacheKey) { Mutex() }
        return mutex.withLock {
            val fetched = try {
                fetcher.fetchCandidate(request, candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@withLock null
            val pinned = fetched.copy(key = request.cacheKey, pinned = true)
            cache.writeMeta(pinned)
            memory[request.cacheKey] = pinned
            missTracker?.reset(request.cacheKey)
            pinned
        }
    }

    /**
     * 后台补全元数据：只处理缺少封面或简介的条目。
     * 强制重新抓取但不清除旧数据：成功才替换，失败时旧元数据与封面保持不变。
     * 返回本次是否真的发起了抓取。
     */
    suspend fun fetchIfMissing(request: CoverRequest, hasLocalCover: Boolean = false): Boolean {
        if (!needsFetch(request, hasLocalCover)) return false
        fetch(request, force = true)
        return true
    }

    /** 手动“更新当前视频元数据”：强制重新抓取，成功才替换本地缓存。 */
    suspend fun refresh(request: CoverRequest) {
        fetch(request, force = true)
    }

    private fun isUsable(meta: MediaMetadata): Boolean =
        meta.found || (clock() - meta.fetchedAt) < negativeTtlMs

    private fun isUsableForRequest(meta: MediaMetadata, request: CoverRequest): Boolean {
        if (!meta.found) return true
        // 用户手动固定（可能刻意选择了与文件名不同的影片）时跳过片名校验。
        if (meta.pinned) return true
        return meta.isAccurateForRequest(request)
    }

    /** 影评补全失败时返回 null 并保留原有影评，不影响已缓存的元数据。 */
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
    val names = listOf(title) + aliases
    val level = names
        .maxOfOrNull { CoverMatcher.matchLevel(it, request) }
        ?: CoverMatcher.MATCH_NONE
    val titleYearMatched = names.any { CoverMatcher.matchesTitleWithYear(it, request) }
    if (!titleYearMatched && request.year != null && year != null && kotlin.math.abs(year - request.year) > 1) {
        // 剧集文件名年份可能是单集播出年份，仅剧集元数据片名精确一致时不以年份拒绝；
        // 电影元数据（如片名为 Reply 的电影）不能因该兜底被误判为剧集缓存。
        val seriesExact = request.isSeriesRequest && level == CoverMatcher.MATCH_EXACT && tmdbType != "movie"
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
