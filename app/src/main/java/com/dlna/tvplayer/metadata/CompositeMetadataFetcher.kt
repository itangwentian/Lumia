package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest
import com.dlna.tvplayer.ui.home.CoverSearchParsing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 多来源元数据抓取：豆瓣（rexxar）+ TMDB 并发抓取基础资料后按字段缺口合并，
 * 两个来源各自独立失败不影响对方；影评仍由豆瓣/猫眼单独补全。
 */
class CompositeMetadataFetcher(
    private val douban: DoubanMetadataFetcher = DoubanMetadataFetcher(),
    private val tmdb: TmdbMetadataFetcher = TmdbMetadataFetcher(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun fetchBasic(request: CoverRequest): MediaMetadata? = withContext(Dispatchers.IO) {
        coroutineScope {
            val doubanDeferred = async { safe { douban.fetchBasic(request) } }
            val tmdbDeferred = async { safe { tmdb.fetch(request) } }
            val doubanMeta = doubanDeferred.await()
            val tmdbMeta = tmdbDeferred.await()
            MetadataMerger.merge(request, doubanMeta, tmdbMeta, clock())
        }
    }

    suspend fun fetchAdditionalReviews(meta: MediaMetadata, request: CoverRequest?): ReviewFetchResult? =
        douban.fetchAdditionalReviews(meta, request)

    /** 增量抓取下一页影评，供瀑布流浏览到末尾时追加。 */
    suspend fun fetchMoreReviews(
        meta: MediaMetadata,
        request: CoverRequest?,
        doubanStart: Int,
        maoyanOffset: Int,
    ): ReviewFetchResult? = douban.fetchMoreReviews(meta, request, doubanStart, maoyanOffset)

    private suspend fun <T> safe(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** 合并豆瓣与 TMDB 基础资料：中文简介/标题优先，评分保留原平台不跨平台平均。 */
internal object MetadataMerger {

    fun merge(
        request: CoverRequest,
        douban: MediaMetadata?,
        tmdb: MediaMetadata?,
        fetchedAt: Long,
    ): MediaMetadata? {
        val d = douban?.takeIf { it.found }
        val t = tmdb?.takeIf { it.found }
        if (d == null && t == null) return null

        val title = chooseTitle(request, d, t)
        val titleKey = CoverMatcher.normalizeTitle(title)
        val aliases = buildList {
            addAll(d?.aliases.orEmpty())
            addAll(t?.aliases.orEmpty())
            d?.title?.let { add(it) }
            t?.title?.let { add(it) }
            t?.originalTitle?.let { add(it) }
            addAll(request.aliases)
        }.map { CoverSearchParsing.cleanText(it).trim() }
            .filter { it.isNotBlank() && CoverMatcher.normalizeTitle(it) != titleKey }
            .distinctBy { CoverMatcher.normalizeTitle(it) }

        val doubanHasRating = d?.rating != null
        val rating = if (doubanHasRating) d?.rating else t?.rating
        val ratingCount = if (doubanHasRating) d?.ratingCount else t?.ratingCount
        val existingReviews = d?.reviews.orEmpty()
        val existingReviewsRevision = if (existingReviews.isNotEmpty()) d?.reviewsRevision ?: 0 else 0
        val ratingSource = when {
            doubanHasRating -> d?.ratingSource?.takeIf { it.isNotBlank() } ?: "豆瓣"
            t?.rating != null -> t.ratingSource?.takeIf { it.isNotBlank() } ?: "TMDB"
            else -> null
        }
        val backdropUrls = (t?.backdropUrls.orEmpty().ifEmpty { listOfNotNull(t?.backdropUrl) } +
            d?.backdropUrls.orEmpty().ifEmpty { listOfNotNull(d?.backdropUrl) })
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return MediaMetadata(
            key = request.cacheKey,
            title = title,
            aliases = aliases,
            year = d?.year ?: t?.year,
            coverUrl = d?.coverUrl?.takeIf { it.isNotBlank() } ?: t?.coverUrl,
            backdropUrl = t?.backdropUrl?.takeIf { it.isNotBlank() } ?: backdropUrls.firstOrNull() ?: d?.backdropUrl,
            backdropUrls = backdropUrls,
            intro = chooseLocalized(d?.intro, t?.intro),
            tagline = chooseLocalized(t?.tagline, d?.tagline),
            episodeTitle = t?.episodeTitle,
            episodeOverview = t?.episodeOverview,
            episodeStillUrl = t?.episodeStillUrl,
            episodeAirDate = t?.episodeAirDate,
            seasonNumber = t?.seasonNumber,
            episodeNumber = t?.episodeNumber,
            companies = t?.companies.orEmpty(),
            status = t?.status,
            collection = t?.collection,
            seasonCount = t?.seasonCount,
            episodeCount = t?.episodeCount,
            imdbId = t?.imdbId,
            rating = rating,
            ratingCount = ratingCount,
            ratingSource = ratingSource,
            genres = d?.genres?.takeIf { it.isNotEmpty() } ?: t?.genres.orEmpty(),
            directors = d?.directors?.takeIf { it.isNotEmpty() } ?: t?.directors.orEmpty(),
            actors = d?.actors?.takeIf { it.isNotEmpty() } ?: t?.actors.orEmpty(),
            countries = d?.countries?.takeIf { it.isNotEmpty() } ?: t?.countries.orEmpty(),
            languages = d?.languages?.takeIf { it.isNotEmpty() } ?: t?.languages.orEmpty(),
            pubdate = d?.pubdate?.takeIf { it.isNotBlank() } ?: t?.pubdate,
            durations = d?.durations?.takeIf { it.isNotBlank() } ?: t?.durations,
            doubanId = d?.doubanId?.takeIf { it.isNotBlank() },
            tmdbId = t?.tmdbId,
            tmdbType = t?.tmdbType,
            originalTitle = t?.originalTitle?.takeIf { it.isNotBlank() },
            reviews = existingReviews,
            reviewsRevision = existingReviewsRevision,
            doubanReviewCursor = d?.doubanReviewCursor ?: 0,
            doubanReviewsExhausted = d?.doubanReviewsExhausted ?: false,
            maoyanId = d?.maoyanId,
            maoyanReviewCursor = d?.maoyanReviewCursor ?: 0,
            maoyanReviewsExhausted = d?.maoyanReviewsExhausted ?: false,
            reviewsExhausted = d?.reviewsExhausted ?: false,
            fetchedAt = fetchedAt,
            found = true,
        )
    }

    private fun chooseTitle(request: CoverRequest, douban: MediaMetadata?, tmdb: MediaMetadata?): String {
        val candidates = listOfNotNull(
            douban?.title?.trim()?.takeIf { it.isNotEmpty() },
            tmdb?.title?.trim()?.takeIf { it.isNotEmpty() },
        )
        candidates.firstOrNull { name -> name.any { it.isCjk() } }?.let { return it }
        candidates.firstOrNull { CoverMatcher.matchLevel(it, request) == CoverMatcher.MATCH_EXACT }?.let { return it }
        return candidates.firstOrNull() ?: request.title
    }

    private fun chooseLocalized(preferred: String?, fallback: String?): String? {
        val first = preferred?.trim()?.takeIf { it.isNotEmpty() }
        val second = fallback?.trim()?.takeIf { it.isNotEmpty() }
        if (first != null && second != null) {
            if (first.any { it.isCjk() } || second.none { it.isCjk() }) return first
            return second
        }
        return first ?: second
    }

    private fun Char.isCjk(): Boolean = this in '\u4E00'..'\u9FFF'
}
