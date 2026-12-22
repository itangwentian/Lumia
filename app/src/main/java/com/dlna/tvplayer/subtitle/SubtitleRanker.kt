package com.dlna.tvplayer.subtitle

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/** 排序后的字幕候选；score 仅用于排序，yearConflict 用于 UI 标注。 */
data class RankedSubtitle(
    val candidate: SubtitleCandidate,
    val score: Int,
    val yearConflict: Boolean = false,
)

/**
 * 本地候选排序（任务 6.7）：标题 55、季集 20、年份 10、语言偏好 10、发行版本 5；
 * 电影去掉季集项并按剩余满分归一化；未知项不得分；季集冲突直接排除。
 */
object SubtitleRanker {

    private const val W_TITLE = 55
    private const val W_SEASON_EPISODE = 20
    private const val W_YEAR = 10
    private const val W_LANGUAGE = 10
    private const val W_RELEASE = 5

    fun rank(
        media: MediaQuery,
        candidates: List<SubtitleCandidate>,
        preferredLanguages: List<String>,
    ): List<RankedSubtitle> {
        val isMovie = media.season == null && media.episode == null
        val maxScore = if (isMovie) W_TITLE + W_YEAR + W_LANGUAGE + W_RELEASE else 100
        val preferred = preferredLanguages.map { it.lowercase() }
        val deduped = linkedMapOf<String, RankedSubtitle>()

        for (candidate in candidates) {
            val parsed = SubtitleFileName.parse(candidate.fileName ?: candidate.release.orEmpty())
            if (!seasonEpisodeCompatible(media, parsed)) continue

            var points = 0
            points += (maxSimilarity(media, candidate) * W_TITLE).toInt()
            if (!isMovie && seasonEpisodeMatches(media, parsed)) points += W_SEASON_EPISODE
            val yearConflict = media.year != null && parsed.year != null && media.year != parsed.year
            if (!yearConflict && media.year != null && parsed.year == media.year) points += W_YEAR
            if (candidate.language != null && candidate.language.lowercase() in preferred) points += W_LANGUAGE
            if (media.releaseTags.isNotEmpty() && parsed.releaseTags.any { it in media.releaseTags }) points += W_RELEASE

            val ranked = RankedSubtitle(candidate, points * 100 / maxScore, yearConflict)
            val keys = listOfNotNull(
                candidate.fileId,
                candidate.fileName?.lowercase()?.let { "${candidate.language}:$it" },
            )
            val existingKey = keys.firstOrNull { it in deduped }
            if (existingKey == null) {
                deduped[keys.first()] = ranked
            } else {
                val existing = deduped.getValue(existingKey)
                if (ranked.score > existing.score ||
                    (ranked.score == existing.score && candidate.downloads > existing.candidate.downloads)
                ) {
                    deduped[existingKey] = ranked
                }
            }
        }
        return deduped.values.sortedWith(
            compareByDescending<RankedSubtitle> { it.score }
                .thenBy { preferenceRank(it.candidate.language, preferred) }
                .thenByDescending { it.candidate.downloads },
        )
    }

    /** 同分时按语言偏好顺序靠前优先，未命中偏好排最后。 */
    private fun preferenceRank(language: String?, preferred: List<String>): Int {
        if (language == null) return Int.MAX_VALUE
        val index = preferred.indexOf(language.lowercase())
        return if (index < 0) Int.MAX_VALUE - 1 else index
    }

    private fun seasonEpisodeCompatible(media: MediaQuery, candidate: MediaQuery): Boolean {
        if (media.season != null && candidate.season != null && media.season != candidate.season) return false
        if (media.episode != null && candidate.episode != null && media.episode != candidate.episode) return false
        return true
    }

    private fun seasonEpisodeMatches(media: MediaQuery, candidate: MediaQuery): Boolean = when {
        media.episode != null && candidate.episode != null -> candidate.episode == media.episode
        media.season != null && candidate.season != null -> candidate.season == media.season
        else -> false
    }

    private fun maxSimilarity(media: MediaQuery, candidate: SubtitleCandidate): Double {
        val candidateName = candidate.fileName ?: candidate.release ?: return 0.0
        val candidateQuery = SubtitleFileName.parse(candidateName)
        val names = (listOf(candidateQuery.title) + candidateQuery.aliases)
            .filter { it.isNotBlank() }
        return media.titles.maxOfOrNull { title -> names.maxOfOrNull { similarity(title, it) } ?: 0.0 } ?: 0.0
    }

    /** 中文按字符二元组 Dice，英文按词集合相似度与归一化编辑距离取较高值。 */
    fun similarity(rawA: String, rawB: String): Double {
        val a = normalize(rawA)
        val b = normalize(rawB)
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        return if (isChinese(a) || isChinese(b)) {
            if (a.length < 2 || b.length < 2) {
                if (a in b || b in a) 0.5 else 0.0
            } else {
                bigramDice(a, b)
            }
        } else {
            val tokensA = a.split(' ').filter { it.isNotBlank() }.toSet()
            val tokensB = b.split(' ').filter { it.isNotBlank() }.toSet()
            val overlap = if (tokensA.isEmpty() || tokensB.isEmpty()) emptySet() else tokensA.intersect(tokensB)
            val jaccard = if (overlap.isEmpty()) 0.0 else overlap.size.toDouble() / tokensA.union(tokensB).size
            // 没有任何共同词时视为无关片名，避免编辑距离把无关标题抬到高分。
            val edit = if (overlap.isEmpty()) 0.0 else 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)
            max(jaccard, edit)
        }
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase()
            .replace(Regex("[^a-z0-9\\u3400-\\u9fff\\u3040-\\u30ff ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun isChinese(text: String): Boolean {
        val letters = text.count { !it.isWhitespace() }
        if (letters == 0) return false
        val cjk = text.count { it.code in 0x3400..0x9FFF || it.code in 0x3040..0x30FF }
        return cjk * 10 >= letters * 3
    }

    private fun bigramDice(a: String, b: String): Double {
        val gramsA = a.replace(" ", "").windowed(2)
        val gramsB = b.replace(" ", "").windowed(2)
        if (gramsA.isEmpty() || gramsB.isEmpty()) return 0.0
        val setA = gramsA.toSet()
        val setB = gramsB.toSet()
        val overlap = setA.intersect(setB).size
        return overlap * 2.0 / (setA.size + setB.size)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
