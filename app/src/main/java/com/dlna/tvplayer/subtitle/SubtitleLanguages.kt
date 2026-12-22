package com.dlna.tvplayer.subtitle

/**
 * 简中字幕语言代码与文件名判定。
 * OpenSubtitles 用 zh-cn 表示简体中文、ze 表示中英双语（可能包含简中或繁中）。
 */
object SubtitleLanguages {

    const val SIMPLIFIED_CHINESE = "zh-cn"
    const val CHINESE_BILINGUAL = "ze"

    val CANDIDATE_LANGUAGES = listOf(SIMPLIFIED_CHINESE, CHINESE_BILINGUAL)

    private val SIMPLIFIED_LANGUAGE_CODES = setOf(SIMPLIFIED_CHINESE, "zh-hans", "zhs", "chs", CHINESE_BILINGUAL)
    private val SIMPLIFIED_MARKERS = listOf("chs", "zh-cn", "zhcn", "zh-hans", "简")
    private val TRADITIONAL_MARKERS = listOf("cht", "zh-tw", "zhtw", "zh-hk", "zh-hant", "繁", "big5")

    fun isSimplifiedChinese(language: String?): Boolean =
        language?.trim()?.lowercase() in SIMPLIFIED_LANGUAGE_CODES

    /**
     * 只接受简中候选：zh-cn 由服务端语言标记保证；
     * ze 双语若文件名明确标注繁体且没有简体标记，则排除。
     */
    fun isAcceptable(candidate: SubtitleCandidate): Boolean {
        val language = candidate.language?.trim()?.lowercase() ?: return false
        if (language !in SIMPLIFIED_LANGUAGE_CODES) return false
        if (language != CHINESE_BILINGUAL) return true
        val name = listOfNotNull(candidate.fileName, candidate.release).joinToString(" ").lowercase()
        if (name.isBlank()) return true
        val hasSimplified = SIMPLIFIED_MARKERS.any { name.contains(it) }
        if (hasSimplified) return true
        return TRADITIONAL_MARKERS.none { name.contains(it) }
    }
}
