package com.dlna.tvplayer.subtitle

/**
 * 多文件字幕包的筛选与选择（任务 7.2）：
 * 先按候选语言与当前季集过滤；只剩一个时自动使用，仍有多个候选则交由用户选择。
 */
object SubtitlePackSelector {

    data class Selection(val matched: List<ExtractedSubtitle>, val needsChoice: Boolean)

    fun select(
        entries: List<ExtractedSubtitle>,
        media: MediaQuery?,
        language: String?,
    ): Selection {
        if (entries.size <= 1) return Selection(entries, false)
        val byLanguage = filterByLanguage(entries, language).ifEmpty { entries }
        val byEpisode = filterBySeasonEpisode(byLanguage, media).ifEmpty { byLanguage }
        return Selection(byEpisode, byEpisode.size > 1)
    }

    private fun filterByLanguage(
        entries: List<ExtractedSubtitle>,
        language: String?,
    ): List<ExtractedSubtitle> {
        val lang = language?.lowercase().orEmpty()
        return when {
            lang.isBlank() -> entries
            lang.startsWith("zh") || lang == SubtitleLanguages.CHINESE_BILINGUAL -> filterSimplifiedChinese(entries)
            lang.startsWith("en") -> entries.filter { entry ->
                EN_TOKENS.any { entry.fileName.lowercase().contains(it) }
            }
            else -> entries.filter { entry -> entry.fileName.lowercase().contains(lang) }
        }
    }

    /** 优先简体标记；没有简体标记时排除繁体文件，只保留通用中文文件。 */
    private fun filterSimplifiedChinese(entries: List<ExtractedSubtitle>): List<ExtractedSubtitle> {
        val simplified = entries.filter { entry ->
            val name = entry.fileName.lowercase()
            SIMPLIFIED_TOKENS.any { name.contains(it) }
        }
        if (simplified.isNotEmpty()) return simplified
        return entries.filter { entry ->
            val name = entry.fileName.lowercase()
            val chinese = CHINESE_TOKENS.any { name.contains(it) }
            val traditional = TRADITIONAL_TOKENS.any { name.contains(it) }
            chinese && !traditional
        }
    }

    private fun filterBySeasonEpisode(
        entries: List<ExtractedSubtitle>,
        media: MediaQuery?,
    ): List<ExtractedSubtitle> {
        val season = media?.season
        val episode = media?.episode
        if (season == null && episode == null) return entries
        return entries.filter { entry ->
            val parsed = SubtitleFileName.parse(entry.fileName)
            val seasonOk = season == null || parsed.season == null || parsed.season == season
            val episodeOk = episode == null || parsed.episode == null || parsed.episode == episode
            seasonOk && episodeOk
        }
    }

    private val SIMPLIFIED_TOKENS = listOf("chs", "zh-cn", "zhcn", "zh-hans", "简")
    private val CHINESE_TOKENS = listOf("zh", "chi", "zho", "chinese", "中", "双语", "bilingual")
    private val TRADITIONAL_TOKENS = listOf("cht", "zh-tw", "zh-hk", "zh-hant", "繁", "big5")
    private val EN_TOKENS = listOf("en", "eng")
}
