package com.dlna.tvplayer.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentDirectoryClientTest {

    private val client = ContentDirectoryClient()

    private val soapResponse = """
        <?xml version="1.0" encoding="utf-8"?>
        <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
          <s:Body>
            <u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">
              <Result>&lt;DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"&gt;
                &lt;item id="65" parentID="64"&gt;&lt;title&gt;示例.mkv&lt;/title&gt;
                &lt;res protocolInfo="http-get:*:video/x-matroska:*"&gt;http://192.168.1.10/media/65.mkv&lt;/res&gt;
                &lt;/item&gt;&lt;/DIDL-Lite&gt;</Result>
              <NumberReturned>1</NumberReturned>
              <TotalMatches>37</TotalMatches>
            </u:BrowseResponse>
          </s:Body>
        </s:Envelope>
    """.trimIndent()

    @Test
    fun `解析 SOAP Browse 响应中的转义 DIDL`() {
        val parsed = client.parseBrowseResponse(soapResponse)
        assertEquals(1, parsed.numberReturned)
        assertEquals(37, parsed.totalMatches)

        val entries = DidlParser.parse(parsed.result)
        assertEquals(1, entries.size)
        assertEquals("65", entries[0].objectId)
        assertEquals("示例.mkv", entries[0].title)
        assertEquals("http://192.168.1.10/media/65.mkv", entries[0].resources.single().url)
    }

    @Test
    fun `请求体转义特殊字符并携带分页参数`() {
        val envelope = client.buildEnvelope("64&65", "BrowseDirectChildren", 100, 50)
        assertTrue(envelope.contains("<ObjectID>64&amp;65</ObjectID>"))
        assertTrue(envelope.contains("<StartingIndex>100</StartingIndex>"))
        assertTrue(envelope.contains("<RequestedCount>50</RequestedCount>"))
        assertTrue(envelope.contains(ContentDirectoryClient.SERVICE_TYPE))
    }

    @Test
    fun `缺失 Result 字段时抛错`() {
        val broken = "<s:Envelope><s:Body><u:BrowseResponse>" +
            "<NumberReturned>0</NumberReturned></u:BrowseResponse></s:Body></s:Envelope>"
        assertTrue(runCatching { client.parseBrowseResponse(broken) }.isFailure)
    }

    @Test
    fun `DIDL 内的转义实体不会被二次解码`() {
        val soap = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">
                  <Result>&lt;DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/"&gt;
                    &lt;item id="65" parentID="64"&gt;&lt;dc:title&gt;汤姆 &amp;amp; 杰瑞 &amp;lt;2024&amp;gt;&lt;/dc:title&gt;
                    &lt;res protocolInfo="http-get:*:video/mp4:*"&gt;http://192.168.1.10:8200/media/65.mp4?a=1&amp;amp;b=2&lt;/res&gt;
                    &lt;/item&gt;&lt;/DIDL-Lite&gt;</Result>
                  <NumberReturned>1</NumberReturned>
                  <TotalMatches>1</TotalMatches>
                </u:BrowseResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val parsed = client.parseBrowseResponse(soap)
        val entries = DidlParser.parse(parsed.result)
        assertEquals(1, entries.size)
        assertEquals("汤姆 & 杰瑞 <2024>", entries[0].title)
        assertEquals("http://192.168.1.10:8200/media/65.mp4?a=1&b=2", entries[0].resources.single().url)
    }

    @Test
    fun `服务端双重转义的 Result 仍可解析`() {
        val soap = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
              <u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">
                <Result>&amp;lt;DIDL-Lite&amp;gt;&amp;lt;item id="1"&amp;gt;&amp;lt;title&amp;gt;A &amp;amp;amp; B&amp;lt;/title&amp;gt;&amp;lt;/item&amp;gt;&amp;lt;/DIDL-Lite&amp;gt;</Result>
                <NumberReturned>1</NumberReturned><TotalMatches>1</TotalMatches>
              </u:BrowseResponse>
            </s:Body></s:Envelope>
        """.trimIndent()

        val entries = DidlParser.parse(client.parseBrowseResponse(soap).result)
        assertEquals("A & B", entries.single().title)
    }

    @Test
    fun `SOAP 响应含非法控制字符时仍可解析`() {
        val soap = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>" +
            "<u:BrowseResponse xmlns:u=\"urn:schemas-upnp-org:service:ContentDirectory:1\">" +
            "<Result>&lt;DIDL-Lite&gt;&lt;item id=\"1\"&gt;&lt;title&gt;坏\u0001字符&lt;/title&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</Result>" +
            "<NumberReturned>1</NumberReturned><TotalMatches>1</TotalMatches>" +
            "</u:BrowseResponse></s:Body></s:Envelope>"

        val entries = DidlParser.parse(client.parseBrowseResponse(soap).result)
        assertEquals("坏字符", entries.single().title)
    }

    @Test
    fun `文本转义往返一致`() {
        val source = "汤姆 & 杰瑞 <2024> \"S01\""
        assertEquals(source, XmlText.unescape(XmlText.escape(source)))
    }

    @Test
    fun `解析 GetSystemUpdateID 响应`() {
        val soap = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetSystemUpdateIDResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">
                  <Id>42</Id>
                </u:GetSystemUpdateIDResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        assertEquals("42", client.parseSystemUpdateId(soap))
    }

    @Test
    fun `GetSystemUpdateID 请求体包含正确动作`() {
        val envelope = client.buildSystemUpdateEnvelope()
        assertTrue(envelope.contains("<u:GetSystemUpdateID xmlns:u=\"${ContentDirectoryClient.SERVICE_TYPE}\"/>"))
    }

    @Test
    fun `GetSystemUpdateID 响应缺失 Id 时返回 null`() {
        val fault = "<s:Envelope><s:Body><s:Fault><faultcode>401</faultcode></s:Fault></s:Body></s:Envelope>"
        assertEquals(null, client.parseSystemUpdateId(fault))
    }
}
