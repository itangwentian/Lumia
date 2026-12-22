package com.dlna.tvplayer.subtitle

/** 一次查询尝试；reason 仅用于日志与调试。 */
data class SubtitleQueryAttempt(val text: String, val reason: String)

/** 零召回时的快捷改词（任务 6.5）。 */
data class QuerySuggestion(val label: String, val text: String)

/**
 * 查询降级规划（任务 6.4）：主查询（含年份/季集）→ 去年份 → 别名/核心词，
 * 每次操作最多 3 个顺序请求；扩大范围由用户主动选择。
 */
object SubtitleQueryPlanner {

    private val LEADING_ARTICLES = Regex("(?i)^(the|a|an)\\s+")

    fun attempts(media: MediaQuery): List<SubtitleQueryAttempt> {
        val titles = media.titles
        if (titles.isEmpty()) return emptyList()
        val primary = titles.first()
        val seasonEpisode = media.seasonEpisodeText()
        val withYear = listOfNotNull(primary, media.year?.toString(), seasonEpisode)
            .joinToString(" ")
            .trim()
        val plain = listOfNotNull(primary, seasonEpisode).joinToString(" ").trim()
        // 别名来自解析结果；核心词只作为零召回时的手动建议，避免无意义的多余请求。
        val alias = titles.getOrNull(1)
        val attempts = buildList {
            add(SubtitleQueryAttempt(withYear, "主查询"))
            if (plain != withYear) add(SubtitleQueryAttempt(plain, "去掉年份"))
            if (alias != null && alias != plain) add(SubtitleQueryAttempt(alias, "别名或核心词"))
        }
        return attempts.distinctBy { it.text.lowercase() }.take(MAX_ATTEMPTS)
    }

    /** 零召回时展示的改词入口，按顺序最多 3 个。 */
    fun suggestions(media: MediaQuery, currentQuery: String): List<QuerySuggestion> {
        val primary = media.title
        val seasonEpisode = media.seasonEpisodeText()
        val plain = listOfNotNull(primary, seasonEpisode).joinToString(" ").trim()
        val alias = media.aliases.firstOrNull()
        val core = coreWords(primary)
        val suggestions = buildList {
            if (media.year != null) add(QuerySuggestion("去掉年份", plain))
            if (alias != null) add(QuerySuggestion("使用别名《$alias》", listOfNotNull(alias, seasonEpisode).joinToString(" ")))
            if (core != primary) add(QuerySuggestion("只搜片名", listOfNotNull(core, seasonEpisode).joinToString(" ")))
        }
        return suggestions.filter { it.text.lowercase() != currentQuery.lowercase() }
            .distinctBy { it.text.lowercase() }
            .take(MAX_ATTEMPTS)
    }

    private fun coreWords(title: String): String =
        title.replace(LEADING_ARTICLES, "").trim().ifBlank { title }

    private const val MAX_ATTEMPTS = 3
}
