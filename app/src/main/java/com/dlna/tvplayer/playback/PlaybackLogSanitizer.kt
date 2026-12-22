package com.dlna.tvplayer.playback

import com.dlna.tvplayer.playback.color.ColorOutputMode
import com.dlna.tvplayer.playback.color.PlaybackPlan
import com.dlna.tvplayer.playback.format.VideoFormatInfo
import java.net.URI
import java.security.MessageDigest

/**
 * 播放诊断日志脱敏：只允许出现 mediaId、主机名/散列指纹、格式摘要、方案与原因码、
 * 引擎标识、异常类型；禁止完整媒体 URL（路径/query/userinfo）、HTTP 认证头/凭据、
 * 字幕 API Key/用户凭据/下载链接。
 */
object PlaybackLogSanitizer {

    private val URL_REGEX = Regex("(?i)\\b(?:https?|ftp)://[^\\s\"'<>）)]+")
    private val CREDENTIAL_REGEX = Regex(
        "(?i)\\b(authorization|proxy-authorization|cookie|set-cookie|x-api-key|api[-_]?key|apikey|token|password|passwd)\\s*[:=]\\s*[^\\s,;&\"']+",
    )
    private val BEARER_REGEX = Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+")
    private val USERINFO_REGEX = Regex("(?i)(\\b[a-z][a-z0-9+.-]*://)[^/\\s@]+@")

    /** 仅保留协议、主机名与主机散列指纹；路径/查询参数/userinfo 全部丢弃。 */
    fun sanitizeUrl(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return "地址(空)"
        val withoutUserinfo = USERINFO_REGEX.replace(value, "$1")
        return try {
            val uri = URI(withoutUserinfo)
            val scheme = uri.scheme?.lowercase() ?: "未知"
            val host = uri.host?.takeIf { it.isNotBlank() }
                ?: return "$scheme://地址(已脱敏)"
            "$scheme://$host#${fingerprint(host)}"
        } catch (_: Exception) {
            val scheme = withoutUserinfo.substringBefore("://", "未知").lowercase()
            "$scheme://地址(已脱敏)"
        }
    }

    /** 取字符串的 SHA-256 前 8 位十六进制指纹。 */
    fun fingerprint(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    /** 对自由文本做脱敏：替换 URL、认证头、Bearer/凭据键值。 */
    fun sanitizeMessage(message: String?): String {
        var result = message.orEmpty()
        result = URL_REGEX.replace(result) { match -> sanitizeUrl(match.value) }
        result = BEARER_REGEX.replace(result, "$1 [已脱敏]")
        result = CREDENTIAL_REGEX.replace(result, "$1=[已脱敏]")
        return result
    }

    /** 异常只保留类型名与脱敏后的简短消息（不含堆栈）。 */
    fun describeException(error: Throwable?): String {
        if (error == null) return "无异常"
        val type = error.javaClass.simpleName.ifBlank { "Exception" }
        val message = sanitizeMessage(error.message)
        return if (message.isBlank()) type else "$type: $message"
    }

    /** 格式摘要：仅枚举与结构字段，不含地址与文件名。 */
    fun formatSummary(info: VideoFormatInfo?): String {
        if (info == null) return "尚未探测"
        return buildString {
            append("container=").append(info.container)
            append(" codec=").append(info.codec)
            append(" bitDepth=").append(info.bitDepth ?: "未知")
            append(" pixelFormat=").append(info.pixelFormat ?: "未知")
            append(" primaries=").append(info.primaries)
            append(" matrix=").append(info.matrix)
            append(" transfer=").append(info.transfer)
            append(" range=").append(info.range)
            append(" dvProfile=").append(info.dvProfile)
            append(" dvCompatBase=").append(info.dvCompatBase)
            append(" rpu=").append(info.rpu)
            append(" enhancementLayer=").append(info.enhancementLayer)
            append(" hdr10Plus=").append(info.hdr10Plus)
            append(" status=").append(info.status)
            if (info.conflicts.isNotEmpty()) append(" conflicts=").append(info.conflicts.size)
            if (info.error != null) append(" error=").append(sanitizeMessage(info.error))
        }
    }

    /** 方案摘要：模式、处理方式、候选引擎与原因码，不含 URL 与凭据。 */
    fun planSummary(plan: PlaybackPlan?): String {
        if (plan == null) return "尚未生成色彩方案"
        return "requested=${plan.requestedMode.name} effective=${plan.effectiveMode.name}" +
            " target=${plan.targetOutput.name} method=${plan.processingMethod.name}" +
            " engine=${plan.candidateEngine.name} reason=${plan.reason.name}"
    }

    /** 统一会话日志行：始终以 mediaId 开头，消息经脱敏。 */
    fun event(mediaId: Long, event: String, detail: String? = null): String {
        val suffix = detail?.takeIf { it.isNotBlank() }?.let { " ${sanitizeMessage(it)}" }.orEmpty()
        return "mediaId=$mediaId $event$suffix"
    }

    fun modeLabel(mode: ColorOutputMode): String = mode.label
}
