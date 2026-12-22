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
        )

        var thumbnailUrl: String? = null
        var thumbnailBest: DidlResource? = null
    }

    private class Handler(private val baseUrl: String?) : DefaultHandler() {
        val entries = mutableListOf<DidlEntry>()
        private var current: EntryBuilder? = null
        private var resource: ResourceBuilder? = null
        private val text = StringBuilder()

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
                    }
                }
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
                                val resolved = resolveUrl(baseUrl, url) ?: url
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
                    resource = null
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
