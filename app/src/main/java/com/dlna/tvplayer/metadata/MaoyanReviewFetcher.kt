package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverSearchParsing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class MaoyanMovie(
    val id: String,
    val title: String,
    val aliases: List<String>,
    val year: Int?,
)

/** 猫眼短评一页的抓取结果：影片 ID、本页短评、下一页偏移与是否已到底。 */
data class MaoyanReviewPage(
    val movieId: String,
    val reviews: List<MediaReview>,
    val nextOffset: Int,
    val exhausted: Boolean,
)

/**
 * 猫眼短评抓取：搜索匹配影片 → mmdb 短评接口。
 * 与豆瓣一致，仅在片名精确匹配且年份不冲突时才采用，避免串片。
 */
class MaoyanReviewFetcher(
    private val http: LanHttpClient = LanHttpClient(
        maxBytes = 2 * 1024 * 1024,
        connectTimeoutMs = 5_000,
        readTimeoutMs = 8_000,
    ),
    private val userAgent: String = USER_AGENT,
) {

    /**
     * 抓取一页猫眼短评：给出 [movieId] 时直接按 [offset] 续抓；
     * 否则按片名/别名搜索匹配影片后从 [offset] 开始抓取。失败返回 null。
     */
    suspend fun fetchPage(
        title: String,
        year: Int?,
        aliases: List<String> = emptyList(),
        offset: Int = 0,
        movieId: String? = null,
    ): MaoyanReviewPage? = withContext(Dispatchers.IO) {
        val id = movieId?.takeIf { it.isNotBlank() }
            ?: run {
                if (title.isBlank()) return@withContext null
                findMovie(title, year, aliases)?.id ?: return@withContext null
            }
        fetchCommentsPage(id, offset)
    }

    private suspend fun findMovie(title: String, year: Int?, aliases: List<String>): MaoyanMovie? {
        val queries = (listOf(title) + aliases)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_QUERIES)
        for (query in queries) {
            val body = attempt {
                http.get(searchUrl(query), allowCleartextLan = false, headers = headers())
            } ?: continue
            pickMovie(parseSearch(body), title, year, aliases)?.let { return it }
        }
        return null
    }

    private suspend fun fetchCommentsPage(movieId: String, offset: Int): MaoyanReviewPage? {
        val url = "https://m.maoyan.com/mmdb/comments/movie/${CoverSearchParsing.urlEncode(movieId)}.json" +
            "?offset=$offset&limit=$COMMENT_LIMIT&_v_=yes"
        val body = attempt { http.get(url, allowCleartextLan = false, headers = headers()) } ?: return null
        val root = MiniJson.parse(body).asJsonMap() ?: return null
        val rawCount = root.jsonArray("cmts").orEmpty().size
        val exhausted = rawCount < COMMENT_LIMIT
        return MaoyanReviewPage(
            movieId = movieId,
            reviews = parseComments(body),
            nextOffset = if (exhausted) offset else offset + COMMENT_LIMIT,
            exhausted = exhausted,
        )
    }

    private fun headers(): Map<String, String> = mapOf(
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
        null
    }

    companion object {
        const val REFERER = "https://m.maoyan.com/"
        const val REVIEW_SOURCE = "猫眼"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        const val REVIEW_COUNT = 12
        const val MAX_QUERIES = 3
        private const val COMMENT_LIMIT = REVIEW_COUNT

        internal fun searchUrl(query: String): String =
            "https://m.maoyan.com/ajax/search?kw=${CoverSearchParsing.urlEncode(query)}&cityId=1&stype=-1"

        internal fun parseSearch(json: String): List<MaoyanMovie> {
            val items = MiniJson.parse(json).asJsonMap()
                ?.jsonObject("movies")
                ?.jsonArray("list") ?: return emptyList()
            return items.mapNotNull { item ->
                val map = item.asJsonMap() ?: return@mapNotNull null
                val id = map.jsonString("id")?.trim().orEmpty()
                val title = CoverSearchParsing.cleanText(map.jsonString("nm").orEmpty())
                if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
                val aliases = buildList {
                    map.jsonString("enm")?.let { add(CoverSearchParsing.cleanText(it)) }
                    addAll(map.jsonStringList("movieAlias").map { CoverSearchParsing.cleanText(it) })
                }.filter { it.isNotBlank() }.distinct()
                val year = map.jsonString("rt")?.trim()?.take(4)?.toIntOrNull()
                MaoyanMovie(id = id, title = title, aliases = aliases, year = year)
            }
        }

        /** 严格选择匹配项：片名/别名需精确命中，年份不冲突，优先同片名且年份一致的条目。 */
        internal fun pickMovie(
            candidates: List<MaoyanMovie>,
            title: String,
            year: Int?,
            aliases: List<String> = emptyList(),
        ): MaoyanMovie? {
            val targets = (listOf(title) + aliases)
                .map { CoverMatcher.baseTitle(it) }
                .filter { it.isNotEmpty() }
                .toSet()
            if (targets.isEmpty()) return null
            data class Scored(val movie: MaoyanMovie, val score: Int, val index: Int)
            return candidates.mapIndexedNotNull { index, movie ->
                val names = listOf(movie.title) + movie.aliases
                val titleMatched = names.any { name ->
                    val normalized = CoverMatcher.normalizeTitle(name)
                    normalized.isNotEmpty() && (normalized in targets || CoverMatcher.baseTitle(name) in targets)
                }
                if (!titleMatched) return@mapIndexedNotNull null
                if (year != null && movie.year != null && abs(year - movie.year) > 1) {
                    return@mapIndexedNotNull null
                }
                val score = (if (year != null && movie.year == year) 20 else 0) +
                    (if (CoverMatcher.normalizeTitle(movie.title) in targets) 10 else 0)
                Scored(movie, score, index)
            }
                .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.index })
                .firstOrNull()
                ?.movie
        }

        internal fun parseComments(json: String): List<MediaReview> {
            val root = MiniJson.parse(json).asJsonMap() ?: return emptyList()
            return root.jsonArray("cmts").orEmpty().mapNotNull { item ->
                val map = item.asJsonMap() ?: return@mapNotNull null
                if (map.jsonInt("spoiler") == 1) return@mapNotNull null
                val content = CoverSearchParsing.cleanText(map.jsonString("content").orEmpty())
                if (content.isEmpty()) return@mapNotNull null
                val stars = map.jsonDouble("score")?.takeIf { it > 0 }?.let {
                    it.roundToInt().coerceIn(1, 5)
                }
                val votes = map.jsonInt("approve")?.takeIf { it > 0 }
                    ?: map.jsonInt("upCount")?.takeIf { it > 0 }
                MediaReview(
                    author = (map.jsonString("nick") ?: map.jsonString("nickName")).orEmpty().trim(),
                    content = content,
                    stars = stars,
                    votes = votes,
                    time = map.jsonString("time")?.substringBefore(' ')?.takeIf { it.isNotBlank() },
                    source = REVIEW_SOURCE,
                )
            }.distinctBy { it.content }.take(REVIEW_COUNT)
        }
    }
}
