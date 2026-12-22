package com.dlna.tvplayer.dlna

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.HttpURLConnection

/**
 * 局域网 HTTP 访问策略。
 *
 * 明文 HTTP 只允许访问已确认的局域网主机；每次重定向都重新校验目标，字幕服务强制 HTTPS。
 */
object LanHttpPolicy {

    /** 允许明文 HTTP 的地址（含 127.0.0.1 与链路本地地址）。 */
    fun isLanHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
        if (address.isSiteLocalAddress) return true
        return false
    }

    fun isAllowed(url: String, allowCleartextLan: Boolean = true): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return when (uri.scheme?.lowercase()) {
            "https" -> true
            "http" -> allowCleartextLan && isLanHost(uri.host)
            else -> false
        }
    }

    fun isHttps(url: String): Boolean = url.startsWith("https://", ignoreCase = true)
}

/** 受限范围读取结果：字节、资源总长度与缓存校验字段。 */
data class RangeResponse(
    val bytes: ByteArray,
    val totalLength: Long?,
    val contentRange: String?,
    val lastModified: String?,
)

/** 有大小上限的局域网 HTTP 读取，拒绝跳出局域网的重定向。 */
class LanHttpClient(
    private val maxBytes: Int = 2 * 1024 * 1024,
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 8_000,
    private val maxRedirects: Int = 3,
) {

    @Throws(IOException::class)
    fun get(
        url: String,
        allowCleartextLan: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): String = getWith(url, allowCleartextLan, headers) { connection, current ->
        val charset = connection.contentType
            ?.substringAfter("charset=", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "utf-8"
        try {
            connection.inputStream.use { readString(it, charset) }
        } finally {
            connection.disconnect()
        }
    }

    /** 读取图片等二进制响应；按字节原样返回，不能被文本解码破坏。 */
    @Throws(IOException::class)
    fun getBytes(
        url: String,
        allowCleartextLan: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): ByteArray = getWith(url, allowCleartextLan, headers) { connection, _ ->
        try {
            connection.inputStream.use { readBytes(it) }
        } finally {
            connection.disconnect()
        }
    }

    private fun <T> getWith(
        url: String,
        allowCleartextLan: Boolean,
        headers: Map<String, String>,
        read: (HttpURLConnection, String) -> T,
    ): T {
        var current = url
        repeat(maxRedirects + 1) {
            if (!LanHttpPolicy.isAllowed(current, allowCleartextLan)) {
                throw IOException("目标地址不在允许范围内: $current")
            }
            val connection = open("GET", current, null, headers)
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("重定向缺少 Location: $current")
                current = URL(URL(current), location).toString()
                return@repeat
            }
            if (code !in 200..299) {
                connection.errorStream?.close()
                connection.disconnect()
                throw IOException("HTTP $code: $current")
            }
            return read(connection, current)
        }
        throw IOException("重定向次数过多: $url")
    }

    /** SOAP 控制请求；控制请求不接受重定向，避免被引导到非预期主机。 */
    @Throws(IOException::class)
    fun post(url: String, body: String, headers: Map<String, String>): String {
        if (!LanHttpPolicy.isAllowed(url)) throw IOException("目标地址不在允许范围内: $url")
        val connection = open("POST", url, body, headers)
        if (connection.responseCode in 300..399) {
            connection.disconnect()
            throw IOException("控制请求返回重定向: $url")
        }
        return readResponse(connection, url)
    }

    /**
     * 受限范围读取：只接受 206 Partial Content，校验 Content-Range 起点与请求一致，
     * 逐跳重定向仍执行局域网策略；超过 [maxBytes] 或非 206 快速失败，不整段下载。
     */
    @Throws(IOException::class)
    fun getRange(
        url: String,
        offset: Long,
        length: Int,
        allowCleartextLan: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): RangeResponse {
        if (offset < 0) throw IOException("Range 偏移非法: $offset")
        if (length <= 0) throw IOException("Range 长度非法: $length")
        if (length > maxBytes) throw IOException("Range 请求超出大小上限 $maxBytes 字节")
        var current = url
        repeat(maxRedirects + 1) {
            if (!LanHttpPolicy.isAllowed(current, allowCleartextLan)) {
                throw IOException("目标地址不在允许范围内: $current")
            }
            val requestHeaders = headers + ("Range" to "bytes=$offset-${offset + length - 1}")
            val connection = open("GET", current, null, requestHeaders)
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    if (location.isNullOrBlank()) throw IOException("重定向缺少 Location: $current")
                    current = URL(URL(current), location).toString()
                    return@repeat
                }
                if (code != HttpURLConnection.HTTP_PARTIAL) {
                    connection.errorStream?.close()
                    throw IOException("服务器不支持 Range（HTTP $code）: $current")
                }
                val contentRange = connection.getHeaderField("Content-Range")
                val parsed = parseContentRange(contentRange)
                    ?: throw IOException("缺少或非法 Content-Range: $contentRange")
                if (parsed.first != offset) {
                    throw IOException("Content-Range 起点不匹配: 期望 $offset，实际 ${parsed.first}")
                }
                val body = connection.inputStream.use { readBounded(it, length) }
                val expectedEndExclusive = minOf(offset + length, parsed.third ?: Long.MAX_VALUE)
                if (offset + body.size > expectedEndExclusive) {
                    throw IOException("Range 响应长度超出请求范围")
                }
                return RangeResponse(body, parsed.third, contentRange, connection.getHeaderField("Last-Modified"))
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("重定向次数过多: $url")
    }

    private fun parseContentRange(header: String?): Triple<Long, Long, Long?>? {
        if (header.isNullOrBlank()) return null
        val value = header.trim()
        if (!value.startsWith("bytes ", ignoreCase = true)) return null
        val spec = value.substring(6).trim()
        val rangePart = spec.substringBefore('/').trim()
        val totalPart = spec.substringAfter('/', "").trim()
        val start = rangePart.substringBefore('-').trim().toLongOrNull() ?: return null
        val end = rangePart.substringAfter('-', "").trim().toLongOrNull() ?: return null
        if (start < 0 || end < start) return null
        val total = if (totalPart == "*") null else totalPart.toLongOrNull()?.takeIf { it > end } ?: return null
        return Triple(start, end, total)
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) throw IOException("Range 响应超出请求长度 $limit 字节")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun readResponse(connection: HttpURLConnection, url: String): String {
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.errorStream?.close()
            connection.disconnect()
            throw IOException("HTTP $code: $url")
        }
        val charset = connection.contentType
            ?.substringAfter("charset=", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "utf-8"
        return try {
            connection.inputStream.use { readString(it, charset) }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(method: String, url: String, body: String?, headers: Map<String, String>): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = method
        connection.setRequestProperty("Accept", "*/*")
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        return connection
    }

    private fun readString(input: InputStream, charset: String): String {
        // 用 InputStreamReader 按字符解码，避免分块截断多字节 UTF-8 字符。
        val reader = java.io.InputStreamReader(input, charsetFor(charset))
        val buffer = CharArray(8 * 1024)
        val builder = StringBuilder()
        var total = 0
        while (true) {
            val read = reader.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw IOException("响应超出大小上限 $maxBytes 字节")
            builder.append(buffer, 0, read)
        }
        return builder.toString()
    }

    private fun readBytes(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) throw IOException("响应超出大小上限 $maxBytes 字节")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun charsetFor(name: String): java.nio.charset.Charset =
        runCatching { java.nio.charset.Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
}
