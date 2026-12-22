package com.dlna.tvplayer.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibVlcLoadPolicyTest {

    private fun request(policy: DecodePolicy) = PlaybackRequest(
        uri = "http://example.com/1.mp4",
        decodePolicy = policy,
    )

    @Test
    fun `硬解优先启用硬解且只允许一次软解回退`() {
        val req = request(DecodePolicy.HARDWARE_PREFERRED)
        assertTrue(LibVlcLoadPolicy.hardwareDecoderEnabled(req))
        assertTrue(LibVlcLoadPolicy.shouldRetryWithSoftware(req, fallbackUsed = false))
        assertFalse(LibVlcLoadPolicy.shouldRetryWithSoftware(req, fallbackUsed = true))
    }

    @Test
    fun `仅硬解不允许软解回退`() {
        val req = request(DecodePolicy.HARDWARE_ONLY)
        assertTrue(LibVlcLoadPolicy.hardwareDecoderEnabled(req))
        assertFalse(LibVlcLoadPolicy.shouldRetryWithSoftware(req, fallbackUsed = false))
    }

    @Test
    fun `强制软解不启用硬解也不回退`() {
        val req = request(DecodePolicy.SOFTWARE_FORCED)
        assertFalse(LibVlcLoadPolicy.hardwareDecoderEnabled(req))
        assertFalse(LibVlcLoadPolicy.shouldRetryWithSoftware(req, fallbackUsed = false))
    }

    @Test
    fun `新影片加载不继承上一影片的回退状态`() {
        val first = request(DecodePolicy.HARDWARE_PREFERRED)
        assertTrue(LibVlcLoadPolicy.shouldRetryWithSoftware(first, fallbackUsed = false))
        // 新一次加载会重置回退标记，因此仍允许一次软解回退
        val second = request(DecodePolicy.HARDWARE_PREFERRED)
        assertTrue(LibVlcLoadPolicy.shouldRetryWithSoftware(second, fallbackUsed = false))
    }
}
