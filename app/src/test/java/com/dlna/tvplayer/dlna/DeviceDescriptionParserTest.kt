package com.dlna.tvplayer.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDescriptionParserTest {

    private val description = """
        <?xml version="1.0"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <specVersion><major>1</major><minor>0</minor></specVersion>
          <device>
            <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
            <friendlyName>书房 NAS</friendlyName>
            <UDN>uuid:abcd-1234</UDN>
            <modelName>DS220+</modelName>
            <serviceList>
              <service>
                <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
                <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
                <controlURL>/upnp/control/content_directory</controlURL>
                <SCPDURL>/upnp/contentdirectory.xml</SCPDURL>
              </service>
            </serviceList>
          </device>
        </root>
    """.trimIndent()

    @Test
    fun `解析设备信息并解析相对 controlURL`() {
        val result = DeviceDescriptionParser.parse(
            description,
            "http://192.168.1.10:8200/rootDesc.xml",
        )

        assertEquals("书房 NAS", result.friendlyName)
        assertEquals("uuid:abcd-1234", result.udn)
        assertTrue(result.isMediaServer())
        assertEquals(
            "http://192.168.1.10:8200/upnp/control/content_directory",
            result.contentDirectory()?.controlUrl,
        )
    }

    @Test
    fun `URLBase 优先于描述文档地址`() {
        val withBase = description.replace(
            "<device>",
            "<URLBase>http://192.168.1.20:5000/</URLBase><device>",
        )
        val result = DeviceDescriptionParser.parse(withBase, "http://192.168.1.10:8200/rootDesc.xml")
        assertEquals(
            "http://192.168.1.20:5000/upnp/control/content_directory",
            result.contentDirectory()?.controlUrl,
        )
    }

    @Test
    fun `重复 UDN 描述相同设备时结果一致`() {
        val first = DeviceDescriptionParser.parse(description, "http://192.168.1.10:8200/rootDesc.xml")
        val second = DeviceDescriptionParser.parse(description, "http://192.168.1.10:8200/rootDesc.xml")
        assertNotNull(first.contentDirectory()?.controlUrl)
        assertEquals(first.udn, second.udn)
    }

    @Test
    fun `非媒体服务器设备被识别`() {
        val other = description.replace(
            "urn:schemas-upnp-org:device:MediaServer:1",
            "urn:schemas-upnp-org:device:Basic:1",
        ).replace(
            "urn:schemas-upnp-org:service:ContentDirectory:1",
            "urn:schemas-upnp-org:service:ConnectionManager:1",
        )
        val result = DeviceDescriptionParser.parse(other, "http://192.168.1.10:8200/rootDesc.xml")
        assertTrue(!result.isMediaServer())
        assertEquals(null, result.contentDirectory())
    }
}
