package com.dlna.tvplayer.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

data class ProcessedCover(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val signature: Long,
)

/**
 * 封面图片编解码与格式转换：
 * - 边界解码校验可解码性与尺寸，避免大图整张解码；
 * - 小尺寸评分图验证非占位图；
 * - 按卡片比例中心裁切并等比缩放（禁止拉伸），输出 WebP 质量 85；
 * - 横版最大 640×360，竖版 427×640（2:3 卡片比例）。
 */
object CoverImageCodec {

    private const val WEBP_QUALITY = 85
    private const val ANALYSIS_MAX_DIM = 192
    private const val MAX_SOURCE_DIMENSION = 12_000
    private const val MAX_SOURCE_PIXELS = 80_000_000L

    fun isDecodable(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }.onFailure { return false }
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    fun dimensions(bytes: ByteArray): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }.onFailure { return null }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return bounds.outWidth to bounds.outHeight
    }

    /** 解码用于评分的小图（长边不超过 [ANALYSIS_MAX_DIM]）。 */
    fun decodeAnalysis(bytes: ByteArray): Bitmap? {
        val dims = dimensions(bytes) ?: return null
        if (dims.first > MAX_SOURCE_DIMENSION || dims.second > MAX_SOURCE_DIMENSION) return null
        if (dims.first.toLong() * dims.second.toLong() > MAX_SOURCE_PIXELS) return null
        var sample = 1
        while (maxOf(dims.first, dims.second) / (sample * 2) >= ANALYSIS_MAX_DIM) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
    }

    fun pixelsOf(bitmap: Bitmap): IntArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels
    }

    /** 校验图片能否解码、尺寸有效且不是通用占位图。 */
    fun validateCover(bytes: ByteArray): CoverQuality {
        val dims = dimensions(bytes) ?: return CoverQuality(false, 0, 0, "undecodable")
        if (!ImageQualityPolicy.sizeValid(dims.first, dims.second)) {
            return CoverQuality(false, dims.first, dims.second, "invalid_size")
        }
        val bitmap = decodeAnalysis(bytes) ?: return CoverQuality(false, dims.first, dims.second, "undecodable")
        return try {
            val pixels = pixelsOf(bitmap)
            ImageQualityPolicy.assessCover(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * 校验并转换为本地存储用的 WebP：中心裁切到目标比例、等比缩放、WebP 85。
     * 失败返回 null（调用方继续下一来源）。
     */
    fun process(bytes: ByteArray): ProcessedCover? {
        val dims = dimensions(bytes) ?: return null
        if (!ImageQualityPolicy.sizeValid(dims.first, dims.second)) return null
        val analysis = decodeAnalysis(bytes) ?: return null
        val signature: Long
        try {
            val pixels = pixelsOf(analysis)
            val quality = ImageQualityPolicy.assessCover(analysis.width, analysis.height, pixels)
            if (!quality.acceptable) return null
            signature = FrameSamplePolicy.signature(analysis.width, analysis.height, pixels)
        } finally {
            analysis.recycle()
        }

        val sourceWidth = dims.first
        val sourceHeight = dims.second
        val target = FrameSamplePolicy.targetSize(sourceWidth, sourceHeight)
        val targetWidth = target.first
        val targetHeight = target.second
        val targetAspect = targetWidth.toDouble() / targetHeight.toDouble()

        var sample = 1
        while (sourceWidth / (sample * 2) >= targetWidth && sourceHeight / (sample * 2) >= targetHeight) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
            ?: return null
        var cropped: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val w = decoded.width
            val h = decoded.height
            val cropWidth: Int
            val cropHeight: Int
            if (w.toDouble() / h > targetAspect) {
                cropHeight = h
                cropWidth = (h * targetAspect).roundToInt().coerceIn(1, w)
            } else {
                cropWidth = w
                cropHeight = (w / targetAspect).roundToInt().coerceIn(1, h)
            }
            val x = ((w - cropWidth) / 2).coerceAtLeast(0)
            val y = ((h - cropHeight) / 2).coerceAtLeast(0)
            cropped = if (cropWidth == w && cropHeight == h) decoded else Bitmap.createBitmap(decoded, x, y, cropWidth, cropHeight)
            scaled = if (cropped.width == targetWidth && cropped.height == targetHeight) {
                cropped
            } else {
                Bitmap.createScaledBitmap(cropped, targetWidth, targetHeight, true)
            }
            val output = ByteArrayOutputStream()
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            if (!scaled.compress(format, WEBP_QUALITY, output)) return null
            val encoded = output.toByteArray()
            val encodedDims = dimensions(encoded) ?: return null
            if (!ImageQualityPolicy.sizeValid(encodedDims.first, encodedDims.second)) return null
            return ProcessedCover(encoded, encodedDims.first, encodedDims.second, signature)
        } catch (_: Throwable) {
            return null
        } finally {
            if (scaled != null && scaled !== cropped && scaled !== decoded) runCatching { scaled.recycle() }
            if (cropped != null && cropped !== decoded) runCatching { cropped.recycle() }
            if (decoded != null && decoded !== scaled && decoded !== cropped) runCatching { decoded.recycle() }
        }
    }

    /** 计算已保存图片（如旧封面）的平均哈希签名，用于手动更新时避免重复画面。 */
    fun signatureOf(bytes: ByteArray): Long? {
        val bitmap = decodeAnalysis(bytes) ?: return null
        return try {
            val pixels = pixelsOf(bitmap)
            FrameSamplePolicy.signature(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }
}
