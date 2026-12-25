package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.BuildConfig
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.ui.home.CoverCandidate
import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest
import com.dlna.tvplayer.ui.home.CoverSearchParsing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.log10

internal data class TmdbSearchItem(
    val id: Int,
    val mediaType: String,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val overview: String?,
    val posterPath: String?,
    val backdropPath: String?,
    val rating: Double?,
    val ratingCount: Int?,
    val popularity: Double?,
)

internal data class TmdbDetail(
    val id: Int,
    val mediaType: String,
    val title: String,
    val originalTitle: String?,
    val aliases: List<String>,
    val year: Int?,
    val overview: String?,
    val tagline: String?,
    val posterPath: String?,
    val backdropPath: String?,
    val rating: Double?,
    val ratingCount: Int?,
    val genres: List<String>,
    val directors: List<String>,
    val actors: List<String>,
    val countries: List<String>,
    val languages: List<String>,
    val releaseDate: String?,
    val runtimeMinutes: Int?,
    val companies: List<String> = emptyList(),
    val status: String? = null,
    val collection: String? = null,
    val seasonCount: Int? = null,
    val episodeCount: Int? = null,
    val imdbId: String? = null,
    /** 剧集单集资讯（仅请求包含季/集时填充）。 */
    val episodeTitle: String? = null,
    val episodeOverview: String? = null,
    val episodeStillPath: String? = null,
    val episodeAirDate: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeRuntimeMinutes: Int? = null,
    /** /images 返回的多张横版背景图路径，已按语言与评分排序。 */
    val backdropPaths: List<String> = emptyList(),
) {
    val durations: String? get() =
        (episodeRuntimeMinutes?.takeIf { it > 0 } ?: runtimeMinutes?.takeIf { it > 0 })?.let { "${it}分钟" }
}

internal data class TmdbEpisode(
    val title: String? = null,
    val overview: String? = null,
    val stillPath: String? = null,
    val airDate: String? = null,
    val runtimeMinutes: Int? = null,
)

internal enum class TmdbCandidateDecision { REJECT, FALLBACK, ACCEPT }

/** TMDB 图片根地址与尺寸，来自 /configuration 并按实例缓存，失败时回退官方固定地址。 */
internal data class TmdbImageConfig(
    val secureBaseUrl: String,
    val posterSize: String,
    val backdropSize: String,
    val stillSize: String = "w780",
) {
    fun posterUrl(path: String?): String? = buildUrl(path, posterSize)

    fun backdropUrl(path: String?): String? = buildUrl(path, backdropSize)

    fun stillUrl(path: String?): String? = buildUrl(path, stillSize)

    private fun buildUrl(path: String?, size: String): String? {
        val value = path?.trim().orEmpty()
        if (value.isEmpty()) return null
        val normalizedPath = if (value.startsWith("/")) value else "/$value"
        val base = if (secureBaseUrl.endsWith("/")) secureBaseUrl else "$secureBaseUrl/"
        return base + size + normalizedPath
    }

    companion object {
        val FALLBACK = TmdbImageConfig(
            secureBaseUrl = "https://image.tmdb.org/t/p/",
            posterSize = "w500",
            backdropSize = "w1280",
            stillSize = "w780",
        )

        fun parse(body: String): TmdbImageConfig? {
            val root = MiniJson.parse(body).asJsonMap() ?: return null
            val images = root.jsonObject("images") ?: return null
            val rawBase = images.jsonString("secure_base_url")?.trim().orEmpty()
            if (rawBase.isBlank()) return null
            if (!rawBase.startsWith("https://", ignoreCase = true)) return null
            val httpsBase = rawBase
            val posterSizes = images.jsonStringList("poster_sizes")
            val backdropSizes = images.jsonStringList("backdrop_sizes")
            val stillSizes = images.jsonStringList("still_sizes")
            return TmdbImageConfig(
                secureBaseUrl = if (httpsBase.endsWith("/")) httpsBase else "$httpsBase/",
                posterSize = pickSize(posterSizes, listOf("w500", "w342", "w780", "original"), "w500"),
                backdropSize = pickSize(backdropSizes, listOf("w1280", "w780", "original"), "w1280"),
                stillSize = pickSize(stillSizes, listOf("w780", "w500", "original"), "w780"),
            )
        }

        private fun pickSize(available: List<String>, preferred: List<String>, fallback: String): String {
            for (preferredSize in preferred) {
                available.firstOrNull { it.equals(preferredSize, ignoreCase = true) }?.let { return it }
            }
            return fallback
        }
    }
}

/** TMDB 响应解析（纯函数，便于单测）。 */
internal object TmdbSearchParsing {

    fun parseSearch(body: String, mediaType: String): List<TmdbSearchItem> {
        val root = MiniJson.parse(body).asJsonMap() ?: return emptyList()
        val isTv = mediaType == "tv"
        return root.jsonArray("results").orEmpty().mapNotNull { entry ->
            val map = entry.asJsonMap() ?: return@mapNotNull null
            val id = map.jsonInt("id") ?: return@mapNotNull null
            val title = map.jsonString(if (isTv) "name" else "title")?.trim().orEmpty()
                .ifEmpty { map.jsonString(if (isTv) "original_name" else "original_title")?.trim().orEmpty() }
            if (title.isEmpty()) return@mapNotNull null
            val original = map.jsonString(if (isTv) "original_name" else "original_title")?.trim()
                ?.takeIf { it.isNotEmpty() && CoverMatcher.normalizeTitle(it) != CoverMatcher.normalizeTitle(title) }
            val date = map.jsonString(if (isTv) "first_air_date" else "release_date")?.trim()
            TmdbSearchItem(
                id = id,
                mediaType = mediaType,
                title = title,
                originalTitle = original,
                year = date?.yearFromDate(),
                overview = map.jsonString("overview")?.trim()?.takeIf { it.isNotEmpty() },
                posterPath = map.jsonString("poster_path")?.trim()?.takeIf { it.isNotEmpty() },
                backdropPath = map.jsonString("backdrop_path")?.trim()?.takeIf { it.isNotEmpty() },
                rating = map.jsonDouble("vote_average")?.takeIf { it > 0.0 },
                ratingCount = map.jsonInt("vote_count")?.takeIf { it > 0 },
                popularity = map.jsonDouble("popularity"),
            )
        }
    }

    fun parseDetail(body: String, mediaType: String, id: Int): TmdbDetail? {
        val root = MiniJson.parse(body).asJsonMap() ?: return null
        val isTv = mediaType == "tv"
        val title = root.jsonString(if (isTv) "name" else "title")?.trim().orEmpty()
            .ifEmpty { root.jsonString(if (isTv) "original_name" else "original_title")?.trim().orEmpty() }
        val originalTitle = root.jsonString(if (isTv) "original_name" else "original_title")?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (title.isEmpty() && originalTitle == null) return null
        val displayTitle = title.ifEmpty { originalTitle.orEmpty() }
        val date = root.jsonString(if (isTv) "first_air_date" else "release_date")?.trim()
        val credits = root.jsonObject("credits")
        val crew = credits?.jsonArray("crew").orEmpty()
        val directors = if (isTv) {
            buildList {
                addAll(root.jsonArray("created_by").names("name"))
                addAll(crew.filter { it.asJsonMap()?.jsonString("job") == "Director" }.names("name"))
            }
        } else {
            crew.filter { it.asJsonMap()?.jsonString("job") == "Director" }.names("name")
        }.map { CoverSearchParsing.cleanText(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)
        val actors = credits?.jsonArray("cast").names("name")
            .map { CoverSearchParsing.cleanText(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
        val countries = root.jsonArray("production_countries").names("name")
            .ifEmpty { root.jsonArray("origin_country").orEmpty().mapNotNull { countryName(it as? String) } }
            .map { CoverSearchParsing.cleanText(it) }
            .filter { it.isNotBlank() }
            .distinct()
        val languages = root.jsonArray("spoken_languages").orEmpty().mapNotNull { entry ->
            val map = entry.asJsonMap() ?: return@mapNotNull null
            val name = map.jsonString("name")?.trim().orEmpty().ifEmpty { map.jsonString("english_name")?.trim().orEmpty() }
            CoverSearchParsing.cleanText(name).takeIf { it.isNotBlank() }
        }.distinct().take(4)
        val alternative = root.jsonObject("alternative_titles")
            ?.jsonArray(if (isTv) "results" else "titles")
            .orEmpty()
            .mapNotNull { it.asJsonMap()?.jsonString("title")?.let { name -> CoverSearchParsing.cleanText(name) } }
            .filter { it.isNotBlank() && CoverMatcher.normalizeTitle(it) != CoverMatcher.normalizeTitle(displayTitle) }
            .distinct()
            .take(MAX_ALIASES)
        val runtime = if (isTv) {
            (root.jsonArray("episode_run_time").orEmpty().firstNotNullOfOrNull { (it as? Number)?.toInt()?.takeIf { m -> m > 0 } }
                ?: root.jsonObject("last_episode_to_air")?.jsonInt("runtime")?.takeIf { it > 0 })
        } else {
            root.jsonInt("runtime")?.takeIf { it > 0 }
        }
        val companies = root.jsonArray("production_companies").names("name")
            .map { CoverSearchParsing.cleanText(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(5)
        val collection = root.jsonObject("belongs_to_collection")?.jsonString("name")?.trim()
            ?.takeIf { it.isNotEmpty() }
        val imdbId = root.jsonObject("external_ids")?.jsonString("imdb_id")?.trim()
            ?.takeIf { it.isNotEmpty() }
        val backdropPaths = parseBackdropPaths(root)
        return TmdbDetail(
            id = id,
            mediaType = mediaType,
            title = displayTitle,
            originalTitle = originalTitle,
            aliases = alternative,
            year = date?.yearFromDate(),
            overview = root.jsonString("overview")?.trim()?.takeIf { it.isNotEmpty() },
            tagline = root.jsonString("tagline")?.trim()?.takeIf { it.isNotEmpty() },
            posterPath = root.jsonString("poster_path")?.trim()?.takeIf { it.isNotEmpty() },
            backdropPath = root.jsonString("backdrop_path")?.trim()?.takeIf { it.isNotEmpty() },
            rating = root.jsonDouble("vote_average")?.takeIf { it > 0.0 },
            ratingCount = root.jsonInt("vote_count")?.takeIf { it > 0 },
            genres = root.jsonArray("genres").names("name")
                .map { CoverSearchParsing.cleanText(it) }
                .filter { it.isNotBlank() }
                .distinct(),
            directors = directors,
            actors = actors,
            countries = countries,
            languages = languages,
            releaseDate = date?.takeIf { it.isNotEmpty() },
            runtimeMinutes = runtime,
            companies = companies,
            status = root.jsonString("status")?.trim()?.takeIf { it.isNotEmpty() },
            collection = collection,
            seasonCount = root.jsonInt("number_of_seasons")?.takeIf { it > 0 },
            episodeCount = root.jsonInt("number_of_episodes")?.takeIf { it > 0 },
            imdbId = imdbId,
            backdropPaths = backdropPaths,
        )
    }

    /** 从 append_to_response=images 的 backdrops 中挑选横版背景图：无文字/中文优先，其次评分与分辨率。 */
    private fun parseBackdropPaths(root: Map<String, Any?>): List<String> {
        val entries = root.jsonObject("images")?.jsonArray("backdrops").orEmpty().mapNotNull { entry ->
            val map = entry.asJsonMap() ?: return@mapNotNull null
            val path = map.jsonString("file_path")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val width = map.jsonInt("width") ?: 0
            val height = map.jsonInt("height") ?: 0
            if (width > 0 && height > 0 && width <= height) return@mapNotNull null
            val language = map.jsonString("iso_639_1")?.trim()?.lowercase().orEmpty()
            val languageRank = when (language) {
                "", "xx", "zh", "cn", "tw" -> 2
                "en" -> 1
                else -> 0
            }
            BackdropEntry(
                path = path,
                languageRank = languageRank,
                vote = map.jsonDouble("vote_average") ?: 0.0,
                width = width,
            )
        }
        return entries
            .sortedWith(
                compareByDescending<BackdropEntry> { it.languageRank }
                    .thenByDescending { it.vote }
                    .thenByDescending { it.width },
            )
            .map { it.path }
            .distinct()
            .take(MAX_BACKDROPS)
    }

    /** 解析 `/tv/{id}/season/{season}/episode/{episode}` 单集详情。 */
    fun parseEpisode(body: String): TmdbEpisode? {
        val root = MiniJson.parse(body).asJsonMap() ?: return null
        val episode = TmdbEpisode(
            title = root.jsonString("name")?.trim()?.takeIf { it.isNotEmpty() },
            overview = root.jsonString("overview")?.trim()?.takeIf { it.isNotEmpty() },
            stillPath = root.jsonString("still_path")?.trim()?.takeIf { it.isNotEmpty() },
            airDate = root.jsonString("air_date")?.trim()?.takeIf { it.isNotEmpty() },
            runtimeMinutes = root.jsonInt("runtime")?.takeIf { it > 0 },
        )
        if (episode.title == null && episode.overview == null && episode.stillPath == null &&
            episode.airDate == null && episode.runtimeMinutes == null
        ) {
            return null
        }
        return episode
    }

    private const val MAX_BACKDROPS = 8
    const val MAX_ALIASES = 24

    private data class BackdropEntry(
        val path: String,
        val languageRank: Int,
        val vote: Double,
        val width: Int,
    )

    private fun List<Any?>?.names(field: String): List<String> =
        orEmpty().mapNotNull { entry ->
            entry.asJsonMap()?.jsonString(field)?.trim()?.takeIf { it.isNotEmpty() }
        }

    private fun String.yearFromDate(): Int? {
        val trimmed = trim()
        if (trimmed.length < 4) return null
        return trimmed.take(4).toIntOrNull()?.takeIf { it in 1900..2100 }
    }

    private fun countryName(code: String?): String? {
        val key = code?.trim()?.uppercase().orEmpty()
        if (key.isEmpty()) return null
        return COUNTRY_NAMES[key] ?: key
    }

    private val COUNTRY_NAMES = mapOf(
        "CN" to "中国大陆",
        "HK" to "中国香港",
        "TW" to "中国台湾",
        "US" to "美国",
        "GB" to "英国",
        "JP" to "日本",
        "KR" to "韩国",
        "FR" to "法国",
        "DE" to "德国",
        "IT" to "意大利",
        "ES" to "西班牙",
        "IN" to "印度",
        "CA" to "加拿大",
        "AU" to "澳大利亚",
        "RU" to "俄罗斯",
        "TH" to "泰国",
        "SG" to "新加坡",
        "NZ" to "新西兰",
    )
}

internal fun tmdbTitleMatchLevel(request: CoverRequest, detail: TmdbDetail): Int {
    val names = buildList {
        add(detail.title)
        detail.originalTitle?.let { add(it) }
        addAll(detail.aliases)
    }
    return names.maxOfOrNull { CoverMatcher.matchLevel(it, request) } ?: CoverMatcher.MATCH_NONE
}

/**
 * TMDB 搜索条目的片名匹配强度：本地化结果主标题是译名、原名与请求片名精确一致时，
 * 与主标题精确命中同权，避免同名冷门新片仅因主标题恰好等于查询词而被排到前面。
 */
internal fun tmdbTitleStrength(item: TmdbSearchItem, request: CoverRequest): Int {
    val candidate = CoverCandidate(
        title = item.title,
        year = item.year,
        url = "",
        altTitle = item.originalTitle,
    )
    val strength = CoverMatcher.titleStrength(candidate, request)
    if (strength >= 10) return strength
    val targets = (listOf(request.title) + request.aliases)
        .map { CoverMatcher.normalizeTitle(it) }
        .filter { it.isNotEmpty() }
        .toSet()
    val exact = listOfNotNull(item.title, item.originalTitle)
        .map { CoverMatcher.normalizeTitle(it) }
        .any { it.isNotEmpty() && it in targets }
    return if (exact) 10 else strength
}

/** 排名并列时的决胜分：真实热度与票数，票数取对数避免极值主导。 */
private fun tmdbPopularityTieBreak(item: TmdbSearchItem): Double {
    val popularity = (item.popularity ?: 0.0).coerceIn(0.0, 200.0)
    val votes = (item.ratingCount ?: 0).coerceAtLeast(0)
    return (popularity + log10(1.0 + votes) * 10.0) / 10.0
}

/** 同名候选择优分：票数、热度与评分综合，用于无年份时在多个精确同名候选中挑选。 */
internal fun tmdbCandidateConfidence(item: TmdbSearchItem, detail: TmdbDetail): Double {
    val votes = (detail.ratingCount ?: item.ratingCount ?: 0).coerceAtLeast(0)
    val popularity = (item.popularity ?: 0.0).coerceAtLeast(0.0)
    val rating = (detail.rating ?: item.rating ?: 0.0).coerceAtLeast(0.0)
    return log10(1.0 + votes) * 10.0 + popularity + rating
}

/** 请求无年份且存在多个同名精确候选时，需要看完本轮候选再择优，不能拿到首个就接受。 */
internal fun shouldCompareTmdbCandidates(request: CoverRequest, items: List<TmdbSearchItem>): Boolean =
    request.year == null && items.count { tmdbTitleStrength(it, request) >= 10 } > 1

internal fun rankTmdbSearchItems(items: List<TmdbSearchItem>, request: CoverRequest): List<RankedItem> =
    items.mapNotNull { item ->
        val titleScore = tmdbTitleStrength(item, request)
        if (titleScore < 5) return@mapNotNull null
        val candidate = CoverCandidate(
            title = item.title,
            year = item.year,
            url = "",
            altTitle = item.originalTitle,
        )
        val yearScore = CoverMatcher.yearStrength(candidate, request)
        val score = titleScore * 100.0 + yearScore * 10.0 + tmdbPopularityTieBreak(item)
        RankedItem(item, titleScore, score)
    }.sortedWith(compareByDescending<RankedItem> { it.score }.thenByDescending { it.item.popularity ?: 0.0 })

internal data class RankedItem(val item: TmdbSearchItem, val titleScore: Int, val score: Double)

internal fun decideTmdbCandidate(request: CoverRequest, detail: TmdbDetail): TmdbCandidateDecision {
    if (detail.title.isBlank() && detail.originalTitle.isNullOrBlank()) return TmdbCandidateDecision.REJECT
    val level = tmdbTitleMatchLevel(request, detail)
    val names = buildList {
        add(detail.title)
        detail.originalTitle?.let { add(it) }
        addAll(detail.aliases)
    }
    // 片名本身包含年份（如 Reply 1988 被解析成片名 Reply + 年份 1988）时，年份不是发行年份。
    val titleYearMatched = names.any { CoverMatcher.matchesTitleWithYear(it, request) }
    val yearConflict = !titleYearMatched && request.year != null && detail.year != null &&
        abs(detail.year - request.year) > 1
    // 剧集文件名里的年份可能是单集播出年份，仅剧集候选且片名精确一致时不以年份硬拒绝。
    if (yearConflict && !(request.isSeriesRequest && detail.mediaType == "tv" && level == CoverMatcher.MATCH_EXACT)) {
        return TmdbCandidateDecision.REJECT
    }
    val durationConflict = detail.mediaType == "movie" &&
        CoverMatcher.durationConflicts(detail.runtimeMinutes, request.durationMinutes)
    return when (level) {
        CoverMatcher.MATCH_EXACT -> if (durationConflict) TmdbCandidateDecision.FALLBACK else TmdbCandidateDecision.ACCEPT
        CoverMatcher.MATCH_NEAR -> {
            if (CoverMatcher.durationStatus(request.durationMinutes, detail.durations) == true) {
                TmdbCandidateDecision.ACCEPT
            } else {
                TmdbCandidateDecision.FALLBACK
            }
        }
        else -> TmdbCandidateDecision.REJECT
    }
}

internal fun buildTmdbMetadata(
    request: CoverRequest,
    detail: TmdbDetail,
    imageConfig: TmdbImageConfig,
    fetchedAt: Long,
): MediaMetadata {
    val title = detail.title.ifBlank { detail.originalTitle.orEmpty() }.trim()
    val titleKey = CoverMatcher.normalizeTitle(title)
    val aliases = buildList {
        detail.originalTitle?.let { add(it) }
        addAll(detail.aliases)
    }.map { CoverSearchParsing.cleanText(it) }
        .filter { it.isNotBlank() && CoverMatcher.normalizeTitle(it) != titleKey }
        .distinctBy { CoverMatcher.normalizeTitle(it) }
    val backdropUrls = (detail.backdropPaths + listOfNotNull(detail.backdropPath))
        .distinct()
        .mapNotNull { imageConfig.backdropUrl(it) }
        .distinct()
    return MediaMetadata(
        key = request.cacheKey,
        title = title,
        aliases = aliases,
        year = detail.year,
        coverUrl = imageConfig.posterUrl(detail.posterPath),
        backdropUrl = backdropUrls.firstOrNull() ?: imageConfig.backdropUrl(detail.backdropPath),
        backdropUrls = backdropUrls,
        intro = detail.overview?.trim()?.takeIf { it.isNotEmpty() },
        tagline = detail.tagline?.trim()?.takeIf { it.isNotEmpty() },
        rating = detail.rating,
        ratingCount = detail.ratingCount,
        ratingSource = if (detail.rating != null) "TMDB" else null,
        genres = detail.genres,
        directors = detail.directors,
        actors = detail.actors,
        countries = detail.countries,
        languages = detail.languages,
        pubdate = detail.releaseDate ?: detail.year?.toString(),
        durations = detail.durations,
        episodeTitle = detail.episodeTitle?.trim()?.takeIf { it.isNotEmpty() },
        episodeOverview = detail.episodeOverview?.trim()?.takeIf { it.isNotEmpty() },
        episodeStillUrl = imageConfig.stillUrl(detail.episodeStillPath),
        episodeAirDate = detail.episodeAirDate?.trim()?.takeIf { it.isNotEmpty() },
        seasonNumber = detail.seasonNumber,
        episodeNumber = detail.episodeNumber,
        companies = detail.companies,
        status = detail.status,
        collection = detail.collection,
        seasonCount = detail.seasonCount,
        episodeCount = detail.episodeCount,
        imdbId = detail.imdbId,
        tmdbId = detail.id,
        tmdbType = detail.mediaType,
        originalTitle = detail.originalTitle,
        reviews = emptyList(),
        reviewsRevision = 0,
        fetchedAt = fetchedAt,
        found = true,
    )
}

/**
 * TMDB 影视资讯抓取：按电影/剧集分别检索（zh-CN 优先，缺简介时回退 zh-TW/en-US），
 * 校验片名、年份与片长后抓取详情（简介、标语、背景图、评分、类型、演职员、国家/语言、
 * 制作公司、状态、系列合集、IMDb ID、季/集规模），剧集带季集标记时再补抓单集标题、剧情、剧照与播出日期。
 * 凭据通过 BuildConfig 内嵌，仅在请求头/参数中使用，不展示在界面或日志中。
 */
class TmdbMetadataFetcher(
    private val readAccessToken: String = BuildConfig.TMDB_READ_ACCESS_TOKEN,
    private val apiKey: String = BuildConfig.TMDB_API_KEY,
    private val http: LanHttpClient = LanHttpClient(
        maxBytes = 4 * 1024 * 1024,
        connectTimeoutMs = 5_000,
        readTimeoutMs = 8_000,
    ),
    private val userAgent: String = USER_AGENT,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val isConfigured: Boolean = readAccessToken.isNotBlank() || apiKey.isNotBlank()
    private val configMutex = Mutex()

    @Volatile
    private var imageConfigCache: TmdbImageConfig? = null

    /** 最近一次可用的 API 域名，避免每次请求重复探测不可达域名。 */
    @Volatile
    private var activeBaseUrl: String? = null

    internal suspend fun reviews(meta: MediaMetadata, request: CoverRequest?, page: Int): ReviewFetchResult? {
        if (!isConfigured) return null
        return withContext(Dispatchers.IO) { TmdbReviews.fetch(meta, request, page, ::get) }
    }

    suspend fun fetch(request: CoverRequest): MediaMetadata? {
        if (!isConfigured) {
            // 未配置凭据属于能力缺失而非"无匹配"，标记为临时故障，不计入缓存清理计数。
            coroutineContext.markFetchFailure()
            return null
        }
        return withContext(Dispatchers.IO) {
            val mediaTypes = if (request.isSeriesRequest) listOf("tv", "movie") else listOf("movie", "tv")
            var fallback: TmdbDetail? = null
            var fallbackExact = false
            for (mediaType in mediaTypes) {
                val candidates = search(mediaType, request)
                val attempts = candidates.take(MAX_DETAIL_ATTEMPTS)
                val compareExact = shouldCompareTmdbCandidates(request, attempts)
                var bestAccepted: Pair<TmdbSearchItem, TmdbDetail>? = null
                for (item in attempts) {
                    val detail = fetchDetail(item) ?: continue
                    when (decideTmdbCandidate(request, detail)) {
                        TmdbCandidateDecision.REJECT -> continue
                        TmdbCandidateDecision.FALLBACK -> if (fallback == null) {
                            fallback = detail
                            fallbackExact = tmdbTitleMatchLevel(request, detail) == CoverMatcher.MATCH_EXACT
                        }
                        TmdbCandidateDecision.ACCEPT -> {
                            if (!compareExact) {
                                return@withContext toMetadata(request, withEpisode(request, detail))
                            }
                            if (bestAccepted == null ||
                                tmdbCandidateConfidence(item, detail) >
                                tmdbCandidateConfidence(bestAccepted.first, bestAccepted.second)
                            ) {
                                bestAccepted = item to detail
                            }
                        }
                    }
                }
                bestAccepted?.let { (_, detail) ->
                    return@withContext toMetadata(request, withEpisode(request, detail))
                }
                // 已有片名精确匹配的电影兜底时，不再转而匹配同名的其他剧集，避免把电影错配成剧集。
                if (fallbackExact) break
            }
            // 片名精确同名但片长不符时继续寻找更吻合候选，全部不吻合才退回原结果，避免元数据完全缺失。
            fallback?.let { toMetadata(request, withEpisode(request, it)) }
        }
    }

    /** 手动更新时列出 TMDB 检索到的同名候选（不按年份硬过滤，交由用户选择并固定）。 */
    suspend fun searchManualCandidates(request: CoverRequest): List<MetadataCandidate> {
        if (!isConfigured) return emptyList()
        return withContext(Dispatchers.IO) {
            val relaxed = request.copy(year = null)
            val mediaTypes = if (request.isSeriesRequest) listOf("tv", "movie") else listOf("movie", "tv")
            val collected = LinkedHashMap<String, Pair<MetadataCandidate, Double>>()
            for (mediaType in mediaTypes) {
                for (item in search(mediaType, relaxed)) {
                    val strength = tmdbTitleStrength(item, request)
                    if (strength < 5) continue
                    val score = strength * 100.0 +
                        CoverMatcher.yearStrength(
                            CoverCandidate(
                                title = item.title,
                                year = item.year,
                                url = "",
                                altTitle = item.originalTitle,
                            ),
                            request,
                        ) * 10.0 +
                        tmdbPopularityTieBreak(item) +
                        (item.rating ?: 0.0).coerceAtLeast(0.0) / 10.0
                    val candidate = MetadataCandidate(
                        title = item.title.trim().ifBlank { item.originalTitle.orEmpty().trim() },
                        originalTitle = item.originalTitle?.trim()?.takeIf { it.isNotEmpty() },
                        year = item.year,
                        tmdbId = item.id,
                        tmdbType = item.mediaType,
                        rank = score,
                    )
                    if (candidate.title.isEmpty()) continue
                    val key = "${item.mediaType}:${item.id}"
                    val existing = collected[key]
                    if (existing == null || score > existing.second) collected[key] = candidate to score
                }
                if (collected.size >= MAX_MANUAL_CANDIDATES) break
            }
            collected.values
                .sortedByDescending { it.second }
                .take(MAX_MANUAL_CANDIDATES)
                .map { it.first }
        }
    }

    /** 按用户选定的 TMDB 条目抓取、组装固定元数据。 */
    suspend fun fetchManualCandidate(request: CoverRequest, tmdbId: Int, mediaType: String): MediaMetadata? {
        if (!isConfigured) return null
        return withContext(Dispatchers.IO) {
            val item = TmdbSearchItem(
                id = tmdbId,
                mediaType = mediaType,
                title = "",
                originalTitle = null,
                year = null,
                overview = null,
                posterPath = null,
                backdropPath = null,
                rating = null,
                ratingCount = null,
                popularity = null,
            )
            val detail = fetchDetail(item) ?: return@withContext null
            if (detail.title.isBlank() && detail.originalTitle.isNullOrBlank()) return@withContext null
            toMetadata(request, withEpisode(request, detail))
        }
    }

    private suspend fun toMetadata(request: CoverRequest, detail: TmdbDetail): MediaMetadata {
        val hasImage = detail.posterPath != null || detail.backdropPath != null || detail.episodeStillPath != null
        val config = if (hasImage) imageConfig() else TmdbImageConfig.FALLBACK
        return buildTmdbMetadata(request, detail, config, clock())
    }

    private suspend fun search(mediaType: String, request: CoverRequest): List<TmdbSearchItem> {
        val queries = (listOf(request.title) + request.aliases)
            .flatMap { listOf(it, CoverMatcher.stripPartSuffix(it)) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_SEARCH_QUERIES)
        if (queries.isEmpty()) return emptyList()
        val allowYearFilter = mediaType == "movie" || !request.isSeriesRequest
        val collected = LinkedHashMap<Int, RankedItem>()
        fun collect(items: List<TmdbSearchItem>): Boolean {
            val ranked = rankItems(items, request)
            ranked.forEach { rankedItem ->
                val existing = collected[rankedItem.item.id]
                if (existing == null || rankedItem.score > existing.score) {
                    collected[rankedItem.item.id] = rankedItem
                }
            }
            return ranked.any { it.titleScore >= 8 }
        }
        // 中文检索结果片名多为本地化译名，英文片名在 zh-CN 结果中可能无法命中；
        // 未得到精确/别名级候选时再用 en-US 检索一次，避免漏掉英文命名的影片。
        suspend fun searchQuery(query: String, withYear: Boolean) {
            val zhStrong = collect(searchOnce(mediaType, query, request.year, withYear, "zh-CN"))
            if (!zhStrong) {
                collect(searchOnce(mediaType, query, request.year, withYear, "en-US"))
            }
        }
        for (query in queries) {
            searchQuery(query, allowYearFilter)
        }
        if (collected.values.none { it.titleScore >= 8 } && allowYearFilter && request.year != null) {
            for (query in queries) {
                searchQuery(query, withYear = false)
                if (collected.values.any { it.titleScore >= 8 }) break
            }
        }
        return collected.values
            .sortedWith(compareByDescending<RankedItem> { it.score }.thenByDescending { it.item.popularity ?: 0.0 })
            .map { it.item }
            .take(MAX_SEARCH_CANDIDATES)
    }

    private suspend fun searchOnce(
        mediaType: String,
        query: String,
        year: Int?,
        withYear: Boolean,
        language: String,
    ): List<TmdbSearchItem> {
        val path = if (mediaType == "tv") "search/tv" else "search/movie"
        val params = mutableListOf(
            "query" to query,
            "language" to language,
            "include_adult" to "false",
            "page" to "1",
        )
        if (withYear && year != null && year > 0) {
            if (mediaType == "tv") {
                params += "first_air_date_year" to year.toString()
            } else {
                params += "year" to year.toString()
            }
        }
        val body = get(path, params) ?: return emptyList()
        return TmdbSearchParsing.parseSearch(body, mediaType)
    }

    private fun rankItems(items: List<TmdbSearchItem>, request: CoverRequest): List<RankedItem> =
        rankTmdbSearchItems(items, request)

    private suspend fun fetchDetail(item: TmdbSearchItem): TmdbDetail? {
        var merged: TmdbDetail? = null
        for (language in FALLBACK_LANGUAGES) {
            val body = get("${item.mediaType}/${item.id}", detailParams(language)) ?: continue
            val parsed = TmdbSearchParsing.parseDetail(body, item.mediaType, item.id) ?: continue
            merged = if (merged == null) parsed else mergeDetail(merged, parsed)
            if (!merged.title.isBlank() && !merged.overview.isNullOrBlank()) break
        }
        val detail = merged ?: return null
        return detail.copy(
            title = detail.title.ifBlank { item.title },
            originalTitle = detail.originalTitle?.takeIf { it.isNotBlank() } ?: item.originalTitle,
            // 搜索接口命中的片名（可能是本地化片名）也作为别名参与候选校验，避免详情缺少英文别名时误拒。
            aliases = (detail.aliases + listOfNotNull(item.title, item.originalTitle))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct(),
            year = detail.year ?: item.year,
            overview = detail.overview?.takeIf { it.isNotBlank() } ?: item.overview,
            posterPath = detail.posterPath ?: item.posterPath,
            backdropPath = detail.backdropPath ?: item.backdropPath,
            rating = detail.rating ?: item.rating,
            ratingCount = detail.ratingCount ?: item.ratingCount,
        )
    }

    private fun mergeDetail(primary: TmdbDetail, fallback: TmdbDetail): TmdbDetail = primary.copy(
        title = primary.title.ifBlank { fallback.title },
        originalTitle = primary.originalTitle?.takeIf { it.isNotBlank() } ?: fallback.originalTitle,
        aliases = (primary.aliases + fallback.aliases).distinct().take(TmdbSearchParsing.MAX_ALIASES),
        year = primary.year ?: fallback.year,
        overview = primary.overview?.takeIf { it.isNotBlank() } ?: fallback.overview,
        tagline = primary.tagline?.takeIf { it.isNotBlank() } ?: fallback.tagline,
        posterPath = primary.posterPath ?: fallback.posterPath,
        backdropPath = primary.backdropPath ?: fallback.backdropPath,
        rating = primary.rating ?: fallback.rating,
        ratingCount = primary.ratingCount ?: fallback.ratingCount,
        genres = primary.genres.ifEmpty { fallback.genres },
        directors = primary.directors.ifEmpty { fallback.directors },
        actors = primary.actors.ifEmpty { fallback.actors },
        countries = primary.countries.ifEmpty { fallback.countries },
        languages = primary.languages.ifEmpty { fallback.languages },
        releaseDate = primary.releaseDate ?: fallback.releaseDate,
        runtimeMinutes = primary.runtimeMinutes ?: fallback.runtimeMinutes,
        companies = primary.companies.ifEmpty { fallback.companies },
        status = primary.status?.takeIf { it.isNotBlank() } ?: fallback.status,
        collection = primary.collection?.takeIf { it.isNotBlank() } ?: fallback.collection,
        seasonCount = primary.seasonCount ?: fallback.seasonCount,
        episodeCount = primary.episodeCount ?: fallback.episodeCount,
        imdbId = primary.imdbId?.takeIf { it.isNotBlank() } ?: fallback.imdbId,
        episodeTitle = primary.episodeTitle?.takeIf { it.isNotBlank() } ?: fallback.episodeTitle,
        episodeOverview = primary.episodeOverview?.takeIf { it.isNotBlank() } ?: fallback.episodeOverview,
        episodeStillPath = primary.episodeStillPath ?: fallback.episodeStillPath,
        episodeAirDate = primary.episodeAirDate?.takeIf { it.isNotBlank() } ?: fallback.episodeAirDate,
        seasonNumber = primary.seasonNumber ?: fallback.seasonNumber,
        episodeNumber = primary.episodeNumber ?: fallback.episodeNumber,
        episodeRuntimeMinutes = primary.episodeRuntimeMinutes ?: fallback.episodeRuntimeMinutes,
        backdropPaths = (primary.backdropPaths + fallback.backdropPaths).distinct(),
    )

    /** 剧集请求带季/集信息时补抓单集标题、剧情、剧照、播出日期与时长；失败不影响主详情。 */
    private suspend fun withEpisode(request: CoverRequest, detail: TmdbDetail): TmdbDetail {
        if (detail.mediaType != "tv" || request.season == null || request.episode == null) return detail
        val season = request.season
        val episode = request.episode
        var info: TmdbEpisode? = null
        for (language in FALLBACK_LANGUAGES) {
            val body = get(
                "tv/${detail.id}/season/$season/episode/$episode",
                listOf("language" to language),
            ) ?: continue
            val parsed = TmdbSearchParsing.parseEpisode(body) ?: continue
            val current = if (info == null) parsed else mergeEpisode(info, parsed)
            info = current
            if (!current.title.isNullOrBlank() && !current.overview.isNullOrBlank()) break
        }
        return detail.copy(
            episodeTitle = info?.title,
            episodeOverview = info?.overview,
            episodeStillPath = info?.stillPath,
            episodeAirDate = info?.airDate,
            seasonNumber = season,
            episodeNumber = episode,
            episodeRuntimeMinutes = info?.runtimeMinutes,
        )
    }

    private fun mergeEpisode(primary: TmdbEpisode, fallback: TmdbEpisode): TmdbEpisode = TmdbEpisode(
        title = primary.title?.takeIf { it.isNotBlank() } ?: fallback.title,
        overview = primary.overview?.takeIf { it.isNotBlank() } ?: fallback.overview,
        stillPath = primary.stillPath ?: fallback.stillPath,
        airDate = primary.airDate?.takeIf { it.isNotBlank() } ?: fallback.airDate,
        runtimeMinutes = primary.runtimeMinutes ?: fallback.runtimeMinutes,
    )

    private suspend fun imageConfig(): TmdbImageConfig {
        imageConfigCache?.let { return it }
        return configMutex.withLock {
            imageConfigCache ?: run {
                val parsed = get("configuration")?.let { TmdbImageConfig.parse(it) }
                val resolved = parsed ?: TmdbImageConfig.FALLBACK
                imageConfigCache = resolved
                resolved
            }
        }
    }

    private fun detailParams(language: String): List<Pair<String, String>> = listOf(
        "language" to language,
        "append_to_response" to "credits,alternative_titles,external_ids,images",
        "include_image_language" to "zh,en,null",
    )

    private fun endpointUrl(
        baseUrl: String,
        path: String,
        params: List<Pair<String, String>> = emptyList(),
    ): String {
        val query = buildList {
            addAll(params)
            if (readAccessToken.isBlank() && apiKey.isNotBlank()) {
                add("api_key" to apiKey)
            }
        }
        val queryString = query.joinToString("&") { (key, value) ->
            "$key=${CoverSearchParsing.urlEncode(value)}"
        }
        return if (queryString.isEmpty()) {
            "$baseUrl/$path"
        } else {
            "$baseUrl/$path?$queryString"
        }
    }

    private fun headers(): Map<String, String> = buildMap {
        put("Accept", "application/json")
        put("User-Agent", userAgent)
        if (readAccessToken.isNotBlank()) {
            put("Authorization", "Bearer $readAccessToken")
        }
    }

    /**
     * 依次尝试可用 API 域名：优先使用直连更稳定的 api.tmdb.org，
     * 失败时回退官方 api.themoviedb.org，并记住最近成功的域名。
     */
    private suspend fun get(path: String, params: List<Pair<String, String>> = emptyList()): String? {
        val bases = buildList {
            activeBaseUrl?.let { add(it) }
            add(API_BASE_URL)
            add(FALLBACK_API_BASE_URL)
        }.distinct()
        for (base in bases) {
            val body = try {
                http.get(endpointUrl(base, path, params), allowCleartextLan = false, headers = headers())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                coroutineContext.markFetchFailure()
                null
            }
            if (body != null) {
                activeBaseUrl = base
                return body
            }
        }
        return null
    }

    companion object {
        const val API_BASE_URL = "https://api.tmdb.org/3"
        const val FALLBACK_API_BASE_URL = "https://api.themoviedb.org/3"
        private const val USER_AGENT = "CineNest/1.0 (Android TV)"
        private const val MAX_SEARCH_QUERIES = 3
        private const val MAX_SEARCH_CANDIDATES = 6
        private const val MAX_DETAIL_ATTEMPTS = 3
        private const val MAX_MANUAL_CANDIDATES = 8
        private val FALLBACK_LANGUAGES = listOf("zh-CN", "zh-TW", "en-US")
    }
}
