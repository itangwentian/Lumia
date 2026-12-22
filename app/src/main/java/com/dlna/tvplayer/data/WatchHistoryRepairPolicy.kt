package com.dlna.tvplayer.data

import kotlin.math.abs

/**
 * 旧版观看记录错挂修复策略：判断观看记录时长与当前媒体行时长是否明显不符，
 * 并在时长匹配的候选文件中唯一确定真实文件。
 */
object WatchHistoryRepairPolicy {

    private const val MIN_DURATION_TOLERANCE_MS = 5_000L
    const val DURATION_MATCH_TOLERANCE_MS = 1_500L

    data class Candidate(val mediaId: Long, val resourceUrl: String)

    sealed interface RepairDecision {
        data class Rebind(val mediaId: Long, val resourceUrl: String) : RepairDecision
        data object Drop : RepairDecision
    }

    /** 时长差异超过 5 秒且超过 5% 视为观看记录被错挂到另一部影片。 */
    fun isDurationMismatch(watchDurationMs: Long, mediaDurationMs: Long?): Boolean {
        if (watchDurationMs <= 0 || mediaDurationMs == null || mediaDurationMs <= 0) return false
        val diff = abs(mediaDurationMs - watchDurationMs)
        return diff > maxOf(MIN_DURATION_TOLERANCE_MS, mediaDurationMs / 20)
    }

    /** 仅有一个唯一文件候选时改绑；无候选或存在多个不同文件时丢弃错挂记录。 */
    fun decideRepair(candidates: List<Candidate>): RepairDecision {
        val distinct = candidates.distinctBy { it.resourceUrl }
        return if (distinct.size == 1) {
            val only = distinct.first()
            RepairDecision.Rebind(only.mediaId, only.resourceUrl)
        } else {
            RepairDecision.Drop
        }
    }
}
