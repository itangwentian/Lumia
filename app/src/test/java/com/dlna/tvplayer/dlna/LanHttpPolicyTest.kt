package com.dlna.tvplayer.dlna

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanHttpPolicyTest {

    @Test
    fun `内网明文 HTTP 被允许`() {
        assertTrue(LanHttpPolicy.isAllowed("http://192.168.1.10:8200/media/65.mkv"))
        assertTrue(LanHttpPolicy.isAllowed("http://10.0.0.2:8200/rootDesc.xml"))
        assertTrue(LanHttpPolicy.isAllowed("http://172.16.3.4/desc.xml"))
        assertTrue(LanHttpPolicy.isAllowed("http://127.0.0.1:8080/test"))
        assertTrue(LanHttpPolicy.isAllowed("http://192.168.1.10/"))
    }

    @Test
    fun `外网明文 HTTP 被拒绝`() {
        assertFalse(LanHttpPolicy.isAllowed("http://8.8.8.8/media/65.mkv"))
        assertFalse(LanHttpPolicy.isAllowed("http://example.com/media/65.mkv"))
        assertFalse(LanHttpPolicy.isAllowed("http://172.32.0.1/media"))
    }

    @Test
    fun `HTTPS 始终允许`() {
        assertTrue(LanHttpPolicy.isAllowed("https://api.opensubtitles.com/api/v1/subtitles"))
    }

    @Test
    fun `非法地址不被允许`() {
        assertFalse(LanHttpPolicy.isAllowed("file:///sdcard/movie.mkv"))
        assertFalse(LanHttpPolicy.isAllowed("not a url"))
    }
}
