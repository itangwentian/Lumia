package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.ui.home.CoverCandidate
import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest
import com.dlna.tvplayer.ui.home.CoverSearchParsing
import com.dlna.tvplayer.ui.home.DoubanMovieSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.log10

internal data class DoubanSubject(
    val id: String,
    val title: String,
    val year: Int?,
    val coverUrl: String?,
    val altTitle: String?,
    val type: String?,
)

/** 一次影评抓取结果：本批条目，以及豆瓣 / 猫眼各自的下一页偏移与是否已到底。 */
data class ReviewFetchResult(
    val reviews: List<MediaReview>,
    val doubanCursor: Int,
    val doubanExhausted: Boolean,
    val maoyanId: String? = null,
    val maoyanCursor: Int = 0,
    val maoyanExhausted: Boolean = true,
    val tmdbId: Int? = null,
    val tmdbType: String? = null,
    val tmdbPage: Int = 0,
    val tmdbExhausted: Boolean = true,
) {
    /** 所有来源都没有更多时才算整体到底。 */
    val exhausted: Boolean get() = doubanExhausted && maoyanExhausted && tmdbExhausted
}

internal data class DoubanDetail(
    val id: String?,
    val title: String,
    val titles: List<String>,
    val year: Int?,
    val coverUrl: String?,
    val intro: String?,
    val rating: Double?,
    val ratingCount: Int?,
    val genres: List<String>,
    val directors: List<String>,
    val actors: List<String>,
    val countries: List<String>,
    val pubdate: String?,
    val durations: String?,
)

/**
 * 豆瓣影视元数据抓取：rexxar 搜索条目 → rexxar 详情（简介/评分/演职员/封面）→ rexxar 热门短评。
 * 仅在片名与年份通过严格校验时才返回结果，避免串片。
 */
class DoubanMetadataFetcher(
    private val http: LanHttpClient = LanHttpClient(
        maxBytes = 4 * 1024 * 1024,
        connectTimeoutMs = 5_000,
        readTimeoutMs = 8_000,
    ),
    private val userAgent: String = USER_AGENT,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maoyanFetcher: MaoyanReviewFetcher = MaoyanReviewFetcher(http = http, userAgent = userAgent),
) {

    suspend fun fetch(request: CoverRequest): MediaMetadata? = withContext(Dispatchers.IO) {
        val resolved = resolveDetail(request) ?: return@withContext null
        buildMetadata(request, resolved.first, resolved.second, includeReviews = true)
    }

    /**
     * 仅抓取基础资料（简介/评分/演职员/封面），不等待影评；
     * 供多来源合并先写入缓存，影评由介绍页按独立步骤补全。
     */
    suspend fun fetchBasic(request: CoverRequest): MediaMetadata? = withContext(Dispatchers.IO) {
        val resolved = resolveDetail(request) ?: return@withContext null
        buildMetadata(request, resolved.first, resolved.second, includeReviews = false)
    }

    /** 手动更新时列出豆瓣检索到的同名候选（带详情中的原名/年份），供用户选择并固定。 */
    suspend fun searchManualCandidates(request: CoverRequest): List<MetadataCandidate> = withContext(Dispatchers.IO) {
        val queries = (listOf(request.title) + request.aliases)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_MANUAL_QUERIES)
        val subjects = LinkedHashMap<String, DoubanSubject>()
        for (query in queries) {
            searchCandidates(query).forEach { subjects.putIfAbsent(it.id, it) }
            if (subjects.size >= MAX_MANUAL_SUBJECTS) break
        }
        coroutineScope {
            subjects.values.take(MAX_MANUAL_SUBJECTS).map { subject ->
                async {
                    val detail = try {
                        fetchDetail(subject)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    buildManualCandidate(request, subject, detail)
                }
            }.awaitAll()
        }.filterNotNull()
            .sortedWith(compareByDescending<MetadataCandidate> { it.rank }.thenBy { it.year ?: Int.MAX_VALUE })
    }

    /** 按用户选定的豆瓣条目抓取、组装固定元数据（不抓取影评）。 */
    suspend fun fetchManualCandidate(request: CoverRequest, doubanId: String): MediaMetadata? =
        withContext(Dispatchers.IO) {
            val subject = DoubanSubject(
                id = doubanId,
                title = "",
                year = null,
                coverUrl = null,
                altTitle = null,
                type = null,
            )
            val detail = fetchDetail(subject) ?: return@withContext null
            if (detail.title.isBlank()) return@withContext null
            buildMetadata(
                request,
                detail,
                subject.copy(title = detail.title, year = detail.year),
                includeReviews = false,
            )
        }

    private fun buildManualCandidate(
        request: CoverRequest,
        subject: DoubanSubject,
        detail: DoubanDetail?,
    ): MetadataCandidate? {
        val title = detail?.title?.trim()?.takeIf { it.isNotEmpty() } ?: subject.title.trim()
        if (title.isEmpty()) return null
        val names = buildList {
            add(title)
            detail?.titles?.let { addAll(it) }
            add(subject.title)
            subject.altTitle?.let { add(it) }
        }.map { CoverSearchParsing.cleanText(it) }
            .filter { it.isNotBlank() }
            .distinct()
        val strength = metadataCandidateTitleStrength(request, names)
        if (strength < 5) return null
        val year = detail?.year ?: subject.year
        val original = pickOriginalTitle(title, detail?.titles.orEmpty() + listOfNotNull(subject.altTitle))
        val yearScore = CoverMatcher.yearStrength(
            CoverCandidate(title = title, year = year, url = "", altTitle = original),
            request,
        )
        val confidence = log10(1.0 + (detail?.ratingCount ?: 0).coerceAtLeast(0)) +
            (detail?.rating ?: 0.0).coerceAtLeast(0.0) / 10.0
        return MetadataCandidate(
            title = title,
            originalTitle = original,
            year = year,
            doubanId = subject.id,
            rank = strength * 100.0 + yearScore * 10.0 + confidence,
        )
    }

    private suspend fun resolveDetail(request: CoverRequest): Pair<DoubanDetail, DoubanSubject>? {
        var fallback: Pair<DoubanDetail, DoubanSubject>? = null
        for (subject in findCandidates(request).take(MAX_DETAIL_ATTEMPTS)) {
            val detail = fetchDetail(subject) ?: continue
            when (decideCandidate(request, detail, subject)) {
                CandidateDecision.REJECT -> continue
                CandidateDecision.FALLBACK -> {
                    if (fallback == null) fallback = detail to subject
                }
                CandidateDecision.ACCEPT -> return detail to subject
            }
        }
        // 片名精确同名但时长不符时继续寻找更吻合的候选（如错别字文件名同时命中同名旧片），
        // 全部候选都不吻合才退回原精确匹配结果，避免老片元数据完全缺失。
        return fallback
    }

    private suspend fun buildMetadata(
        request: CoverRequest,
        detail: DoubanDetail,
        subject: DoubanSubject,
        includeReviews: Boolean = true,
    ): MediaMetadata {
        val title = detail.title.ifBlank { subject.title }
        val year = detail.year ?: subject.year
        val doubanId = detail.id ?: subject.id
        val reviewResult = if (includeReviews) {
            fetchAllReviews(request, doubanId, title, year, detail.titles)
        } else {
            ReviewFetchResult(emptyList(), 0, false)
        }
        val aliases = buildList {
            addAll(detail.titles)
            subject.altTitle?.let { add(it) }
            add(subject.title)
        }.map { CoverSearchParsing.cleanText(it) }
            .filter { it.isNotBlank() && it != title }
            .distinct()
        return MediaMetadata(
            key = request.cacheKey,
            title = title,
            aliases = aliases,
            year = year,
            coverUrl = detail.coverUrl ?: subject.coverUrl,
            intro = detail.intro,
            rating = detail.rating,
            ratingCount = detail.ratingCount,
            ratingSource = if (detail.rating != null) "豆瓣" else null,
            genres = detail.genres,
            directors = detail.directors,
            actors = detail.actors,
            countries = detail.countries,
            pubdate = detail.pubdate,
            durations = detail.durations,
            doubanId = doubanId,
            reviews = reviewResult.reviews,
            reviewsRevision = if (includeReviews) MediaMetadata.REVIEWS_REVISION else 0,
            doubanReviewCursor = reviewResult.doubanCursor,
            doubanReviewsExhausted = reviewResult.doubanExhausted,
            maoyanId = reviewResult.maoyanId,
            maoyanReviewCursor = reviewResult.maoyanCursor,
            maoyanReviewsExhausted = reviewResult.maoyanExhausted,
            reviewsExhausted = reviewResult.exhausted,
            fetchedAt = clock(),
            found = true,
        )
    }

    /**
     * 为旧版缓存补全多来源影评（豆瓣 + 猫眼）。两个来源都失败时返回 null，避免把空结果写回缓存。
     * 返回结果同时记录豆瓣影评下一页偏移与是否已到底，供后续增量抓取使用。
     */
    suspend fun fetchAdditionalReviews(meta: MediaMetadata, request: CoverRequest?): ReviewFetchResult? =
        withContext(Dispatchers.IO) {
            val id = meta.doubanId?.takeIf { it.isNotBlank() }
            val douban = id?.let { fetchDoubanReviews(it) }.orEmpty()
            val maoyanPage = maoyanFetcher.fetchPage(
                title = meta.title,
                year = meta.year,
                aliases = request?.aliases.orEmpty(),
            )
            val maoyan = maoyanPage?.reviews.orEmpty()
            if (douban.isEmpty() && maoyan.isEmpty()) return@withContext null
            ReviewFetchResult(
                reviews = mergeReviews(douban, maoyan, meta.reviews),
                doubanCursor = reviewCursorAfter(id, douban),
                doubanExhausted = reviewExhaustedAfter(id, douban),
                maoyanId = maoyanPage?.movieId,
                maoyanCursor = maoyanPage?.nextOffset ?: 0,
                maoyanExhausted = maoyanPage?.exhausted ?: true,
            )
        }

    /**
     * 增量抓取下一页影评：豆瓣按 [doubanStart]、猫眼按 [maoyanOffset] 各自续抓，
     * 某个来源已到底则跳过；新条目由调用方追加到已有列表末尾，不覆盖旧顺序。
     */
    suspend fun fetchMoreReviews(
        meta: MediaMetadata,
        request: CoverRequest?,
        doubanStart: Int,
        maoyanOffset: Int,
    ): ReviewFetchResult? = withContext(Dispatchers.IO) {
        val doubanId = meta.doubanId?.takeIf { it.isNotBlank() }
        val doubanAttempted = !meta.doubanReviewsExhausted && doubanId != null
        val doubanPage = if (doubanAttempted) fetchDoubanReviews(doubanId!!, doubanStart) else null
        val maoyanPage = if (!meta.maoyanReviewsExhausted) {
            maoyanFetcher.fetchPage(
                title = meta.title,
                year = meta.year,
                aliases = request?.aliases.orEmpty(),
                offset = maoyanOffset,
                movieId = meta.maoyanId,
            )
        } else null
        if (!doubanAttempted && maoyanPage == null) return@withContext null

        val doubanCursor: Int
        val doubanExhausted: Boolean
        if (doubanPage != null) {
            val full = doubanPage.size >= REVIEW_COUNT
            doubanCursor = if (full) doubanStart + REVIEW_COUNT else doubanStart
            doubanExhausted = !full
        } else {
            doubanCursor = meta.doubanReviewCursor
            doubanExhausted = true
        }
        ReviewFetchResult(
            reviews = doubanPage.orEmpty() + maoyanPage?.reviews.orEmpty(),
            doubanCursor = doubanCursor,
            doubanExhausted = doubanExhausted,
            maoyanId = maoyanPage?.movieId ?: meta.maoyanId,
            maoyanCursor = maoyanPage?.nextOffset ?: meta.maoyanReviewCursor,
            maoyanExhausted = maoyanPage?.exhausted ?: meta.maoyanReviewsExhausted,
        )
    }

    private fun reviewCursorAfter(id: String?, douban: List<MediaReview>): Int =
        if (!id.isNullOrBlank() && douban.size >= REVIEW_COUNT) REVIEW_COUNT else 0

    private fun reviewExhaustedAfter(id: String?, douban: List<MediaReview>): Boolean =
        id.isNullOrBlank() || douban.size < REVIEW_COUNT

    private suspend fun fetchAllReviews(
        request: CoverRequest,
        doubanId: String,
        title: String,
        year: Int?,
        titles: List<String>,
    ): ReviewFetchResult {
        val douban = fetchDoubanReviews(doubanId)
        val aliases = (request.aliases + titles).filter { it.isNotBlank() }.distinct()
        val maoyanPage = maoyanFetcher.fetchPage(title = title, year = year, aliases = aliases)
        val maoyan = maoyanPage?.reviews.orEmpty()
        return ReviewFetchResult(
            reviews = mergeReviews(douban, maoyan),
            doubanCursor = reviewCursorAfter(doubanId, douban),
            doubanExhausted = reviewExhaustedAfter(doubanId, douban),
            maoyanId = maoyanPage?.movieId,
            maoyanCursor = maoyanPage?.nextOffset ?: 0,
            maoyanExhausted = maoyanPage?.exhausted ?: true,
        )
    }

    /** 合并多来源影评并按正文去重，优先保留来源明确的新抓取结果。 */
    private fun mergeReviews(vararg groups: List<MediaReview>): List<MediaReview> {
        val seen = HashSet<String>()
        val result = ArrayList<MediaReview>()
        for (group in groups) {
            for (review in group) {
                if (review.content.isBlank()) continue
                val signature = review.content.filter { !it.isWhitespace() }
                if (!seen.add(signature)) continue
                result += review
                if (result.size >= MAX_REVIEW_COUNT) return result
            }
        }
        return result
    }

    /**
     * 依次尝试片名与别名，返回通过片名/年份校验的候选列表。
     * 豆瓣搜索接口会按 IP 限流返回 403 need_login，单个检索源失败不能直接判为未收录。
     */
    private suspend fun findCandidates(request: CoverRequest): List<DoubanSubject> {
        val queries = (listOf(request.title) + request.aliases).distinct()
        var rawFallback: List<DoubanSubject> = emptyList()
        for (query in queries) {
            val found = searchCandidates(query)
            if (found.isEmpty()) continue
            val ranked = rankSubjects(found, request)
            if (ranked.isNotEmpty()) return ranked
            // 外文片名检索常返回本地化译名（如 Zootopia → 疯狂动物城），
            // 片名无法预先匹配时保留原始排序，交由详情 original_title/aka 与年份校验。
            if (rawFallback.isEmpty()) rawFallback = found
        }
        return rawFallback
    }

    /**
     * 豆瓣条目检索：rexxar /search/movie（App 端接口，/search/subjects 已 403）→
     * 旧 /search/subjects → 下拉补全 suggest → 移动站 HTML 搜索。
     */
    private suspend fun searchCandidates(query: String): List<DoubanSubject> {
        attempt {
            val body = http.get(DoubanMovieSearch.movieSearchUrl(query), allowCleartextLan = false, headers = searchHeaders())
            parseMovieSearch(body)
        }?.takeIf { it.isNotEmpty() }?.let { return it }
        attempt {
            val body = http.get(DoubanMovieSearch.searchUrl(query), allowCleartextLan = false, headers = searchHeaders())
            parseSubjects(body)
        }?.takeIf { it.isNotEmpty() }?.let { return it }
        attempt {
            val body = http.get(DoubanMovieSearch.suggestUrl(query), allowCleartextLan = false, headers = suggestHeaders())
            parseSuggestions(body)
        }?.takeIf { it.isNotEmpty() }?.let { return it }
        return attempt {
            val body = http.get(DoubanMovieSearch.mobileSearchUrl(query), allowCleartextLan = false, headers = htmlHeaders())
            parseMobileSearchHtml(body)
        }.orEmpty()
    }

    private suspend fun fetchDetail(subject: DoubanSubject): DoubanDetail? {
        val kinds = if (subject.type == "tv") listOf("tv", "movie") else listOf("movie", "tv")
        for (kind in kinds) {
            val url = "https://m.douban.com/rexxar/api/v2/$kind/" +
                "${CoverSearchParsing.urlEncode(subject.id)}?for_mobile=1"
            val body = attempt { http.get(url, allowCleartextLan = false, headers = apiHeaders()) } ?: continue
            val detail = parseDetail(body)?.takeIf { it.title.isNotBlank() } ?: continue
            return detail
        }
        return null
    }

    private suspend fun fetchDoubanReviews(id: String, start: Int = 0): List<MediaReview> {
        val encoded = CoverSearchParsing.urlEncode(id)
        val movieUrl = interestsUrl("movie", encoded, start)
        val body = attempt { http.get(movieUrl, allowCleartextLan = false, headers = apiHeaders()) }
        val reviews = body?.let { parseReviews(it) }.orEmpty()
        if (reviews.isNotEmpty()) return reviews
        val tvBody = attempt {
            http.get(interestsUrl("tv", encoded, start), allowCleartextLan = false, headers = apiHeaders())
        }
        return tvBody?.let { parseReviews(it) }.orEmpty()
    }

    private fun interestsUrl(kind: String, encodedId: String, start: Int): String {
        val paging = if (start > 0) "&start=$start" else ""
        return "https://m.douban.com/rexxar/api/v2/$kind/$encodedId/interests" +
            "?count=$REVIEW_COUNT&order_by=hot$paging&for_mobile=1"
    }

    internal enum class CandidateDecision { REJECT, FALLBACK, ACCEPT }

    /**
     * 候选详情接受策略：片名精确匹配仍需排除年份冲突；一字之差的近似片名（文件名常见错别字）
     * 必须有时长吻合才接受；片名精确但时长冲突时降为兜底候选，继续尝试后续条目。
     */
    internal fun decideCandidate(
        request: CoverRequest,
        detail: DoubanDetail,
        subject: DoubanSubject,
    ): CandidateDecision {
        val year = detail.year ?: subject.year
        val names = buildList {
            add(detail.title)
            addAll(detail.titles)
            add(subject.title)
            subject.altTitle?.let { add(it) }
        }
        // 片名本身包含年份（如 Reply 1988 被解析成片名 Reply + 年份 1988）时，年份不是发行年份。
        val titleYearMatched = names.any { CoverMatcher.matchesTitleWithYear(it, request) }
        if (!titleYearMatched && request.year != null && year != null && abs(year - request.year) > 1) {
            return CandidateDecision.REJECT
        }
        val level = names.maxOfOrNull { CoverMatcher.matchLevel(it, request) } ?: CoverMatcher.MATCH_NONE
        if (level == CoverMatcher.MATCH_NONE) return CandidateDecision.REJECT
        if (request.durationMinutes == null) {
            return if (level == CoverMatcher.MATCH_EXACT) {
                CandidateDecision.ACCEPT
            } else {
                CandidateDecision.REJECT
            }
        }
        val durationMatched = CoverMatcher.durationStatus(request.durationMinutes, detail.durations)
        return when (level) {
            CoverMatcher.MATCH_NEAR -> if (durationMatched == true) {
                CandidateDecision.ACCEPT
            } else {
                CandidateDecision.REJECT
            }
            CoverMatcher.MATCH_EXACT -> if (durationMatched == true) {
                CandidateDecision.ACCEPT
            } else {
                // 时长不符或条目缺少时长（如未上映条目）时先作为兜底，继续寻找时长吻合的候选。
                CandidateDecision.FALLBACK
            }
            else -> CandidateDecision.REJECT
        }
    }

    private fun searchHeaders(): Map<String, String> = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Referer" to DoubanMovieSearch.REFERER,
    )

    private fun suggestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Referer" to SUGGEST_REFERER,
    )

    private fun htmlHeaders(): Map<String, String> = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "text/html,application/xhtml+xml",
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Referer" to REFERER,
    )

    private fun apiHeaders(): Map<String, String> = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Referer" to REFERER,
    )

    private suspend fun <T : Any> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        coroutineContext.markFetchFailure()
        null
    }

    companion object {
        const val REFERER = "https://m.douban.com/"
        const val SUGGEST_REFERER = "https://movie.douban.com/"
        const val REVIEW_SOURCE = "豆瓣"
        const val REVIEW_COUNT = 12
        const val MAX_REVIEW_COUNT = MediaMetadata.MAX_REVIEWS
        private const val RESULT_COUNT = 8
        private const val MAX_DETAIL_ATTEMPTS = 8
        private const val MAX_MANUAL_QUERIES = 3
        private const val MAX_MANUAL_SUBJECTS = 8
        private val HTML_SUBJECT = Regex(
            "<a[^>]+href=\"/movie/subject/(\\d+)/\"[^>]*>(.*?)</a>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        private val HTML_TITLE = Regex("class=\"subject-title\"[^>]*>([^<]*)<")
        private val HTML_IMG = Regex("<img[^>]+(?:data-)?src=\"([^\"]+)\"")
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        internal fun parseSubjects(json: String): List<DoubanSubject> {
            val items = MiniJson.parse(json).asJsonMap()
                ?.jsonObject("subjects")
                ?.jsonArray("items") ?: return emptyList()
            return parseSubjectItems(items)
        }

        /** 解析 /search/movie 响应：搜索结果直接放在根级 items，条目结构与 /search/subjects 一致。 */
        internal fun parseMovieSearch(json: String): List<DoubanSubject> {
            val items = MiniJson.parse(json).asJsonMap()?.jsonArray("items") ?: return emptyList()
            return parseSubjectItems(items)
        }

        private fun parseSubjectItems(items: List<Any?>): List<DoubanSubject> =
            items.mapNotNull { item ->
                val entry = item.asJsonMap() ?: return@mapNotNull null
                val target = entry.jsonObject("target") ?: return@mapNotNull null
                val type = entry.jsonString("target_type")?.lowercase()
                if (type != null && type != "movie" && type != "tv" && type != "series") return@mapNotNull null
                val id = target.jsonString("id")?.trim().orEmpty()
                if (id.isEmpty()) return@mapNotNull null
                val title = CoverSearchParsing.cleanText(target.jsonString("title").orEmpty())
                if (title.isEmpty()) return@mapNotNull null
                val year = target.jsonString("year")?.trim()?.take(4)?.toIntOrNull()
                DoubanSubject(
                    id = id,
                    title = title,
                    year = year,
                    coverUrl = DoubanMovieSearch.posterUrl(target.jsonString("cover_url")),
                    altTitle = null,
                    type = type,
                )
            }.distinctBy { it.id }.take(RESULT_COUNT)

        /** 解析 movie.douban.com/j/subject_suggest 下拉补全数组（含片名、年份与类型）。 */
        internal fun parseSuggestions(json: String): List<DoubanSubject> {
            val items = MiniJson.parse(json) as? List<*> ?: return emptyList()
            return items.mapNotNull { item ->
                val map = item.asJsonMap() ?: return@mapNotNull null
                val type = map.jsonString("type")?.lowercase()
                if (type != null && type != "movie" && type != "tv" && type != "series") return@mapNotNull null
                val id = map.jsonString("id")?.trim().orEmpty()
                if (id.isEmpty()) return@mapNotNull null
                val title = CoverSearchParsing.cleanText(map.jsonString("title").orEmpty())
                if (title.isEmpty()) return@mapNotNull null
                val altTitle = CoverSearchParsing.cleanText(map.jsonString("sub_title").orEmpty())
                    .takeIf { it.isNotEmpty() && it != title }
                DoubanSubject(
                    id = id,
                    title = title,
                    year = map.jsonString("year")?.trim()?.take(4)?.toIntOrNull(),
                    coverUrl = DoubanMovieSearch.posterUrl(map.jsonString("img")),
                    altTitle = altTitle,
                    type = type,
                )
            }.distinctBy { it.id }.take(RESULT_COUNT)
        }

        /** 解析 m.douban.com/search 移动站 HTML 结果（无年份与类型，后续由详情接口校验）。 */
        internal fun parseMobileSearchHtml(html: String): List<DoubanSubject> {
            val text = CoverSearchParsing.htmlUnescape(html)
            return HTML_SUBJECT.findAll(text).mapNotNull { match ->
                val id = match.groupValues[1]
                val block = match.groupValues[2]
                val rawTitle = HTML_TITLE.find(block)?.groupValues?.get(1) ?: return@mapNotNull null
                val title = CoverSearchParsing.cleanText(CoverSearchParsing.stripTags(rawTitle))
                if (title.isEmpty()) return@mapNotNull null
                val img = HTML_IMG.find(block)?.groupValues?.get(1)
                DoubanSubject(
                    id = id,
                    title = title,
                    year = null,
                    coverUrl = DoubanMovieSearch.posterUrl(img),
                    altTitle = null,
                    type = null,
                )
            }.distinctBy { it.id }.take(RESULT_COUNT).toList()
        }

        /** 按片名与年份匹配度排序候选：片名需精确/别名/去季号命中（不得仅为包含匹配），年份不得明显冲突。 */
        internal fun rankSubjects(subjects: List<DoubanSubject>, request: CoverRequest): List<DoubanSubject> {
            data class Scored(val subject: DoubanSubject, val score: Int, val index: Int)

            return subjects.mapIndexedNotNull { index, subject ->
                val candidate = CoverCandidate(
                    title = subject.title,
                    year = subject.year,
                    url = subject.coverUrl ?: REFERER,
                    altTitle = subject.altTitle,
                    source = DoubanMovieSearch.SOURCE,
                )
                val titleScore = CoverMatcher.titleStrength(candidate, request)
                if (titleScore < 8) return@mapIndexedNotNull null
                val yearScore = CoverMatcher.yearStrength(candidate, request)
                if (yearScore <= -6) return@mapIndexedNotNull null
                Scored(subject, titleScore * 10 + yearScore, index)
            }
                .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.index })
                .map { it.subject }
        }

        internal fun pickSubject(subjects: List<DoubanSubject>, request: CoverRequest): DoubanSubject? =
            rankSubjects(subjects, request).firstOrNull()

        internal fun parseDetail(json: String): DoubanDetail? {
            val root = MiniJson.parse(json).asJsonMap() ?: return null
            val title = CoverSearchParsing.cleanText(root.jsonString("title").orEmpty())
            if (title.isEmpty()) return null
            val titles = buildList {
                root.jsonString("original_title")?.let { add(CoverSearchParsing.cleanText(it)) }
                addAll(root.jsonStringList("aka").map { CoverSearchParsing.cleanText(it) })
            }.filter { it.isNotBlank() }.distinct()
            val year = root.jsonString("year")?.trim()?.take(4)?.toIntOrNull() ?: root.jsonInt("year")
            val ratingObject = root.jsonObject("rating")
            var rating = ratingObject?.jsonDouble("value")
            if (rating != null) {
                if (rating > 10.0) rating /= 10.0
                if (rating <= 0.0) rating = null
            }
            val intro = CoverSearchParsing.cleanText(root.jsonString("intro").orEmpty())
                .takeIf { it.isNotEmpty() }
            val pubdate = when (val value = root["pubdate"]) {
                is List<*> -> value.mapNotNull { (it as? String)?.trim() }.filter { it.isNotEmpty() }
                    .joinToString(" / ").takeIf { it.isNotEmpty() }
                is String -> value.trim().takeIf { it.isNotEmpty() }
                else -> null
            }
            val durations = when (val value = root["durations"]) {
                is List<*> -> value.mapNotNull { (it as? String)?.trim() }.filter { it.isNotEmpty() }
                    .joinToString(" / ").takeIf { it.isNotEmpty() }
                is String -> value.trim().takeIf { it.isNotEmpty() }
                else -> null
            }?.let { CoverSearchParsing.cleanText(it) }
            return DoubanDetail(
                id = root.jsonString("id"),
                title = title,
                titles = titles,
                year = year,
                coverUrl = parseCoverUrl(root),
                intro = intro,
                rating = rating,
                ratingCount = ratingObject?.jsonInt("count"),
                genres = root.jsonStringList("genres"),
                directors = parseNames(root.jsonArray("directors")),
                actors = parseNames(root.jsonArray("actors")).take(8),
                countries = root.jsonStringList("countries"),
                pubdate = pubdate,
                durations = durations,
            )
        }

        internal fun parseReviews(json: String): List<MediaReview> {
            val root = MiniJson.parse(json).asJsonMap() ?: return emptyList()
            return root.jsonArray("interests").orEmpty().mapNotNull { item ->
                val map = item.asJsonMap() ?: return@mapNotNull null
                val content = CoverSearchParsing.cleanText(map.jsonString("comment").orEmpty())
                if (content.isEmpty()) return@mapNotNull null
                val stars = map.jsonObject("rating")?.jsonDouble("value")?.let { value ->
                    (if (value > 5.0) value / 2.0 else value).toInt().coerceIn(0, 5)
                }
                MediaReview(
                    author = map.jsonObject("user")?.jsonString("name")?.trim().orEmpty(),
                    content = content,
                    stars = stars,
                    votes = map.jsonInt("vote_count"),
                    time = map.jsonString("create_time")?.substringBefore(' ')?.takeIf { it.isNotBlank() },
                    source = REVIEW_SOURCE,
                )
            }.distinctBy { it.content }.take(REVIEW_COUNT)
        }

        private fun parseNames(items: List<Any?>?): List<String> =
            items.orEmpty().mapNotNull { item ->
                item.asJsonMap()?.jsonString("name")?.trim()?.takeIf { it.isNotEmpty() }
            }.distinct()

        private fun parseCoverUrl(root: Map<String, Any?>): String? {
            val pic = root.jsonObject("pic")
            val images = root.jsonObject("images")
            val coverImage = root.jsonObject("cover")?.jsonObject("image")
            return listOfNotNull(
                pic?.jsonString("large"),
                pic?.jsonString("normal"),
                root.jsonString("cover_url"),
                images?.jsonString("large"),
                images?.jsonString("medium"),
                coverImage?.jsonObject("large")?.jsonString("url"),
                coverImage?.jsonObject("normal")?.jsonString("url"),
            ).firstNotNullOfOrNull { DoubanMovieSearch.posterUrl(it) }
        }
    }
}
