package com.dlna.tvplayer.playback

/**
 * 跨内核/重载后的轨道重匹配纯函数：
 * 音轨按“语言 → 规范化名称 → 同语言序号”，字幕内嵌轨同样按描述符匹配，绝不使用旧引擎 track id。
 */
object TrackRematcher {

    private val languageAliases = mapOf(
        "chi" to "zh", "zho" to "zh", "chs" to "zh", "cht" to "zh", "chn" to "zh",
        "chinese" to "zh", "中文" to "zh", "简体" to "zh", "繁体" to "zh",
        "eng" to "en", "english" to "en",
        "jpn" to "ja", "japanese" to "ja", "jp" to "ja",
        "kor" to "ko", "korean" to "ko",
        "fre" to "fr", "fra" to "fr", "french" to "fr",
        "ger" to "de", "deu" to "de", "german" to "de",
        "spa" to "es", "spanish" to "es",
    )

    /** 规范化语言：小写、下划线转连字符、别名归并（chi/zho/中文 → zh）。 */
    fun normalizeLanguage(raw: String?): String? {
        val value = raw?.trim()?.lowercase()?.replace('_', '-') ?: return null
        if (value.isEmpty()) return null
        val base = value.substringBefore('-')
        return languageAliases[base] ?: languageAliases[value] ?: base
    }

    /** 规范化轨道名称：去首尾空白、小写、压缩连续空白；"unknown" 视为空。 */
    fun normalizeName(raw: String?): String {
        val value = raw?.trim()?.lowercase()?.replace(Regex("\\s+"), " ") ?: return ""
        return if (value.isEmpty() || value == "unknown") "" else value
    }

    fun matchAudio(desired: TrackDescriptor, tracks: List<TrackInfo>): Int? =
        matchTrack(desired, tracks)

    fun matchSubtitle(desired: TrackDescriptor, tracks: List<TrackInfo>): Int? =
        matchTrack(desired, tracks)

    private fun matchTrack(desired: TrackDescriptor, tracks: List<TrackInfo>): Int? {
        if (tracks.isEmpty()) return null
        val desiredLanguage = normalizeLanguage(desired.language)
        val desiredName = normalizeName(desired.name)

        // 1. 语言匹配：优先在同语言轨道中找规范化名称一致的轨道
        if (desiredLanguage != null) {
            val sameLanguage = tracks.filter { normalizeLanguage(it.language) == desiredLanguage }
            if (sameLanguage.isNotEmpty()) {
                if (desiredName.isNotEmpty()) {
                    sameLanguage.firstOrNull { normalizeName(it.name) == desiredName }?.let { return it.id }
                }
                // 2. 同语言序号兜底
                sameLanguage.getOrNull(desired.ordinalInLanguage)?.let { return it.id }
                // 序号越界时回退该语言第一条
                return sameLanguage.first().id
            }
        }

        // 语言未命中或原始语言未知：按规范化名称全局匹配
        if (desiredName.isNotEmpty()) {
            tracks.firstOrNull { normalizeName(it.name) == desiredName }?.let { return it.id }
        }

        // 仅序号信息可用时（无语言、无名称）无法可靠匹配
        return null
    }
}
