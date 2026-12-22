package com.dlna.tvplayer.subtitle

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** OpenSubtitles REST 响应解析（纯函数，便于单元测试）。 */
object OpenSubtitlesQuery {

    const val BASE_URL = "https://api.opensubtitles.com/api/v1"
    const val DEFAULT_LANGUAGES = "zh-cn,ze"

    /** 参数必须按字典序拼接，否则网关会返回 301 规范化重定向。 */
    fun searchUrl(query: String, languages: String = DEFAULT_LANGUAGES): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        return "$BASE_URL/subtitles?languages=$languages&order_by=download_count" +
            "&per_page=20&query=$encoded"
    }

    fun downloadBody(fileId: String): String? {
        val numeric = fileId.toIntOrNull() ?: return null
        return """{"file_id":$numeric}"""
    }

    fun parseSearchResponse(body: String): List<SubtitleCandidate> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val data = root.optJSONArray("data") ?: return emptyList()
        val result = mutableListOf<SubtitleCandidate>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val attributes = item.optJSONObject("attributes") ?: continue
            val files = attributes.optJSONArray("files") ?: continue
            val first = files.optJSONObject(0) ?: continue
            val fileId = first.optInt("file_id", 0)
            if (fileId <= 0) continue
            result += SubtitleCandidate(
                fileId = fileId.toString(),
                language = attributes.optString("language").takeIf { it.isNotBlank() },
                fileName = first.optString("file_name").takeIf { it.isNotBlank() },
                release = attributes.optString("release").takeIf { it.isNotBlank() },
                downloads = attributes.optInt("download_count", 0),
            )
        }
        return result
    }
}

/**
 * OpenSubtitles 真实调用（任务 6.2）：搜索与下载，全部走 HTTPS。
 * 注意 User-Agent 必须可识别，否则服务端返回 406。
 */
class OpenSubtitlesClient(
    private val apiKey: String,
    private val userAgent: String = "LANVideoPlayer/1.0",
) : SubtitleProvider {

    override val id: String = "opensubtitles"

    override suspend fun search(query: String, languages: List<String>): List<SubtitleCandidate> =
        withContext(Dispatchers.IO) {
            requireKey()
            val languageParam = languages.joinToString(",").ifBlank { OpenSubtitlesQuery.DEFAULT_LANGUAGES }
            val body = request("GET", OpenSubtitlesQuery.searchUrl(query, languageParam), body = null)
            OpenSubtitlesQuery.parseSearchResponse(body)
        }

    override suspend fun download(candidate: SubtitleCandidate): SubtitlePayload =
        withContext(Dispatchers.IO) {
            requireKey()
            val payload = OpenSubtitlesQuery.downloadBody(candidate.fileId)
                ?: throw IOException("字幕文件 ID 非法")
            val response = request("POST", "$BASE_URL/download", payload)
            val json = runCatching { JSONObject(response) }.getOrNull()
                ?: throw IOException("字幕下载响应无法解析")
            val link = json.optString("link")
            if (link.isBlank()) throw IOException("字幕下载链接缺失")
            val fileName = json.optString("file_name").ifBlank { "subtitle.srt" }
            SubtitlePayload(fileName, requestBytes(link))
        }

    private fun requireKey() {
        if (apiKey.isBlank()) throw IOException("未配置 OpenSubtitles API Key")
    }

    private fun request(method: String, url: String, body: String?): String {
        var currentUrl = url
        var currentMethod = method
        var currentBody = body
        var redirects = 0
        while (true) {
            val connection = open(currentMethod, currentUrl)
            if (currentBody != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(currentBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (redirects >= MAX_REDIRECTS) throw IOException("字幕服务重定向过多")
                if (location.isNullOrBlank()) throw IOException("字幕服务重定向缺少地址")
                currentUrl = URL(URL(currentUrl), location).toString()
                if (code != 307 && code != 308) {
                    currentMethod = "GET"
                    currentBody = null
                }
                redirects++
                continue
            }
            if (code !in 200..299) {
                val message = readError(connection, code)
                connection.disconnect()
                throw IOException(message)
            }
            val text = connection.inputStream.use { readText(it, MAX_TEXT_BYTES) }
            connection.disconnect()
            return text
        }
    }

    private fun requestBytes(url: String): ByteArray {
        val connection = open("GET", url)
        var current = url
        var redirects = 0
        var active = connection
        while (active.responseCode in 300..399) {
            if (redirects >= MAX_REDIRECTS) {
                active.disconnect()
                throw IOException("字幕下载重定向过多")
            }
            val location = active.getHeaderField("Location")
            active.disconnect()
            if (location.isNullOrBlank()) throw IOException("字幕下载重定向缺少地址")
            current = URL(URL(current), location).toString()
            active = open("GET", current)
            redirects++
        }
        val code = active.responseCode
        if (code !in 200..299) {
            val message = readError(active, code)
            active.disconnect()
            throw IOException(message)
        }
        val bytes = active.inputStream.use { it.readBytesSafely(MAX_BYTES) }
        active.disconnect()
        return bytes
    }

    private fun open(method: String, url: String): HttpURLConnection {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            setRequestProperty("Api-Key", apiKey)
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "application/json")
        }
        return connection
    }

    private fun readError(connection: HttpURLConnection, code: Int): String {
        val detail = runCatching {
            connection.errorStream?.use { readText(it, 8 * 1024) }.orEmpty()
        }.getOrDefault("")
        return when (code) {
            401, 403 -> "OpenSubtitles API Key 无效或无权限"
            406 -> "字幕服务拒绝请求：请检查 API Key 与 User-Agent 配置"
            429 -> {
                val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull()
                if (retryAfter != null && retryAfter > 0) {
                    "字幕服务请求过于频繁，请 $retryAfter 秒后重试"
                } else {
                    "字幕服务请求过于频繁，请稍后重试"
                }
            }
            else -> "字幕服务返回 HTTP $code ${detail.take(120)}".trim()
        }
    }

    private fun readText(stream: java.io.InputStream, limit: Int): String =
        String(stream.readBytesSafely(limit), Charsets.UTF_8)

    private fun java.io.InputStream.readBytesSafely(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) throw IOException("响应超过大小上限")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private companion object {
        const val BASE_URL = OpenSubtitlesQuery.BASE_URL
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 20_000
        const val MAX_REDIRECTS = 4
        const val MAX_BYTES = 10 * 1024 * 1024
        const val MAX_TEXT_BYTES = 1024 * 1024
    }
}
