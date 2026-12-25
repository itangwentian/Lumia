package com.dlna.tvplayer.cover

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.annotation.RequiresApi
import com.dlna.tvplayer.dlna.LanHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** 取帧/读取内嵌图时的时间与流量预算（所有尝试共享，超时/超预算立即中断底层读取）。 */
class FrameBudget(
    val deadlineAtMs: Long,
    val byteLimit: Long = FrameSamplePolicy.BYTE_BUDGET,
    private val isCancelled: () -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val readBytes = AtomicLong(0L)

    @Volatile
    var stopReason: String? = null
        private set

    fun bytesRead(): Long = readBytes.get()

    fun remainingMs(): Long = (deadlineAtMs - clock()).coerceAtLeast(0L)

    fun checkActive() {
        if (isCancelled()) {
            stopReason = STOP_CANCELLED
            throw CoverStoppedException(STOP_CANCELLED)
        }
        if (clock() >= deadlineAtMs) {
            stopReason = STOP_TIMEOUT
            throw CoverStoppedException(STOP_TIMEOUT)
        }
    }

    fun consume(count: Int) {
        val total = readBytes.addAndGet(count.toLong())
        if (total > byteLimit) {
            stopReason = STOP_BYTE_BUDGET
            throw CoverStoppedException(STOP_BYTE_BUDGET)
        }
    }

    fun markStopped(reason: String) {
        if (stopReason == null) stopReason = reason
    }

    companion object {
        const val STOP_CANCELLED = "cancelled"
        const val STOP_TIMEOUT = "timeout"
        const val STOP_BYTE_BUDGET = "byte_budget"
    }
}

/** 底层读取因取消/超时/预算中断（作为 IOException 抛出给 MediaMetadataRetriever）。 */
class CoverStoppedException(reason: String) : IOException(reason)

sealed class FrameExtractionResult {
    abstract val bytesRead: Long

    data class Best(
        val bytes: ByteArray,
        val samplePositionMs: Long?,
        val score: Double,
        override val bytesRead: Long,
    ) : FrameExtractionResult()

    data class NoDifferent(override val bytesRead: Long) : FrameExtractionResult()
    data class Failed(val reason: String, override val bytesRead: Long) : FrameExtractionResult()
    data class Cancelled(override val bytesRead: Long) : FrameExtractionResult()
}

sealed class EmbeddedResult {
    data class Found(val bytes: ByteArray) : EmbeddedResult()
    data class Missing(val reason: String) : EmbeddedResult()
    data object Cancelled : EmbeddedResult()
}

/**
 * 可控网络数据源：所有读取都走 Range（严格 206 + Content-Range），共享字节/时间预算。
 * 服务端忽略 Range 时不回退顺序下载整片，直接失败让流程进入后续处理。
 */
@RequiresApi(Build.VERSION_CODES.M)
class RangeMediaDataSource(
    private val url: String,
    private val client: LanHttpClient,
    private val budget: FrameBudget,
    private val headers: Map<String, String> = emptyMap(),
) : MediaDataSource() {

    @Volatile
    private var totalLength: Long = -1L
    private var start = -1L
    private var window = ByteArray(0)

    /** 部分电视在 setDataSource 时立即读取长度。预取首块，避免返回未知长度。 */
    fun prime() {
        readAt(0, ByteArray(4096), 0, 4096)
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || size < 0 || offset < 0 || offset + size > buffer.size) {
            throw IOException("readAt 参数非法")
        }
        budget.checkActive()
        if (totalLength >= 0 && position >= totalLength) return -1
        if (position >= start && position < start + window.size) {
            val index = (position - start).toInt()
            val count = minOf(size, window.size - index)
            System.arraycopy(window, index, buffer, offset, count)
            return count
        }
        // MiniDLNA 对超过文件末尾的 Range 直接返回 416。
        val preferred = size.coerceIn(256 * 1024, MAX_REQUEST_BYTES)
        val requestLength = if (totalLength > 0) minOf(preferred.toLong(), totalLength - position).toInt()
            else size.coerceIn(1, MAX_REQUEST_BYTES)
        val response = try {
            client.getRange(url, position, requestLength, allowCleartextLan = true, headers = headers)
        } catch (e: CoverStoppedException) {
            throw e
        } catch (e: IOException) {
            if (e.message?.contains("不支持 Range") == true || e.message?.contains("Content-Range") == true) {
                budget.markStopped("range_unsupported")
            }
            throw e
        }
        response.totalLength?.takeIf { it > 0 }?.let { totalLength = it }
        val chunk = response.bytes
        if (chunk.isEmpty()) return -1
        budget.consume(chunk.size)
        start = position
        window = chunk
        val count = minOf(size, chunk.size)
        System.arraycopy(chunk, 0, buffer, offset, count)
        return count
    }

    override fun getSize(): Long = totalLength

    override fun close() = Unit

    companion object {
        const val MAX_REQUEST_BYTES = 512 * 1024
    }
}

/**
 * 取帧器：全局由调用方保证单线程串行执行（[decoderDispatcher]），每次只处理一帧并立即释放临时位图。
 * 使用支持请求头的 MediaDataSource（API 23+）与 getScaledFrameAtTime（API 27+，微秒，OPTION_CLOSEST_SYNC）。
 */
class FrameCoverExtractor(
    private val rangeHttp: LanHttpClient = LanHttpClient(
        maxBytes = RangeMediaDataSource.MAX_REQUEST_BYTES + 64 * 1024,
        connectTimeoutMs = 4_000,
        readTimeoutMs = 4_000,
    ),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val decoderDispatcher = Dispatchers.IO.limitedParallelism(1)

    /**
     * 从视频选取最佳典型帧。仅在预算内处理最多 5 个候选，返回已缓存的最佳帧字节（JPEG 中间格式）。
     * [previousSignature]（整帧签名）或 [previousPortraitSignature]（旧版竖版封面裁切签名）不为 null 表示手动更新：
     * 跳过与旧图重复的画面，全部重复返回 [FrameExtractionResult.NoDifferent]。
     */
    suspend fun extractBestFrame(
        resourceUrl: String,
        durationHintMs: Long?,
        manual: Boolean,
        previousSampleMs: Long?,
        previousSignature: Long?,
        random: Random,
        budget: FrameBudget,
        previousPortraitSignature: Long? = null,
    ): FrameExtractionResult = withContext(decoderDispatcher) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return@withContext FrameExtractionResult.Failed("unsupported_api", budget.bytesRead())
        }
        if (!LanHttpPolicyCheck.allowed(resourceUrl)) {
            return@withContext FrameExtractionResult.Failed("url_rejected", budget.bytesRead())
        }
        val retriever = MediaMetadataRetriever()
        val dataSource = RangeMediaDataSource(
            url = resourceUrl,
            client = rangeHttp,
            budget = budget,
            headers = mapOf("User-Agent" to VIDEO_USER_AGENT, "Accept" to "*/*"),
        )
        var alternate: KeyFrameDecoder? = null
        try {
            dataSource.prime()
            try {
                retriever.setDataSource(dataSource)
            } catch (_: RuntimeException) {
                alternate = KeyFrameDecoder(budget)
                alternate.open(dataSource)
            }
            val durationMs = durationHintMs?.takeIf { it > 0 }
                ?: retriever.takeIf { alternate == null }?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
            val points = if (manual) {
                FrameSamplePolicy.manualPoints(durationMs, previousSampleMs, random)
            } else {
                FrameSamplePolicy.autoPoints(durationMs)
            }
            val scaledSize = if (alternate == null) scaledTarget(retriever) else null
            var best: Bitmap? = null
            var bestPosition: Long? = null
            var bestScore = Double.NEGATIVE_INFINITY
            val seenSignatures = ArrayList<Long>(points.size)
            var processedAnyFrame = false
            var duplicateOfOldOnly = manual && (previousSignature != null || previousPortraitSignature != null)

            for (point in points.take(FrameSamplePolicy.MAX_CANDIDATES)) {
                if (budget.stopReason != null) break
                try {
                    budget.checkActive()
                } catch (_: CoverStoppedException) {
                    break
                }
                val frame = try {
                    if (alternate != null) alternate.frame(point) else frameAt(retriever, point, requireNotNull(scaledSize))
                } catch (_: CoverStoppedException) {
                    null
                } catch (_: Throwable) {
                    null
                }
                if (budget.stopReason != null) {
                    frame?.recycle()
                    break
                }
                if (frame == null) continue
                processedAnyFrame = true
                try {
                    val analysis = downscaleForAnalysis(frame)
                    val signature: Long
                    val score: FrameScore
                    try {
                        val pixels = CoverImageCodec.pixelsOf(analysis)
                        signature = FrameSamplePolicy.signature(analysis.width, analysis.height, pixels)
                        score = ImageQualityPolicy.assessFrame(analysis.width, analysis.height, pixels)
                    } finally {
                        if (analysis !== frame) analysis.recycle()
                    }
                    if (seenSignatures.any { FrameSamplePolicy.isDuplicate(it, signature) }) {
                        continue
                    }
                    seenSignatures += signature
                    val duplicateOfPrevious = when {
                        !manual -> false
                        previousSignature != null -> FrameSamplePolicy.isDuplicate(signature, previousSignature)
                        previousPortraitSignature != null -> portraitCropSignature(frame)?.let { cropSignature ->
                            FrameSamplePolicy.isDuplicate(cropSignature, previousPortraitSignature)
                        } ?: false
                        else -> false
                    }
                    if (duplicateOfPrevious) {
                        continue
                    }
                    duplicateOfOldOnly = false
                    if (score.valid && score.score > bestScore) {
                        best?.recycle()
                        best = frame
                        bestPosition = point
                        bestScore = score.score
                    }
                } finally {
                    if (best !== frame) frame.recycle()
                }
            }
            if (best != null) {
                try {
                    val bytes = encodeJpeg(best)
                    if (bytes != null) {
                        return@withContext FrameExtractionResult.Best(
                            bytes = bytes,
                            samplePositionMs = bestPosition,
                            score = bestScore,
                            bytesRead = budget.bytesRead(),
                        )
                    }
                } finally {
                    best.recycle()
                }
            }
            val stop = budget.stopReason
            if (stop == FrameBudget.STOP_CANCELLED) {
                return@withContext FrameExtractionResult.Cancelled(budget.bytesRead())
            }
            if (manual && duplicateOfOldOnly && processedAnyFrame) {
                return@withContext FrameExtractionResult.NoDifferent(budget.bytesRead())
            }
            val reason = when (stop) {
                FrameBudget.STOP_TIMEOUT -> "timeout"
                FrameBudget.STOP_BYTE_BUDGET -> "byte_budget"
                "range_unsupported" -> "range_unsupported"
                else -> if (processedAnyFrame) "no_qualified_frame" else "frame_unavailable"
            }
            return@withContext FrameExtractionResult.Failed(reason, budget.bytesRead())
        } catch (e: CoverStoppedException) {
            val stop = budget.stopReason ?: e.message
            if (stop == FrameBudget.STOP_CANCELLED) {
                return@withContext FrameExtractionResult.Cancelled(budget.bytesRead())
            }
            return@withContext FrameExtractionResult.Failed(stop ?: "stopped", budget.bytesRead())
        } catch (error: Throwable) {
            if (com.dlna.tvplayer.BuildConfig.DEBUG) android.util.Log.w("FrameCover", error.javaClass.simpleName)
            val stop = budget.stopReason
            if (stop == FrameBudget.STOP_CANCELLED) {
                return@withContext FrameExtractionResult.Cancelled(budget.bytesRead())
            }
            return@withContext FrameExtractionResult.Failed(stop ?: "retriever_failed", budget.bytesRead())
        } finally {
            runCatching { alternate?.close() }
            runCatching { retriever.release() }
            runCatching { dataSource.close() }
        }
    }

    /** 读取容器内嵌封面；同样受共享预算与取消控制。 */
    suspend fun extractEmbeddedPicture(resourceUrl: String, budget: FrameBudget): EmbeddedResult =
        withContext(decoderDispatcher) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@withContext EmbeddedResult.Missing("unsupported_api")
            if (!LanHttpPolicyCheck.allowed(resourceUrl)) return@withContext EmbeddedResult.Missing("url_rejected")
            val retriever = MediaMetadataRetriever()
            val dataSource = RangeMediaDataSource(
                url = resourceUrl,
                client = rangeHttp,
                budget = budget,
                headers = mapOf("User-Agent" to VIDEO_USER_AGENT, "Accept" to "*/*"),
            )
            try {
                retriever.setDataSource(dataSource)
                val picture = retriever.embeddedPicture
                if (picture == null || picture.isEmpty()) {
                    return@withContext EmbeddedResult.Missing("no_embedded_picture")
                }
                if (picture.size > EMBEDDED_MAX_BYTES) {
                    return@withContext EmbeddedResult.Missing("embedded_too_large")
                }
                EmbeddedResult.Found(picture)
            } catch (_: CoverStoppedException) {
                if (budget.stopReason == FrameBudget.STOP_CANCELLED) {
                    EmbeddedResult.Cancelled
                } else {
                    EmbeddedResult.Missing(budget.stopReason ?: "stopped")
                }
            } catch (_: Throwable) {
                if (budget.stopReason == FrameBudget.STOP_CANCELLED) {
                    EmbeddedResult.Cancelled
                } else {
                    EmbeddedResult.Missing(budget.stopReason ?: "retriever_failed")
                }
            } finally {
                runCatching { retriever.release() }
                runCatching { dataSource.close() }
            }
        }

    private fun frameAt(retriever: MediaMetadataRetriever, pointMs: Long?, scaled: Pair<Int, Int>): Bitmap? {
        if (pointMs == null) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, scaled.first, scaled.second)
            } else {
                retriever.frameAtTime
            }
        }
        val timeUs = pointMs.coerceAtLeast(0L) * 1000L
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, scaled.first, scaled.second)
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    }

    /** 按视频原始宽高比计算长边不超过 640 的缩放尺寸，避免缩放拉伸。 */
    private fun scaledTarget(retriever: MediaMetadataRetriever): Pair<Int, Int> {
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        if (width <= 0 || height <= 0) return FrameSamplePolicy.LANDSCAPE_WIDTH to FrameSamplePolicy.LANDSCAPE_HEIGHT
        val longEdge = maxOf(width, height)
        val scale = minOf(1.0, MAX_FRAME_LONG_EDGE.toDouble() / longEdge)
        val dstWidth = (width * scale).roundToInt().coerceAtLeast(2)
        val dstHeight = (height * scale).roundToInt().coerceAtLeast(2)
        // 保证偶数尺寸，部分硬件解码器要求。
        return (dstWidth and 1.inv()) to (dstHeight and 1.inv())
    }

    /** 旧版截帧封面未保存整帧签名时，用相同的竖版中心裁切计算候选帧签名以识别同一帧。 */
    private fun portraitCropSignature(frame: Bitmap): Long? {
        val width = frame.width
        val height = frame.height
        if (width <= 0 || height <= 0) return null
        val targetAspect = FrameSamplePolicy.PORTRAIT_WIDTH.toDouble() / FrameSamplePolicy.PORTRAIT_HEIGHT
        val cropWidth: Int
        val cropHeight: Int
        if (width.toDouble() / height > targetAspect) {
            cropHeight = height
            cropWidth = (height * targetAspect).roundToInt().coerceIn(1, width)
        } else {
            cropWidth = width
            cropHeight = (width / targetAspect).roundToInt().coerceIn(1, height)
        }
        val x = ((width - cropWidth) / 2).coerceAtLeast(0)
        val y = ((height - cropHeight) / 2).coerceAtLeast(0)
        val cropped = runCatching { Bitmap.createBitmap(frame, x, y, cropWidth, cropHeight) }.getOrNull() ?: return null
        val scaled = runCatching {
            if (cropped.width == PORTRAIT_SIG_WIDTH && cropped.height == PORTRAIT_SIG_HEIGHT) {
                cropped
            } else {
                Bitmap.createScaledBitmap(cropped, PORTRAIT_SIG_WIDTH, PORTRAIT_SIG_HEIGHT, true)
            }
        }.getOrNull()
        try {
            val bitmap = scaled ?: return null
            return FrameSamplePolicy.signature(bitmap.width, bitmap.height, CoverImageCodec.pixelsOf(bitmap))
        } finally {
            if (scaled != null && scaled !== cropped && scaled !== frame) runCatching { scaled.recycle() }
            if (cropped !== frame) runCatching { cropped.recycle() }
        }
    }

    private fun downscaleForAnalysis(frame: Bitmap): Bitmap {
        val longEdge = maxOf(frame.width, frame.height)
        if (longEdge <= ANALYSIS_MAX_EDGE) return frame
        val scale = ANALYSIS_MAX_EDGE.toDouble() / longEdge
        val width = (frame.width * scale).roundToInt().coerceAtLeast(1)
        val height = (frame.height * scale).roundToInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(frame, width, height, true) }.getOrDefault(frame)
    }

    private fun encodeJpeg(bitmap: Bitmap): ByteArray? {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) return null
        return output.toByteArray()
    }

    /** 复用统一局域网策略，避免把异常/非局域网地址交给系统解码器。 */
    private object LanHttpPolicyCheck {
        fun allowed(url: String?): Boolean =
            !url.isNullOrBlank() && com.dlna.tvplayer.dlna.LanHttpPolicy.isAllowed(url, allowCleartextLan = true)
    }

    companion object {
        const val EMBEDDED_MAX_BYTES = 4 * 1024 * 1024
        private const val ANALYSIS_MAX_EDGE = 192
        /** 取帧长边：需同时裁出 427×640 的竖版封面，640 长边在横版视频中只能裁出 240×360，放大后偏模糊。 */
        private const val MAX_FRAME_LONG_EDGE = 1280
        private const val PORTRAIT_SIG_WIDTH = 96
        private const val PORTRAIT_SIG_HEIGHT = 144
        private const val VIDEO_USER_AGENT = "DLNATvPlayer/CoverAgent"
    }
}
