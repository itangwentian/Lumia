package com.dlna.tvplayer.cover

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * 典型帧采样与去重策略（纯逻辑）：
 * - 自动：按 10%、20%、35%、50%、65% 取附近关键帧，最多 5 个候选；
 * - 手动：在原采样点附近随机偏移 ±3 个百分点，优先与旧图不同；
 * - 时长未知：先试系统代表帧（null），再试可达的短时间点；
 * - 重复关键帧用平均哈希签名去重；短视频自动合并重复时间点。
 */
object FrameSamplePolicy {

    val AUTO_FRACTIONS = listOf(0.10, 0.20, 0.35, 0.50, 0.65)
    val UNKNOWN_DURATION_POINTS_MS = listOf(3_000L, 8_000L, 15_000L)
    const val MAX_CANDIDATES = 5
    const val FRAME_BUDGET_MS = 15_000L
    const val BYTE_BUDGET = 32L * 1024 * 1024
    const val MANUAL_JITTER = 0.03
    const val DUPLICATE_HAMMING_DISTANCE = 8

    /** 自动采样点；null 表示不指定时间的系统代表帧。 */
    fun autoPoints(durationMs: Long?): List<Long?> {
        if (durationMs == null || durationMs <= 0) {
            return (listOf<Long?>(null) + UNKNOWN_DURATION_POINTS_MS).take(MAX_CANDIDATES)
        }
        val result = ArrayList<Long>(AUTO_FRACTIONS.size)
        for (fraction in AUTO_FRACTIONS) {
            val position = (durationMs * fraction).roundToLong().coerceIn(0L, max(0L, durationMs - 1))
            if (result.none { abs(it - position) < MIN_POINT_GAP_MS }) result += position
        }
        if (result.isEmpty()) result += (durationMs / 2).coerceAtLeast(0L)
        return result.take(MAX_CANDIDATES)
    }

    /**
     * 手动更新采样点：在自动采样点基础上随机偏移 ±3 个百分点，尽量避开旧图采样位置；
     * 时长未知时使用旧采样位置（或代表帧）附近的短时间点。
     */
    fun manualPoints(
        durationMs: Long?,
        previousSampleMs: Long?,
        random: Random = Random(),
    ): List<Long?> {
        if (durationMs == null || durationMs <= 0) {
            if (previousSampleMs == null) return listOf(null, 3_000L, 8_000L, 15_000L)
            val base = previousSampleMs.coerceAtLeast(0L)
            val result = ArrayList<Long>()
            for (i in 0 until MAX_CANDIDATES) {
                val jitter = ((random.nextDouble() * 2.0 - 1.0) * 3_000.0).roundToLong()
                val point = (base + jitter + i * 2_000L).coerceAtLeast(0L)
                if (result.none { abs(it - point) < MIN_POINT_GAP_MS }) result += point
            }
            return result
        }
        val jitterMs = (durationMs * MANUAL_JITTER).roundToLong().coerceAtLeast(1L)
        val candidates = ArrayList<Long>(AUTO_FRACTIONS.size)
        fun addCandidate(point: Long) {
            if (candidates.none { abs(it - point) < MIN_POINT_GAP_MS }) candidates += point
        }
        if (previousSampleMs != null) {
            // 优先在原采样点附近随机偏移 ±3 个百分点，且避免与旧采样位置完全重合。
            val offset = ((random.nextDouble() * 2.0 - 1.0) * jitterMs).roundToLong()
            var point = (previousSampleMs + offset).coerceIn(0L, max(0L, durationMs - 1))
            if (abs(point - previousSampleMs) < MIN_POINT_GAP_MS) {
                val delta = jitterMs.coerceAtLeast(MIN_POINT_GAP_MS)
                val shifted = previousSampleMs + if (previousSampleMs + delta < durationMs) delta else -delta
                point = shifted.coerceIn(0L, max(0L, durationMs - 1))
            }
            addCandidate(point)
        }
        for (fraction in AUTO_FRACTIONS) {
            val base = durationMs * fraction
            val offset = ((random.nextDouble() * 2.0 - 1.0) * jitterMs).roundToLong()
            var point = (base + offset).roundToLong().coerceIn(0L, max(0L, durationMs - 1))
            // 避免与旧采样位置重合：偏移到附近不同时间点。
            if (previousSampleMs != null && abs(point - previousSampleMs) < MIN_POINT_GAP_MS) {
                val shifted = point + if (point + jitterMs < durationMs) jitterMs else -jitterMs
                point = shifted.coerceIn(0L, max(0L, durationMs - 1))
            }
            addCandidate(point)
        }
        // 旧采样附近优先尝试；其余位置按距旧采样点由远到近排序，提高得到不同画面的概率。
        if (previousSampleMs != null && candidates.size > 1) {
            val first = candidates.removeAt(0)
            candidates.sortByDescending { abs(it - previousSampleMs) }
            candidates.add(0, first)
        }
        return candidates.take(MAX_CANDIDATES)
    }

    /**
     * 按卡片比例输出目标尺寸：横版最多 640×360（16:9），竖版按 2:3 海报比例且长边不超过 640。
     */
    fun targetSize(sourceWidth: Int, sourceHeight: Int): Pair<Int, Int> =
        if (sourceWidth >= sourceHeight) LANDSCAPE_SIZE else PORTRAIT_SIZE

    /** 平均哈希签名：缩放为 8×8 灰度，高于均值记 1。 */
    fun signature(width: Int, height: Int, pixels: IntArray): Long {
        if (width <= 0 || height <= 0) return 0L
        val cells = LongArray(64)
        for (gy in 0 until 8) {
            for (gx in 0 until 8) {
                val x0 = gx * width / 8
                val x1 = maxOf(x0 + 1, (gx + 1) * width / 8)
                val y0 = gy * height / 8
                val y1 = maxOf(y0 + 1, (gy + 1) * height / 8)
                var sum = 0L
                var count = 0
                for (y in y0 until minOf(y1, height)) {
                    for (x in x0 until minOf(x1, width)) {
                        val p = pixels[y * width + x]
                        val r = (p ushr 16) and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = p and 0xFF
                        sum += (r * 299 + g * 587 + b * 114) / 1000
                        count++
                    }
                }
                cells[gy * 8 + gx] = if (count > 0) sum / count else 0L
            }
        }
        val mean = cells.average()
        var bits = 0L
        for (i in cells.indices) {
            if (cells[i] >= mean) bits = bits or (1L shl i)
        }
        return bits
    }

    fun isDuplicate(first: Long, second: Long): Boolean =
        java.lang.Long.bitCount(first xor second) <= DUPLICATE_HAMMING_DISTANCE

    const val LANDSCAPE_WIDTH = 640
    const val LANDSCAPE_HEIGHT = 360
    const val PORTRAIT_WIDTH = 427
    const val PORTRAIT_HEIGHT = 640
    private const val MIN_POINT_GAP_MS = 500L

    private val LANDSCAPE_SIZE = LANDSCAPE_WIDTH to LANDSCAPE_HEIGHT
    private val PORTRAIT_SIZE = PORTRAIT_WIDTH to PORTRAIT_HEIGHT
}
