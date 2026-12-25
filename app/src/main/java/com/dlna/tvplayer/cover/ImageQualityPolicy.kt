package com.dlna.tvplayer.cover

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 图片合法性校验结果。 */
data class CoverQuality(
    val acceptable: Boolean,
    val width: Int,
    val height: Int,
    val reason: String? = null,
)

/** 典型帧评分（各项归一化到 0..1，score 已按权重合并并扣除片头文字降权）。 */
data class FrameScore(
    val sharpness: Double,
    val exposure: Double,
    val detail: Double,
    val color: Double,
    val textPenalty: Double,
    val score: Double,
    val valid: Boolean,
    val reason: String? = null,
)

/**
 * 封面/典型帧质量策略（纯像素逻辑，可单测）：
 * - 尺寸有效、能解码、非通用占位图（近纯色/平滑渐变/极低细节）；
 * - 典型帧忽略上下黑边，过滤近乎纯色、严重欠曝、过曝；
 * - 按清晰度 40%、曝光 30%、细节 20%、色彩 10% 评分，片头/字幕文字降权；
 * - 黑白影片允许入选（色彩项权重低，不作过滤条件）。
 */
object ImageQualityPolicy {

    const val MIN_DIMENSION = 64
    const val MIN_PIXELS = 64 * 64
    const val PLACEHOLDER_EDGE_LIMIT = 1.2
    const val PLACEHOLDER_STD_LIMIT = 5.0
    /** 模糊占位图（CDN 返回的低清模糊图）：整体对比度很低且几乎没有清晰边缘。 */
    const val BLUR_PLACEHOLDER_STD_LIMIT = 12.0
    const val BLUR_PLACEHOLDER_EDGE_LIMIT = 2.0
    const val FRAME_STD_LIMIT = 8.0
    const val FRAME_EDGE_LIMIT = 2.0
    const val FRAME_ACCEPT_THRESHOLD = 0.05

    fun sizeValid(width: Int, height: Int): Boolean {
        if (width < MIN_DIMENSION || height < MIN_DIMENSION) return false
        if (width.toLong() * height.toLong() < MIN_PIXELS) return false
        val ratio = width.toDouble() / height.toDouble()
        return ratio in 0.1..10.0
    }

    fun assessCover(width: Int, height: Int, pixels: IntArray): CoverQuality {
        if (pixels.size < width * height) return CoverQuality(false, width, height, "pixel_count_mismatch")
        if (!sizeValid(width, height)) return CoverQuality(false, width, height, "invalid_size")
        val stats = ImageStats.of(width, height, pixels, cropLetterbox = false)
        if (stats.stdLuma < PLACEHOLDER_STD_LIMIT) return CoverQuality(false, width, height, "flat_image")
        if (stats.edgeEnergy < PLACEHOLDER_EDGE_LIMIT) return CoverQuality(false, width, height, "low_detail_placeholder")
        if (isBlurPlaceholder(stats)) return CoverQuality(false, width, height, "blurred_placeholder")
        if (stats.occupiedBins <= 2) return CoverQuality(false, width, height, "single_color")
        return CoverQuality(true, width, height)
    }

    /** 是否为低对比度且缺少清晰边缘的模糊占位图（例如在线图床返回的模糊预览图）。 */
    fun isBlurPlaceholder(width: Int, height: Int, pixels: IntArray): Boolean {
        if (pixels.size < width * height || width <= 0 || height <= 0) return false
        return isBlurPlaceholder(ImageStats.of(width, height, pixels, cropLetterbox = false))
    }

    private fun isBlurPlaceholder(stats: ImageStats): Boolean =
        stats.stdLuma < BLUR_PLACEHOLDER_STD_LIMIT && stats.edgeEnergy < BLUR_PLACEHOLDER_EDGE_LIMIT

    fun assessFrame(width: Int, height: Int, pixels: IntArray): FrameScore {
        if (pixels.size < width * height) {
            return FrameScore(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false, "pixel_count_mismatch")
        }
        if (!sizeValid(width, height)) {
            return FrameScore(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false, "invalid_size")
        }
        val stats = ImageStats.of(width, height, pixels, cropLetterbox = true)
        val rejectReason = when {
            stats.cropHeight < height / 4 -> "letterboxed_empty"
            stats.stdLuma < FRAME_STD_LIMIT -> "flat_frame"
            stats.edgeEnergy < FRAME_EDGE_LIMIT -> "low_detail"
            stats.meanLuma < 14.0 -> "underexposed"
            stats.meanLuma > 242.0 -> "overexposed"
            stats.clippedBlackRatio > 0.85 -> "underexposed"
            stats.clippedWhiteRatio > 0.85 -> "overexposed"
            stats.occupiedBins <= 3 -> "single_color"
            else -> null
        }
        if (rejectReason != null) {
            return FrameScore(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false, rejectReason)
        }
        val sharpness = clamp01(1.0 - exp(-stats.laplaceVariance / 220.0))
        val meanScore = clamp01(1.0 - abs(stats.meanLuma - 128.0) / 128.0)
        val midRatio = clamp01(stats.midRatio)
        val exposure = clamp01(0.45 * meanScore + 0.35 * midRatio + 0.20 * (1.0 - stats.clippedRatio))
        val colorScore = clamp01(0.6 * clamp01(stats.meanSaturation / 0.30) + 0.4 * clamp01(stats.saturationStd / 0.22))
        val binsScore = clamp01(stats.occupiedBins / 64.0)
        val edgeDensityScore = clamp01(stats.edgeDensity / 0.32)
        val detail = clamp01(0.5 * binsScore + 0.5 * edgeDensityScore)
        val textPenalty = clamp01(stats.bandTextRatio * 1.2) * 0.12
        val score = clamp01(0.40 * sharpness + 0.30 * exposure + 0.20 * detail + 0.10 * colorScore - textPenalty)
        val valid = score >= FRAME_ACCEPT_THRESHOLD
        return FrameScore(
            sharpness = sharpness,
            exposure = exposure,
            detail = detail,
            color = colorScore,
            textPenalty = textPenalty,
            score = score,
            valid = valid,
            reason = if (valid) null else "low_score",
        )
    }

    private fun clamp01(value: Double): Double = when {
        value.isNaN() -> 0.0
        value < 0.0 -> 0.0
        value > 1.0 -> 1.0
        else -> value
    }

    private class ImageStats {
        var width = 0
        var height = 0
        var top = 0
        var bottom = 0
        var cropHeight = 0
        var meanLuma = 0.0
        var stdLuma = 0.0
        var meanSaturation = 0.0
        var saturationStd = 0.0
        var laplaceVariance = 0.0
        var edgeEnergy = 0.0
        var edgeDensity = 0.0
        var occupiedBins = 0
        var midRatio = 0.0
        var clippedBlackRatio = 0.0
        var clippedWhiteRatio = 0.0
        var clippedRatio = 0.0
        var bandTextRatio = 0.0

        companion object {
            fun of(width: Int, height: Int, pixels: IntArray, cropLetterbox: Boolean): ImageStats {
                val stats = ImageStats()
                stats.width = width
                stats.height = height
                val luma = IntArray(width * height)
                for (i in luma.indices) {
                    val p = pixels[i]
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    luma[i] = (r * 299 + g * 587 + b * 114) / 1000
                }
                var top = 0
                var bottom = height - 1
                if (cropLetterbox) {
                    while (top < bottom && isBarRow(luma, width, top)) top++
                    while (bottom > top && isBarRow(luma, width, bottom)) bottom--
                }
                stats.top = top
                stats.bottom = bottom
                stats.cropHeight = (bottom - top + 1).coerceAtLeast(0)
                if (stats.cropHeight == 0) return stats
                val rows = stats.cropHeight
                val count = width * rows

                // 亮度直方图 + 均值/方差
                val histogram = IntArray(256)
                var sumLuma = 0.0
                var sumSat = 0.0
                for (y in top..bottom) {
                    val row = y * width
                    for (x in 0 until width) {
                        val l = luma[row + x]
                        histogram[l]++
                        sumLuma += l
                        val p = pixels[row + x]
                        val r = (p ushr 16) and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = p and 0xFF
                        val maxC = max(r, max(g, b))
                        val minC = min(r, min(g, b))
                        sumSat += if (maxC == 0) 0.0 else (maxC - minC).toDouble() / maxC
                    }
                }
                stats.meanLuma = sumLuma / count
                var sumLumaSq = 0.0
                for (y in top..bottom) {
                    val row = y * width
                    for (x in 0 until width) {
                        val d = luma[row + x] - stats.meanLuma
                        sumLumaSq += d * d
                    }
                }
                stats.stdLuma = sqrt(sumLumaSq / count)
                stats.meanSaturation = sumSat / count
                var sumSatSq = 0.0
                for (y in top..bottom) {
                    val row = y * width
                    for (x in 0 until width) {
                        val p = pixels[row + x]
                        val r = (p ushr 16) and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = p and 0xFF
                        val maxC = max(r, max(g, b))
                        val minC = min(r, min(g, b))
                        val s = if (maxC == 0) 0.0 else (maxC - minC).toDouble() / maxC
                        val d = s - stats.meanSaturation
                        sumSatSq += d * d
                    }
                }
                stats.saturationStd = sqrt(sumSatSq / count)

                var occupied = 0
                var mid = 0
                var black = 0
                var white = 0
                for (bin in 0 until 256) {
                    if (histogram[bin] > 0) occupied++
                }
                for (y in top..bottom) {
                    val row = y * width
                    for (x in 0 until width) {
                        val l = luma[row + x]
                        if (l in 32..223) mid++
                        if (l < 16) black++
                        if (l > 240) white++
                    }
                }
                stats.occupiedBins = occupied
                stats.midRatio = mid.toDouble() / count
                stats.clippedBlackRatio = black.toDouble() / count
                stats.clippedWhiteRatio = white.toDouble() / count
                stats.clippedRatio = (black + white).toDouble() / count

                // 拉普拉斯方差（清晰度）、平均拉普拉斯幅值（细节）与高梯度像素占比
                var lapSum = 0.0
                var lapSqSum = 0.0
                var lapAbsSum = 0.0
                var lapCount = 0
                var strongEdges = 0
                val xStart = 1
                val xEnd = width - 1
                for (y in (top + 1) until bottom) {
                    val row = y * width
                    for (x in xStart until xEnd) {
                        val c = luma[row + x]
                        val lap = (4 * c - luma[row + x - 1] - luma[row + x + 1] -
                            luma[row - width + x] - luma[row + width + x]).toDouble()
                        lapSum += lap
                        val lapAbs = abs(lap)
                        lapAbsSum += lapAbs
                        lapSqSum += lap * lap
                        lapCount++
                        if (lapAbs > 48.0) strongEdges++
                    }
                }
                if (lapCount > 0) {
                    val meanLap = lapSum / lapCount
                    stats.laplaceVariance = max(0.0, lapSqSum / lapCount - meanLap * meanLap)
                    stats.edgeEnergy = lapAbsSum / lapCount
                    stats.edgeDensity = strongEdges.toDouble() / lapCount
                }

                // 片头/字幕文字降权：统计上下文字区域中含明显局部反差的像素占比。
                val topBandEnd = top + max(1, rows / 6)
                val bottomBandStart = bottom - max(1, rows / 4)
                var bandPixels = 0
                var bandText = 0
                for (y in (top + 1) until bottom) {
                    if (y in (top + 1) until topBandEnd || y in bottomBandStart..bottom) {
                        val row = y * width
                        for (x in xStart until xEnd) {
                            val c = luma[row + x]
                            val diff = max(
                                abs(c - luma[row + x - 1]),
                                max(abs(c - luma[row + x + 1]), abs(c - luma[row - width + x])),
                            )
                            bandPixels++
                            val brightText = c > 205 && diff > 42
                            val darkText = c < 45 && diff > 42
                            if (brightText || darkText) bandText++
                        }
                    }
                }
                stats.bandTextRatio = if (bandPixels > 0) bandText.toDouble() / bandPixels else 0.0
                return stats
            }

            /** 整行几乎纯黑（或整行极暗且无细节）视为上下黑边。 */
            private fun isBarRow(luma: IntArray, width: Int, y: Int): Boolean {
                val row = y * width
                var dark = 0
                for (x in 0 until width) {
                    if (luma[row + x] < 24) dark++
                }
                return dark >= (width * 95) / 100
            }
        }
    }
}
