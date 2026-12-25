package com.dlna.tvplayer.metadata

/** 一条影视短评/影评。 */
data class MediaReview(
    val author: String = "",
    val content: String = "",
    /** 0..5 星，无评分时为 null。 */
    val stars: Int? = null,
    val votes: Int? = null,
    val time: String? = null,
    /** 影评来源，例如“豆瓣”“猫眼”。 */
    val source: String = "",
)

/**
 * 影视元数据（本地持久化缓存）。
 * [found] 为 false 表示抓取失败的负缓存条目，[fetchedAt] 用于判断负缓存是否过期。
 * [isDetailReady] 为 true 时进入介绍页：有封面与简介即可，影评可缺失（介绍页显示“暂无影评”）。
 * [isComplete] 表示封面、简介与影评全部齐全。
 */
data class MediaMetadata(
    val key: String,
    val title: String,
    /** 原始片名/别名（豆瓣原名、TMDB original_title 等），用于外文文件名与本地化片名互相校验。 */
    val aliases: List<String> = emptyList(),
    val year: Int? = null,
    val coverUrl: String? = null,
    /** 横版背景图（TMDB backdrop），详情页作为背景展示。 */
    val backdropUrl: String? = null,
    /** 多张横版背景图，详情页按序轮播。 */
    val backdropUrls: List<String> = emptyList(),
    val intro: String? = null,
    val tagline: String? = null,
    /** TMDB 剧集单集资讯：本集标题、剧情、剧照与播出日期。 */
    val episodeTitle: String? = null,
    val episodeOverview: String? = null,
    val episodeStillUrl: String? = null,
    val episodeAirDate: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    /** 制作公司/出品公司。 */
    val companies: List<String> = emptyList(),
    /** TMDB 作品状态（Released / Returning Series / Ended 等原始值，展示时本地化）。 */
    val status: String? = null,
    /** 所属系列/合集名称。 */
    val collection: String? = null,
    val seasonCount: Int? = null,
    val episodeCount: Int? = null,
    val imdbId: String? = null,
    /** 0..10 评分；[ratingSource] 标注评分平台，不跨平台平均。 */
    val rating: Double? = null,
    val ratingCount: Int? = null,
    /** 评分来源，如“豆瓣”“TMDB”；旧缓存为空时按豆瓣处理。 */
    val ratingSource: String? = null,
    val genres: List<String> = emptyList(),
    val directors: List<String> = emptyList(),
    val actors: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val pubdate: String? = null,
    val durations: String? = null,
    val doubanId: String? = null,
    val tmdbId: Int? = null,
    /** TMDB 媒体类型：movie 或 tv。 */
    val tmdbType: String? = null,
    /** 原始语言片名，如 Interstellar。 */
    val originalTitle: String? = null,
    val reviews: List<MediaReview> = emptyList(),
    /** 影评抓取版本，低于 [REVIEWS_REVISION] 的旧缓存会在进入介绍页时补全多来源影评。 */
    val reviewsRevision: Int = 0,
    val tmdbReviewPage: Int = 0,
    /** 豆瓣影评下一页起始偏移，0 表示旧缓存未记录（按首屏条数续抓）。 */
    val doubanReviewCursor: Int = 0,
    /** 豆瓣影评是否已没有更多。 */
    val doubanReviewsExhausted: Boolean = false,
    /** 猫眼影片 ID，用于增量抓取后续短评页。 */
    val maoyanId: String? = null,
    /** 猫眼短评下一页偏移，0 表示旧缓存未记录（按首屏条数续抓）。 */
    val maoyanReviewCursor: Int = 0,
    /** 猫眼短评是否已没有更多。 */
    val maoyanReviewsExhausted: Boolean = false,
    /** 所有影评来源都已没有更多。 */
    val reviewsExhausted: Boolean = false,
    val fetchedAt: Long = 0L,
    val found: Boolean = true,
    /** 用户手动从候选列表选定的元数据：固定使用该结果，自动抓取不再覆盖，直到下次手动更新。 */
    val pinned: Boolean = false,
) {
    val usesTmdbReviews: Boolean get() = key.startsWith("adult:")
    val requiredReviewsRevision: Int get() = if (usesTmdbReviews) 3 else REVIEWS_REVISION
    val needsReviews: Boolean get() = found && reviewsRevision < requiredReviewsRevision

    val isComplete: Boolean
        get() = isDetailReady() && reviews.any { it.content.isNotBlank() }

    /**
     * 是否具备进入介绍页的基本信息：有封面与简介，影评可为空。
     * [hasLocalCover] 表示 DLNA 提供了本地封面地址，可在豆瓣封面缺失时替代。
     */
    fun isDetailReady(hasLocalCover: Boolean = false): Boolean =
        found && (!intro.isNullOrBlank() || !episodeOverview.isNullOrBlank() ||
            (key.startsWith("adult:") && coverUrl?.startsWith("https://thumb.theporndb.net/") == true &&
                (actors.isNotEmpty() || companies.isNotEmpty() || !pubdate.isNullOrBlank()))) &&
            (!coverUrl.isNullOrBlank() || hasLocalCover)

    fun toJson(): String = MiniJson.stringify(
        mapOf(
            "key" to key,
            "title" to title,
            "aliases" to aliases,
            "year" to year,
            "coverUrl" to coverUrl,
            "backdropUrl" to backdropUrl,
            "backdropUrls" to backdropUrls,
            "intro" to intro,
            "tagline" to tagline,
            "episodeTitle" to episodeTitle,
            "episodeOverview" to episodeOverview,
            "episodeStillUrl" to episodeStillUrl,
            "episodeAirDate" to episodeAirDate,
            "seasonNumber" to seasonNumber,
            "episodeNumber" to episodeNumber,
            "companies" to companies,
            "status" to status,
            "collection" to collection,
            "seasonCount" to seasonCount,
            "episodeCount" to episodeCount,
            "imdbId" to imdbId,
            "rating" to rating,
            "ratingCount" to ratingCount,
            "ratingSource" to ratingSource,
            "genres" to genres,
            "directors" to directors,
            "actors" to actors,
            "countries" to countries,
            "languages" to languages,
            "pubdate" to pubdate,
            "durations" to durations,
            "doubanId" to doubanId,
            "tmdbId" to tmdbId,
            "tmdbType" to tmdbType,
            "originalTitle" to originalTitle,
            "reviews" to reviews.map { review ->
                mapOf(
                    "author" to review.author,
                    "content" to review.content,
                    "stars" to review.stars,
                    "votes" to review.votes,
                    "time" to review.time,
                    "source" to review.source,
                )
            },
            "reviewsRevision" to reviewsRevision,
            "tmdbReviewPage" to tmdbReviewPage,
            "doubanReviewCursor" to doubanReviewCursor,
            "doubanReviewsExhausted" to doubanReviewsExhausted,
            "maoyanId" to maoyanId,
            "maoyanReviewCursor" to maoyanReviewCursor,
            "maoyanReviewsExhausted" to maoyanReviewsExhausted,
            "reviewsExhausted" to reviewsExhausted,
            "fetchedAt" to fetchedAt,
            "found" to found,
            "pinned" to pinned,
        ),
    )

    fun writeTo(file: java.io.File): Boolean {
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(toJson(), Charsets.UTF_8)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }.getOrDefault(false)
    }

    companion object {
        /** 当前多来源影评抓取版本。 */
        const val REVIEWS_REVISION = 2

        /** 影片影评缓存上限：增量抓取达到该数量后不再继续。 */
        const val MAX_REVIEWS = 60

        fun failure(key: String, title: String, year: Int?, fetchedAt: Long): MediaMetadata =
            MediaMetadata(key = key, title = title, year = year, fetchedAt = fetchedAt, found = false)

        fun readFrom(file: java.io.File): MediaMetadata? {
            if (!file.isFile) return null
            return runCatching {
                val root = MiniJson.parse(file.readText(Charsets.UTF_8)).asJsonMap() ?: return null
                val key = root.jsonString("key") ?: return null
                val reviews = root.jsonArray("reviews").orEmpty().mapNotNull { item ->
                    val map = item.asJsonMap() ?: return@mapNotNull null
                    val content = map.jsonString("content")?.trim().orEmpty()
                    if (content.isEmpty()) return@mapNotNull null
                    MediaReview(
                        author = map.jsonString("author").orEmpty(),
                        content = content,
                        stars = map.jsonInt("stars"),
                        votes = map.jsonInt("votes"),
                        time = map.jsonString("time"),
                        source = map.jsonString("source").orEmpty(),
                    )
                }
                MediaMetadata(
                    key = key,
                    title = root.jsonString("title").orEmpty(),
                    aliases = root.jsonStringList("aliases").map { it.trim() }.filter { it.isNotEmpty() },
                    year = root.jsonInt("year"),
                    coverUrl = root.jsonString("coverUrl"),
                    backdropUrl = root.jsonString("backdropUrl"),
                    backdropUrls = root.jsonStringList("backdropUrls"),
                    intro = root.jsonString("intro"),
                    tagline = root.jsonString("tagline"),
                    episodeTitle = root.jsonString("episodeTitle"),
                    episodeOverview = root.jsonString("episodeOverview"),
                    episodeStillUrl = root.jsonString("episodeStillUrl"),
                    episodeAirDate = root.jsonString("episodeAirDate"),
                    seasonNumber = root.jsonInt("seasonNumber"),
                    episodeNumber = root.jsonInt("episodeNumber"),
                    companies = root.jsonStringList("companies"),
                    status = root.jsonString("status"),
                    collection = root.jsonString("collection"),
                    seasonCount = root.jsonInt("seasonCount"),
                    episodeCount = root.jsonInt("episodeCount"),
                    imdbId = root.jsonString("imdbId"),
                    rating = root.jsonDouble("rating"),
                    ratingCount = root.jsonInt("ratingCount"),
                    ratingSource = root.jsonString("ratingSource"),
                    genres = root.jsonStringList("genres"),
                    directors = root.jsonStringList("directors"),
                    actors = root.jsonStringList("actors"),
                    countries = root.jsonStringList("countries"),
                    languages = root.jsonStringList("languages"),
                    pubdate = root.jsonString("pubdate"),
                    durations = root.jsonString("durations"),
                    doubanId = root.jsonString("doubanId"),
                    tmdbId = root.jsonInt("tmdbId"),
                    tmdbType = root.jsonString("tmdbType"),
                    originalTitle = root.jsonString("originalTitle"),
                    reviews = reviews,
                    tmdbReviewPage = root.jsonInt("tmdbReviewPage") ?: 0,
                    reviewsRevision = root.jsonInt("reviewsRevision") ?: 0,
                    doubanReviewCursor = root.jsonInt("doubanReviewCursor") ?: 0,
                    doubanReviewsExhausted = root["doubanReviewsExhausted"] as? Boolean ?: false,
                    maoyanId = root.jsonString("maoyanId"),
                    maoyanReviewCursor = root.jsonInt("maoyanReviewCursor") ?: 0,
                    maoyanReviewsExhausted = root["maoyanReviewsExhausted"] as? Boolean ?: false,
                    reviewsExhausted = root["reviewsExhausted"] as? Boolean ?: false,
                    fetchedAt = root.jsonDouble("fetchedAt")?.toLong() ?: 0L,
                    found = root["found"] as? Boolean ?: true,
                    pinned = root["pinned"] as? Boolean ?: false,
                )
            }.getOrNull()
        }
    }
}

/**
 * 增量合并影评：保留已有顺序与内容，新抓取到的条目按原顺序追加到末尾，
 * 按正文（忽略空白）去重，超过 [MediaMetadata.MAX_REVIEWS] 后截断。
 */
internal fun appendReviews(existing: List<MediaReview>, incoming: List<MediaReview>): List<MediaReview> {
    if (incoming.isEmpty()) return existing
    val result = ArrayList(existing)
    val seen = HashSet<String>()
    existing.forEach { seen += it.reviewSignature() }
    for (review in incoming) {
        val content = review.content.trim()
        if (content.isEmpty()) continue
        if (!seen.add(content.filterNot { it.isWhitespace() })) continue
        result += review.copy(content = content)
        if (result.size >= MediaMetadata.MAX_REVIEWS) break
    }
    return result
}

private fun MediaReview.reviewSignature(): String = content.filterNot { it.isWhitespace() }
