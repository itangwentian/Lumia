package com.dlna.tvplayer.dlna

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import java.io.IOException

/** 内容目录 Browse 结果。 */
data class BrowseResult(
    val entries: List<DidlEntry>,
    val numberReturned: Int,
    val totalMatches: Int,
)

/**
 * ContentDirectory:1 的最小实现：BrowseDirectChildren 与 BrowseMetadata。
 */
class ContentDirectoryClient(
    private val http: LanHttpClient = LanHttpClient(),
) {

    suspend fun browseChildren(
        controlUrl: String,
        objectId: String = "0",
        startIndex: Int = 0,
        requestCount: Int = PAGE_SIZE,
    ): BrowseResult = withContext(Dispatchers.IO) {
        val response = browse(controlUrl, objectId, "BrowseDirectChildren", startIndex, requestCount)
        BrowseResult(
            entries = DidlParser.parse(response.result, controlUrl),
            numberReturned = response.numberReturned,
            totalMatches = response.totalMatches,
        )
    }

    suspend fun browseMetadata(controlUrl: String, objectId: String): DidlEntry? =
        withContext(Dispatchers.IO) {
            val response = browse(controlUrl, objectId, "BrowseMetadata", 0, 1)
            DidlParser.parse(response.result, controlUrl).firstOrNull()
        }

    /** 服务端不支持该动作或响应异常时返回 null，由调用方回退到差异扫描。 */
    suspend fun getSystemUpdateId(controlUrl: String): String? = withContext(Dispatchers.IO) {
        try {
            val raw = http.post(
                controlUrl,
                buildSystemUpdateEnvelope(),
                mapOf(
                    "Content-Type" to "text/xml; charset=\"utf-8\"",
                    "SOAPACTION" to "\"$SERVICE_TYPE#GetSystemUpdateID\"",
                ),
            )
            parseSystemUpdateId(raw)
        } catch (error: Exception) {
            null
        }
    }

    private fun browse(
        controlUrl: String,
        objectId: String,
        flag: String,
        startIndex: Int,
        requestCount: Int,
    ): SoapBrowseResponse {
        val body = buildEnvelope(objectId, flag, startIndex, requestCount)
        val raw = http.post(
            controlUrl,
            body,
            mapOf(
                "Content-Type" to "text/xml; charset=\"utf-8\"",
                "SOAPACTION" to "\"$SERVICE_TYPE#Browse\"",
            ),
        )
        return parseBrowseResponse(raw)
    }

    internal fun buildEnvelope(
        objectId: String,
        flag: String,
        startIndex: Int,
        requestCount: Int,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<s:Envelope s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\" ")
        append("xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">")
        append("<s:Body>")
        append("<u:Browse xmlns:u=\"$SERVICE_TYPE\">")
        append("<ObjectID>").append(XmlText.escape(objectId)).append("</ObjectID>")
        append("<BrowseFlag>").append(flag).append("</BrowseFlag>")
        append("<Filter>*</Filter>")
        append("<StartingIndex>").append(startIndex).append("</StartingIndex>")
        append("<RequestedCount>").append(requestCount).append("</RequestedCount>")
        append("<SortCriteria></SortCriteria>")
        append("</u:Browse>")
        append("</s:Body>")
        append("</s:Envelope>")
    }

    internal fun buildSystemUpdateEnvelope(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<s:Envelope s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\" ")
        append("xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">")
        append("<s:Body>")
        append("<u:GetSystemUpdateID xmlns:u=\"$SERVICE_TYPE\"/>")
        append("</s:Body>")
        append("</s:Envelope>")
    }

    internal fun parseSystemUpdateId(raw: String): String? {
        var updateId: String? = null
        val handler = object : DefaultHandler() {
            private val text = StringBuilder()
            private var inId = false

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val name = localName?.takeIf { it.isNotEmpty() } ?: qName
                inId = name == "Id"
                text.setLength(0)
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inId) text.append(String(ch, start, length))
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val name = localName?.takeIf { it.isNotEmpty() } ?: qName
                if (inId && name == "Id") {
                    val value = text.toString().trim()
                    if (updateId == null && value.isNotEmpty()) updateId = value
                    inId = false
                }
                text.setLength(0)
            }
        }
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        }
        val reader = factory.newSAXParser().xmlReader
        reader.entityResolver = EntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        reader.contentHandler = handler
        runCatching { reader.parse(InputSource(StringReader(XmlSanitizer.sanitize(raw)))) }
        return updateId
    }

    internal fun parseBrowseResponse(raw: String): SoapBrowseResponse {
        val handler = BrowseHandler()
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        }
        val reader = factory.newSAXParser().xmlReader
        reader.entityResolver = EntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        reader.contentHandler = handler
        reader.parse(InputSource(StringReader(XmlSanitizer.sanitize(raw))))
        val result = handler.result ?: throw IOException("服务端响应缺少 Result 字段")
        return SoapBrowseResponse(
            result = decodeResult(result),
            numberReturned = handler.numberReturned ?: 0,
            totalMatches = handler.totalMatches ?: 0,
        )
    }

    /**
     * Result 文本已被外层 SAX 解码一层，规范响应到这里就是合法 DIDL。
     * 只有服务端额外多做了一层转义（仍以 `&lt;` 开头）时才再解码，避免把 DIDL 内的
     * `&amp;` 二次解码成裸 `&` 导致解析报 invalid token。
     */
    private fun decodeResult(raw: String): String {
        var current = raw.trim().trimStart('\uFEFF')
        repeat(MAX_ESCAPE_LAYERS) {
            if (!current.startsWith("&lt;")) return current
            current = XmlText.unescape(current).trim().trimStart('\uFEFF')
        }
        return current
    }

    data class SoapBrowseResponse(val result: String, val numberReturned: Int, val totalMatches: Int)

    private class BrowseHandler : DefaultHandler() {
        var result: String? = null
        var numberReturned: Int? = null
        var totalMatches: Int? = null
        private val text = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            text.setLength(0)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.append(String(ch, start, length))
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName ?: return
            when (name) {
                "Result" -> result = text.toString()
                "NumberReturned" -> numberReturned = text.toString().trim().toIntOrNull()
                "TotalMatches" -> totalMatches = text.toString().trim().toIntOrNull()
            }
            text.setLength(0)
        }
    }

    companion object {
        const val SERVICE_TYPE = "urn:schemas-upnp-org:service:ContentDirectory:1"
        const val PAGE_SIZE = 50
        private const val MAX_ESCAPE_LAYERS = 2
    }
}

/**
 * 容错清洗服务端返回的 XML：去掉 XML 1.0 非法控制字符，转义文本中孤立或未定义的 `&` 与 `<`。
 * 保留合法实体、标签与 DOCTYPE，安全校验仍由解析器的禁用 DTD 特性负责。
 */
internal object XmlSanitizer {

    fun sanitize(xml: String): String {
        val out = StringBuilder(xml.length + 16)
        var index = 0
        while (index < xml.length) {
            if (xml.startsWith("<![CDATA[", index)) {
                val end = xml.indexOf("]]>", index + 9)
                val stop = if (end < 0) xml.length else end + 3
                appendAllowed(out, xml, index, stop)
                index = stop
                continue
            }
            if (xml.startsWith("<!--", index)) {
                val end = xml.indexOf("-->", index + 4)
                val stop = if (end < 0) xml.length else end + 3
                appendAllowed(out, xml, index, stop)
                index = stop
                continue
            }
            val ch = xml[index]
            when {
                !isAllowedXmlChar(ch) -> index++
                ch == '&' -> {
                    val end = entityEnd(xml, index)
                    if (end > 0) {
                        out.append(xml, index, end)
                        index = end
                    } else {
                        out.append("&amp;")
                        index++
                    }
                }
                ch == '<' -> {
                    val next = xml.getOrNull(index + 1)
                    if (next != null && (next.isLetter() || next == '/' || next == '!' || next == '?' || next == '_' || next == ':')) {
                        out.append(ch)
                    } else {
                        out.append("&lt;")
                    }
                    index++
                }
                else -> {
                    out.append(ch)
                    index++
                }
            }
        }
        return out.toString()
    }

    private fun appendAllowed(out: StringBuilder, source: String, start: Int, end: Int) {
        for (i in start until end) {
            val ch = source[i]
            if (isAllowedXmlChar(ch)) out.append(ch)
        }
    }

    private fun isAllowedXmlChar(ch: Char): Boolean {
        val code = ch.code
        return !(code in 0x00..0x08 || code == 0x0B || code == 0x0C || code in 0x0E..0x1F || code == 0xFFFE || code == 0xFFFF)
    }

    /** 合法实体返回分号后的下标，否则返回 -1。 */
    private fun entityEnd(xml: String, ampersand: Int): Int {
        val semicolon = xml.indexOf(';', ampersand + 1)
        if (semicolon < 0 || semicolon - ampersand > MAX_ENTITY_LENGTH) return -1
        val body = xml.substring(ampersand + 1, semicolon)
        val valid = when {
            body == "amp" || body == "lt" || body == "gt" || body == "quot" || body == "apos" -> true
            body.startsWith("#x") || body.startsWith("#X") ->
                body.length > 2 && body.drop(2).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
            body.startsWith("#") -> body.length > 1 && body.drop(1).all { it.isDigit() }
            else -> false
        }
        return if (valid) semicolon + 1 else -1
    }

    private const val MAX_ENTITY_LENGTH = 12
}

/** SOAP 与 DIDL 文本转义工具。 */
object XmlText {

    fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun unescape(value: String): String {
        if ('&' !in value) return value
        val builder = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch != '&') {
                builder.append(ch)
                index++
                continue
            }
            val end = value.indexOf(';', index)
            if (end < 0) {
                builder.append(ch)
                index++
                continue
            }
            val entity = value.substring(index + 1, end)
            val decoded = when {
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "amp" -> "&"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                entity.startsWith("#x") -> entity.drop(2).toIntOrNull(16)?.let(::codePointToString)
                entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::codePointToString)
                else -> null
            }
            if (decoded == null) {
                builder.append(ch)
                index++
            } else {
                builder.append(decoded)
                index = end + 1
            }
        }
        return builder.toString()
    }

    private fun codePointToString(code: Int): String? =
        runCatching { String(Character.toChars(code)) }.getOrNull()
}
