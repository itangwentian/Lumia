package com.dlna.tvplayer.ui.home

import java.util.Locale

/** 首页与卡片上的文本格式化，纯函数便于测试。 */
object MediaFormat {

    /** 从 `dc:date`（2024-05-01 或 2024）取年份。 */
    fun year(date: String?): String? {
        if (date.isNullOrBlank()) return null
        val year = date.trim().take(4)
        return year.takeIf { it.all(Char::isDigit) }
    }

    /** 时长：1:23:45 或 23:45。 */
    fun duration(ms: Long?): String? {
        if (ms == null || ms <= 0) return null
        val totalSeconds = ms / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    /** 剩余时长，用于继续观看卡片。 */
    fun remaining(positionMs: Long, durationMs: Long): String? {
        if (durationMs <= 0) return null
        val left = (durationMs - positionMs).coerceAtLeast(0)
        return if (left == 0L) "0:00" else duration(left)
    }

    /** 进度百分比（0..100）。 */
    fun progressPercent(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0) return 0
        return ((positionMs * 100) / durationMs).coerceIn(0, 100).toInt()
    }

    fun metaLine(date: String?, durationMs: Long?, resolution: String?): String {
        val parts = listOfNotNull(year(date), duration(durationMs), resolution)
        return parts.joinToString(" · ")
    }
}
