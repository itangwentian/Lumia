package com.dlna.tvplayer.ui.home

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.dlna.tvplayer.cover.CoverStore
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.metadata.MediaCache
import com.dlna.tvplayer.metadata.MediaMetadataRepository
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.PriorityQueue
import kotlin.coroutines.resume

/**
 * 海报加载：内存 LRU + 本地磁盘缓存 + 目标尺寸采样解码 + 最多 2 个并发下载。
 * 加载通道按优先级调度：最近观看优先，其次列表越靠上的海报越先加载，避免下方海报抢占带宽与解码。
 * 优先加载 DLNA 提供的 albumArtUrl；缺失或失败时先查豆瓣准确元数据封面，再按片名多站检索；
 * 命中的封面原图会写入本地缓存，后续启动或滚动不再重复拉取。
 */
class PosterLoader(
    private val http: LanHttpClient = LanHttpClient(maxBytes = 8 * 1024 * 1024),
    private val onlineFetcher: OnlineCoverFetcher = OnlineCoverFetcher(),
    private val cache: MediaCache? = null,
    private val metadataRepository: MediaMetadataRepository? = null,
    private val coverStore: CoverStore? = null,
    maxConcurrent: Int = MAX_CONCURRENT,
    cacheSizeBytes: Int = defaultCacheBytes(),
    private val failureTtlMs: Long = DEFAULT_FAILURE_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val semaphore = PrioritySemaphore(maxConcurrent)
    /** 本地已保存封面的解码通道：与联网下载互不抢占，且限制并发解码数量，避免快速滚动时大量解码卡主线程。 */
    private val savedSemaphore = PrioritySemaphore(SAVED_CONCURRENT)
    // 按 Bitmap 实际占用字节数计量，否则默认按条目数计数会让内存缓存几乎不淘汰。
    private val memory = object : LruCache<String, Bitmap>(cacheSizeBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val onlineLock = PrioritySemaphore(1)
    private val onlineFailures = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_FAILURE_ENTRIES
    }

    /** 加载指定封面地址；磁盘缓存命中时直接解码返回，不发起网络请求。priority 越大越先加载。 */
    suspend fun load(
        url: String?,
        targetWidth: Int = 320,
        targetHeight: Int = 480,
        priority: Long = 0L,
    ): Bitmap? {
        if (url.isNullOrBlank()) return null
        val key = "url:$url#${targetWidth}x$targetHeight"
        memory.get(key)?.let { return it }
        val diskKey = "url:$url"
        return withContext(Dispatchers.IO) {
            semaphore.acquire(priority)
            try {
                loadUrlLocked(url, diskKey, key, targetWidth, targetHeight)
            } finally {
                semaphore.release()
            }
        }
    }

    /**
     * 同步查询内存中已解码的本地封面（不读盘、不阻塞），供绑定路径立即显示；
     * 未命中返回 null，由 [loadSaved] 异步读取解码。
     */
    fun peekSaved(
        mediaKey: String?,
        version: Int,
        targetWidth: Int = 320,
        targetHeight: Int = 480,
    ): Bitmap? {
        if (mediaKey.isNullOrBlank() || version <= 0) return null
        return memory.get(savedKey(mediaKey, version, targetWidth, targetHeight))
    }

    /**
     * 只读本地已保存封面：仅从 filesDir/covers/ 读取该版本封面并解码，不发起网络请求。
     * 没有已保存封面时返回 null，由界面保留占位，等待后台完成并通过版本令牌触发刷新。
     * priority 越大越先占用解码通道。
     */
    suspend fun loadSaved(
        mediaKey: String?,
        version: Int,
        targetWidth: Int = 320,
        targetHeight: Int = 480,
        priority: Long = 0L,
        landscape: Boolean = false,
    ): Bitmap? {
        if (mediaKey.isNullOrBlank() || version <= 0) return null
        val key = savedKey(mediaKey, version, targetWidth, targetHeight, landscape)
        memory.get(key)?.let { return it }
        val store = coverStore ?: return null
        return withContext(Dispatchers.IO) {
            memory.get(key)?.let { return@withContext it }
            savedSemaphore.acquire(priority)
            try {
                memory.get(key)?.let { return@withContext it }
                val valid = runCatching { store.readValid(mediaKey, landscape) }.getOrNull()
                    ?: return@withContext null
                // 读盘过程中版本已更新，旧版本文件已被清理，放弃本次解码。
                if (valid.first.version != version) return@withContext null
                val bytes = valid.second
                val decoded = runCatching { decodeSampled(bytes, targetWidth, targetHeight) }
                    .getOrNull() ?: return@withContext null
                memory.put(key, decoded)
                decoded
            } finally {
                savedSemaphore.release()
            }
        }
    }

    private fun savedKey(
        mediaKey: String,
        version: Int,
        targetWidth: Int,
        targetHeight: Int,
        landscape: Boolean = false,
    ): String =
        "saved:$mediaKey@$version${if (landscape) ":landscape" else ""}#${targetWidth}x$targetHeight"

    /** 封面版本变化后清理该 mediaKey 的旧内存图，避免旧图滞留内存缓存。 */
    fun invalidateSaved(mediaKey: String) {
        val prefix = "saved:$mediaKey@"
        val staleKeys = memory.snapshot().keys.filter { it.startsWith(prefix) }
        staleKeys.forEach { memory.remove(it) }
    }

    /**
     * 先尝试 DLNA 提供的封面地址；拿不到时优先使用豆瓣准确元数据封面，
     * 再回退到多站检索兜底。封面原图与元数据均写入本地磁盘缓存，
     * 命中缓存后不再发起网络请求；没有相关候选时返回 null，由界面保留占位背景。
     * priority 越大越先占用下载与联网检索通道。
     */
    suspend fun loadForMedia(
        title: String?,
        url: String?,
        targetWidth: Int = 320,
        targetHeight: Int = 480,
        durationMs: Long? = null,
        priority: Long = 0L,
    ): Bitmap? {
        val direct = load(url, targetWidth, targetHeight, priority)
        val request = CoverQuery.fromTitle(title, durationMs) ?: return direct
        val pinned = metadataRepository?.peek(request)?.takeIf { it.pinned }
        if (pinned != null) {
            // 用户手动固定的影片优先使用所选封面，不用 DLNA 占位图或多站检索替换。
            val coverUrl = pinned.coverUrl
            return if (!coverUrl.isNullOrBlank()) load(coverUrl, targetWidth, targetHeight, priority) else direct
        }
        if (direct != null) {
            // 已有 DLNA 封面时后台补齐元数据，供点击时决定是否进入介绍页。
            metadataRepository?.prefetch(request)
            return direct
        }
        val failureKey = request.cacheKey
        val memKey = "online:$failureKey#${targetWidth}x$targetHeight"
        val diskKey = "online:$failureKey"
        memory.get(memKey)?.let { return it }
        if (isRecentFailure(failureKey)) return null
        return withContext(Dispatchers.IO) {
            decodeOnlineCached(diskKey, memKey, targetWidth, targetHeight, priority)?.let { return@withContext it }
            if (isRecentFailure(failureKey)) return@withContext null
            onlineLock.acquire(priority)
            try {
                fetchOnlineLocked(request, failureKey, diskKey, memKey, targetWidth, targetHeight)
            } finally {
                onlineLock.release()
            }
        }
    }

    private suspend fun loadUrlLocked(
        url: String,
        diskKey: String,
        memKey: String,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        decodeCached(diskKey, memKey, targetWidth, targetHeight)?.let { return it }
        val bytes = attempt {
            http.getBytes(url, allowCleartextLan = true, headers = imageHeaders(url))
        } ?: return null
        val decoded = runCatching { decodeSampled(bytes, targetWidth, targetHeight) }
            .getOrNull() ?: return null
        runCatching { cache?.writeCover(diskKey, bytes) }
        memory.put(memKey, decoded)
        return decoded
    }

    /** 本地已缓存的联网封面：读取与解码同样走优先级通道，避免占用过多并发 I/O。 */
    private suspend fun decodeOnlineCached(
        diskKey: String,
        memKey: String,
        targetWidth: Int,
        targetHeight: Int,
        priority: Long,
    ): Bitmap? {
        memory.get(memKey)?.let { return it }
        semaphore.acquire(priority)
        return try {
            memory.get(memKey) ?: decodeCached(diskKey, memKey, targetWidth, targetHeight)
        } finally {
            semaphore.release()
        }
    }

    private suspend fun fetchOnlineLocked(
        request: CoverRequest,
        failureKey: String,
        diskKey: String,
        memKey: String,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        memory.get(memKey)?.let { return it }
        decodeCached(diskKey, memKey, targetWidth, targetHeight)?.let { return it }
        if (isRecentFailure(failureKey)) return null
        val decoded = attempt { fetchOnlineCover(request, diskKey, targetWidth, targetHeight) }
        if (decoded != null) {
            memory.put(memKey, decoded)
            synchronized(onlineFailures) { onlineFailures.remove(failureKey) }
        } else {
            synchronized(onlineFailures) { onlineFailures[failureKey] = clock() }
        }
        return decoded
    }

    /** 单个片名元数据更新后，仅清除它自己的内存封面与失败记录，避免影响其它已加载海报。 */
    fun invalidate(cacheKey: String) {
        if (cacheKey.isBlank()) return
        val prefix = "online:$cacheKey#"
        memory.snapshot().keys
            .filter { it.startsWith(prefix) }
            .forEach { memory.remove(it) }
        synchronized(onlineFailures) { onlineFailures.remove(cacheKey) }
    }

    private fun decodeCached(diskKey: String, memKey: String, targetWidth: Int, targetHeight: Int): Bitmap? {
        val cached = cache?.readCover(diskKey) ?: return null
        val decoded = runCatching { decodeSampled(cached, targetWidth, targetHeight) }.getOrNull() ?: return null
        memory.put(memKey, decoded)
        return decoded
    }

    private suspend fun fetchOnlineCover(
        request: CoverRequest,
        diskKey: String,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        // 1. 准确的豆瓣元数据封面（已有缓存或现场抓取）
        val meta = metadataRepository?.getOrFetch(request)
        val metaCoverUrl = meta?.coverUrl
        if (!metaCoverUrl.isNullOrBlank()) {
            val bytes = fetchImageBytes(metaCoverUrl)
            if (bytes != null) {
                val decoded = runCatching { decodeSampled(bytes, targetWidth, targetHeight) }.getOrNull()
                if (decoded != null) {
                    runCatching { cache?.writeCover(diskKey, bytes) }
                    return decoded
                }
            }
        }
        // 固定选择缺少可用封面时不再用多站检索兜底，避免又换回错误影片。
        if (meta?.pinned == true) return null
        // 2. 多站检索兜底
        return fetchFallback(request, diskKey, targetWidth, targetHeight)
    }

    private suspend fun fetchFallback(
        request: CoverRequest,
        diskKey: String,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        val bytes = attempt {
            onlineFetcher.fetchRankedBytes(request) { candidateBytes ->
                runCatching { decodeSampled(candidateBytes, targetWidth, targetHeight) }.getOrNull() != null
            }
        } ?: return null
        val decoded = runCatching { decodeSampled(bytes, targetWidth, targetHeight) }.getOrNull() ?: return null
        runCatching { cache?.writeCover(diskKey, bytes) }
        return decoded
    }

    private suspend fun fetchImageBytes(url: String): ByteArray? {
        val diskKey = "url:$url"
        cache?.readCover(diskKey)?.let { return it }
        val bytes = attempt {
            http.getBytes(url, allowCleartextLan = false, headers = imageHeaders(url))
        } ?: return null
        runCatching { cache?.writeCover(diskKey, bytes) }
        return bytes
    }

    private fun imageHeaders(url: String): Map<String, String> = buildMap {
        put("User-Agent", OnlineCoverFetcher.USER_AGENT)
        put("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        put("Accept-Language", "zh-CN,zh;q=0.9")
        // TMDB 官方图床不携带豆瓣来源页，避免防盗链策略差异。
        if (!url.contains("image.tmdb.org", ignoreCase = true)) {
            put("Referer", "https://m.douban.com/")
        }
    }

    private fun isRecentFailure(query: String): Boolean {
        val at = synchronized(onlineFailures) { onlineFailures[query] } ?: return false
        if (clock() - at < failureTtlMs) return true
        synchronized(onlineFailures) { onlineFailures.remove(query) }
        return false
    }

    private suspend fun <T : Any> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** 先读边界算采样率，避免大图整张解码爆内存。 */
    internal fun decodeSampled(bytes: ByteArray, targetWidth: Int, targetHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, targetWidth, targetHeight)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    internal fun sampleSize(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, targetHeight: Int): Int {
        var sample = 1
        while (sourceWidth / (sample * 2) >= targetWidth && sourceHeight / (sample * 2) >= targetHeight) {
            sample *= 2
        }
        return sample
    }

    companion object {
        const val MAX_CONCURRENT = 2
        const val SAVED_CONCURRENT = 2
        const val DEFAULT_CACHE_BYTES = 24 * 1024 * 1024
        const val DEFAULT_FAILURE_TTL_MS = 5 * 60 * 1000L

        /** 按可用堆内存自适应封面缓存（每张 RGB565 封面约 0.5MB），在 32MB～96MB 之间；小内存设备回落 32MB。 */
        private fun defaultCacheBytes(): Int {
            val max = Runtime.getRuntime().maxMemory()
            val adaptive = (max / 8L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            return adaptive.coerceIn(32 * 1024 * 1024, 96 * 1024 * 1024)
        }
        const val MAX_FAILURE_ENTRIES = 128
        private const val CONTINUE_PRIORITY_BASE = 1_000_000L

        /** 继续观看横排优先级：整体高于海报格，越靠左（最近播放）优先级越高。 */
        fun continuePriority(index: Int): Long = CONTINUE_PRIORITY_BASE - index.coerceAtLeast(0)

        /** 海报格优先级：列表位置越靠上（position 越小）越先加载。 */
        fun posterPriority(position: Int): Long = -position.coerceAtLeast(0).toLong()
    }
}

/**
 * 带优先级的许可池：高优先级等待者先获得许可，同优先级按请求先后顺序执行。
 * 等待中的协程被取消时会从队列移除并归还许可，避免快速滚动后残留请求占用通道。
 */
internal class PrioritySemaphore(private val maxPermits: Int) {

    private class Waiter(val priority: Long, val seq: Long) {
        var continuation: CancellableContinuation<Unit>? = null
        var granted = false
    }

    private val lock = Any()
    private val waiters = PriorityQueue<Waiter>(
        compareByDescending<Waiter> { it.priority }.thenBy { it.seq },
    )
    private var available = maxPermits
    private var nextSeq = 0L

    suspend fun acquire(priority: Long) {
        val waiter: Waiter
        synchronized(lock) {
            if (available > 0 && waiters.isEmpty()) {
                available--
                return
            }
            waiter = Waiter(priority, nextSeq++)
            waiters.add(waiter)
        }
        suspendCancellableCoroutine<Unit> { continuation ->
            val alreadyGranted = synchronized(lock) {
                if (waiter.granted) {
                    true
                } else {
                    waiter.continuation = continuation
                    false
                }
            }
            if (alreadyGranted) {
                continuation.resume(Unit)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                val wasGranted = synchronized(lock) {
                    if (waiter.granted) {
                        true
                    } else {
                        waiters.remove(waiter)
                        false
                    }
                }
                // 许可已在该协程取消前转交给它，需要继续传给其它等待者。
                if (wasGranted) release()
            }
        }
    }

    fun release() {
        val continuation: CancellableContinuation<Unit>?
        synchronized(lock) {
            val waiter = waiters.poll()
            if (waiter == null) {
                if (available < maxPermits) available++
                return
            }
            waiter.granted = true
            continuation = waiter.continuation
        }
        continuation?.resume(Unit)
    }
}
