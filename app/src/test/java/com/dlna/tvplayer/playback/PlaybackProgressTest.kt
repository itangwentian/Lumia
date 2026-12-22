package com.dlna.tvplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackProgressTest {

    @Test
    fun `不足 30 秒不进入继续观看`() {
        assertFalse(PlaybackProgress.shouldOfferResume(29_999, 3_600_000))
        assertTrue(PlaybackProgress.shouldOfferResume(30_000, 3_600_000))
    }

    @Test
    fun `到达 95 百分比视为看完`() {
        val duration = 1_000_000L
        assertFalse(PlaybackProgress.isFinished(duration * 94 / 100, duration))
        assertTrue(PlaybackProgress.isFinished(duration * 95 / 100, duration))
        assertFalse(PlaybackProgress.shouldOfferResume(duration * 95 / 100, duration))
    }

    @Test
    fun `有未看完进度时提示按左从头播放`() {
        assertFalse(PlaybackProgress.shouldShowResumeHint(0, 1_000_000))
        assertTrue(PlaybackProgress.shouldShowResumeHint(10_000, 1_000_000))
        assertTrue(PlaybackProgress.shouldShowResumeHint(60_000, 0))
        assertFalse(PlaybackProgress.shouldShowResumeHint(950_000, 1_000_000))
        assertFalse(PlaybackProgress.shouldShowResumeHint(1_000_000, 1_000_000))
    }

    @Test
    fun `时长未知时不做看完判断`() {
        assertFalse(PlaybackProgress.isFinished(10_000, 0))
        assertFalse(PlaybackProgress.shouldOfferResume(10_000, 0))
    }

    @Test
    fun `跳转目标被限制在时长范围`() {
        assertEquals(0L, PlaybackProgress.clampSeek(-5_000, 600_000))
        assertEquals(600_000L, PlaybackProgress.clampSeek(700_000, 600_000))
        assertEquals(120_000L, PlaybackProgress.clampSeek(120_000, 600_000))
        assertEquals(120_000L, PlaybackProgress.clampSeek(120_000, 0))
    }

    @Test
    fun `时间格式化为分秒与时分秒`() {
        assertEquals("0:00", PlaybackProgress.formatTime(0))
        assertEquals("0:05", PlaybackProgress.formatTime(5_000))
        assertEquals("23:45", PlaybackProgress.formatTime(23 * 60_000L + 45_000))
        assertEquals("1:23:45", PlaybackProgress.formatTime(83 * 60_000L + 45_000))
    }

    @Test
    fun `零位置不写进度`() {
        assertFalse(PlaybackProgress.shouldPersist(0))
        assertTrue(PlaybackProgress.shouldPersist(1))
    }

    @Test
    fun `进度条刻度与位置双向换算`() {
        assertEquals(500, PlaybackProgress.progressOf(600_000, 1_200_000))
        assertEquals(600_000L, PlaybackProgress.positionAtProgress(500, 1_200_000))
        assertEquals(1000, PlaybackProgress.progressOf(2_000_000, 1_200_000))
        assertEquals(0, PlaybackProgress.progressOf(100, 0))
        assertEquals(1_200_000L, PlaybackProgress.positionAtProgress(1_500, 1_200_000))
        assertEquals(0L, PlaybackProgress.positionAtProgress(500, 0))
    }

    @Test
    fun `跳转未生效时返回目标位置并屏蔽旧位置`() {
        var now = 0L
        val tracker = SeekTracker(clockMs = { now })
        tracker.start(100_000)
        // 异步跳转生效前的旧位置应被目标位置替换
        assertEquals(100_000L, tracker.currentPosition(30_000))
        assertEquals(100_000L, tracker.acceptReported(30_000))
        // 上报接近目标后确认跳转完成
        assertEquals(101_000L, tracker.acceptReported(101_000))
        assertEquals(102_000L, tracker.currentPosition(102_000))
    }

    @Test
    fun `连续跳转以最新目标为准`() {
        var now = 0L
        val tracker = SeekTracker(clockMs = { now })
        tracker.start(100_000)
        assertEquals(100_000L, tracker.currentPosition(30_000))
        tracker.start(110_000)
        assertEquals(110_000L, tracker.currentPosition(30_000))
        // 上一个目标位置仍属于旧位置，不应提前确认
        assertEquals(110_000L, tracker.acceptReported(100_000))
        assertEquals(110_500L, tracker.acceptReported(110_500))
    }

    @Test
    fun `跳转超时后回到播放器真实位置`() {
        var now = 0L
        val tracker = SeekTracker(clockMs = { now })
        tracker.start(100_000)
        now = 5_000L
        assertEquals(30_000L, tracker.acceptReported(30_000))
        assertEquals(31_000L, tracker.currentPosition(31_000))
    }

    @Test
    fun `重置后不再屏蔽位置`() {
        val tracker = SeekTracker(clockMs = { 0L })
        tracker.start(100_000)
        tracker.reset()
        assertEquals(30_000L, tracker.currentPosition(30_000))
        assertEquals(30_500L, tracker.acceptReported(30_500))
    }
}
