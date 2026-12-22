package com.dlna.tvplayer.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceSelectorTest {

    @Test
    fun `多资源时选原始清晰度`() {
        val resources = listOf(
            DidlResource("http://192.168.1.10/65_480.mp4", "http-get:*:video/mp4:*", 1000L, 50L, "854x480", null),
            DidlResource("http://192.168.1.10/65_1080.mkv", "http-get:*:video/x-matroska:*", 1000L, 500L, "1920x1080", null),
            DidlResource("http://192.168.1.10/65_thumb.jpg", "http-get:*:image/jpeg:*", null, 1L, "1920x1080", null),
        )
        val best = ResourceSelector.selectBest(resources)
        assertEquals("http://192.168.1.10/65_1080.mkv", best?.url)
    }

    @Test
    fun `保留查询串`() {
        val url = "http://192.168.1.10:8200/media?id=65&token=a%2Bb"
        val resources = listOf(DidlResource(url, "http-get:*:video/mp4:*", null, null, null, null))
        assertEquals(url, ResourceSelector.selectBest(resources)?.url)
    }

    @Test
    fun `非 HTTP 资源不被选中`() {
        val resources = listOf(DidlResource("rtsp://192.168.1.10/stream", "rtsp-rtp-udp:*:video/mpeg:*", null, null, null, null))
        assertNull(ResourceSelector.selectBest(resources))
    }

    @Test
    fun `无协议信息时回退首个 HTTP 资源`() {
        val resources = listOf(
            DidlResource("http://192.168.1.10/65.bin", null, null, null, null, null),
            DidlResource("http://192.168.1.10/65.mp4", "http-get:*:video/mp4:*", null, null, "1280x720", null),
        )
        assertTrue(ResourceSelector.selectBest(resources)?.url == "http://192.168.1.10/65.mp4")
    }
}
