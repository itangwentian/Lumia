package com.dlna.tvplayer.playback

import java.util.Locale

/**
 * 播放进度规则（纯函数，便于单元测试）：续播门槛、看完判定与时间格式化。
 * 时间单位统一为毫秒。
 */
object PlaybackProgress {

    /** 不足 30 秒不入续播列表。 */
    const val RESUME_MIN_MS = 30_000L

    /** 播放到 95% 视为看完。 */
    const val FINISHED_RATIO = 0.95

    /** 播放中每 15 秒保存一次进度。 */
    const val SAVE_INTERVAL_MS = 15_000L

    /** 进度条最大刻度（SeekBar 的 android:max 必须与此一致）。 */
    const val SEEK_PROGRESS_MAX = 1000

    /** 播放位置换算为进度条刻度（0..1000）。 */
    fun progressOf(positionMs: Long, durationMs: Long): Int =
        if (durationMs > 0) {
            ((positionMs * SEEK_PROGRESS_MAX) / durationMs).toInt().coerceIn(0, SEEK_PROGRESS_MAX)
        } else {
            0
        }

    /** 进度条刻度换算为播放位置（毫秒）。 */
    fun positionAtProgress(progress: Int, durationMs: Long): Long =
        if (durationMs > 0) {
            (durationMs * progress.coerceIn(0, SEEK_PROGRESS_MAX)) / SEEK_PROGRESS_MAX
        } else {
            0L
        }

    /** 续播位置是否需要写入（0 位置不写，避免“刚打开就续播”）。 */
    fun shouldPersist(positionMs: Long): Boolean = positionMs > 0

    /** 是否展示继续观看：达到 30 秒且未到 95%。 */
    fun shouldOfferResume(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && positionMs >= RESUME_MIN_MS && positionMs < durationMs * FINISHED_RATIO

    /** 是否已看完（到 95%），看完后不再出现在继续观看。 */
    fun isFinished(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && positionMs >= durationMs * FINISHED_RATIO

    /** 打开影片时是否需要提示“按左，从头播放”：有未看完的已保存进度。 */
    fun shouldShowResumeHint(positionMs: Long, durationMs: Long): Boolean =
        positionMs > 0 && !isFinished(positionMs, durationMs)

    /** 跳转目标限制在有效时长内；时长未知时只保证非负。 */
    fun clampSeek(targetMs: Long, durationMs: Long): Long =
        if (durationMs > 0) targetMs.coerceIn(0L, durationMs) else targetMs.coerceAtLeast(0L)

    /** 时间显示：1:23:45 或 23:45。 */
    fun formatTime(ms: Long): String {
        val safe = if (ms > 0) ms else 0L
        val totalSeconds = safe / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}

/**
 * 跳转跟踪器（纯逻辑，便于单元测试）。
 *
 * LibVLC 的 seek 是异步的：调用后短时间内 `player.time` 与 TimeChanged 仍会返回跳转前的位置。
 * 在跳转生效前对外提供目标位置并屏蔽旧位置上报，直到上报位置接近目标或超时，
 * 避免连续快进/快退在旧位置基准上重复累加、界面回弹以及把旧位置写入续播进度。
 */
class SeekTracker(
    private val toleranceMs: Long = SEEK_SETTLE_TOLERANCE_MS,
    private val timeoutMs: Long = SEEK_SETTLE_TIMEOUT_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var targetMs: Long? = null
    private var startedAtMs: Long = 0L

    /** 记录一次跳转目标，返回限制为非负后的目标位置。 */
    @Synchronized
    fun start(targetMs: Long): Long {
        val safe = targetMs.coerceAtLeast(0L)
        this.targetMs = safe
        startedAtMs = clockMs()
        return safe
    }

    /** 清除待生效跳转（换片、停止、结束等）。 */
    @Synchronized
    fun reset() {
        targetMs = null
    }

    /** 界面读取当前位置：跳转待生效期间返回目标位置；超时后放弃等待并返回真实位置。 */
    @Synchronized
    fun currentPosition(reportedMs: Long): Long {
        val target = targetMs ?: return reportedMs
        if (isTimedOut()) {
            targetMs = null
            return reportedMs
        }
        return target
    }

    /**
     * 处理播放器上报的位置：跳转待生效期间的旧位置被替换为目标位置；
     * 上报位置接近目标或等待超时后确认跳转完成，返回真实位置并清除待生效状态。
     */
    @Synchronized
    fun acceptReported(reportedMs: Long): Long {
        val target = targetMs ?: return reportedMs
        if (kotlin.math.abs(reportedMs - target) <= toleranceMs || isTimedOut()) {
            targetMs = null
            return reportedMs
        }
        return target
    }

    private fun isTimedOut(): Boolean = clockMs() - startedAtMs >= timeoutMs

    companion object {
        /** 上报位置与目标相差在该范围内视为跳转已完成。 */
        const val SEEK_SETTLE_TOLERANCE_MS = 1_500L

        /** 跳转等待上限，超过后以播放器真实位置为准。 */
        const val SEEK_SETTLE_TIMEOUT_MS = 5_000L
    }
}
