package com.dlna.tvplayer.dlna

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.net.URL
import javax.xml.parsers.SAXParserFactory

/**
 * 解析 UPnP 设备描述文档，定位 ContentDirectory 服务并解析相对 controlURL。
 */
object DeviceDescriptionParser {

    const val CONTENT_DIRECTORY_TYPE = "urn:schemas-upnp-org:service:ContentDirectory:1"
    const val MEDIA_SERVER_DEVICE = "urn:schemas-upnp-org:device:MediaServer:1"

    data class ServiceInfo(
        val serviceType: String,
        val serviceId: String?,
        val controlUrl: String?,
        val scpdUrl: String?,
        val eventSubUrl: String?,
    )

    data class Description(
        val deviceType: String?,
        val friendlyName: String?,
        val udn: String?,
        val modelName: String?,
        val urlBase: String?,
        val services: List<ServiceInfo>,
    ) {
        fun contentDirectory(): ServiceInfo? =
            services.firstOrNull { it.serviceType.startsWith(CONTENT_DIRECTORY_TYPE) }
                ?: services.firstOrNull { it.serviceType.contains(":service:ContentDirectory:") }

        fun isMediaServer(): Boolean =
            deviceType == MEDIA_SERVER_DEVICE || contentDirectory() != null
    }

    fun parse(xml: String, descriptionUrl: String): Description {
        val handler = Handler()
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val reader = factory.newSAXParser().xmlReader
        reader.entityResolver = EntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        reader.contentHandler = handler
        reader.parse(InputSource(StringReader(xml)))

        val base = resolveBase(handler.urlBase, descriptionUrl)
        return Description(
            deviceType = handler.deviceType,
            friendlyName = handler.friendlyName,
            udn = handler.udn,
            modelName = handler.modelName,
            urlBase = base,
            services = handler.services.map { it.resolve(base) },
        )
    }

    /** URLBase 优先，否则以描述文档地址为基准。 */
    fun resolveBase(urlBase: String?, descriptionUrl: String): String {
        val candidate = urlBase?.trim()?.takeIf { it.isNotEmpty() } ?: descriptionUrl
        return runCatching {
            val url = URL(candidate)
            if (urlBase != null && url.host.isNullOrEmpty()) descriptionUrl else url.toString()
        }.getOrElse { descriptionUrl }
    }

    fun resolveUrl(baseOrDocument: String, reference: String?): String? {
        if (reference.isNullOrBlank()) return null
        return runCatching { URL(URL(baseOrDocument), reference).toString() }.getOrNull()
    }

    private class ServiceBuilder {
        var serviceType: String = ""
        var serviceId: String? = null
        var controlUrl: String? = null
        var scpdUrl: String? = null
        var eventSubUrl: String? = null

        fun build(): ServiceInfo =
            ServiceInfo(serviceType, serviceId, controlUrl, scpdUrl, eventSubUrl)
    }

    private fun ServiceInfo.resolve(base: String): ServiceInfo = copy(
        controlUrl = DeviceDescriptionParser.resolveUrl(base, controlUrl),
        scpdUrl = DeviceDescriptionParser.resolveUrl(base, scpdUrl),
        eventSubUrl = DeviceDescriptionParser.resolveUrl(base, eventSubUrl),
    )

    private class Handler : DefaultHandler() {
        var deviceType: String? = null
        var friendlyName: String? = null
        var udn: String? = null
        var modelName: String? = null
        var urlBase: String? = null
        val services = mutableListOf<ServiceInfo>()

        private val text = StringBuilder()
        private val elementPath = ArrayDeque<String>()
        private var service: ServiceBuilder? = null
        private var inServiceList = false
        private var inDevice = false

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName ?: return
            elementPath.addLast(name)
            text.setLength(0)
            when (name) {
                "device" -> inDevice = true
                "serviceList" -> inServiceList = true
                "service" -> service = ServiceBuilder()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.append(String(ch, start, length))
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName ?: return
            val value = text.toString().trim()
            when (name) {
                "deviceType" -> if (inDevice && deviceType == null) deviceType = value
                "friendlyName" -> if (inDevice && friendlyName == null) friendlyName = value
                "UDN" -> if (inDevice && udn == null) udn = value
                "modelName" -> if (inDevice && modelName == null) modelName = value
                "URLBase" -> if (urlBase == null) urlBase = value
                "serviceType" -> service?.serviceType = value
                "serviceId" -> service?.serviceId = value
                "controlURL" -> service?.controlUrl = value
                "SCPDURL" -> service?.scpdUrl = value
                "eventSubURL" -> service?.eventSubUrl = value
                "service" -> {
                    service?.takeIf { it.serviceType.isNotEmpty() }?.let { services.add(it.build()) }
                    service = null
                }
                "serviceList" -> inServiceList = false
                "device" -> inDevice = false
            }
            elementPath.removeLastOrNull()
            text.setLength(0)
        }
    }
}
