package com.dlna.tvplayer.dlna

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.net.URL
import javax.xml.parsers.SAXParserFactory

/** DIDL-Lite 中的一个条目（容器或视频）。 */
data class DidlEntry(
    val objectId: String,
    val parentId: String?,
    val title: String,
    val isContainer: Boolean,
    val upnpClass: String?,
    val date: String?,
    val albumArtUri: String?,
    val resources: List<DidlResource>,
    val childCount: Int?,
    /** 明确标注为 image 类型的缩略图资源（已按控制地址补全相对路径）。 */
    val thumbnailUrl: String? = null,
    /** 服务端在条目元数据中明确声明的外挂字幕资源（未声明时不猜测同名字幕）。 */
    val declaredSubtitles: List<DidlDeclaredSubtitle> = emptyList(),
)

/** DIDL-Lite 中明确声明的外挂字幕资源。 */
data class DidlDeclaredSubtitle(
    val url: String,
    val protocolInfo: String? = null,
    val language: String? = null,
)

/** DIDL-Lite 中的一条资源地址。 */
data class DidlResource(
    val url: String,
    val protocolInfo: String?,
    val durationMs: Long?,
    val sizeBytes: Long?,
    val resolution: String?,
    val bitrate: Int?,
) {
    val isHttp: Boolean get() = url.startsWith("http://") || url.startsWith("https://")
}

/**
 * DIDL-Lite 解析：禁用 DTD 与外部实体，并限制输入大小由调用方负责。
 */
object DidlParser {

    private const val MAX_ENTRIES = 5_000

    fun parse(xml: String, baseUrl: String? = null): List<DidlEntry> {
        val handler = Handler(baseUrl)
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val reader = factory.newSAXParser().xmlReader
        reader.entityResolver = EntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        reader.contentHandler = handler
        reader.parse(InputSource(StringReader(XmlSanitizer.sanitize(xml))))
        return handler.entries
    }

    /** 封面地址可能是相对路径（如 `/art/65.jpg`），按服务端控制地址补全为绝对地址。 */
    fun resolveUrl(baseUrl: String?, raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) {
            return value
        }
        if (baseUrl.isNullOrBlank()) return value
        return runCatching { URL(URL(baseUrl), value).toString() }.getOrDefault(value)
    }

    /** 解析 `H:MM:SS.mmm` 形式的时长，无法解析时返回 null。 */
    fun parseDuration(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = value.split(':')
        if (parts.size !in 2..3) return null
        val secondsPart = parts.last()
        val seconds = secondsPart.toDoubleOrNull() ?: return null
        val minutes = parts[parts.size - 2].toLongOrNull() ?: return null
        val hours = if (parts.size == 3) parts[0].toLongOrNull() ?: return null else 0L
        if (seconds < 0 || minutes < 0 || hours < 0) return null
        return ((hours * 3600 + minutes * 60) * 1000) + (seconds * 1000).toLong()
    }

    private fun isImageResource(protocolInfo: String?): Boolean {
        val mime = protocolInfo?.split(':')?.getOrNull(2)?.trim()?.lowercase() ?: return false
        return mime.startsWith("image/")
    }

    private val subtitleMimes = setOf(
        "text/srt", "application/x-subrip", "application/subrip", "application/vnd.ms-subrip",
        "text/vtt", "text/x-ssa", "text/x-ass", "application/ssa", "application/x-ssa",
        "application/ass", "application/x-ass",
    )
    private val subtitleExtensions = listOf("srt", "ass", "ssa", "vtt", "sub")

    /** 服务端用 text/srt 等 mime 或字幕扩展名明确标注的字幕 res；视频 res 不在此列。 */
    internal fun isSubtitleResource(protocolInfo: String?, url: String): Boolean {
        val mime = protocolInfo?.split(':')?.getOrNull(2)?.trim()?.lowercase()
        if (mime != null && mime.startsWith("video/")) return false
        if (mime != null && (mime in subtitleMimes || mime.startsWith("text/"))) return true
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return subtitleExtensions.any { path.endsWith(".$it") }
    }

    /** 多个图片缩略图时保留分辨率/体积更大的一个。 */
    private fun pickImage(current: DidlResource?, candidate: DidlResource): DidlResource {
        if (current == null) return candidate
        val currentScore = imageScore(current)
        val candidateScore = imageScore(candidate)
        return if (candidateScore > currentScore) candidate else current
    }

    private fun imageScore(resource: DidlResource): Long {
        val parts = resource.resolution?.lowercase()?.split('x')
        val width = parts?.getOrNull(0)?.toLongOrNull() ?: 0L
        val height = parts?.getOrNull(1)?.toLongOrNull() ?: 0L
        return width * height * 1_000_000L + (resource.sizeBytes ?: 0L)
    }

    private class ResourceBuilder(var url: String = "") {
        var protocolInfo: String? = null
        var durationMs: Long? = null
        var sizeBytes: Long? = null
        var resolution: String? = null
        var bitrate: Int? = null
        var language: String? = null
    }

    private class EntryBuilder(
        val objectId: String,
        val parentId: String?,
        val isContainer: Boolean,
        val childCount: Int?,
    ) {
        var title: String? = null
        var upnpClass: String? = null
        var date: String? = null
        var albumArtUri: String? = null
        val resources = mutableListOf<DidlResource>()
        val declaredSubtitles = mutableListOf<DidlDeclaredSubtitle>()

        fun addDeclaredSubtitle(subtitle: DidlDeclaredSubtitle) {
            if (declaredSubtitles.none { it.url == subtitle.url }) declaredSubtitles += subtitle
        }

        fun build(): DidlEntry = DidlEntry(
            objectId = objectId,
            parentId = parentId,
            title = title?.takeIf { it.isNotBlank() } ?: "未命名",
            isContainer = isContainer,
            upnpClass = upnpClass,
            date = date,
            albumArtUri = albumArtUri,
            resources = resources.toList(),
            childCount = childCount,
            thumbnailUrl = thumbnailUrl,
            declaredSubtitles = declaredSubtitles.toList(),
        )

        var thumbnailUrl: String? = null
        var thumbnailBest: DidlResource? = null
    }

    private class Handler(private val baseUrl: String?) : DefaultHandler() {
        val entries = mutableListOf<DidlEntry>()
        private var current: EntryBuilder? = null
        private var resource: ResourceBuilder? = null
        private var captionType: String? = null
        private val text = StringBuilder()

        private fun attributeByLocalName(attributes: Attributes?, localName: String): String? {
            val attrs = attributes ?: return null
            for (index in 0 until attrs.length) {
                val name = attrs.getLocalName(index)?.takeIf { it.isNotEmpty() } ?: attrs.getQName(index)
                if (name == localName) return attrs.getValue(index)
            }
            return null
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName ?: return
            text.setLength(0)
            when (name) {
                "container", "item" -> {
                    if (entries.size >= MAX_ENTRIES) return
                    val attrs = attributes ?: return
                    val id = attrs.getValue("id")
                    if (id.isNullOrBlank()) {
                        current = null
                    } else {
                        current = EntryBuilder(
                            objectId = id,
                            parentId = attrs.getValue("parentID"),
                            isContainer = name == "container",
                            childCount = attrs.getValue("childCount")?.toIntOrNull(),
                        )
                    }
                }
                "res" -> {
                    current?.let {
                        resource = ResourceBuilder(url = "")
                        resource?.protocolInfo = attributes?.getValue("protocolInfo")
                        resource?.durationMs = parseDuration(attributes?.getValue("duration"))
                        resource?.sizeBytes = attributes?.getValue("size")?.toLongOrNull()
                        resource?.resolution = attributes?.getValue("resolution")
                        resource?.bitrate = attributes?.getValue("bitrate")?.toIntOrNull()
                        resource?.language = attributeByLocalName(attributes, "lang")
                    }
                }
                "CaptionInfoEx", "CaptionInfo" -> captionType = attributeByLocalName(attributes, "type")
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.append(String(ch, start, length))
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName ?: return
            val value = text.toString()
            when (name) {
                "title" -> current?.title = value.trim()
                "class" -> current?.upnpClass = value.trim()
                "date" -> current?.date = value.trim()
                "albumArtURI" -> current?.albumArtUri = resolveUrl(baseUrl, value)
                "res" -> {
                    val entry = current
                    val item = resource
                    if (entry != null && item != null) {
                        val url = value.trim()
                        if (url.isNotEmpty()) {
                            val resolved = resolveUrl(baseUrl, url) ?: url
                            if (isSubtitleResource(item.protocolInfo, resolved)) {
                                // 服务端明确声明的外挂字幕：不进入视频候选，避免被当成播放地址。
                                entry.addDeclaredSubtitle(
                                    DidlDeclaredSubtitle(
                                        url = resolved,
                                        protocolInfo = item.protocolInfo,
                                        language = item.language,
                                    ),
                                )
                            } else {
                                entry.resources.add(
                                    DidlResource(
                                        url = url,
                                        protocolInfo = item.protocolInfo,
                                        durationMs = item.durationMs,
                                        sizeBytes = item.sizeBytes,
                                        resolution = item.resolution,
                                        bitrate = item.bitrate,
                                    ),
                                )
                                // 仅捕获明确标记为图片的缩略图；相对地址按控制器地址补全，视频资源行为保持不变。
                                if (isImageResource(item.protocolInfo)) {
                                    val candidate = DidlResource(
                                        url = resolved,
                                        protocolInfo = item.protocolInfo,
                                        durationMs = item.durationMs,
                                        sizeBytes = item.sizeBytes,
                                        resolution = item.resolution,
                                        bitrate = item.bitrate,
                                    )
                                    val best = pickImage(entry.thumbnailBest, candidate)
                                    entry.thumbnailBest = best
                                    entry.thumbnailUrl = best.url
                                }
                            }
                        }
                    }
                    resource = null
                }
                "subtitleFileUri" -> {
                    val url = value.trim()
                    if (url.isNotEmpty()) {
                        resolveUrl(baseUrl, url)?.let { resolved ->
                            current?.addDeclaredSubtitle(DidlDeclaredSubtitle(url = resolved))
                        }
                    }
                }
                "CaptionInfoEx", "CaptionInfo" -> {
                    val url = value.trim()
                    if (url.isNotEmpty()) {
                        resolveUrl(baseUrl, url)?.let { resolved ->
                            val type = captionType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "srt"
                            current?.addDeclaredSubtitle(
                                DidlDeclaredSubtitle(
                                    url = resolved,
                                    protocolInfo = "http-get:*:text/$type:*",
                                ),
                            )
                        }
                    }
                    captionType = null
                }
                "container", "item" -> {
                    current?.let { if (entries.size < MAX_ENTRIES) entries.add(it.build()) }
                    current = null
                }
            }
            text.setLength(0)
        }
    }
}
