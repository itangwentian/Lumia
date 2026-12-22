package com.dlna.tvplayer.library

import com.dlna.tvplayer.data.DeviceStore
import com.dlna.tvplayer.data.MediaStore
import com.dlna.tvplayer.dlna.BrowsePager
import com.dlna.tvplayer.dlna.ContentDirectoryClient
import com.dlna.tvplayer.dlna.DidlEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * 单设备的媒体索引扫描：按层广度优先、每批最多 2 个并发 Browse。
 *
 * 增量同步基于本地缓存：
 * 1. 按目录比对缓存，只写入新增/变化项，通常仅下钻 `childCount` 发生变化的子目录；
 * 2. 服务端 `GetSystemUpdateID` 相对上次发生变化时，本次全量下钻（避免"删一增一"使
 *    `childCount` 不变而漏删），但绝不因该值相同就跳过同步；
 * 3. 每个目录完整读取成功后就按差异立即删除该目录下已消失的条目，读取失败的目录保留原索引；
 * 4. 整库成功后补做一次孤儿条目清理。
 *
 * 部分服务器删除内容后不更新 `GetSystemUpdateID` 或始终返回常量，若据此判定"无变化"跳过同步，
 * 已移除的分组和影片会长期残留在本地索引与首页中。
 */
class MediaScanner(
    private val contentDirectory: ContentDirectoryClient,
    private val mediaStore: MediaStore,
    private val deviceStore: DeviceStore,
    private val concurrency: Int = PER_DEVICE_CONCURRENCY,
) {

    private val writeLock = Mutex()

    /**
     * 同步设备目录。单个目录读取失败不中断整库扫描：先继续其它目录，
     * 结束后再对失败目录重试一次。每个成功读取的目录都会立即按差异增删改，
     * 读取失败的目录保留旧索引；仅整库成功后才清理孤儿条目。
     *
     * @param incremental true 时启用缓存差异同步；false 为手动全量重扫（仍只写入变化项）。
     */
    suspend fun scanDevice(
        deviceId: Long,
        controlUrl: String,
        generation: Long,
        incremental: Boolean = true,
        onIndexed: (total: Int) -> Unit = {},
        /** 有目录实际写入变化时回调累计变更数，供界面增量刷新，避免无变化的扫描触发重建。 */
        onChanged: (changed: Int) -> Unit = {},
    ): ScanOutcome = withContext(Dispatchers.IO) {
        val syncState = deviceStore.syncState(deviceId)
        val cacheUsable = incremental &&
            syncState != null &&
            syncState.controlUrl == controlUrl &&
            mediaStore.hasCachedEntries(deviceId)
        val updateId = contentDirectory.getSystemUpdateId(controlUrl)
        // UpdateID 仅用于在服务端确认内容变化时扩大下钻范围；即使不可用或未变化也照常做差异同步。
        val forceDescend = cacheUsable && updateId != null && updateId != syncState?.systemUpdateId
        val incrementalWalk = cacheUsable && !forceDescend

        val stats = ScanStats()
        val visited = mutableSetOf(ROOT_OBJECT_ID)
        var failed = walkLevels(
            deviceId = deviceId,
            controlUrl = controlUrl,
            generation = generation,
            roots = listOf(ROOT_OBJECT_ID),
            visited = visited,
            incremental = incrementalWalk,
            stats = stats,
            onIndexed = onIndexed,
            onChanged = onChanged,
        )
        if (failed.isNotEmpty()) {
            // 服务端瞬时超时/繁忙时只重试失败目录，避免整库索引因此中断。
            delay(RETRY_DELAY_MS)
            failed = walkLevels(
                deviceId = deviceId,
                controlUrl = controlUrl,
                generation = generation,
                roots = failed.map { it.objectId },
                visited = visited,
                incremental = incrementalWalk,
                stats = stats,
                onIndexed = onIndexed,
                onChanged = onChanged,
            )
        }

        val error = failed.firstOrNull()?.error
        if (error == null) {
            val extraRemoved = writeLock.withLock { mediaStore.deleteOrphans(deviceId) }
            stats.removed.addAndGet(extraRemoved)
            deviceStore.markSynced(deviceId, controlUrl, System.currentTimeMillis(), updateId)
            ScanOutcome(
                indexed = stats.indexed.get(),
                removed = stats.removed.get(),
                error = null,
                added = stats.added.get(),
                updated = stats.updated.get(),
                unchanged = stats.unchanged.get(),
            )
        } else {
            ScanOutcome(
                indexed = stats.indexed.get(),
                removed = stats.removed.get(),
                error = error,
                added = stats.added.get(),
                updated = stats.updated.get(),
                unchanged = stats.unchanged.get(),
            )
        }
    }

    /** 按层广度优先浏览给定目录；返回失败的目录，单个目录失败不会抛出。 */
    private suspend fun walkLevels(
        deviceId: Long,
        controlUrl: String,
        generation: Long,
        roots: List<String>,
        visited: MutableSet<String>,
        incremental: Boolean,
        stats: ScanStats,
        onIndexed: (total: Int) -> Unit,
        onChanged: (changed: Int) -> Unit,
    ): List<DirectoryFailure> {
        val failures = mutableListOf<DirectoryFailure>()
        var level = roots
        while (level.isNotEmpty()) {
            val nextLevel = mutableListOf<String>()
            level.chunked(concurrency).forEach { batch ->
                val results = coroutineScope {
                    batch.map { objectId ->
                        async {
                            runCatching {
                                syncDirectory(
                                    controlUrl = controlUrl,
                                    deviceId = deviceId,
                                    objectId = objectId,
                                    generation = generation,
                                    incremental = incremental,
                                    stats = stats,
                                    onIndexed = onIndexed,
                                    onChanged = onChanged,
                                )
                            }
                        }
                    }.awaitAll()
                }
                results.forEachIndexed { position, result ->
                    result.onSuccess { children ->
                        children.forEach { child ->
                            if (visited.add(child)) nextLevel.add(child)
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        failures += DirectoryFailure(batch[position], error)
                    }
                }
            }
            level = nextLevel
        }
        return failures
    }

    /** 浏览一个目录并与缓存比对，返回增量模式下需要继续下钻的子目录。 */
    private suspend fun syncDirectory(
        controlUrl: String,
        deviceId: Long,
        objectId: String,
        generation: Long,
        incremental: Boolean,
        stats: ScanStats,
        onIndexed: (total: Int) -> Unit,
        onChanged: (changed: Int) -> Unit,
    ): List<String> {
        val entries = mutableListOf<DidlEntry>()
        collectPages(controlUrl, objectId) { page ->
            entries += page
            stats.indexed.addAndGet(page.size)
            onIndexed(stats.indexed.get())
        }
        val containers = entries.filter { it.isContainer }
        val diff = writeLock.withLock {
            val result = mediaStore.diffDirectory(deviceId, objectId, entries, generation)
            stats.added.addAndGet(result.added)
            stats.updated.addAndGet(result.updated)
            stats.unchanged.addAndGet(result.unchanged)
            // 目录已完整读取，缺失的子项即为服务端已删除的条目，立即按差异删除，避免整库结束后集中清理。
            if (result.removed.isNotEmpty()) {
                stats.removed.addAndGet(mediaStore.deleteRemoved(deviceId, result.removed))
            }
            result
        }
        val changed = stats.added.get() + stats.updated.get() + stats.removed.get()
        if (changed > 0) onChanged(changed)
        if (!incremental) return containers.map { it.objectId }
        return containers.filter { child ->
            val cached = diff.existingChildren[child.objectId]
            val sameChildCount = cached?.childCount != null &&
                child.childCount != null &&
                cached.childCount == child.childCount
            val hasCachedChildren = if (sameChildCount && (child.childCount ?: 0) > 0) {
                mediaStore.hasDirectoryEntries(deviceId, child.objectId)
            } else {
                false
            }
            IncrementalSyncPolicy.shouldDescend(child, cached, hasCachedChildren)
        }.map { it.objectId }
    }

    /** 可见目录优先：浏览时单独刷新该目录，不等待全量扫描。 */
    suspend fun refreshDirectory(
        deviceId: Long,
        controlUrl: String,
        objectId: String,
        generation: Long,
    ): Int = withContext(Dispatchers.IO) {
        val entries = mutableListOf<DidlEntry>()
        collectPages(controlUrl, objectId) { entries += it }
        writeLock.withLock {
            mediaStore.upsertDirectory(deviceId, objectId, entries, generation)
            mediaStore.pruneDirectory(deviceId, objectId, entries.mapTo(HashSet()) { it.objectId })
        }
        entries.size
    }

    private suspend fun collectPages(
        controlUrl: String,
        objectId: String,
        onPage: (List<DidlEntry>) -> Unit,
    ) {
        val pager = BrowsePager(
            loadPage = { startIndex, count ->
                contentDirectory.browseChildren(controlUrl, objectId, startIndex, count)
            },
        )
        pager.collect { entries -> onPage(entries) }
    }

    private class ScanStats {
        val indexed = AtomicInteger(0)
        val added = AtomicInteger(0)
        val updated = AtomicInteger(0)
        val unchanged = AtomicInteger(0)
        val removed = AtomicInteger(0)
    }

    private data class DirectoryFailure(val objectId: String, val error: Throwable)

    data class ScanOutcome(
        val indexed: Int,
        val removed: Int,
        val error: Throwable?,
        val added: Int = 0,
        val updated: Int = 0,
        val unchanged: Int = 0,
        val skipped: Boolean = false,
    ) {
        val success: Boolean get() = error == null
        val changed: Boolean get() = added > 0 || updated > 0 || removed > 0
    }

    companion object {
        const val PER_DEVICE_CONCURRENCY = 2
        const val ROOT_OBJECT_ID = "0"
        private const val RETRY_DELAY_MS = 2_000L
    }
}
