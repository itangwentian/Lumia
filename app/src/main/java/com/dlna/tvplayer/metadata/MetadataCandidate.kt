package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverCandidate
import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest

/**
 * 手动更新封面/元数据时的影片候选：同一部作品会合并豆瓣与 TMDB 的条目标识，
 * 菜单展示为《片名》（原名） 年份；用户选定后固定使用该候选直到下次手动更新。
 */
data class MetadataCandidate(
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val doubanId: String? = null,
    val tmdbId: Int? = null,
    val tmdbType: String? = null,
    internal val rank: Double = 0.0,
    internal val tpdb: MediaMetadata? = null,
) {
    val key: String
        get() = when {
            doubanId != null -> "douban:$doubanId"
            tmdbId != null -> "tmdb:${tmdbType.orEmpty()}:$tmdbId"
            else -> "$title#$year"
        }

    /** 菜单文案：《电影名》（英文名） 年份；原名与片名相同或缺失时省略括号。 */
    fun displayLabel(): String = buildString {
        append('《').append(title.trim()).append('》')
        val original = originalTitle?.trim().orEmpty()
        if (original.isNotEmpty() &&
            CoverMatcher.normalizeTitle(original) != CoverMatcher.normalizeTitle(title)
        ) {
            append('（').append(original).append('）')
        }
        year?.let { append(' ').append(it) }
    }
}

/** 跨来源合并候选：片名或原名一致且年份不冲突的豆瓣/TMDB 条目合并为同一部作品。 */
internal object MetadataCandidateMerger {

    fun merge(douban: List<MetadataCandidate>, tmdb: List<MetadataCandidate>): List<MetadataCandidate> {
        val result = ArrayList<MetadataCandidate>()
        for (candidate in douban + tmdb) {
            if (candidate.title.isBlank() && candidate.originalTitle.isNullOrBlank()) continue
            val existingIndex = result.indexOfFirst { sameWork(it, candidate) }
            if (existingIndex >= 0) {
                result[existingIndex] = combine(result[existingIndex], candidate)
            } else {
                result += candidate
            }
        }
        return result.sortedWith(
            compareByDescending<MetadataCandidate> { it.rank }
                .thenByDescending { listOfNotNull(it.doubanId, it.tmdbId).size }
                .thenBy { it.year ?: Int.MAX_VALUE },
        )
    }

    private fun sameWork(first: MetadataCandidate, second: MetadataCandidate): Boolean {
        if (first.year != null && second.year != null && first.year != second.year) return false
        if (first.tmdbType != null && second.tmdbType != null && first.tmdbType != second.tmdbType) return false
        val firstNames = first.normalizedNames()
        val secondNames = second.normalizedNames()
        if (firstNames.isEmpty() || secondNames.isEmpty()) return false
        return firstNames.any { it in secondNames }
    }

    private fun combine(first: MetadataCandidate, second: MetadataCandidate): MetadataCandidate {
        val title = pickTitle(first.title, second.title)
        val original = listOfNotNull(first.originalTitle, second.originalTitle, first.title, second.title)
            .map { it.trim() }
            .filter { it.isNotEmpty() && CoverMatcher.normalizeTitle(it) != CoverMatcher.normalizeTitle(title) }
            .sortedBy { name -> if (name.any { it.isCjkIdeograph() }) 1 else 0 }
            .firstOrNull()
        return MetadataCandidate(
            title = title,
            originalTitle = original,
            year = first.year ?: second.year,
            doubanId = first.doubanId ?: second.doubanId,
            tmdbId = first.tmdbId ?: second.tmdbId,
            tmdbType = first.tmdbType ?: second.tmdbType,
            rank = maxOf(first.rank, second.rank),
        )
    }

    private fun pickTitle(first: String, second: String): String {
        val candidates = listOf(first.trim(), second.trim()).filter { it.isNotEmpty() }
        return candidates.firstOrNull { title -> title.any { it.isCjkIdeograph() } }
            ?: candidates.firstOrNull().orEmpty()
    }

    private fun MetadataCandidate.normalizedNames(): Set<String> =
        listOfNotNull(title, originalTitle)
            .map { CoverMatcher.normalizeTitle(it) }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun Char.isCjkIdeograph(): Boolean = this in '\u4E00'..'\u9FFF'
}

/** 从原始/别名列表中挑选展示用英文名（优先非中文名称）。 */
internal fun pickOriginalTitle(title: String, names: List<String>): String? {
    val titleKey = CoverMatcher.normalizeTitle(title)
    val cleaned = names.map { it.trim() }
        .filter { it.isNotEmpty() && CoverMatcher.normalizeTitle(it) != titleKey }
        .distinctBy { CoverMatcher.normalizeTitle(it) }
    return cleaned.firstOrNull { name -> name.none { it in '\u4E00'..'\u9FFF' } }
        ?: cleaned.firstOrNull()
}

/** 候选与请求的片名匹配强度：任一名称（本地化名/原名/别名）精确命中均视为最高强度。 */
internal fun metadataCandidateTitleStrength(request: CoverRequest, names: List<String>): Int {
    val targetNames = (listOf(request.title) + request.aliases)
        .map { CoverMatcher.normalizeTitle(it) }
        .filter { it.isNotEmpty() }
        .toSet()
    if (targetNames.isEmpty()) return 0
    val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }
    if (cleaned.any { CoverMatcher.normalizeTitle(it) in targetNames }) return 10
    if (cleaned.any { CoverMatcher.matchesTitleWithYear(it, request) }) return 10
    val candidate = CoverCandidate(
        title = cleaned.firstOrNull().orEmpty(),
        url = "",
        altTitle = cleaned.drop(1).firstOrNull(),
    )
    return CoverMatcher.titleStrength(candidate, request)
}
