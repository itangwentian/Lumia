package com.dlna.tvplayer.subtitle

import java.text.Normalizer

/** 一次字幕检索所需的媒体信息（任务 6.2/6.3 的查询模型）。 */
data class MediaQuery(
    val title: String,
    val aliases: List<String> = emptyList(),
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val releaseTags: Set<String> = emptySet(),
) {
    val titles: List<String> get() = (listOf(title) + aliases).filter { it.isNotBlank() }.distinct()

    fun seasonEpisodeText(): String? = when {
        season != null && episode != null -> "S%02dE%02d".format(season, episode)
        season != null -> "S%02d".format(season)
        episode != null -> "E%02d".format(episode)
        else -> null
    }
}

/**
 * 文件名解析（任务 6.3）：NFKC、大小写折叠、分隔符合并，
 * 先提取季集与年份，再剔除明确的发行标签，保留数字片名与中英文别名。
 */
object SubtitleFileName {

    private val SEASON_EPISODE = Regex("(?i)\\bs\\s*(\\d{1,2})\\s*e\\s*(\\d{1,2})")
    private val SEASON_ONLY = Regex("(?i)\\bs\\s*(\\d{1,2})\\b")
    private val EPISODE_WORD = Regex("(?i)\\bep\\s*(\\d{1,3})\\b")
    private val EPISODE_SHORT = Regex("(?i)\\be\\s*(\\d{1,3})\\b")
    private val CHINESE_EPISODE = Regex("第\\s*(\\d{1,3})\\s*集")
    private val YEAR_TOKEN = Regex("(19|20)\\d{2}")

    /** 解析高频调用的固定分隔符正则，避免每次解析片名都重新编译。 */
    private val BRACKET_SEPARATORS = Regex("([\\[\\](){}【】,;+])")
    private val DOT_DASH_SEPARATORS = Regex("[._\\-]+")
    private val WHITESPACE = Regex("\\s+")

    /** 单词标签（小写）。 */
    private val TAGS = setOf(
        "480p", "576p", "720p", "1080p", "1080i", "2160p", "4k", "8k",
        "x264", "x265", "h264", "h265", "hevc", "avc", "mpeg2", "vc1", "vp9", "av1", "10bit", "8bit",
        "aac", "ac3", "eac3", "dts", "dtshd", "truehd", "ddp", "dd", "atmos", "flac", "mp3", "opus",
        "webdl", "webrip", "web", "bluray", "bdrip", "brrip", "hdtv", "hdtvrip", "dvdrip", "hdrip",
        "dvd", "remux", "hdr", "hdr10", "hdr10plus", "sdr", "dv", "dolbyvision", "hybrid",
        "itunes", "amzn", "nf", "netflix", "dsnp", "hmax", "atvp", "hulu", "pcok", "cr",
        "ddp5", "dd5", "dd2", "ddp2",
        "repack", "proper", "extended", "uncut", "remastered", "imax",
        "zh", "cn", "chs", "cht", "chi", "zhcn", "zhtw", "eng", "en", "jpn", "kor", "fre", "ger",
        "spa", "ita", "rus", "por", "ara", "simplified", "traditional", "chinese", "english",
        "bilingual", "multi", "sub", "subs", "srt", "ass", "ssa", "vtt",
    )

    /** 被分隔符拆开的复合标签（相邻两词）。 */
    private val COMPOUND_TAGS = setOf(
        "web" to "dl", "web" to "rip", "blu" to "ray", "bd" to "rip", "br" to "rip",
        "dvd" to "rip", "hdtv" to "rip", "hd" to "rip", "h" to "264", "h" to "265",
        "x" to "264", "x" to "265", "dolby" to "vision", "hdr" to "10", "dts" to "hd",
        "true" to "hd",
    )

    fun parse(raw: String, parentFolder: String? = null): MediaQuery {
        val base = stripExtension(raw)
        // 目录形式的输入（“三体/第03集.mp4”）用上级目录补剧名。
        val folder = parentFolder?.takeIf { it.isNotBlank() } ?: parentFromPath(raw)
        var flat = normalize(base)
            .replace(BRACKET_SEPARATORS, " ")
            .replace(DOT_DASH_SEPARATORS, " ")
            .replace(WHITESPACE, " ")
            .trim()

        var season: Int? = null
        var episode: Int? = null

        SEASON_EPISODE.find(flat)?.let { match ->
            season = match.groupValues[1].toIntOrNull()
            episode = match.groupValues[2].toIntOrNull()
            flat = flat.removeRange(match.range)
        } ?: CHINESE_EPISODE.find(flat)?.let { match ->
            episode = match.groupValues[1].toIntOrNull()
            flat = flat.removeRange(match.range)
        } ?: EPISODE_WORD.find(flat)?.let { match ->
            episode = match.groupValues[1].toIntOrNull()
            flat = flat.removeRange(match.range)
        } ?: SEASON_ONLY.find(flat)?.let { match ->
            season = match.groupValues[1].toIntOrNull()
            flat = flat.removeRange(match.range)
        } ?: EPISODE_SHORT.find(flat)?.let { match ->
            episode = match.groupValues[1].toIntOrNull()
            flat = flat.removeRange(match.range)
        }

        val tokens = flat.split(' ').filter { it.isNotBlank() }
        var year: Int? = null
        val yearIndexes = tokens.indices.filter { YEAR_TOKEN.matches(tokens[it]) }
        // 年份词必须出现在其他内容之后，避免把 1917、2001 这类数字片名当成发行年份。
        if (tokens.size > 1) {
            val index = yearIndexes.lastOrNull()
            if (index != null && index > 0) {
                year = tokens[index].toIntOrNull()
            }
        }

        val titleTokens = mutableListOf<String>()
        val tags = mutableSetOf<String>()
        // 年份或首个清晰度/编码标签之后均为发行信息（发布组、声道、HDR 等），不能再混入片名。
        var releaseSection = false
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            if (year != null && YEAR_TOKEN.matches(token) && token.toIntOrNull() == year && yearIndexes.last() == i) {
                releaseSection = true
                i++
                continue
            }
            val lower = token.lowercase()
            val next = tokens.getOrNull(i + 1)?.lowercase()
            val compound = if (next != null && (lower to next) in COMPOUND_TAGS) "${lower}${next}" else null
            if (compound != null) {
                tags += compound
                releaseSection = true
                i += 2
                continue
            }
            if (lower in TAGS) {
                tags += lower
                releaseSection = true
                i++
                continue
            }
            if (!releaseSection) titleTokens += token
            i++
        }

        if (titleTokens.isEmpty() && folder != null) {
            val parent = parse(folder)
            if (parent.title.isNotBlank()) {
                return MediaQuery(
                    title = parent.title,
                    aliases = parent.aliases,
                    year = parent.year ?: year,
                    season = season ?: parent.season,
                    episode = episode ?: parent.episode,
                    releaseTags = tags,
                )
            }
        }

        // 纯集号文件（如 “03.mkv”）可用父目录补剧名（任务 6.3）。
        val onlyToken = titleTokens.singleOrNull()
        if (onlyToken != null && onlyToken.all { it.isDigit() } && onlyToken.length <= 3 &&
            episode == null && folder != null
        ) {
            val parent = parse(folder)
            val number = onlyToken.toIntOrNull()
            if (parent.title.isNotBlank() && number != null) {
                return MediaQuery(
                    title = parent.title,
                    aliases = parent.aliases,
                    year = parent.year ?: year,
                    season = parent.season ?: season,
                    episode = number,
                    releaseTags = tags,
                )
            }
        }

        val groups = mutableListOf<String>()
        for (token in titleTokens) {
            if (groups.isEmpty() || scriptOf(groups.last()) != scriptOf(token)) {
                groups += token
            } else {
                groups[groups.lastIndex] = groups.last() + " " + token
            }
        }
        val primary = groups.firstOrNull()?.ifBlank { base } ?: base
        val aliases = groups.drop(1).filter { it.isNotBlank() }

        return MediaQuery(
            title = primary,
            aliases = aliases,
            year = year,
            season = season,
            episode = episode,
            releaseTags = tags,
        )
    }

    private fun stripExtension(name: String): String {
        val trimmed = name.substringAfterLast('/').substringAfterLast('\\')
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0) return trimmed
        val suffix = trimmed.substring(dot + 1)
        return if (suffix.isNotEmpty() && suffix.length <= 6 && suffix.all { it.isLetter() || it.isDigit() }) {
            trimmed.substring(0, dot)
        } else {
            trimmed
        }
    }

    /** 取路径中紧邻文件名的上级目录名。 */
    private fun parentFromPath(raw: String): String? {
        val normalized = raw.replace('\\', '/')
        val slash = normalized.lastIndexOf('/')
        if (slash <= 0) return null
        return normalized.substring(0, slash).substringAfterLast('/').takeIf { it.isNotBlank() }
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)

    private fun scriptOf(text: String): String {
        val cjk = text.count { isCjk(it) }
        val latin = text.count { it.isLetter() && !isCjk(it) }
        return if (cjk > 0 && cjk >= latin) "cjk" else "latin"
    }

    private fun isCjk(ch: Char): Boolean =
        ch.code in 0x3400..0x9FFF || ch.code in 0x3040..0x30FF || ch.code in 0xAC00..0xD7AF
}
