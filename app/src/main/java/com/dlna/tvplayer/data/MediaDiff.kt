package com.dlna.tvplayer.data

import com.dlna.tvplayer.dlna.DidlEntry
import com.dlna.tvplayer.dlna.ResourceSelector

/** 远程 DIDL 条目映射后的本地字段快照，用于与缓存比对。 */
data class MediaSnapshot(
    val objectId: String,
    val parentId: String,
    val title: String,
    val isContainer: Boolean,
    val upnpClass: String?,
    val date: String?,
    val durationMs: Long?,
    val resolution: String?,
    val sizeBytes: Long?,
    val resourceUrl: String?,
    val albumArtUrl: String?,
    val childCount: Int?,
    val thumbnailUrl: String? = null,
)

/** 单个目录与缓存的差异结果。 */
data class MediaDiffResult(
    val added: List<MediaSnapshot>,
    val updated: List<MediaSnapshot>,
    val unchanged: Int,
    val removedObjectIds: Set<String>,
) {
    val hasChanges: Boolean
        get() = added.isNotEmpty() || updated.isNotEmpty() || removedObjectIds.isNotEmpty()
}

/** 纯内存的目录差异计算，不依赖数据库，便于验证。 */
object MediaDiffer {

    fun snapshot(entry: DidlEntry, parentId: String): MediaSnapshot {
        val best = ResourceSelector.selectBest(entry.resources)
        return MediaSnapshot(
            objectId = entry.objectId,
            parentId = parentId,
            title = entry.title,
            isContainer = entry.isContainer,
            upnpClass = entry.upnpClass,
            date = entry.date,
            durationMs = best?.durationMs,
            resolution = best?.resolution,
            sizeBytes = best?.sizeBytes,
            resourceUrl = best?.url,
            albumArtUrl = entry.albumArtUri,
            childCount = entry.childCount,
            thumbnailUrl = entry.thumbnailUrl,
        )
    }

    fun snapshot(media: StoredMedia): MediaSnapshot = MediaSnapshot(
        objectId = media.objectId,
        parentId = media.parentId,
        title = media.title,
        isContainer = media.isContainer,
        upnpClass = media.upnpClass,
        date = media.date,
        durationMs = media.durationMs,
        resolution = media.resolution,
        sizeBytes = media.sizeBytes,
        resourceUrl = media.resourceUrl,
        albumArtUrl = media.albumArtUrl,
        childCount = media.childCount,
        thumbnailUrl = media.thumbnailUrl,
    )

    fun sameContent(remote: MediaSnapshot, cached: MediaSnapshot): Boolean =
        remote.parentId == cached.parentId &&
            remote.title == cached.title &&
            remote.isContainer == cached.isContainer &&
            remote.upnpClass == cached.upnpClass &&
            remote.date == cached.date &&
            remote.durationMs == cached.durationMs &&
            remote.resolution == cached.resolution &&
            remote.sizeBytes == cached.sizeBytes &&
            remote.resourceUrl == cached.resourceUrl &&
            remote.albumArtUrl == cached.albumArtUrl &&
            remote.childCount == cached.childCount &&
            remote.thumbnailUrl == cached.thumbnailUrl

    fun diff(
        existing: Map<String, StoredMedia>,
        entries: List<DidlEntry>,
        parentId: String,
    ): MediaDiffResult {
        val seen = HashSet<String>(entries.size)
        val added = mutableListOf<MediaSnapshot>()
        val updated = mutableListOf<MediaSnapshot>()
        var unchanged = 0
        entries.forEach { entry ->
            if (!seen.add(entry.objectId)) return@forEach
            val remote = snapshot(entry, parentId)
            val cached = existing[entry.objectId]
            when {
                cached == null -> added += remote
                sameContent(remote, snapshot(cached)) -> unchanged++
                else -> updated += remote
            }
        }
        val removed = existing.keys.filterTo(HashSet()) { it !in seen }
        return MediaDiffResult(
            added = added,
            updated = updated,
            unchanged = unchanged,
            removedObjectIds = removed,
        )
    }
}
