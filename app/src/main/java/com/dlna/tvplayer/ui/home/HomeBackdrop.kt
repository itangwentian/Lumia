package com.dlna.tvplayer.ui.home

import android.graphics.Bitmap
import com.dlna.tvplayer.metadata.MediaMetadata

/**
 * 首页选中影片背景：只取元数据中的横版背景图（TMDB backdrop），不使用本地截帧横版图；
 * 在缩小后的位图上做多次箱式模糊，放大铺满后呈柔和虚化效果，避免整屏大图模糊的计算与内存开销。
 */
object HomeBackdrop {

    fun backdropUrl(meta: MediaMetadata?): String? {
        if (meta == null || !meta.found) return null
        meta.backdropUrls.forEach { url ->
            val trimmed = url.trim()
            if (trimmed.isNotEmpty()) return trimmed
        }
        return meta.backdropUrl?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun blur(source: Bitmap): Bitmap {
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return source
        val radius = (minOf(width, height) / 20).coerceIn(6, 24)
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val scratch = IntArray(pixels.size)
        repeat(BLUR_PASSES) {
            boxBlurHorizontal(pixels, scratch, width, height, radius)
            boxBlurVertical(scratch, pixels, width, height, radius)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun boxBlurHorizontal(input: IntArray, output: IntArray, width: Int, height: Int, radius: Int) {
        val diameter = radius * 2 + 1
        for (y in 0 until height) {
            val row = y * width
            var red = 0
            var green = 0
            var blue = 0
            for (offset in -radius..radius) {
                val color = input[row + offset.coerceIn(0, width - 1)]
                red += (color shr 16) and 0xFF
                green += (color shr 8) and 0xFF
                blue += color and 0xFF
            }
            for (x in 0 until width) {
                output[row + x] = argb(red / diameter, green / diameter, blue / diameter)
                val leaving = input[row + (x - radius).coerceIn(0, width - 1)]
                val entering = input[row + (x + radius + 1).coerceIn(0, width - 1)]
                red += ((entering shr 16) and 0xFF) - ((leaving shr 16) and 0xFF)
                green += ((entering shr 8) and 0xFF) - ((leaving shr 8) and 0xFF)
                blue += (entering and 0xFF) - (leaving and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(input: IntArray, output: IntArray, width: Int, height: Int, radius: Int) {
        val diameter = radius * 2 + 1
        for (x in 0 until width) {
            var red = 0
            var green = 0
            var blue = 0
            for (offset in -radius..radius) {
                val color = input[offset.coerceIn(0, height - 1) * width + x]
                red += (color shr 16) and 0xFF
                green += (color shr 8) and 0xFF
                blue += color and 0xFF
            }
            for (y in 0 until height) {
                output[y * width + x] = argb(red / diameter, green / diameter, blue / diameter)
                val leaving = input[(y - radius).coerceIn(0, height - 1) * width + x]
                val entering = input[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                red += ((entering shr 16) and 0xFF) - ((leaving shr 16) and 0xFF)
                green += ((entering shr 8) and 0xFF) - ((leaving shr 8) and 0xFF)
                blue += (entering and 0xFF) - (leaving and 0xFF)
            }
        }
    }

    private fun argb(red: Int, green: Int, blue: Int): Int =
        (0xFF shl 24) or (red shl 16) or (green shl 8) or blue

    private const val BLUR_PASSES = 3
}
