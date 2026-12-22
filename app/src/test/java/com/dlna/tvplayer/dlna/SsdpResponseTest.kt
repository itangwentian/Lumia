package com.dlna.tvplayer.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SsdpResponseTest {

    @Test
    fun `解析 MediaServer 响应并推导 UDN`() {
        val raw = listOf(
            "HTTP/1.1 200 OK",
            "CACHE-CONTROL: max-age=1800",
            "LOCATION: http://192.168.1.10:8200/rootDesc.xml",
            "SERVER: Linux/4.4 UPnP/1.0 NAS/1.2",
            "ST: urn:schemas-upnp-org:device:MediaServer:1",
            "USN: uuid:1234-5678::urn:schemas-upnp-org:device:MediaServer:1",
            "",
        ).joinToString("\r\n")

        val response = SsdpResponse.parse(raw)

        assertEquals("http://192.168.1.10:8200/rootDesc.xml", response?.location)
        assertEquals("uuid:1234-5678", response?.udn)
        assertTrue(response?.server?.contains("NAS/1.2") == true)
    }

    @Test
    fun `缺少 LOCATION 的响应被忽略`() {
        val raw = "HTTP/1.1 200 OK\r\nST: ssdp:all\r\n\r\n"
        assertNull(SsdpResponse.parse(raw))
    }

    @Test
    fun `非 HTTP 起始行的响应被忽略`() {
        val raw = "NOTIFY * HTTP/1.1\r\nLOCATION: http://192.168.1.10/desc.xml\r\n\r\n"
        assertNull(SsdpResponse.parse(raw))
    }
}
