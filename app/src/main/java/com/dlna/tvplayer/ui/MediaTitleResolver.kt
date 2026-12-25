package com.dlna.tvplayer.ui

import com.dlna.tvplayer.metadata.MediaMetadataRepository
import com.dlna.tvplayer.ui.home.CoverQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 影视剧名解析：把文件名（视频资料）与抓取到的网络元数据（豆瓣）交叉对比，取最优中文名。
 * 抓取结果已按片名/年份与文件名校验过，命中时优先采用其中文名，否则回退文件名解析结果；
 * 两者都拿不到中文名时只显示原始名。
 * 解析结果做小型内存缓存，列表滚动复用时绑定路径不重复解析文件名/查缓存。
 */
class MediaTitleResolver(private val repository: MediaMetadataRepository?) {

    private val titleDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val localCache = boundedCache()
    private val resolvedCache = boundedCache()

    fun local(rawTitle: String): MediaTitleUi.Display =
        synchronized(localCache) { localCache[rawTitle] } ?: MediaTitleUi.localDisplay(rawTitle).also {
            synchronized(localCache) { localCache[rawTitle] = it }
        }

    /**
     * 同步取展示名：仅查内存元数据缓存，不读磁盘、不发网络。
     * 返回 null 表示内存中尚无该片名的元数据，调用方可先显示 [local] 再异步调用 [resolveLocal]。
     */
    fun cached(
        rawTitle: String,
        durationMs: Long? = null,
        refreshToken: Int = 0,
        adult: Boolean = false,
    ): MediaTitleUi.Display? {
        val key = cacheKey(rawTitle, durationMs, refreshToken, adult)
        return synchronized(resolvedCache) { resolvedCache[key] }
    }

    /** 仅读本地缓存（内存或磁盘），不发起网络请求；供列表绑定在内存未命中时异步补全。 */
    suspend fun resolveLocal(
        rawTitle: String,
        durationMs: Long? = null,
        refreshToken: Int = 0,
        adult: Boolean = false,
    ): MediaTitleUi.Display {
        val key = cacheKey(rawTitle, durationMs, refreshToken, adult)
        synchronized(resolvedCache) { resolvedCache[key] }?.let { return it }
        return withContext(titleDispatcher) {
            val request = CoverQuery.fromTitle(rawTitle, durationMs, adult)
            val meta = if (request != null) {
                runCatching { repository?.peek(request) }.getOrNull()
            } else {
                null
            }
            val display = if (meta?.found != true) local(rawTitle) else {
                MediaTitleUi.crossDisplay(rawTitle, meta.title)
            }
            // 缓存未命中/无元数据的结果也缓存，避免滚动时对同一片名反复读盘。
            putResolved(key, display)
            display
        }
    }

    /**
     * [allowFetch] 为 false 时只读取本地缓存，不发起网络请求；
     * 为 true 时缓存未命中会抓取网络元数据后再做交叉对比。
     */
    suspend fun resolve(
        rawTitle: String,
        allowFetch: Boolean = false,
        durationMs: Long? = null,
        refreshToken: Int = 0,
        adult: Boolean = false,
    ): MediaTitleUi.Display = withContext(Dispatchers.IO) {
        val request = CoverQuery.fromTitle(rawTitle, durationMs, adult)
            ?: return@withContext MediaTitleUi.crossDisplay(rawTitle)
        val meta = if (allowFetch) {
            repository?.getOrFetch(request)
        } else {
            runCatching { repository?.peek(request) }.getOrNull()
        }
        val onlineTitle = meta?.takeIf { it.found }?.title
        MediaTitleUi.crossDisplay(rawTitle, onlineTitle).also {
            putResolved(cacheKey(rawTitle, durationMs, refreshToken, adult), it)
        }
    }

    private fun putResolved(key: String, display: MediaTitleUi.Display) {
        synchronized(resolvedCache) { resolvedCache[key] = display }
    }

    private fun cacheKey(rawTitle: String, durationMs: Long?, refreshToken: Int, adult: Boolean): String =
        "$adult:$refreshToken\u0000${durationMs ?: -1L}\u0000$rawTitle"

    private fun boundedCache(): LinkedHashMap<String, MediaTitleUi.Display> =
        object : LinkedHashMap<String, MediaTitleUi.Display>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MediaTitleUi.Display>?,
            ): Boolean = size > MAX_CACHE_ENTRIES
        }

    private companion object {
        const val MAX_CACHE_ENTRIES = 2048
    }
}
