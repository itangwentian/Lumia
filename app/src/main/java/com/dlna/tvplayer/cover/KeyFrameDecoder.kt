package com.dlna.tvplayer.cover

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.RequiresApi
import java.io.Closeable
import kotlin.math.roundToInt

/** 部分电视的厂商播放器无法创建 MetadataRetriever。只解码随机访问点，不启动播放器。 */
@RequiresApi(23)
internal class KeyFrameDecoder(private val budget: FrameBudget) : Closeable {
    private val extractor = MediaExtractor()
    private lateinit var format: MediaFormat
    private lateinit var mime: String

    fun open(source: RangeMediaDataSource) {
        extractor.setDataSource(source)
        val track = (0 until extractor.trackCount).first { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        extractor.selectTrack(track)
        format = extractor.getTrackFormat(track)
        mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
    }

    fun frame(pointMs: Long?): Bitmap? {
        budget.checkActive()
        extractor.seekTo((pointMs ?: 0L) * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        if (extractor.sampleTime < 0) return null
        val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
            !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, true) }
        }.sortedByDescending { it.name.startsWith("OMX.google.") || it.name.startsWith("c2.android.") }
        for (candidate in candidates) {
            budget.checkActive()
            try {
                decode(candidate.name)?.let { return it }
            } catch (e: RuntimeException) {
                if (com.dlna.tvplayer.BuildConfig.DEBUG) android.util.Log.w("FrameCover", "decode: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    private fun decode(name: String): Bitmap? {
        val codec = MediaCodec.createByCodecName(name)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val input = codec.dequeueInputBuffer(200_000)
            if (input < 0) return null
            val buffer = codec.getInputBuffer(input) ?: return null
            val count = extractor.readSampleData(buffer, 0)
            if (count <= 0) return null
            codec.queueInputBuffer(input, 0, count, extractor.sampleTime, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val info = MediaCodec.BufferInfo()
            repeat(30) {
                budget.checkActive()
                val index = codec.dequeueOutputBuffer(info, 50_000)
                if (index >= 0) {
                    try {
                        if (info.size > 0) return codec.getOutputImage(index)?.use { toBitmap(it) }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return null
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                }
            }
            return null
        } finally {
            codec.release()
        }
    }

    private fun toBitmap(image: Image): Bitmap {
        val crop = image.cropRect
        val scale = minOf(1.0, 640.0 / maxOf(crop.width(), crop.height()))
        val width = (crop.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (crop.height() * scale).roundToInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        val planes = image.planes
        val buffers = planes.map { it.buffer }
        fun sample(p: Int, x: Int, y: Int): Int {
            val plane = planes[p]
            val data = buffers[p]
            return data.get(data.position() + y * plane.rowStride + x * plane.pixelStride).toInt() and 255
        }
        for (row in 0 until height) {
            val y = crop.top + row * crop.height() / height
            for (col in 0 until width) {
                val x = crop.left + col * crop.width() / width
                val luma = 298 * (sample(0, x, y) - 16) + 128
                val u = sample(1, x / 2, y / 2) - 128
                val v = sample(2, x / 2, y / 2) - 128
                val red = ((luma + 409 * v) shr 8).coerceIn(0, 255)
                val green = ((luma - 100 * u - 208 * v) shr 8).coerceIn(0, 255)
                val blue = ((luma + 516 * u) shr 8).coerceIn(0, 255)
                pixels[row * width + col] = android.graphics.Color.rgb(red, green, blue)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    override fun close() = extractor.release()
}
