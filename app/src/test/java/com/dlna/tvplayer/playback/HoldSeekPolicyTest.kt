package com.dlna.tvplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldSeekPolicyTest {

    @Test
    fun `单击保持十秒步长`() {
        assertEquals(10_000L, HoldSeekPolicy.distanceMs(0))
        assertEquals(10_000L, HoldSeekPolicy.distanceMs(499))
    }

    @Test
    fun `按住越久移动越快`() {
        assertEquals(20_000L, HoldSeekPolicy.distanceMs(1_000))
        assertEquals(50_000L, HoldSeekPolicy.distanceMs(2_000))
        assertEquals(170_000L, HoldSeekPolicy.distanceMs(4_000))
        assertEquals(650_000L, HoldSeekPolicy.distanceMs(8_000))
        assertTrue(HoldSeekPolicy.distanceMs(8_000) > HoldSeekPolicy.distanceMs(4_000) * 3)
    }

    @Test
    fun `逐级加速倍率`() {
        assertEquals(1, HoldSeekPolicy.multiplierFor(0))
        assertEquals(1, HoldSeekPolicy.multiplierFor(499))
        assertEquals(2, HoldSeekPolicy.multiplierFor(500))
        assertEquals(4, HoldSeekPolicy.multiplierFor(1_500))
        assertEquals(8, HoldSeekPolicy.multiplierFor(3_000))
        assertEquals(16, HoldSeekPolicy.multiplierFor(6_000))
    }

    @Test
    fun `画面预览先等待再按间隔节流且目标不变不重复提交`() {
        val throttle = SeekPreviewThrottle()

        // 按下初期不预览，避免单击在松开前额外触发跳转。
        assertNull(throttle.requestTarget(10_000L, heldMs = 0L, nowMs = 0L))
        assertNull(throttle.requestTarget(10_000L, heldMs = 249L, nowMs = 249L))
        assertEquals(10_000L, throttle.requestTarget(10_000L, heldMs = 250L, nowMs = 250L))

        // 间隔未到不提交；目标未变化也不重复提交。
        assertNull(throttle.requestTarget(12_000L, heldMs = 400L, nowMs = 400L))
        assertNull(throttle.requestTarget(14_000L, heldMs = 650L, nowMs = 650L))
        assertEquals(14_000L, throttle.requestTarget(14_000L, heldMs = 1_050L, nowMs = 1_050L))
        assertNull(throttle.requestTarget(14_000L, heldMs = 1_600L, nowMs = 1_600L))

        // 松开时目标与最近一次预览一致则无需再提交。
        assertTrue(throttle.alreadySubmitted(14_000L))
        assertFalse(throttle.alreadySubmitted(16_000L))

        throttle.reset()
        assertFalse(throttle.alreadySubmitted(14_000L))
        assertEquals(20_000L, throttle.requestTarget(20_000L, heldMs = 250L, nowMs = 2_000L))
    }
}
