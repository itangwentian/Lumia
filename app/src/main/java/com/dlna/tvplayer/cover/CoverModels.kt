package com.dlna.tvplayer.cover

import java.security.MessageDigest

/** 封面来源，按获取顺序排列。 */
enum class CoverSource(val label: String) {
    DLNA_ALBUM_ART("dlna_album_art"),
    DLNA_THUMBNAIL("dlna_thumbnail"),
    ONLINE_METADATA("online_metadata"),
    ONLINE_SEARCH("online_search"),
    EMBEDDED("embedded"),
    VIDEO_FRAME("video_frame");

    companion object {
        fun fromName(name: String?): CoverSource? = entries.firstOrNull { it.name == name || it.label == name }
    }
}

/** 用于定位与确认一个视频的稳定身份信息；禁止使用 IP、带签名的播放 URL 或仅片名关联。 */
data class CoverIdentity(
    val deviceUdn: String,
    val objectId: String,
    val dirPath: String?,
    val fileName: String?,
    val sizeBytes: Long?,
    val durationMs: Long?,
)

/** 已持久化的封面索引记录。 */
data class CoverRecord(
    val mediaKey: String,
    val fileName: String,
    val source: CoverSource,
    val version: Int,
    val updatedAt: Long,
    val samplePositionMs: Long?,
    val width: Int,
    val height: Int,
    val identity: CoverIdentity,
    /** 截帧封面附带保存的横版图文件名：竖版主图用于首页封面，横版图用于详情页海报。 */
    val landscapeFileName: String? = null,
    /** 截帧时整帧画面的签名，手动换帧时用于避开与旧帧重复的画面（主图为竖版裁切，不能直接用它计算）。 */
    val frameSignature: Long? = null,
)

data class CoverFailure(
    val mediaKey: String,
    val failedAt: Long,
    val attempts: Int,
    val lastReason: String?,
)

/** 自动获取封面所需的目标描述；[mediaKey] 由 CoverStore 预先按稳定身份解析。 */
data class CoverTarget(
    val mediaKey: String,
    val identity: CoverIdentity,
    val title: String,
    val resourceUrl: String?,
    val albumArtUrl: String?,
    val thumbnailUrl: String?,
    val controlUrl: String? = null,
    /** 影片元数据缓存键；封面成功时用于把该影片的连续未命中计数归零。 */
    val titleKey: String? = null,
)

/** 获取流程的最终结果。 */
sealed class CoverOutcome {
    data class Success(
        val mediaKey: String,
        val record: CoverRecord,
        val totalMs: Long,
        val bytesRead: Long,
    ) : CoverOutcome()

    data class NoDifferentFrame(
        val mediaKey: String,
        val totalMs: Long,
    ) : CoverOutcome()

    data class Failure(
        val mediaKey: String,
        val reason: String,
        val hadPrevious: Boolean,
        val totalMs: Long,
    ) : CoverOutcome()
}

/** 封面引擎向外广播的状态变化：仅携带身份与版本，界面据此刷新对应卡片。 */
data class CoverUpdate(
    val mediaKey: String,
    val version: Int,
    val source: CoverSource,
)

/** 各来源尝试过程的日志记录（禁止包含带凭证的 URL）。 */
data class CoverAttemptLog(
    val mediaKey: String,
    val stage: String,
    val durationMs: Long,
    val bytesRead: Long,
    val success: Boolean,
    val reason: String?,
)

/** 外部元数据源返回的场景背景图（带水印的视频截图）URL，区别于正式海报。 */
internal fun isSceneStillCoverUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    return url.contains("theporndb.net", ignoreCase = true) || url.contains("/background/", ignoreCase = true)
}

/** 封面成功（保存或已存在）后通知影片缓存键，使该影片的连续未命中计数归零。 */
internal fun notifyCoverMatched(target: CoverTarget, onMatched: (String) -> Unit) {
    target.titleKey?.let(onMatched)
}

internal fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val builder = StringBuilder(digest.size * 2)
    for (byte in digest) {
        val v = byte.toInt() and 0xFF
        builder.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
    }
    return builder.toString()
}

private val HEX = "0123456789abcdef".toCharArray()

/** 日志脱敏：去掉 URL 查询串与用户信息，避免输出带凭证地址。 */
internal fun sanitizeUrlForLog(url: String?): String {
    if (url.isNullOrBlank()) return "-"
    return try {
        val uri = java.net.URI(url)
        val host = uri.host ?: return "***"
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = uri.path?.takeIf { it.isNotEmpty() } ?: ""
        val hasQuery = !uri.query.isNullOrEmpty()
        "$host$port$path${if (hasQuery) "?***" else ""}"
    } catch (_: Exception) {
        "***"
    }
}
