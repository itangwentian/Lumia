package com.dlna.tvplayer.playback

/**
 * 长按左右键快进/快退的加速策略（纯逻辑，便于单元测试）。
 *
 * 单击固定 ±10 秒；按住超过 0.3 秒后开始持续移动，并按按住时长逐级提速
 * （×2 → ×4 → ×8 → ×16）。按住期间由 [SeekPreviewThrottle] 节流提交预览跳转让画面实时刷新，
 * 松开时提交最终目标，避免单击也触发预览跳转或每个刷新周期都 seek 给服务端造成压力。
 */
object HoldSeekPolicy {

    /** 单击或刚按下时的固定跳转距离。 */
    const val TAP_DISTANCE_MS = 10_000L

    /** 1 倍速时每秒移动的播放时间（10 秒/秒，即 2 倍速为 20 秒/秒）。 */
    private const val BASE_SPEED_MS_PER_SECOND = TAP_DISTANCE_MS

    /** 加速阶段：从按住多少毫秒开始，以及相对于 1 倍的倍率（0 表示此阶段不连续移动）。 */
    private data class Stage(val fromMs: Long, val multiplier: Int)

    private val STAGES = listOf(
        Stage(fromMs = 0L, multiplier = 0),
        Stage(fromMs = 300L, multiplier = 2),
        Stage(fromMs = 1_500L, multiplier = 4),
        Stage(fromMs = 3_000L, multiplier = 8),
        Stage(fromMs = 6_000L, multiplier = 16),
    )

    /** 按住 [heldMs] 后相对起点的目标偏移量（毫秒，非负）；按住越久增长越快。 */
    fun distanceMs(heldMs: Long): Long {
        val held = heldMs.coerceAtLeast(0L)
        var distance = if (held >= 300L) TAP_DISTANCE_MS else 0L
        for (index in STAGES.indices) {
            val stage = STAGES[index]
            if (held <= stage.fromMs) break
            val nextFrom = STAGES.getOrNull(index + 1)?.fromMs ?: held
            val segmentMs = minOf(held, nextFrom) - stage.fromMs
            if (segmentMs > 0 && stage.multiplier > 0) {
                distance += BASE_SPEED_MS_PER_SECOND * stage.multiplier * segmentMs / 1000L
            }
        }
        return distance
    }

    /** 按住 [heldMs] 时用于界面提示的加速倍率（未进入加速阶段时为 1）。 */
    fun multiplierFor(heldMs: Long): Int {
        val held = heldMs.coerceAtLeast(0L)
        return STAGES.last { held >= it.fromMs }.multiplier.coerceAtLeast(1)
    }
}

/**
 * 长按快进/快退时的画面预览节流器（纯逻辑，便于单元测试）。
 *
 * 按下后先等待 [startDelayMs] 再开始预览，避免单击在松开外也触发跳转；
 * 之后按 [intervalMs] 节流、目标未变化时不重复提交，让画面随预览目标实时刷新，
 * 同时控制 seek 频率以免给解码器与服务端造成过大压力。
 */
class SeekPreviewThrottle(
    private val startDelayMs: Long = START_DELAY_MS,
    private val intervalMs: Long = INTERVAL_MS,
) {
    private var lastTargetMs: Long? = null
    private var lastSeekAtMs = 0L

    /** 本次刷新需要提交预览跳转时返回目标位置，否则返回 null。 */
    fun requestTarget(targetMs: Long, heldMs: Long, nowMs: Long): Long? {
        if (heldMs < startDelayMs) return null
        if (targetMs == lastTargetMs) return null
        if (lastTargetMs != null && nowMs - lastSeekAtMs < intervalMs) return null
        lastTargetMs = targetMs
        lastSeekAtMs = nowMs
        return targetMs
    }

    /** 松开时的最终目标是否已经由预览跳转提交过，用于避免重复 seek。 */
    fun alreadySubmitted(targetMs: Long): Boolean = targetMs == lastTargetMs

    fun reset() {
        lastTargetMs = null
        lastSeekAtMs = 0L
    }

    companion object {
        /** 按住超过该时长才进入画面预览，单击仍只在松开时提交一次跳转。 */
        const val START_DELAY_MS = 300L

        /** 两次画面预览跳转的最小间隔（毫秒）：4K 片源单次 seek 会 flush 解码器，间隔过短会连续卡顿。 */
        const val INTERVAL_MS = 800L
    }
}
