package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.data.CacheMissStore
import com.dlna.tvplayer.data.MediaSchema

/**
 * 连续未命中计数器：确定性无匹配时累加，任一来源匹配成功时归零。
 * 计数持久化在 SQLite，跨进程与重启保留；只有从未成功匹配且累计达到阈值的条目才允许清理。
 */
class CacheMissTracker(
    private val store: CacheMissStore,
    private val threshold: Int = MediaSchema.CACHE_MISS_CLEANUP_THRESHOLD,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onThresholdReached: (String) -> Unit = {},
) {

    fun recordMiss(titleKey: String): Int {
        if (titleKey.isBlank()) return 0
        val count = store.increment(titleKey, clock())
        if (count >= threshold) onThresholdReached(titleKey)
        return count
    }

    fun reset(titleKey: String) {
        if (titleKey.isBlank()) return
        store.reset(titleKey)
    }

    fun count(titleKey: String): Int = store.count(titleKey)

    fun delete(titleKey: String) = store.delete(titleKey)
}
