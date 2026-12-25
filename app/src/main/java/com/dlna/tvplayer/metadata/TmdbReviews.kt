package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest

internal object TmdbReviews {
    suspend fun fetch(
        meta: MediaMetadata,
        request: CoverRequest?,
        page: Int,
        get: suspend (String, List<Pair<String, String>>) -> String?,
    ): ReviewFetchResult? {
        val empty = ReviewFetchResult(emptyList(), doubanCursor = 0, doubanExhausted = true)
        var id = meta.tmdbId
        var type = meta.tmdbType ?: "movie"
        if (id == null) {
            val code = request?.takeIf { it.hasProductCode }?.title
            val titles = listOfNotNull(
                code, meta.title, meta.originalTitle, request?.takeUnless { it.fingerprintOnly }?.title,
                code?.let { meta.title.removePrefix(it).trimStart(' ', ':', '：', '-') },
            ).filter { it.isNotBlank() }.distinct()
            val names = titles.map(CoverMatcher::normalizeTitle).filter { it.isNotEmpty() }.toSet()
            val types = if (request?.isSeriesRequest == true) listOf("tv", "movie") else listOf("movie", "tv")
            var failed = false
            search@ for (kind in types) {
                for (query in titles) {
                    val body = get("search/$kind", listOf(
                        "query" to query, "include_adult" to "true", "language" to "zh-CN",
                    ))
                    if (body == null || MiniJson.parse(body).asJsonMap()?.jsonArray("results") == null) {
                        failed = true
                        continue
                    }
                    val matches = TmdbSearchParsing.parseSearch(body, kind).filter { item ->
                        val year = meta.year ?: request?.year
                        (year == null || item.year == null || item.year == year) &&
                            listOfNotNull(item.title, item.originalTitle).any {
                                CoverMatcher.normalizeTitle(it) in names
                            }
                    }
                    val match = matches.singleOrNull() ?: continue
                    id = match.id
                    type = kind
                    break@search
                }
            }
            if (id == null) return if (failed) null else empty
        }
        if (type != "movie" && type != "tv") return null
        val body = get("$type/$id/reviews", listOf("page" to page.toString(), "language" to ""))
            ?: return null
        val root = MiniJson.parse(body).asJsonMap() ?: return null
        val results = root.jsonArray("results") ?: return null
        val reviews = results.mapNotNull { entry ->
            val row = entry.asJsonMap() ?: return@mapNotNull null
            val content = row.jsonString("content")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val author = row.jsonObject("author_details")
            MediaReview(
                author = row.jsonString("author")?.takeIf { it.isNotBlank() }
                    ?: author?.jsonString("username").orEmpty(),
                content = content,
                stars = author?.jsonDouble("rating")?.takeIf { it in 0.0..10.0 }?.let { Math.round(it / 2).toInt() },
                time = row.jsonString("created_at")?.take(10),
                source = "TMDB",
            )
        }
        return empty.copy(
            reviews = appendReviews(emptyList(), reviews),
            tmdbId = id, tmdbType = type, tmdbPage = page,
            tmdbExhausted = results.isEmpty() || page >= (root.jsonInt("total_pages") ?: page),
        )
    }
}
