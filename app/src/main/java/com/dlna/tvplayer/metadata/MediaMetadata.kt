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
    /** 豆瓣条目的原名/又名，用于外文文件名与本地化片名互相校验。 */
    val aliases: List<String> = emptyList(),
    val year: Int? = null,
    val coverUrl: String? = null,
    val intro: String? = null,
    /** 0..10 评分。 */
    val rating: Double? = null,
    val ratingCount: Int? = null,
    val genres: List<String> = emptyList(),
    val directors: List<String> = emptyList(),
    val actors: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val pubdate: String? = null,
    val durations: String? = null,
    val doubanId: String? = null,
    val reviews: List<MediaReview> = emptyList(),
    /** 影评抓取版本，低于 [REVIEWS_REVISION] 的旧缓存会在进入介绍页时补全多来源影评。 */
    val reviewsRevision: Int = 0,
    val fetchedAt: Long = 0L,
    val found: Boolean = true,
) {
    val isComplete: Boolean
        get() = isDetailReady() && reviews.any { it.content.isNotBlank() }

    /**
     * 是否具备进入介绍页的基本信息：有封面与简介，影评可为空。
     * [hasLocalCover] 表示 DLNA 提供了本地封面地址，可在豆瓣封面缺失时替代。
     */
    fun isDetailReady(hasLocalCover: Boolean = false): Boolean =
        found && !intro.isNullOrBlank() && (!coverUrl.isNullOrBlank() || hasLocalCover)

    fun toJson(): String = MiniJson.stringify(
        mapOf(
            "key" to key,
            "title" to title,
            "aliases" to aliases,
            "year" to year,
            "coverUrl" to coverUrl,
            "intro" to intro,
            "rating" to rating,
            "ratingCount" to ratingCount,
            "genres" to genres,
            "directors" to directors,
            "actors" to actors,
            "countries" to countries,
            "pubdate" to pubdate,
            "durations" to durations,
            "doubanId" to doubanId,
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
            "fetchedAt" to fetchedAt,
            "found" to found,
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
                    intro = root.jsonString("intro"),
                    rating = root.jsonDouble("rating"),
                    ratingCount = root.jsonInt("ratingCount"),
                    genres = root.jsonStringList("genres"),
                    directors = root.jsonStringList("directors"),
                    actors = root.jsonStringList("actors"),
                    countries = root.jsonStringList("countries"),
                    pubdate = root.jsonString("pubdate"),
                    durations = root.jsonString("durations"),
                    doubanId = root.jsonString("doubanId"),
                    reviews = reviews,
                    reviewsRevision = root.jsonInt("reviewsRevision") ?: 0,
                    fetchedAt = root.jsonDouble("fetchedAt")?.toLong() ?: 0L,
                    found = root["found"] as? Boolean ?: true,
                )
            }.getOrNull()
        }
    }
}
