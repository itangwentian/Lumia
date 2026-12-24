package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.cover.sha256Hex
import com.dlna.tvplayer.data.CacheMissStore
import com.dlna.tvplayer.data.MediaSchema
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 本地缓存维护：只有"连续未命中达到阈值且从未成功匹配"的条目才允许回收。
 *
 * 成功条目（存在 found=true 元数据或已缓存的在线封面）永不自动清理，
 * 并会把历史累计计数归零；清理只删除负缓存条目及其在线封面字节，不影响其它影片。
 */
class CacheMaintenance(
    private val cache: MediaCache,
    private val misses: CacheMissStore,
    private val threshold: Int = MediaSchema.CACHE_MISS_CLEANUP_THRESHOLD,
    private val scope: CoroutineScope? = null,
    private val purgeStaleCoverFailures: (Int) -> Int = { 0 },
    private val logger: (String) -> Unit = {},
) {

    private val mutex = Mutex()

    data class Report(
        val scanned: Int,
        val removed: List<String>,
        val kept: List<String>,
        val coverFailuresRemoved: Int,
    )

    /** 非阻塞触发：应用启动后与计数达到阈值时调用。 */
    fun request() {
        scope?.launch { run() }
    }

    /**
     * 执行一次清理；已有实例在运行时直接返回 null（单飞），避免并发重复扫描。
     * 日志只输出键的哈希前缀与阈值，不输出片名或 URL。
     */
    suspend fun run(): Report? = withContext(Dispatchers.IO) {
        if (!mutex.tryLock()) return@withContext null
        try {
            val keys = misses.keysAtLeast(threshold)
            val removed = ArrayList<String>(keys.size)
            val kept = ArrayList<String>(keys.size)
            keys.forEach { key ->
                if (hasSuccessfulMatch(key)) {
                    misses.reset(key)
                    kept += key
                } else {
                    cache.removeMeta(key)
                    misses.delete(key)
                    removed += key
                    logger("cache cleanup key=${sha256Hex(key).take(12)} threshold=$threshold")
                }
            }
            val coverFailuresRemoved = purgeStaleCoverFailures(threshold)
            Report(keys.size, removed, kept, coverFailuresRemoved)
        } finally {
            mutex.unlock()
        }
    }

    private fun hasSuccessfulMatch(titleKey: String): Boolean {
        cache.readMeta(titleKey)?.let { if (it.found) return true }
        return cache.readCover("online:$titleKey") != null
    }
}
