package com.dlna.tvplayer.subtitle

/** 一条字幕候选（来自字幕服务搜索结果）。 */
data class SubtitleCandidate(
    val fileId: String,
    val language: String?,
    val fileName: String?,
    val release: String?,
    val downloads: Int,
)

/** 下载得到的字幕原始内容（未解压、未转码）。 */
data class SubtitlePayload(
    val fileName: String,
    val bytes: ByteArray,
)

/** 字幕服务抽象：真实 OpenSubtitles 与离线调试 provider 共用此接口（任务 6.5）。 */
interface SubtitleProvider {
    val id: String

    suspend fun search(query: String, languages: List<String>): List<SubtitleCandidate>

    suspend fun download(candidate: SubtitleCandidate): SubtitlePayload
}
