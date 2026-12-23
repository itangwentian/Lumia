package com.dlna.tvplayer.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DidlParserTest {

    private val didl = """
        <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
            xmlns:dc="http://purl.org/dc/elements/1.1/"
            xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
          <container id="64" parentID="0" childCount="3">
            <dc:title>电影</dc:title>
            <upnp:class>object.container</upnp:class>
          </container>
          <item id="65" parentID="64">
            <dc:title>示例.2024.1080p.mkv</dc:title>
            <upnp:class>object.item.videoItem</upnp:class>
            <dc:date>2024-05-01</dc:date>
            <upnp:albumArtURI>http://192.168.1.10:8200/art/65.jpg</upnp:albumArtURI>
            <res protocolInfo="http-get:*:video/x-matroska:*" duration="0:45:30.000"
                size="1500000000" resolution="1920x1080" bitrate="8000">http://192.168.1.10:8200/media/65.mkv</res>
            <res protocolInfo="http-get:*:video/mp4:*" duration="0:45:30.000">http://192.168.1.10:8200/media/65.mp4</res>
          </item>
        </DIDL-Lite>
    """.trimIndent()

    @Test
    fun `解析容器与视频条目`() {
        val entries = DidlParser.parse(didl)

        assertEquals(2, entries.size)
        assertTrue(entries[0].isContainer)
        assertEquals("电影", entries[0].title)
        assertEquals(3, entries[0].childCount)

        val item = entries[1]
        assertEquals("65", item.objectId)
        assertEquals("示例.2024.1080p.mkv", item.title)
        assertEquals("2024-05-01", item.date)
        assertEquals("http://192.168.1.10:8200/art/65.jpg", item.albumArtUri)
        assertEquals(2, item.resources.size)
        assertEquals("1920x1080", item.resources[0].resolution)
        assertEquals(1_500_000_000L, item.resources[0].sizeBytes)
        assertTrue(item.resources[0].isHttp)
    }

    @Test
    fun `解析不同格式的时长`() {
        assertEquals(2_730_000L, DidlParser.parseDuration("0:45:30.000"))
        assertEquals(90_000L, DidlParser.parseDuration("1:30"))
        assertEquals(3_600_000L, DidlParser.parseDuration("1:00:00"))
        assertEquals(null, DidlParser.parseDuration("NOT_IMPLEMENTED"))
    }

    @Test
    fun `含 DOCTYPE 与外部实体的文档被拒绝`() {
        val malicious = """
            <?xml version="1.0"?>
            <!DOCTYPE DIDL-Lite [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <DIDL-Lite><item id="1" parentID="0"><title>&xxe;</title></item></DIDL-Lite>
        """.trimIndent()
        val result = runCatching { DidlParser.parse(malicious) }
        assertTrue(result.isFailure)
    }

    @Test
    fun `相对封面地址按服务端地址补全`() {
        val xml = """
            <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
                xmlns:dc="http://purl.org/dc/elements/1.1/"
                xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
              <item id="1" parentID="0">
                <dc:title>相对封面</dc:title>
                <upnp:albumArtURI>/art/1.jpg</upnp:albumArtURI>
                <res protocolInfo="http-get:*:video/mp4:*">http://192.168.1.10:8200/media/1.mp4</res>
              </item>
              <item id="2" parentID="0">
                <dc:title>缺失封面</dc:title>
                <upnp:albumArtURI>  </upnp:albumArtURI>
                <res protocolInfo="http-get:*:video/mp4:*">http://192.168.1.10:8200/media/2.mp4</res>
              </item>
            </DIDL-Lite>
        """.trimIndent()
        val entries = DidlParser.parse(xml, "http://192.168.1.10:8200/ctl/ContentDir")

        assertEquals("http://192.168.1.10:8200/art/1.jpg", entries[0].albumArtUri)
        assertEquals(null, entries[1].albumArtUri)
    }

    @Test
    fun `解析服务端声明的外挂字幕且不混入视频候选`() {
        val xml = """
            <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
                xmlns:dc="http://purl.org/dc/elements/1.1/"
                xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"
                xmlns:sec="http://www.samsung.com/XML/namespace">
              <item id="66" parentID="64">
                <dc:title>带外挂字幕.mp4</dc:title>
                <res protocolInfo="http-get:*:video/mp4:*">http://192.168.1.10:8200/media/66.mp4</res>
                <res protocolInfo="http-get:*:text/srt:*" xml:lang="zh">/media/66.srt</res>
                <upnp:subtitleFileUri>http://192.168.1.10:8200/media/66.zh.ass</upnp:subtitleFileUri>
                <sec:CaptionInfoEx sec:type="srt">http://192.168.1.10:8200/media/66.en.srt</sec:CaptionInfoEx>
              </item>
            </DIDL-Lite>
        """.trimIndent()
        val entry = DidlParser.parse(xml, "http://192.168.1.10:8200/ctl/ContentDir").single()

        assertEquals(1, entry.resources.size)
        assertEquals("http://192.168.1.10:8200/media/66.mp4", entry.resources.single().url)
        assertEquals(3, entry.declaredSubtitles.size)
        assertEquals("http://192.168.1.10:8200/media/66.srt", entry.declaredSubtitles[0].url)
        assertEquals("zh", entry.declaredSubtitles[0].language)
        assertEquals("http://192.168.1.10:8200/media/66.zh.ass", entry.declaredSubtitles[1].url)
        assertEquals("http://192.168.1.10:8200/media/66.en.srt", entry.declaredSubtitles[2].url)
    }

    @Test
    fun `空 DIDL 返回空列表`() {
        val entries = DidlParser.parse("<DIDL-Lite></DIDL-Lite>")
        assertTrue(entries.isEmpty())
        assertNotNull(entries)
    }

    @Test
    fun `标题中的裸 & 与非法控制字符被容错处理`() {
        val xml = "<DIDL-Lite><item id=\"1\" parentID=\"0\">" +
            "<title>A & B &nbsp; C\u0002</title>" +
            "<res protocolInfo=\"http-get:*:video/mp4:*\">http://192.168.1.10:8200/media/1.mp4?x=1&y=2</res>" +
            "</item></DIDL-Lite>"
        val entries = DidlParser.parse(xml)
        assertEquals("A & B &nbsp; C", entries.single().title)
        assertEquals("http://192.168.1.10:8200/media/1.mp4?x=1&y=2", entries.single().resources.single().url)
    }
}
