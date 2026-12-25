package com.dlna.tvplayer.ui.home

import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.dlna.LanHttpPolicy
import com.dlna.tvplayer.metadata.MiniJson
import com.dlna.tvplayer.metadata.asJsonMap
import com.dlna.tvplayer.metadata.jsonArray
import com.dlna.tvplayer.metadata.jsonObject
import com.dlna.tvplayer.metadata.jsonString
import com.dlna.tvplayer.subtitle.SubtitleFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import kotlin.math.abs

/** 封面检索所需信息：清洗后的片名、别名、发行年份与媒体时长（分钟）。 */
private val PRODUCT_CODE = Regex("[A-Z]{2,8}-[0-9]{3,6}")

data class CoverRequest(
    val title: String,
    val year: Int? = null,
    val aliases: List<String> = emptyList(),
    val durationMinutes: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val adult: Boolean = false,
) {
    /** 文件名带季/集信息时按剧集处理，检索 TMDB 时优先 /search/tv。 */
    val isSeriesRequest: Boolean get() = season != null || episode != null
    val fingerprintOnly: Boolean get() = adult && title.startsWith(com.dlna.tvplayer.metadata.AdultNameResolver.UNKNOWN)
    val hasProductCode: Boolean get() = adult && PRODUCT_CODE.matches(title)

    /**
     * 元数据与封面缓存键：片名 + 年份（剧集追加季/集）。
     * 使用不含版本前缀的稳定键，避免检索规则升级后旧缓存不可达而等同于丢失；
     * 数据结构变化由读取时的片名/年份校验与字段默认值兜底。
     */
    val cacheKey: String
        get() = buildString {
            if (adult) append("adult:")
            append(title).append('#').append(year ?: "")
            if (isSeriesRequest) append("#tv").append(season ?: "").append('e').append(episode ?: "")
        }
}

/** 封面检索关键词：清洗文件名中的集数、清晰度、发布组等标签，保留片名、别名与年份。 */
object CoverQuery {

    private val LEADING_BRACKETS = Regex("^\\s*(?:\\[[^\\]]*\\]|【[^】]*】)+\\s*")

    private val productCode = Regex("""(?i)(?<![a-z0-9])([a-z]{2,8})[-_ ](\d{3,6})(?!\d)""")

    private const val CACHE_LIMIT = 2048

    private class CachedRequest(val value: CoverRequest?)

    /** 片名解析涉及 Unicode 规范化与正则，结果按原始片名+时长缓存，避免列表装配/元数据回填/刷新重复解析。 */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, CachedRequest>()

    fun fromTitle(raw: String?, durationMs: Long? = null, adult: Boolean = false): CoverRequest? {
        if (adult) {
            if (raw?.startsWith(com.dlna.tvplayer.metadata.AdultNameResolver.UNKNOWN) == true) return CoverRequest(raw, adult = true)
            val parsed = fromTitle(raw, durationMs)
            val code = productCode.find(raw.orEmpty())?.let {
                "${it.groupValues[1].uppercase()}-${it.groupValues[2]}"
            }
            if (code != null) return CoverRequest(code, durationMinutes = parsed?.durationMinutes, adult = true)
            return parsed?.copy(adult = true)
        }
        val title = raw?.trim().orEmpty()
        if (title.isEmpty()) return null
        val cacheKey = "$title\u0000${durationMs ?: -1L}"
        cache[cacheKey]?.let { return it.value }
        val request = parseTitle(title, durationMs)
        if (cache.size >= CACHE_LIMIT) cache.clear()
        cache[cacheKey] = CachedRequest(request)
        return request
    }

    private fun parseTitle(title: String, durationMs: Long?): CoverRequest? {
        val rawNormalized = Normalizer.normalize(title, Normalizer.Form.NFKC).trim()
        if (rawNormalized.isEmpty()) return null
        val stripped = rawNormalized.replace(LEADING_BRACKETS, "").trim()
        // 清洗前导方括号后若只剩扩展名或为空（整名均由方括号分组构成），保留原名交由解析器处理。
        val normalized = if (isMeaningfulName(stripped)) stripped else rawNormalized
        val parsed = runCatching { SubtitleFileName.parse(normalized) }.getOrNull()
        val name = cleanTitle(parsed?.title.orEmpty().ifBlank { normalized })
        if (!isUsefulTitle(name)) return null
        val primaryKey = CoverMatcher.normalizeTitle(name)
        val aliases = parsed?.aliases.orEmpty()
            .map { cleanTitle(it) }
            .filter { isUsefulTitle(it) && CoverMatcher.normalizeTitle(it) != primaryKey }
            .distinctBy { CoverMatcher.normalizeTitle(it) }
        val durationMinutes = durationMs
            ?.takeIf { it > 0L }
            ?.let { (it / 60_000L).toInt() }
            ?.takeIf { it > 0 }
        val episode = parsed?.episode
        return CoverRequest(
            title = name,
            year = parsed?.year,
            aliases = aliases,
            durationMinutes = durationMinutes,
            // 只写集数（如 Ep01）未写季号时按第 1 季处理，才能补抓对应单集资讯。
            season = parsed?.season ?: episode?.let { 1 },
            episode = episode,
        )
    }

    private fun isMeaningfulName(text: String): Boolean {
        val withoutExtension = SubtitleFileName.stripExtension(text).trim()
        return withoutExtension.any { it.isLetterOrDigit() }
    }

    private fun cleanTitle(value: String): String =
        value.trim().trim('《', '》', '〈', '〉', '「', '」', '『', '』', '"', '\'', ' ')

    private fun isUsefulTitle(name: String): Boolean =
        name.isNotEmpty() && (name.any { it.isLetter() } || name.length > 2)
}

/** 影视站检索到的候选封面（未下载图片，统一由 CoverMatcher 评分排序）。 */
internal data class CoverCandidate(
    val title: String,
    val year: Int? = null,
    val url: String,
    val altTitle: String? = null,
    val source: String = "",
    val sourceId: String? = null,
    val durationMinutes: Int? = null,
)

/** 搜索结果解析工具（纯函数，便于单测）。 */
internal object CoverSearchParsing {

    private val STRIP_TAGS = Regex("<[^>]+>")
    private val DECIMAL_ENTITY = Regex("&#(\\d+);")
    private val HEX_ENTITY = Regex("&#[xX]([0-9a-fA-F]+);")

    fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun htmlUnescape(html: String): String {
        if ('&' !in html) return html
        var result = html
            .replace("&quot;", "\"")
            .replace("&#34;", "\"")
            .replace("&#x22;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
        result = DECIMAL_ENTITY.replace(result) { match ->
            match.groupValues[1].toIntOrNull()?.let { code ->
                runCatching { String(Character.toChars(code)) }.getOrNull()
            } ?: match.value
        }
        result = HEX_ENTITY.replace(result) { match ->
            match.groupValues[1].toIntOrNull(16)?.let { code ->
                runCatching { String(Character.toChars(code)) }.getOrNull()
            } ?: match.value
        }
        return result.replace("&amp;", "&")
    }

    fun decodeJsonString(raw: String): String {
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val ch = raw[index]
            if (ch != '\\' || index == raw.lastIndex) {
                out.append(ch)
                index++
                continue
            }
            when (val next = raw[index + 1]) {
                '/', '\\', '"' -> {
                    out.append(next)
                    index += 2
                }
                'n' -> {
                    out.append('\n')
                    index += 2
                }
                'r' -> {
                    out.append('\r')
                    index += 2
                }
                't' -> {
                    out.append('\t')
                    index += 2
                }
                'u' -> {
                    val hex = raw.substring(index + 2, minOf(index + 6, raw.length))
                    val code = if (hex.length == 4) hex.toIntOrNull(16) else null
                    if (code != null) {
                        out.append(code.toChar())
                        index += 6
                    } else {
                        out.append(ch)
                        index++
                    }
                }
                else -> {
                    out.append(ch)
                    index++
                }
            }
        }
        return out.toString()
    }

    fun normalizeUrl(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> null
        }
    }

    /** 把已知支持 HTTPS 的图片 CDN 地址升级为 HTTPS，仅返回可安全访问的地址。 */
    fun upgradeHttps(value: String?): String? {
        val normalized = normalizeUrl(value.orEmpty()) ?: return null
        val upgraded = if (normalized.startsWith("http://", ignoreCase = true)) {
            "https://" + normalized.substring(7)
        } else {
            normalized
        }
        return upgraded.takeIf { LanHttpPolicy.isHttps(it) }
    }

    fun stripTags(value: String): String = STRIP_TAGS.replace(value, "")

    /** 去掉搜索结果中的高亮标签与 HTML 实体。 */
    fun cleanText(value: String): String = htmlUnescape(stripTags(value)).trim()

    /** 提取 JSON 中所有 `"key":{...}` 对象的完整文本，支持嵌套对象与字符串转义。 */
    fun extractJsonObjects(json: String, key: String): List<String> {
        val marker = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\{")
        val result = mutableListOf<String>()
        for (match in marker.findAll(json)) {
            val start = match.range.last
            val end = findMatchingBrace(json, start) ?: continue
            result += json.substring(start, end + 1)
        }
        return result
    }

    /** 提取 `"key":[...]` 顶层数组中的对象元素，支持元素内嵌套对象与数组。 */
    fun extractJsonArrayObjects(json: String, key: String): List<String> {
        val marker = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\[")
        val match = marker.find(json) ?: return emptyList()
        val result = mutableListOf<String>()
        var index = match.range.last + 1
        var inString = false
        var escaped = false
        var objectDepth = 0
        var objectStart = -1
        var arrayDepth = 0
        while (index < json.length) {
            val ch = json[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (objectDepth == 0 && arrayDepth == 0) objectStart = index
                        objectDepth++
                    }
                    '}' -> {
                        if (objectDepth > 0) {
                            objectDepth--
                            if (objectDepth == 0 && arrayDepth == 0 && objectStart >= 0) {
                                result += json.substring(objectStart, index + 1)
                                objectStart = -1
                            }
                        }
                    }
                    '[' -> arrayDepth++
                    ']' -> {
                        if (arrayDepth == 0) return result
                        arrayDepth--
                    }
                }
            }
            index++
        }
        return result
    }

    private fun findMatchingBrace(text: String, start: Int): Int? {
        if (start !in text.indices || text[start] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val ch = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return null
    }
}

/**
 * 多站候选封面评分：必须命中片名（精确/别名/去季号，或年份吻合的包含匹配），
 * 同年份优先、近似年份次之，跨站同时命中同一年份会获得加权；
 * 条目带时长时按媒体时长剔除同名旧片，并连带排除其他站点的同一部片。
 * 无关图片或年份明显冲突的候选会被过滤，不再退回通用搜索引擎图片。
 */
internal object CoverMatcher {

    const val MIN_SCORE = 8
    const val DURATION_TOLERANCE_MINUTES = 5
    const val MATCH_NONE = 0
    const val MATCH_NEAR = 1
    const val MATCH_EXACT = 2

    private const val NEAR_TITLE_MIN_LENGTH = 4

    private val SEASON_SUFFIX = Regex(
        "(?:第[0-9零一二三四五六七八九十两]+季|第[0-9零一二三四五六七八九十两]+部|" +
            "season[0-9]+|s[0-9]{1,2}|part[0-9]+)$"
    )
    /** 仅去除明确的分部后缀（如“上部”“ 下”“(上)”），避免误伤“云上”等正常片名。 */
    private val PART_SUFFIX = Regex(
        "(?:[上下](?:部|集|篇)|[\\s（(【\\[]+[上下](?:部|集|篇)?[）)】\\]]?)\\s*$"
    )
    private val DURATION_HOURS = Regex("(\\d+)\\s*(?:小时|时|h|hour)", RegexOption.IGNORE_CASE)
    private val DURATION_MINUTES = Regex("(\\d+)\\s*(?:分钟|分|min|m(?![a-z]))", RegexOption.IGNORE_CASE)
    private val BARE_NUMBER = Regex("(\\d+)")
    /** 仅将英文语境中的“&”视作“and”，避免影响“绝命毒师 & 第五季”这类中文季号后缀。 */
    private val AMPERSAND_AND = Regex("(?<=[A-Za-z0-9])\\s*&\\s*(?=[A-Za-z0-9])")

    fun normalizeTitle(value: String): String =
        Normalizer.normalize(CoverSearchParsing.cleanText(value), Normalizer.Form.NFKD)
            .let { AMPERSAND_AND.replace(it, " and ") }
            .lowercase()
            .filter { it.isLetterOrDigit() }

    fun stripPartSuffix(value: String): String =
        PART_SUFFIX.replace(CoverSearchParsing.cleanText(value), "").trim()

    fun baseTitle(value: String): String =
        SEASON_SUFFIX.replace(normalizeTitle(stripPartSuffix(value)), "")

    /**
     * 是否为近似片名：规范化后等长且仅一处不同的汉字（如“捕风捉影/捕风追影”），
     * 或长片名仅少/多一个汉字（如“这杀手不太冷静/这个杀手不太冷静”）。
     * 数字差异不算近似，避免集数/续集误判。
     */
    fun isNearTitle(first: String, second: String): Boolean {
        if (first == second) return false
        if (first.length == second.length) {
            if (first.length < NEAR_TITLE_MIN_LENGTH) return false
            var diffIndex = -1
            for (index in first.indices) {
                if (first[index] == second[index]) continue
                if (diffIndex >= 0) return false
                diffIndex = index
            }
            if (diffIndex < 0) return false
            return isCjkIdeograph(first[diffIndex]) && isCjkIdeograph(second[diffIndex])
        }
        val shorter = if (first.length < second.length) first else second
        val longer = if (first.length < second.length) second else first
        if (longer.length - shorter.length != 1 || shorter.length < NEAR_TITLE_MIN_LENGTH) return false
        for (index in longer.indices) {
            if (!isCjkIdeograph(longer[index])) continue
            if (longer.removeRange(index, index + 1) == shorter) return true
        }
        return false
    }

    private fun isCjkIdeograph(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF'

    /** 从“141分钟”“2小时23分钟”等豆瓣时长文本中解析分钟数。 */
    fun parseDurationMinutes(value: String?): Int? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        val hours = DURATION_HOURS.find(text)?.groupValues?.get(1)?.toIntOrNull()
        val minutes = DURATION_MINUTES.find(text)?.groupValues?.get(1)?.toIntOrNull()
        if (hours != null || minutes != null) {
            return ((hours ?: 0) * 60 + (minutes ?: 0)).takeIf { it > 0 }
        }
        return BARE_NUMBER.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    /** 时长校验结果：null 表示任一方缺少时长无法判断，否则为是否在容差内。 */
    fun durationStatus(requestMinutes: Int?, durations: String?): Boolean? {
        if (requestMinutes == null || requestMinutes <= 0) return null
        val candidateMinutes = parseDurationMinutes(durations) ?: return null
        return abs(candidateMinutes - requestMinutes) <= DURATION_TOLERANCE_MINUTES
    }

    /** 候选与媒体的时长是否明显冲突（任一方缺时长时视为不冲突）。 */
    fun durationConflicts(candidateMinutes: Int?, requestMinutes: Int?): Boolean {
        if (candidateMinutes == null || candidateMinutes <= 0) return false
        if (requestMinutes == null || requestMinutes <= 0) return false
        return abs(candidateMinutes - requestMinutes) > DURATION_TOLERANCE_MINUTES
    }

    /**
     * 候选片名是否把请求年份包含在片名里（如 "Reply 1988"、"请回答1988" 被解析为
     * 片名 "Reply"/"请回答" + 年份 1988）。命中时年份属于片名本身，不能当作发行年份做冲突判断。
     */
    fun matchesTitleWithYear(candidateTitle: String, request: CoverRequest): Boolean {
        val year = request.year ?: return false
        val base = baseTitle(candidateTitle)
        if (base.isEmpty()) return false
        return (listOf(request.title) + request.aliases).any { name ->
            val target = normalizeTitle(name)
            target.isNotEmpty() && base == target + year
        }
    }

    /** 规范化片名对请求的匹配级别：精确/别名/去季号/片名含年份 > 一字之差近似 > 不匹配。 */
    fun matchLevel(candidateTitle: String, request: CoverRequest): Int {
        val base = baseTitle(candidateTitle)
        if (base.isEmpty()) return MATCH_NONE
        if (matchesTitleWithYear(candidateTitle, request)) return MATCH_EXACT
        val targets = (listOf(request.title) + request.aliases)
            .map { baseTitle(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        if (targets.isEmpty()) return MATCH_NONE
        if (base in targets) return MATCH_EXACT
        return if (targets.any { isNearTitle(base, it) }) MATCH_NEAR else MATCH_NONE
    }

    fun titleStrength(candidate: CoverCandidate, request: CoverRequest): Int {
        val targetNames = (listOf(request.title) + request.aliases)
            .map { normalizeTitle(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (targetNames.isEmpty()) return 0
        val primaryTarget = targetNames.first()
        val aliasTargets = targetNames.drop(1)
        val yearTargets = request.year?.let { year ->
            targetNames.map { it + year }.toSet()
        } ?: emptySet()
        val targetBases = (targetNames + yearTargets).map { SEASON_SUFFIX.replace(it, "") }
            .filter { it.isNotEmpty() }
            .toSet()
        val primary = strengthFor(
            name = normalizeTitle(candidate.title),
            isAlt = false,
            primaryTarget = primaryTarget,
            aliasTargets = aliasTargets,
            targetNames = targetNames,
            yearTargets = yearTargets,
            targetBases = targetBases,
        )
        val alt = candidate.altTitle?.let { altTitle ->
            strengthFor(
                name = normalizeTitle(altTitle),
                isAlt = true,
                primaryTarget = primaryTarget,
                aliasTargets = aliasTargets,
                targetNames = targetNames,
                yearTargets = yearTargets,
                targetBases = targetBases,
            )
        } ?: 0
        return maxOf(primary, alt)
    }

    private fun strengthFor(
        name: String,
        isAlt: Boolean,
        primaryTarget: String,
        aliasTargets: List<String>,
        targetNames: List<String>,
        yearTargets: Set<String>,
        targetBases: Set<String>,
    ): Int {
        if (name.isEmpty()) return 0
        if (name == primaryTarget) return if (isAlt) 9 else 10
        if (aliasTargets.contains(name)) return if (isAlt) 8 else 9
        if (yearTargets.contains(name)) return if (isAlt) 9 else 10
        val base = SEASON_SUFFIX.replace(name, "")
        if (base.isNotEmpty()) {
            if (targetBases.contains(base)) return 8
            if (targetBases.any { isNearTitle(base, it) }) return 8
            if (base.length >= 2 && targetBases.any { it.length >= 2 && (base.contains(it) || it.contains(base)) }) {
                return 5
            }
        }
        if (name.length >= 2 && targetNames.any { it.length >= 2 && (name.contains(it) || it.contains(name)) }) {
            return 5
        }
        return 0
    }

    fun yearStrength(candidate: CoverCandidate, request: CoverRequest): Int {
        val requestYear = request.year ?: return 0
        if (matchesTitleWithYear(candidate.title, request) ||
            candidate.altTitle?.let { matchesTitleWithYear(it, request) } == true
        ) {
            return 0
        }
        val candidateYear = candidate.year ?: return 0
        return when {
            candidateYear == requestYear -> 6
            abs(candidateYear - requestYear) <= 1 -> 3
            else -> -6
        }
    }

    fun rank(candidates: List<CoverCandidate>, request: CoverRequest): List<CoverCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val titleScores = candidates.map { titleStrength(it, request) }
        val yearScores = candidates.map { yearStrength(it, request) }
        // 一部片被判为时长不符（多为同名旧片）时，其他站点上的同一部片（片名+年份相同）一并排除。
        val rejectedWorks = candidates
            .filter { durationConflicts(it.durationMinutes, request.durationMinutes) }
            .mapNotNull { candidate -> candidate.year?.let { workKey(candidate.title, it) } }
            .toSet()

        val sourcesByYear = mutableMapOf<Int?, MutableSet<String>>()
        candidates.forEachIndexed { index, candidate ->
            if (titleScores[index] >= 8) {
                val source = candidate.source.ifBlank { "unknown" }
                sourcesByYear.getOrPut(candidate.year) { mutableSetOf() }.add(source)
            }
        }

        return candidates.mapIndexedNotNull { index, candidate ->
            // 同名不同片（如错别字片名同时命中同名老片）时，用时长把明显不符的候选排除。
            if (durationConflicts(candidate.durationMinutes, request.durationMinutes)) {
                return@mapIndexedNotNull null
            }
            if (candidate.year != null && workKey(candidate.title, candidate.year) in rejectedWorks) {
                return@mapIndexedNotNull null
            }
            val titleScore = titleScores[index]
            if (titleScore < 5) return@mapIndexedNotNull null
            val support = sourcesByYear[candidate.year]?.size ?: 1
            val consensusBonus = when {
                support >= 4 -> 3
                support == 3 -> 2
                support == 2 -> 1
                else -> 0
            }
            val total = titleScore + yearScores[index] + consensusBonus
            if (total < MIN_SCORE) null else Ranked(total, index, candidate)
        }
            .sortedWith(compareByDescending<Ranked> { it.score }.thenBy { it.index })
            .map { it.candidate }
            .distinctBy { it.url }
    }

    private data class Ranked(val score: Int, val index: Int, val candidate: CoverCandidate)

    /** 同一部片的标识：规范化片名（去季号）+ 年份。 */
    private fun workKey(title: String, year: Int): Pair<String, Int> = baseTitle(title) to year
}

/**
 * 豆瓣影视条目搜索解析。主接口 /rexxar/api/v2/search/subjects 匿名请求已被豆瓣改为返回
 * 403 need_login，改用 App 端仍可用的 /rexxar/api/v2/search/movie（结果在根级 items）；
 * 只取电影/剧集，并把签名缩略图（imageView2 缩到 120 高）还原为 1080×1605 的大尺寸海报直链。
 * 该接口同样失效时，元数据抓取依次回退到旧 search/subjects、movie.douban.com/j/subject_suggest
 * 与 m.douban.com/search 移动页。
 */
internal object DoubanMovieSearch {

    const val SOURCE = "douban"
    const val REFERER = "https://m.douban.com/search/"
    const val RESULT_COUNT = 10

    private val MEDIA_TYPES = setOf("movie", "tv", "series")
    private val PHOTO = Regex("/public/([^/?#]+\\.(?:jpg|jpeg|png|webp))", RegexOption.IGNORE_CASE)
    private const val LARGE_POSTER_BASE = "https://img9.doubanio.com/view/photo/l_ratio_poster/public/"

    fun movieSearchUrl(title: String): String =
        "https://m.douban.com/rexxar/api/v2/search/movie?q=${CoverSearchParsing.urlEncode(title)}" +
            "&count=$RESULT_COUNT"

    fun searchUrl(title: String): String =
        "https://m.douban.com/rexxar/api/v2/search/subjects?q=${CoverSearchParsing.urlEncode(title)}" +
            "&count=$RESULT_COUNT"

    fun suggestUrl(title: String): String =
        "https://movie.douban.com/j/subject_suggest?q=${CoverSearchParsing.urlEncode(title)}"

    fun mobileSearchUrl(title: String): String =
        "https://m.douban.com/search/?query=${CoverSearchParsing.urlEncode(title)}"

    /** 解析 /search/movie 响应：搜索结果直接放在根级 items 中。 */
    fun parseMovieSearch(json: String): List<CoverCandidate> {
        val items = MiniJson.parse(json).asJsonMap()?.jsonArray("items") ?: return emptyList()
        return items.mapNotNull { toCandidate(it) }.distinctBy { it.url }.take(RESULT_COUNT)
    }

    fun parse(json: String): List<CoverCandidate> {
        val items = MiniJson.parse(json).asJsonMap()
            ?.jsonObject("subjects")
            ?.jsonArray("items") ?: return emptyList()
        return items.mapNotNull { toCandidate(it) }.distinctBy { it.url }.take(RESULT_COUNT)
    }

    private fun toCandidate(item: Any?): CoverCandidate? {
        val entry = item.asJsonMap() ?: return null
        val type = entry.jsonString("target_type")?.lowercase()
        if (type == null || type !in MEDIA_TYPES) return null
        val target = entry.jsonObject("target") ?: return null
        val title = CoverSearchParsing.cleanText(target.jsonString("title").orEmpty())
        if (title.isEmpty()) return null
        val url = posterUrl(target.jsonString("cover_url")) ?: return null
        return CoverCandidate(
            title = title,
            year = target.jsonString("year")?.trim()?.take(4)?.toIntOrNull(),
            url = url,
            sourceId = target.jsonString("id"),
        )
    }

    /** 豆瓣签名缩略图还原为大尺寸海报直链；缺少签名参数的普通地址仅升级精度与 HTTPS。 */
    internal fun posterUrl(img: String?): String? {
        val normalized = CoverSearchParsing.normalizeUrl(img.orEmpty()) ?: return null
        val photo = PHOTO.find(normalized)?.groupValues?.get(1)
        val upgraded = if (photo != null) {
            LARGE_POSTER_BASE + photo
        } else {
            normalized
                .replace("/s_ratio_poster/", "/l_ratio_poster/")
                .replace("/m_ratio_poster/", "/l_ratio_poster/")
        }
        return upgraded.takeIf { LanHttpPolicy.isHttps(it) }
    }
}

/** 猫眼移动版影视搜索（返回服务端渲染的电影/电视剧卡片）。 */
internal object MaoyanMovieSearch {

    const val SOURCE = "maoyan"
    const val REFERER = "https://m.maoyan.com/"
    const val RESULT_COUNT = 10

    private val CELL = Regex("<div class=\"movie cell[^\"]*\"[^>]*>")
    private val POSTER_TAG = Regex("<img[^>]*class=\"poster\"[^>]*>")
    private val SRC = Regex("src=\"([^\"]+)\"")
    private val TITLE = Regex("<span[^>]*class=\"[^\"]*one-line title[^\"]*\"[^>]*>([^<]*)</span>")
    private val EN_NAME = Regex("<p[^>]*class=\"[^\"]*ename one-line[^\"]*\"[^>]*>([^<]*)</p>")
    private val RELEASE = Regex("<p[^>]*class=\"[^\"]*release[^\"]*\"[^>]*>([^<]*)</p>")
    private val YEAR = Regex("(?:19|20)\\d{2}")

    fun searchUrl(title: String): String =
        "https://m.maoyan.com/searchlist/movies?keyword=${CoverSearchParsing.urlEncode(title)}" +
            "&ci=1&limit=$RESULT_COUNT&offset=0"

    fun parse(html: String): List<CoverCandidate> {
        val text = CoverSearchParsing.htmlUnescape(html)
        val starts = CELL.findAll(text).map { it.range.first }.toList()
        return starts.indices.mapNotNull { index ->
            val start = starts[index]
            val end = starts.getOrNull(index + 1) ?: minOf(text.length, start + 2500)
            val block = text.substring(start, end)
            val posterTag = POSTER_TAG.find(block)?.value ?: return@mapNotNull null
            val src = SRC.find(posterTag)?.groupValues?.get(1) ?: return@mapNotNull null
            val url = CoverSearchParsing.upgradeHttps(src) ?: return@mapNotNull null
            val title = TITLE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.cleanText(it) } ?: return@mapNotNull null
            if (title.isEmpty()) return@mapNotNull null
            val year = RELEASE.find(block)?.groupValues?.get(1)
                ?.let { YEAR.find(it)?.value?.toIntOrNull() }
            val altTitle = EN_NAME.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.cleanText(it) }
                ?.takeIf { it.isNotEmpty() && it != title }
            CoverCandidate(title = title, year = year, url = url, altTitle = altTitle)
        }.distinctBy { it.url }.take(RESULT_COUNT)
    }
}

/** 爱奇艺影视搜索（homePageV3 的 albumInfo 条目），海报地址提升为大尺寸 jpg 便于解码与显示。 */
internal object IqiyiVideoSearch {

    const val SOURCE = "iqiyi"
    const val REFERER = "https://so.iqiyi.com/"
    const val RESULT_COUNT = 10

    private val MEDIA_TYPES = setOf("电影", "电视剧", "综艺", "动漫", "纪录片", "少儿", "番剧", "短剧", "动画")
    private val TITLE = Regex("\"title\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val IMG = Regex("\"img\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val CHANNEL = Regex("\"channel\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val DURATION = Regex("\"duration\"\\s*:\\s*(\\d+)")
    private val YEAR_OBJECT = Regex("\"year\"\\s*:\\s*\\{[^{}]*\"value\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val YEAR_NUMBER = Regex("\"year\"\\s*:\\s*(\\d{4})")
    private val AVIF = Regex("\\.avif(?=\\?|$)", RegexOption.IGNORE_CASE)
    private val SMALL_SIZE = Regex("_\\d{2,4}_\\d{2,4}(?=\\.(?:jpg|jpeg|png|webp))", RegexOption.IGNORE_CASE)
    private const val LARGE_SIZE = "_1200_1600"

    fun searchUrl(title: String): String =
        "https://mesh.if.iqiyi.com/portal/lw/search/homePageV3?key=${CoverSearchParsing.urlEncode(title)}" +
            "&pageNum=1&pageSize=$RESULT_COUNT&source=default"

    fun parse(json: String): List<CoverCandidate> =
        CoverSearchParsing.extractJsonObjects(json, "albumInfo").mapNotNull { block ->
            val channel = CHANNEL.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) }?.substringBefore(',')?.trim()
            if (channel.isNullOrEmpty() || channel !in MEDIA_TYPES) return@mapNotNull null
            val title = TITLE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) }?.trim() ?: return@mapNotNull null
            if (title.isEmpty()) return@mapNotNull null
            val rawImg = IMG.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) } ?: return@mapNotNull null
            // 搜索结果默认给 260×360 缩略图，替换为 1200×1600 大图后再解码显示。
            val url = CoverSearchParsing.upgradeHttps(
                SMALL_SIZE.replace(AVIF.replace(rawImg, ".jpg"), LARGE_SIZE),
            ) ?: return@mapNotNull null
            val year = YEAR_OBJECT.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) }?.trim()?.toIntOrNull()
                ?: YEAR_NUMBER.find(block)?.groupValues?.get(1)?.toIntOrNull()
            // 电影条目带总时长（毫秒），用于排除同名不同片的老片；剧集时长是单集时长，不参与校验。
            val durationMinutes = if (channel == "电影") {
                DURATION.find(block)?.groupValues?.get(1)?.toLongOrNull()
                    ?.div(60_000L)?.toInt()?.takeIf { it > 0 }
            } else {
                null
            }
            CoverCandidate(title = title, year = year, url = url, durationMinutes = durationMinutes)
        }.distinctBy { it.url }.take(RESULT_COUNT)
}

/** B 站番剧/影视搜索（media_bangumi 与 media_ft），需要 buvid Cookie 避免 412。 */
internal object BilibiliVideoSearch {

    const val SOURCE = "bilibili"
    const val REFERER = "https://search.bilibili.com/"
    const val FINGER_URL = "https://api.bilibili.com/x/frontend/finger/spi"
    const val TYPE_BANGUMI = "media_bangumi"
    const val TYPE_FILM = "media_ft"
    const val RESULT_COUNT = 10

    private val MEDIA_TYPES = setOf("番剧", "国创", "电影", "电视剧", "纪录片", "综艺", "动漫", "少儿", "短剧", "影视")
    private val CODE = Regex("\"code\"\\s*:\\s*(-?\\d+)")
    private val TITLE = Regex("\"title\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val ORG_TITLE = Regex("\"org_title\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val COVER = Regex("\"cover\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val PUBTIME = Regex("\"pubtime\"\\s*:\\s*(\\d+)")
    private val SEASON_TYPE = Regex("\"season_type_name\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val B_3 = Regex("\"b_3\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val B_4 = Regex("\"b_4\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

    fun searchUrl(title: String, searchType: String): String =
        "https://api.bilibili.com/x/web-interface/search/type?search_type=$searchType" +
            "&keyword=${CoverSearchParsing.urlEncode(title)}"

    fun parseCookie(json: String): String? {
        val b3 = B_3.find(json)?.groupValues?.get(1)
            ?.let { CoverSearchParsing.decodeJsonString(it) }?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val b4 = B_4.find(json)?.groupValues?.get(1)
            ?.let { CoverSearchParsing.decodeJsonString(it) }?.trim()
            .orEmpty()
        return buildString {
            append("buvid3=").append(b3)
            if (b4.isNotEmpty()) append("; buvid4=").append(b4)
        }
    }

    fun parse(json: String): List<CoverCandidate> {
        val code = CODE.find(json)?.groupValues?.get(1)?.toIntOrNull()
        if (code != null && code != 0) return emptyList()
        return CoverSearchParsing.extractJsonArrayObjects(json, "result").mapNotNull { block ->
            val seasonType = SEASON_TYPE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) }?.trim()
            if (seasonType.isNullOrEmpty() || seasonType !in MEDIA_TYPES) return@mapNotNull null
            val rawTitle = TITLE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) } ?: return@mapNotNull null
            val title = CoverSearchParsing.cleanText(rawTitle)
            if (title.isEmpty()) return@mapNotNull null
            val rawCover = COVER.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) } ?: return@mapNotNull null
            val url = CoverSearchParsing.upgradeHttps(rawCover) ?: return@mapNotNull null
            val pubtime = PUBTIME.find(block)?.groupValues?.get(1)?.toLongOrNull()
            val orgTitle = ORG_TITLE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) }
                ?.let { CoverSearchParsing.cleanText(it) }
                ?.takeIf { it.isNotEmpty() && it != title }
            CoverCandidate(
                title = title,
                year = pubtime?.let { yearFromEpochSeconds(it) },
                url = url,
                altTitle = orgTitle,
            )
        }.distinctBy { it.url }.take(RESULT_COUNT)
    }

    private fun yearFromEpochSeconds(seconds: Long): Int? {
        if (seconds <= 0) return null
        val calendar = GregorianCalendar(TimeZone.getTimeZone("Asia/Shanghai"))
        calendar.timeInMillis = seconds * 1000
        return calendar.get(Calendar.YEAR)
    }
}

/** 优酷影视搜索（search.youku.com API 的 commonData 条目）。 */
internal object YoukuVideoSearch {

    const val SOURCE = "youku"
    const val REFERER = "https://so.youku.com/"
    const val RESULT_COUNT = 10

    private val MEDIA_TYPES = setOf("电影", "电视剧", "综艺", "动漫", "纪录片", "少儿", "番剧", "短剧", "动画", "网络电影", "微电影")
    private val TITLE = Regex("\"titleDTO\"\\s*:\\s*\\{[^{}]*\"displayName\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val FEATURE = Regex("\"feature\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val VTHUMB = Regex("\"vThumbUrl\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val YEAR = Regex("(?:19|20)\\d{2}")

    fun searchUrl(title: String): String =
        "https://search.youku.com/api/search?keyword=${CoverSearchParsing.urlEncode(title)}" +
            "&page=1&size=$RESULT_COUNT"

    fun parse(json: String): List<CoverCandidate> =
        CoverSearchParsing.extractJsonObjects(json, "commonData").mapNotNull { block ->
            val feature = FEATURE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) } ?: return@mapNotNull null
            val tokens = feature.split('·').map { it.trim() }
            if (tokens.none { it in MEDIA_TYPES }) return@mapNotNull null
            val title = TITLE.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) }
                ?.let { CoverSearchParsing.cleanText(it) } ?: return@mapNotNull null
            if (title.isEmpty()) return@mapNotNull null
            val rawThumb = VTHUMB.find(block)?.groupValues?.get(1)
                ?.let { CoverSearchParsing.decodeJsonString(it) } ?: return@mapNotNull null
            val url = CoverSearchParsing.upgradeHttps(rawThumb) ?: return@mapNotNull null
            val year = tokens.firstNotNullOfOrNull { token ->
                token.takeIf { YEAR.matches(it) }?.toIntOrNull()
            }
            CoverCandidate(title = title, year = year, url = url)
        }.distinctBy { it.url }.take(RESULT_COUNT)
}

/**
 * 中文影视资讯/视频站多源封面检索：并发查询豆瓣、爱奇艺、优酷、猫眼与 B 站，
 * 汇总候选后按片名/年份/多站一致性严格评分，只下载得分达标的 HTTPS 海报。
 * 百度、时光网等站点对匿名请求已全部风控拦截，不在源列表内；
 * 不再回退到无语义校验的搜索引擎图片，全部失败返回 null，由界面保留占位背景。
 */
class OnlineCoverFetcher(
    private val http: LanHttpClient = LanHttpClient(
        maxBytes = 4 * 1024 * 1024,
        connectTimeoutMs = 5_000,
        readTimeoutMs = 8_000,
    ),
    private val imageHttp: LanHttpClient = LanHttpClient(
        maxBytes = 8 * 1024 * 1024,
        connectTimeoutMs = 5_000,
        readTimeoutMs = 10_000,
    ),
    private val userAgent: String = USER_AGENT,
) {

    @Volatile
    private var bilibiliCookie: String? = null

    @Volatile
    private var bilibiliCookieFetched = false

    private val bilibiliCookieLock = Any()

    suspend fun <T : Any> load(request: CoverRequest, decode: (ByteArray) -> T?): T? = withContext(Dispatchers.IO) {
        val bytes = fetchRankedBytes(request) { candidateBytes ->
            try {
                decode(candidateBytes) != null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        bytes?.let {
            try {
                decode(it)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 多站检索并按评分排序后下载候选封面原图；[accept] 用于校验图片可解码，返回命中的原始字节。 */
    suspend fun fetchRankedBytes(request: CoverRequest, accept: (ByteArray) -> Boolean = { true }): ByteArray? =
        withContext(Dispatchers.IO) {
            val providers = providersFor(request)
            val candidates = coroutineScope {
                providers.map { provider ->
                    async {
                        attempt { fetchCandidates(provider) }.orEmpty()
                    }
                }.awaitAll().flatten()
            }
            val ranked = attempt { CoverMatcher.rank(candidates, request) }.orEmpty()
            for (candidate in ranked.take(MAX_IMAGE_ATTEMPTS)) {
                val referer = refererFor(candidate)
                val bytes = attempt {
                    imageHttp.getBytes(
                        candidate.url,
                        allowCleartextLan = false,
                        headers = imageHeaders(referer),
                    )
                } ?: continue
                if (attempt { accept(bytes) } != true) continue
                return@withContext bytes
            }
            null
        }

    private fun providersFor(request: CoverRequest): List<Provider> {
        val title = request.title
        return listOf(
            Provider(
                source = DoubanMovieSearch.SOURCE,
                referer = DoubanMovieSearch.REFERER,
                searchUrl = DoubanMovieSearch.movieSearchUrl(title),
                parse = { DoubanMovieSearch.parseMovieSearch(it) },
            ),
            Provider(
                source = DoubanMovieSearch.SOURCE,
                referer = DoubanMovieSearch.REFERER,
                searchUrl = DoubanMovieSearch.searchUrl(title),
                parse = { DoubanMovieSearch.parse(it) },
            ),
            Provider(
                source = IqiyiVideoSearch.SOURCE,
                referer = IqiyiVideoSearch.REFERER,
                searchUrl = IqiyiVideoSearch.searchUrl(title),
                parse = { IqiyiVideoSearch.parse(it) },
            ),
            Provider(
                source = YoukuVideoSearch.SOURCE,
                referer = YoukuVideoSearch.REFERER,
                searchUrl = YoukuVideoSearch.searchUrl(title),
                parse = { YoukuVideoSearch.parse(it) },
            ),
            Provider(
                source = MaoyanMovieSearch.SOURCE,
                referer = MaoyanMovieSearch.REFERER,
                searchUrl = MaoyanMovieSearch.searchUrl(title),
                parse = { MaoyanMovieSearch.parse(it) },
            ),
            Provider(
                source = BilibiliVideoSearch.SOURCE,
                referer = BilibiliVideoSearch.REFERER,
                searchUrl = BilibiliVideoSearch.searchUrl(title, BilibiliVideoSearch.TYPE_BANGUMI),
                parse = { BilibiliVideoSearch.parse(it) },
            ),
            Provider(
                source = BilibiliVideoSearch.SOURCE,
                referer = BilibiliVideoSearch.REFERER,
                searchUrl = BilibiliVideoSearch.searchUrl(title, BilibiliVideoSearch.TYPE_FILM),
                parse = { BilibiliVideoSearch.parse(it) },
            ),
        )
    }

    private fun fetchCandidates(provider: Provider): List<CoverCandidate> {
        val headers = if (provider.source == BilibiliVideoSearch.SOURCE) {
            bilibiliSearchHeaders()
        } else {
            searchHeaders(provider.referer)
        }
        val body = http.get(
            provider.searchUrl,
            allowCleartextLan = false,
            headers = headers,
        )
        return provider.parse(body).map { it.copy(source = provider.source) }
    }

    private fun bilibiliSearchHeaders(): Map<String, String> {
        val base = searchHeaders(BilibiliVideoSearch.REFERER)
        val cookie = loadBilibiliCookie() ?: return base
        return base + ("Cookie" to cookie)
    }

    private fun loadBilibiliCookie(): String? {
        if (bilibiliCookieFetched) return bilibiliCookie
        synchronized(bilibiliCookieLock) {
            if (bilibiliCookieFetched) return bilibiliCookie
            bilibiliCookie = runCatching {
                http.get(
                    BilibiliVideoSearch.FINGER_URL,
                    allowCleartextLan = false,
                    headers = searchHeaders(BilibiliVideoSearch.REFERER),
                )
            }.getOrNull()?.let { BilibiliVideoSearch.parseCookie(it) }
            bilibiliCookieFetched = true
            return bilibiliCookie
        }
    }

    private fun refererFor(candidate: CoverCandidate): String = when (candidate.source) {
        DoubanMovieSearch.SOURCE -> DoubanMovieSearch.REFERER
        MaoyanMovieSearch.SOURCE -> MaoyanMovieSearch.REFERER
        IqiyiVideoSearch.SOURCE -> IqiyiVideoSearch.REFERER
        BilibiliVideoSearch.SOURCE -> BilibiliVideoSearch.REFERER
        YoukuVideoSearch.SOURCE -> YoukuVideoSearch.REFERER
        else -> runCatching {
            val uri = URI(candidate.url)
            "${uri.scheme}://${uri.host}/"
        }.getOrDefault("")
    }

    private fun searchHeaders(referer: String): Map<String, String> = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Accept-Encoding" to "identity",
        "Referer" to referer,
    )

    private fun imageHeaders(referer: String): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        put("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        put("Accept-Language", "zh-CN,zh;q=0.9")
        if (referer.isNotBlank()) put("Referer", referer)
    }

    private suspend fun <T : Any> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private class Provider(
        val source: String,
        val referer: String,
        val searchUrl: String,
        val parse: (String) -> List<CoverCandidate>,
    )

    companion object {
        const val MAX_IMAGE_ATTEMPTS = 6
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}
