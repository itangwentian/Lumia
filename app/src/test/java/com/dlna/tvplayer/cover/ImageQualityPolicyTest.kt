package com.dlna.tvplayer.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class ImageQualityPolicyTest {

    private fun richPixels(width: Int, height: Int, grayscale: Boolean = false): IntArray {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val cell = (x / 6) * 17 + (y / 5) * 31
                val checker = if (((x / 6) + (y / 5)) % 2 == 0) 70 else 0
                val v = (40 + (cell + checker) % 160).coerceIn(0, 255)
                val r: Int
                val g: Int
                val b: Int
                if (grayscale) {
                    r = v; g = v; b = v
                } else {
                    r = v
                    g = (v * 3 / 4 + ((x / 11) % 2) * 70).coerceIn(0, 255)
                    b = (v / 2 + ((y / 9) % 2) * 90).coerceIn(0, 255)
                }
                pixels[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return pixels
    }

    private fun solidPixels(width: Int, height: Int, rgb: Int): IntArray =
        IntArray(width * height) { (0xFF shl 24) or rgb }

    @Test
    fun invalidSizeRejected() {
        assertFalse(ImageQualityPolicy.sizeValid(32, 32))
        assertFalse(ImageQualityPolicy.sizeValid(500, 40))
        assertTrue(ImageQualityPolicy.sizeValid(128, 96))
        val quality = ImageQualityPolicy.assessCover(32, 32, IntArray(32 * 32))
        assertFalse(quality.acceptable)
        assertTrue(ImageQualityPolicy.assessFrame(32, 32, IntArray(32 * 32)).valid.not())
    }

    @Test
    fun flatAndSingleColorImagesAreRejectedAsPlaceholders() {
        val solid = solidPixels(128, 96, 0x3366AA)
        val solidQuality = ImageQualityPolicy.assessCover(128, 96, solid)
        assertFalse(solidQuality.acceptable)
        assertFalse(ImageQualityPolicy.assessFrame(128, 96, solid).valid)

        // 平滑渐变：拉普拉斯与直方图分布过于单一，视为通用占位图。
        val gradient = IntArray(128 * 96) { index ->
            val v = index * 200 / (128 * 96) + 20
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        assertFalse(ImageQualityPolicy.assessCover(128, 96, gradient).acceptable)
    }

    @Test
    fun blurredPlaceholderRejected() {
        // 低对比度模糊图：能通过旧的平坦/低细节阈值，但整体缺少清晰边缘，应识别为模糊占位图。
        val width = 128
        val height = 96
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val smooth = 12.0 * kotlin.math.sin(2 * Math.PI * x / 50.0) * kotlin.math.sin(2 * Math.PI * y / 50.0)
            val block = 4 * (((x / 20) + (y / 20)) % 2)
            val v = (128 + smooth.roundToInt() + block).coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        assertTrue(ImageQualityPolicy.isBlurPlaceholder(width, height, pixels))
        val quality = ImageQualityPolicy.assessCover(width, height, pixels)
        assertFalse(quality.acceptable)
        assertEquals("blurred_placeholder", quality.reason)
    }

    @Test
    fun detailedImageAcceptedWithWeightedScore() {
        val pixels = richPixels(128, 96)
        val cover = ImageQualityPolicy.assessCover(128, 96, pixels)
        assertTrue(cover.acceptable)
        val frame = ImageQualityPolicy.assessFrame(128, 96, pixels)
        assertTrue(frame.valid)
        assertTrue(frame.sharpness in 0.0..1.0)
        assertTrue(frame.exposure in 0.0..1.0)
        assertTrue(frame.detail in 0.0..1.0)
        assertTrue(frame.color in 0.0..1.0)
        val expected = (0.40 * frame.sharpness + 0.30 * frame.exposure + 0.20 * frame.detail +
            0.10 * frame.color - frame.textPenalty).coerceIn(0.0, 1.0)
        assertTrue(kotlin.math.abs(frame.score - expected) < 1e-9)
    }

    @Test
    fun blackAndWhiteFilmFrameStillAllowed() {
        val pixels = richPixels(128, 96, grayscale = true)
        val frame = ImageQualityPolicy.assessFrame(128, 96, pixels)
        assertTrue(frame.valid)
        assertTrue(frame.score > ImageQualityPolicy.FRAME_ACCEPT_THRESHOLD)
    }

    @Test
    fun letterboxBarsAreIgnoredAndDarkOrBrightFramesRejected() {
        val width = 128
        val height = 120
        val content = richPixels(width, height)
        val bar = 30
        val letterboxed = IntArray(width * height) { (0xFF shl 24) or 0x020202 }
        for (y in bar until height - bar) {
            for (x in 0 until width) {
                letterboxed[y * width + x] = content[y * width + x]
            }
        }
        val frame = ImageQualityPolicy.assessFrame(width, height, letterboxed)
        assertTrue(frame.valid)

        val dark = richPixels(width, height).map { p ->
            val v = (p and 0xFF) / 20
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }.toIntArray()
        assertFalse(ImageQualityPolicy.assessFrame(width, height, dark).valid)

        val bright = richPixels(width, height).map { p ->
            val v = 235 + (p and 0xFF) % 20
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }.toIntArray()
        assertFalse(ImageQualityPolicy.assessFrame(width, height, bright).valid)
    }

    @Test
    fun textInTitleBandLowersScore() {
        val width = 128
        val height = 96
        val clean = richPixels(width, height)
        val withText = clean.copyOf()
        val bottomBandStart = height - height / 4
        for (y in bottomBandStart until height) {
            for (x in 2 until width - 2 step 2) {
                val value = if ((x / 2 + y) % 2 == 0) 0xFAFAFA else 0x101010
                withText[y * width + x] = (0xFF shl 24) or value
            }
        }
        val cleanScore = ImageQualityPolicy.assessFrame(width, height, clean)
        val textScore = ImageQualityPolicy.assessFrame(width, height, withText)
        assertTrue(cleanScore.valid)
        assertTrue(textScore.textPenalty > 0.0)
        assertTrue(textScore.score < cleanScore.score)
    }
}
