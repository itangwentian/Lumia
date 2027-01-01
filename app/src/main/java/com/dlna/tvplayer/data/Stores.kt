package com.dlna.tvplayer.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.dlna.tvplayer.dlna.DidlEntry
import com.dlna.tvplayer.dlna.DlnaDevice
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class StoredDevice(
    val id: Long,
    val udn: String,
    val friendlyName: String,
    val descriptionUrl: String,
    val controlUrl: String,
    val modelName: String?,
    val lastSeenAt: Long,
)

/** 首页筛选阶段只需的轻量视频行字段，避免为被去重/虚拟目录丢弃的条目解码整行。 */
data class VideoCandidate(
    val id: Long,
    val deviceId: Long,
    val parentId: String,
    val resourceUrl: String?,
    val upnpClass: String?,
    val date: String?,
    val title: String,
)

data class StoredMedia(
    val id: Long,
    val deviceId: Long,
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
    val scanGeneration: Long,
    val childCount: Int? = null,
    val thumbnailUrl: String? = null,
    val declaredSubtitles: List<com.dlna.tvplayer.dlna.DidlDeclaredSubtitle> = emptyList(),
    val originalDlnaTitle: String? = null,
)

/** 设备最近一次成功同步的缓存状态。 */
data class DeviceSyncState(
    val deviceId: Long,
    val controlUrl: String,
    val lastSyncedAt: Long,
    val systemUpdateId: String?,
)

class DeviceStore(private val db: SQLiteDatabase) {

    fun upsert(device: DlnaDevice, now: Long): Long {
        val values = ContentValues().apply {
            put("friendly_name", device.friendlyName)
            put("description_url", device.descriptionUrl)
            put("control_url", device.controlUrl)
            put("model_name", device.modelName)
            put("last_seen_at", now)
        }
        val updated = db.update(MediaSchema.TABLE_DEVICES, values, "udn = ?", arrayOf(device.udn))
        if (updated == 0) {
            values.put("udn", device.udn)
            db.insert(MediaSchema.TABLE_DEVICES, null, values)
        }
        return findByUdn(device.udn)?.id ?: -1L
    }

    fun findByUdn(udn: String): StoredDevice? = query("udn = ?", arrayOf(udn)).firstOrNull()

    fun byId(id: Long): StoredDevice? = query("id = ?", arrayOf(id.toString())).firstOrNull()

    fun all(): List<StoredDevice> = query(null, null)

    fun syncState(deviceId: Long): DeviceSyncState? =
        db.query(
            MediaSchema.TABLE_DEVICE_SYNC,
            arrayOf("device_id", "control_url", "last_synced_at", "system_update_id"),
            "device_id = ?",
            arrayOf(deviceId.toString()),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            DeviceSyncState(
                deviceId = cursor.getLong(0),
                controlUrl = cursor.getString(1),
                lastSyncedAt = cursor.getLong(2),
                systemUpdateId = if (cursor.isNull(3)) null else cursor.getString(3),
            )
        }

    fun markSynced(deviceId: Long, controlUrl: String, syncedAt: Long, systemUpdateId: String?) {
        val values = ContentValues().apply {
            put("device_id", deviceId)
            put("control_url", controlUrl)
            put("last_synced_at", syncedAt)
            put("system_update_id", systemUpdateId)
        }
        db.insertWithOnConflict(
            MediaSchema.TABLE_DEVICE_SYNC,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun query(selection: String?, args: Array<String>?): List<StoredDevice> =
        db.query(
            MediaSchema.TABLE_DEVICES,
            COLUMNS,
            selection,
            args,
            null,
            null,
            "friendly_name ASC",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toDevice())
            }
        }

    private fun Cursor.toDevice() = StoredDevice(
        id = getLong(0),
        udn = getString(1),
        friendlyName = getString(2),
        descriptionUrl = getString(3),
        controlUrl = getString(4),
        modelName = if (isNull(5)) null else getString(5),
        lastSeenAt = getLong(6),
    )

    private companion object {
        val COLUMNS = arrayOf(
            "id", "udn", "friendly_name", "description_url", "control_url", "model_name", "last_seen_at",
        )
    }
}

data class DirectoryDiff(
    val added: Int,
    val updated: Int,
    val unchanged: Int,
    val removed: List<RemovedMedia>,
    val existingChildren: Map<String, StoredMedia>,
) {
    val hasChanges: Boolean get() = added > 0 || updated > 0 || removed.isNotEmpty()
}

/** 待删除的失效条目：限定原父目录，避免误删本次同步中已移动到新目录的同一条目。 */
data class RemovedMedia(val parentId: String, val objectId: String)

class MediaStore(
    private val db: SQLiteDatabase,
    private val displayName: (StoredMedia) -> StoredMedia = { it },
) {

    /**
     * 写入一个目录的完整结果：与缓存逐条比对，只插入新增、更新变化项，未变化项不改写。
     */
    fun upsertDirectory(deviceId: Long, parentId: String, entries: List<DidlEntry>, generation: Long) {
        diffDirectory(deviceId, parentId, entries, generation)
    }

    /**
     * 目录已完整读取后，删除缓存中已不再返回的直属子项及其子树。
     * 与逐页 [upsertDirectory] 配合使用：只有整目录读取成功后才能确认缺失条目已被服务端移除，读取中断时不得调用。
     */
    fun pruneDirectory(deviceId: Long, parentId: String, presentObjectIds: Set<String>): Int {
        val removed = children(deviceId, parentId)
            .filter { it.objectId !in presentObjectIds }
            .map { RemovedMedia(parentId, it.objectId) }
        return deleteRemoved(deviceId, removed)
    }

    /**
     * 基于缓存差异更新一个目录。返回新增/更新/未变化计数、待清理的失效条目以及更新前的直属子项缓存。
     */
    fun diffDirectory(
        deviceId: Long,
        parentId: String,
        entries: List<DidlEntry>,
        generation: Long,
    ): DirectoryDiff {
        val existingChildren = children(deviceId, parentId).associateBy { it.objectId }
        val existingForCompare = HashMap<String, StoredMedia>(existingChildren)
        // 一次性批量查询可能从别的目录移入的条目，避免逐条查询导致大目录同步变慢。
        val missing = entries.map { it.objectId }
            .filterNot(existingForCompare::containsKey)
            .distinct()
        if (missing.isNotEmpty()) {
            byObjectIds(deviceId, missing).forEach { existingForCompare[it.objectId] = it }
        }
        val diff = MediaDiffer.diff(existingForCompare, entries, parentId)
        db.beginTransaction()
        try {
            diff.added.forEach { insertSnapshot(deviceId, it, generation) }
            diff.updated.forEach { updateSnapshot(deviceId, it, generation) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return DirectoryDiff(
            added = diff.added.size,
            updated = diff.updated.size,
            unchanged = diff.unchanged,
            removed = diff.removedObjectIds.map { RemovedMedia(parentId, it) },
            existingChildren = existingChildren,
        )
    }

    private fun insertSnapshot(deviceId: Long, snapshot: MediaSnapshot, generation: Long) {
        val values = snapshotValues(snapshot, generation).apply {
            put("device_id", deviceId)
            put("object_id", snapshot.objectId)
        }
        db.insertWithOnConflict(
            MediaSchema.TABLE_MEDIA,
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    private fun updateSnapshot(deviceId: Long, snapshot: MediaSnapshot, generation: Long) {
        db.update(
            MediaSchema.TABLE_MEDIA,
            snapshotValues(snapshot, generation),
            "device_id = ? AND object_id = ?",
            arrayOf(deviceId.toString(), snapshot.objectId),
        )
    }

    private fun snapshotValues(snapshot: MediaSnapshot, generation: Long): ContentValues =
        ContentValues().apply {
            put("parent_id", snapshot.parentId)
            put("title", snapshot.title)
            put("is_container", if (snapshot.isContainer) 1 else 0)
            put("upnp_class", snapshot.upnpClass)
            put("date", snapshot.date)
            put("duration_ms", snapshot.durationMs)
            put("resolution", snapshot.resolution)
            put("size_bytes", snapshot.sizeBytes)
            put("resource_url", snapshot.resourceUrl)
            put("album_art_url", snapshot.albumArtUrl)
            put("thumbnail_url", snapshot.thumbnailUrl)
            put("declared_subtitles", DeclaredSubtitlesCodec.encode(snapshot.declaredSubtitles))
            put("child_count", snapshot.childCount)
            put("scan_generation", generation)
        }

    /** 仅完整扫描成功后调用：按原父目录删除本次未再出现的缓存条目，并级联清理已删除目录下的子树。 */
    fun deleteRemoved(deviceId: Long, removed: Collection<RemovedMedia>): Int {
        if (removed.isEmpty()) return 0
        var total = 0
        val queue = ArrayDeque(removed)
        db.beginTransaction()
        try {
            while (queue.isNotEmpty()) {
                val item = queue.removeFirst()
                val deleted = db.delete(
                    MediaSchema.TABLE_MEDIA,
                    "device_id = ? AND parent_id = ? AND object_id = ?",
                    arrayOf(deviceId.toString(), item.parentId, item.objectId),
                )
                total += deleted
                if (deleted == 0) continue
                db.query(
                    MediaSchema.TABLE_MEDIA,
                    arrayOf("object_id"),
                    "device_id = ? AND parent_id = ?",
                    arrayOf(deviceId.toString(), item.objectId),
                    null,
                    null,
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        queue.add(RemovedMedia(item.objectId, cursor.getString(0)))
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return total
    }

    fun hasCachedEntries(deviceId: Long): Boolean =
        db.rawQuery(
            "SELECT 1 FROM ${MediaSchema.TABLE_MEDIA} WHERE device_id = ? LIMIT 1",
            arrayOf(deviceId.toString()),
        ).use { cursor -> cursor.moveToFirst() }

    fun hasDirectoryEntries(deviceId: Long, objectId: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM ${MediaSchema.TABLE_MEDIA} WHERE device_id = ? AND parent_id = ? LIMIT 1",
            arrayOf(deviceId.toString(), objectId),
        ).use { cursor -> cursor.moveToFirst() }

    /** 仅完整扫描成功后调用：删除父目录既非根目录也不是已收录容器的失效条目及其子树。 */
    fun deleteOrphans(deviceId: Long): Int {
        val nodes = db.rawQuery(
            "SELECT object_id, parent_id, is_container FROM ${MediaSchema.TABLE_MEDIA} WHERE device_id = ?",
            arrayOf(deviceId.toString()),
        ).use { cursor ->
            ArrayList<MediaOrphanPolicy.MediaNode>(cursor.count).apply {
                while (cursor.moveToNext()) {
                    add(MediaOrphanPolicy.MediaNode(cursor.getString(0), cursor.getString(1), cursor.getInt(2) != 0))
                }
            }
        }
        val orphans = MediaOrphanPolicy.orphanObjectIdsFromNodes(nodes).toList()
        if (orphans.isEmpty()) return 0
        var total = 0
        orphans.chunked(ORPHAN_DELETE_CHUNK).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            total += db.delete(
                MediaSchema.TABLE_MEDIA,
                "device_id = ? AND object_id IN ($placeholders)",
                arrayOf(deviceId.toString(), *chunk.toTypedArray()),
            )
        }
        return total
    }

    /** 仅完整扫描成功后调用：删除本次代次未再次出现的条目。 */
    fun purgeStale(deviceId: Long, generation: Long): Int =
        db.delete(
            MediaSchema.TABLE_MEDIA,
            "device_id = ? AND scan_generation < ?",
            arrayOf(deviceId.toString(), generation.toString()),
        )

    fun children(deviceId: Long, parentId: String): List<StoredMedia> = query(
        "device_id = ? AND parent_id = ?",
        arrayOf(deviceId.toString(), parentId),
        "is_container DESC, date DESC, title ASC",
    )

    fun videos(deviceId: Long): List<StoredMedia> = query(
        "device_id = ? AND is_container = 0",
        arrayOf(deviceId.toString()),
        "date DESC, title ASC",
    )

    fun byId(id: Long): StoredMedia? = query("id = ?", arrayOf(id.toString()), null).firstOrNull()

    fun byObjectId(deviceId: Long, objectId: String): StoredMedia? =
        query(
            "device_id = ? AND object_id = ?",
            arrayOf(deviceId.toString(), objectId),
            null,
        ).firstOrNull()

    private fun byObjectIds(deviceId: Long, objectIds: List<String>): List<StoredMedia> {
        val result = ArrayList<StoredMedia>(objectIds.size)
        objectIds.chunked(OBJECT_LOOKUP_CHUNK).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.query(
                MediaSchema.TABLE_MEDIA,
                COLUMNS,
                "device_id = ? AND object_id IN ($placeholders)",
                arrayOf(deviceId.toString(), *chunk.toTypedArray()),
                null,
                null,
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) result += cursor.toMedia()
            }
        }
        return result
    }

    /**
     * 继续观看：已播满 30 秒且未到 95% 的影片，按最近更新时间倒序。
     * 观看记录以 resource_url 关联真实文件，DLNA object_id 漂移或媒体行重建后仍指向真正播放过的影片；
     * 同一文件在重复目录树中存在多行时取最小 id 作为代表行。
     * 默认返回全部符合条件记录，由首页在过滤隐藏分组与去重后再截取展示上限，
     * 避免隐藏分组或已看完记录占满截断名额导致可见历史丢失。
     */
    fun continueWatching(limit: Int? = null): List<ContinueItem> {
        val limitClause = if (limit != null) "\nLIMIT ?" else ""
        val args = limit?.let { arrayOf(it.toString()) }
        return db.rawQuery(
            """
            SELECT ${COLUMNS.joinToString(",") { "m.$it" }}, w.position_ms, w.duration_ms, w.updated_at
            FROM ${MediaSchema.TABLE_WATCH} w
            JOIN ${MediaSchema.TABLE_MEDIA} m ON m.id = (
                SELECT MIN(c.id) FROM ${MediaSchema.TABLE_MEDIA} c
                WHERE c.resource_url = w.resource_url
            )
            WHERE w.resource_url IS NOT NULL AND w.resource_url != ''
              AND w.position_ms >= 30000
              AND w.duration_ms > 0
              AND w.position_ms * 100 / w.duration_ms < 95
              AND m.is_container = 0
            UNION ALL
            SELECT ${COLUMNS.joinToString(",") { "m.$it" }}, w.position_ms, w.duration_ms, w.updated_at
            FROM ${MediaSchema.TABLE_WATCH} w
            JOIN ${MediaSchema.TABLE_MEDIA} m ON m.id = w.media_id
            WHERE (w.resource_url IS NULL OR w.resource_url = '')
              AND w.position_ms >= 30000
              AND w.duration_ms > 0
              AND w.position_ms * 100 / w.duration_ms < 95
              AND m.is_container = 0
            ORDER BY updated_at DESC$limitClause
            """.trimIndent(),
            args,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(ContinueItem(cursor.toMedia(), WatchState(
                        mediaId = cursor.getLong(0),
                        positionMs = cursor.getLong(COLUMNS.size),
                        durationMs = cursor.getLong(COLUMNS.size + 1),
                        updatedAt = cursor.getLong(COLUMNS.size + 2),
                    )))
                }
            }
        }
    }

    /** 轻量视频候选行：排序与 [recentVideos] 一致，供首页先做目录过滤与去重，再按需加载展示影片的完整字段。 */
    fun videoCandidates(deviceId: Long? = null): List<VideoCandidate> {
        val selection = buildString {
            append("is_container = 0")
            if (deviceId != null) append(" AND device_id = $deviceId")
        }
        val rows = db.query(
            MediaSchema.TABLE_MEDIA,
            arrayOf("id", "device_id", "parent_id", "resource_url", "upnp_class", "date", "title"),
            selection,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        VideoCandidate(
                            id = cursor.getLong(0),
                            deviceId = cursor.getLong(1),
                            parentId = cursor.getString(2),
                            resourceUrl = cursor.getString(3),
                            upnpClass = cursor.getString(4),
                            date = cursor.getString(5),
                            title = cursor.getString(6),
                        )
                    )
                }
            }
        }
        // 排序放到内存完成，避免 SQLite 在慢速电视存储上建临时 B-Tree；规则与 SQL 版本一致。
        return rows.sortedWith(
            compareBy<VideoCandidate> { it.date == null }
                .thenByDescending { it.date ?: "" }
                .thenBy { it.title }
        )
    }

    /** 按 [ids] 的顺序加载完整媒体行，供首页只读取最终展示的影片。 */
    fun recentVideosByIds(ids: List<Long>): List<StoredMedia> {
        if (ids.isEmpty()) return emptyList()
        val byId = HashMap<Long, StoredMedia>(ids.size * 2)
        ids.chunked(500).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.query(
                MediaSchema.TABLE_MEDIA,
                COLUMNS,
                "id IN ($placeholders)",
                chunk.map { it.toString() }.toTypedArray(),
                null,
                null,
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val media = cursor.toMedia()
                    byId[media.id] = media
                }
            }
        }
        return ids.mapNotNull { byId[it] }
    }

    /** 按服务端日期倒序（缺失日期按标题）列出视频，供首页按目录分组使用；[limit] 为 null 时返回全部。 */
    fun recentVideos(deviceId: Long? = null, limit: Int? = null): List<StoredMedia> {
        val selection = buildString {
            append("is_container = 0")
            if (deviceId != null) append(" AND device_id = $deviceId")
        }
        return db.query(
            MediaSchema.TABLE_MEDIA,
            COLUMNS,
            selection,
            null,
            null,
            null,
            "date IS NULL, date DESC, title ASC",
            limit?.toString(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toMedia())
            }
        }
    }

    /** 一次查询同时返回目录标题与父级映射，避免启动时对容器表做两次全表扫描。 */
    fun directoryMaps(deviceId: Long? = null): Pair<Map<String, String>, Map<String, String>> {
        val selection = buildString {
            append("is_container = 1")
            if (deviceId != null) append(" AND device_id = $deviceId")
        }
        val titles = HashMap<String, String>()
        val parents = HashMap<String, String>()
        db.query(
            MediaSchema.TABLE_MEDIA,
            arrayOf("device_id", "object_id", "title", "parent_id"),
            selection,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val key = directoryKey(cursor.getLong(0), cursor.getString(1))
                titles[key] = cursor.getString(2) ?: ""
                parents[key] = directoryKey(cursor.getLong(0), cursor.getString(3) ?: "")
            }
        }
        return titles to parents
    }

    /** 目录标题映射：key 为 [directoryKey]（设备 + 父容器 objectId），用于首页按目录分组。 */
    fun directoryTitles(deviceId: Long? = null): Map<String, String> {
        val selection = buildString {
            append("is_container = 1")
            if (deviceId != null) append(" AND device_id = $deviceId")
        }
        return db.query(
            MediaSchema.TABLE_MEDIA,
            arrayOf("device_id", "object_id", "title"),
            selection,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    put(directoryKey(cursor.getLong(0), cursor.getString(1)), cursor.getString(2))
                }
            }
        }
    }

    /** 目录父级映射：key 为子目录的 [directoryKey]，value 为父目录的 [directoryKey]，用于首页小目录向上合并。 */
    fun directoryParents(deviceId: Long? = null): Map<String, String> {
        val selection = buildString {
            append("is_container = 1")
            if (deviceId != null) append(" AND device_id = $deviceId")
        }
        return db.query(
            MediaSchema.TABLE_MEDIA,
            arrayOf("device_id", "object_id", "parent_id"),
            selection,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    put(
                        directoryKey(id, cursor.getString(1)),
                        directoryKey(id, cursor.getString(2)),
                    )
                }
            }
        }
    }

    private fun query(selection: String, args: Array<String>, orderBy: String?): List<StoredMedia> =
        db.query(MediaSchema.TABLE_MEDIA, COLUMNS, selection, args, null, null, orderBy).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toMedia())
            }
        }

    private fun Cursor.toMedia() = displayName(StoredMedia(
        id = getLong(0),
        deviceId = getLong(1),
        objectId = getString(2),
        parentId = getString(3),
        title = getString(4),
        isContainer = getInt(5) != 0,
        upnpClass = if (isNull(6)) null else getString(6),
        date = if (isNull(7)) null else getString(7),
        durationMs = if (isNull(8)) null else getLong(8),
        resolution = if (isNull(9)) null else getString(9),
        sizeBytes = if (isNull(10)) null else getLong(10),
        resourceUrl = if (isNull(11)) null else getString(11),
        albumArtUrl = if (isNull(12)) null else getString(12),
        scanGeneration = getLong(13),
        childCount = if (isNull(14)) null else getInt(14),
        thumbnailUrl = if (isNull(15)) null else getString(15),
        declaredSubtitles = if (isNull(16)) emptyList() else DeclaredSubtitlesCodec.decode(getString(16)),
    ))

    private companion object {
        /** 分块删除，避免超出 SQLite 绑定参数上限。 */
        const val ORPHAN_DELETE_CHUNK = 500

        /** 分块按 object_id 批量查询。 */
        const val OBJECT_LOOKUP_CHUNK = 200

        val COLUMNS = arrayOf(
            "id", "device_id", "object_id", "parent_id", "title", "is_container", "upnp_class",
            "date", "duration_ms", "resolution", "size_bytes", "resource_url", "album_art_url",
            "scan_generation", "child_count", "thumbnail_url", "declared_subtitles",
        )
    }
}

/** 首页按目录分组的组合键：设备 + 父容器 objectId。 */
fun directoryKey(deviceId: Long, parentId: String): String = "$deviceId:$parentId"

data class WatchState(val mediaId: Long, val positionMs: Long, val durationMs: Long, val updatedAt: Long)

/** 继续观看条目：媒体信息 + 上次观看进度。 */
data class ContinueItem(val media: StoredMedia, val watch: WatchState)

class WatchStore(private val db: SQLiteDatabase) {

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** 播放进度写入或删除后发出，供首页刷新继续观看列表顺序与进度。 */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    /**
     * 写入观看进度。观看记录以真实资源地址为身份：优先使用播放会话载入时的资源地址，
     * 避免播放期间媒体行被扫描原地改成别的文件；同地址只保留最新一条记录。
     */
    fun save(
        mediaId: Long,
        positionMs: Long,
        durationMs: Long,
        now: Long,
        resourceUrl: String? = null,
    ) {
        val url = resourceUrl?.takeIf { it.isNotBlank() }
            ?: mediaResourceUrl(mediaId)?.takeIf { it.isNotBlank() }
        db.beginTransaction()
        try {
            if (url != null) {
                db.delete(
                    MediaSchema.TABLE_WATCH,
                    "resource_url = ? AND media_id != ?",
                    arrayOf(url, mediaId.toString()),
                )
            }
            val values = ContentValues().apply {
                put("media_id", mediaId)
                put("position_ms", positionMs)
                put("duration_ms", durationMs)
                put("updated_at", now)
                if (url == null) putNull("resource_url") else put("resource_url", url)
            }
            db.insertWithOnConflict(MediaSchema.TABLE_WATCH, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            // 只清理多余的看完/观看不足 30 秒等非续播记录；未看完且已满 30 秒的记录保留，
            // 避免看完的影片或短暂打开过的影片把真正的继续观看历史挤出保留名额。
            db.execSQL(
                """
                DELETE FROM ${MediaSchema.TABLE_WATCH}
                WHERE NOT (${RESUME_ELIGIBLE_SQL})
                  AND media_id NOT IN (
                      SELECT media_id FROM ${MediaSchema.TABLE_WATCH}
                      WHERE NOT (${RESUME_ELIGIBLE_SQL})
                      ORDER BY updated_at DESC, media_id DESC
                      LIMIT $MAX_NON_RESUME_HISTORY
                  )
                """.trimIndent(),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _changes.tryEmit(Unit)
    }

    /** 查找播放进度；媒体行发生漂移后优先按真实资源地址命中，不把别的影片的进度用在新影片上。 */
    fun find(mediaId: Long): WatchState? {
        val url = mediaResourceUrl(mediaId)?.takeIf { it.isNotBlank() }
        return if (url != null) {
            db.query(
                MediaSchema.TABLE_WATCH,
                WATCH_COLUMNS,
                "resource_url = ?",
                arrayOf(url),
                null,
                null,
                "updated_at DESC",
                "1",
            ).use { cursor -> if (cursor.moveToFirst()) cursor.toWatchState() else null }
        } else {
            db.query(
                MediaSchema.TABLE_WATCH,
                WATCH_COLUMNS,
                "media_id = ?",
                arrayOf(mediaId.toString()),
                null,
                null,
                null,
            ).use { cursor -> if (cursor.moveToFirst()) cursor.toWatchState() else null }
        }
    }

    /** 删除该影片的观看记录；同一资源地址在重复目录树中的副本记录一并删除，避免移除后又以副本出现。 */
    fun remove(mediaId: Long) {
        val url = mediaResourceUrl(mediaId)?.takeIf { it.isNotBlank() }
        if (url == null) {
            db.delete(MediaSchema.TABLE_WATCH, "media_id = ?", arrayOf(mediaId.toString()))
        } else {
            db.delete(
                MediaSchema.TABLE_WATCH,
                """
                media_id = ? OR resource_url = ? OR media_id IN (
                    SELECT id FROM ${MediaSchema.TABLE_MEDIA}
                    WHERE resource_url IS NOT NULL AND resource_url != ''
                      AND resource_url = ?
                )
                """.trimIndent(),
                arrayOf(mediaId.toString(), url, url),
            )
        }
        _changes.tryEmit(Unit)
    }

    private fun mediaResourceUrl(mediaId: Long): String? =
        db.rawQuery(
            "SELECT resource_url FROM ${MediaSchema.TABLE_MEDIA} WHERE id = ?",
            arrayOf(mediaId.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private fun Cursor.toWatchState() = WatchState(
        mediaId = getLong(0),
        positionMs = getLong(1),
        durationMs = getLong(2),
        updatedAt = getLong(3),
    )

    companion object {
        /** 继续观看最多展示的条数。 */
        const val MAX_RECENT = 10

        /** 看完或观看不足 30 秒等非续播记录最多保留的条数，不挤占继续观看记录。 */
        const val MAX_NON_RESUME_HISTORY = 20

        private const val RESUME_ELIGIBLE_SQL =
            "duration_ms > 0 AND position_ms >= 30000 AND position_ms * 100 / duration_ms < 95"

        private val WATCH_COLUMNS = arrayOf("media_id", "position_ms", "duration_ms", "updated_at")
    }
}

/** 字幕绑定的稳定媒体键：优先资源地址，缺失时退回媒体行 ID。 */
object SubtitleMediaKey {
    fun of(mediaId: Long, resourceUrl: String?): String =
        resourceUrl?.takeIf { it.isNotBlank() }?.let { "url:$it" } ?: "id:$mediaId"

    fun resourceUrlOf(mediaKey: String): String? =
        if (mediaKey.startsWith("url:")) mediaKey.removePrefix("url:") else null
}

data class SubtitleBinding(
    val mediaKey: String,
    val mediaId: Long,
    val provider: String,
    val subtitleFileId: String,
    val language: String?,
    val displayName: String?,
    val storagePath: String?,
    val offsetMs: Long,
    val enabled: Boolean,
    val updatedAt: Long,
)

/** 字幕校时偏移的独立持久化：与字幕来源解耦，内嵌/外挂/未绑定字幕均可按影片恢复。 */
class SubtitleOffsetStore(private val db: SQLiteDatabase) {

    /** 返回 null 表示该影片从未保存过偏移。 */
    fun find(mediaKey: String): Long? =
        db.query(
            MediaSchema.TABLE_SUBTITLE_OFFSETS,
            arrayOf("offset_ms"),
            "media_key = ?",
            arrayOf(mediaKey),
            null,
            null,
            null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }

    fun save(mediaKey: String, offsetMs: Long, now: Long) {
        val values = ContentValues().apply {
            put("media_key", mediaKey)
            put("offset_ms", offsetMs)
            put("updated_at", now)
        }
        db.insertWithOnConflict(
            MediaSchema.TABLE_SUBTITLE_OFFSETS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }
}

class SubtitleStore(private val db: SQLiteDatabase) {

    /**
     * 写入字幕绑定。字幕以真实资源地址为身份：
     * - 绑定带资源地址时，清理同一地址的其它键（旧 `id:` 键或指向已重建媒体行的 `url:` 键），
     *   避免同一影片残留多条绑定，或旧绑定遮蔽新下载的字幕；
     * - 绑定不带资源地址时，只清理同一媒体行的旧键。
     */
    fun save(binding: SubtitleBinding) {
        val url = binding.url()
        db.beginTransaction()
        try {
            // 同一媒体行重建后键可能变化：清理旧键记录，避免同一影片残留多条绑定。
            db.delete(
                MediaSchema.TABLE_SUBTITLES,
                "media_id = ? AND media_key != ?",
                arrayOf(binding.mediaId.toString(), binding.mediaKey),
            )
            if (url != null) {
                db.delete(
                    MediaSchema.TABLE_SUBTITLES,
                    "resource_url = ? AND media_key != ?",
                    arrayOf(url, binding.mediaKey),
                )
            }
            val values = ContentValues().apply {
                put("media_key", binding.mediaKey)
                put("media_id", binding.mediaId)
                put("resource_url", url)
                put("provider", binding.provider)
                put("subtitle_file_id", binding.subtitleFileId)
                put("language", binding.language)
                put("display_name", binding.displayName)
                put("storage_path", binding.storagePath)
                put("offset_ms", binding.offsetMs)
                put("enabled", if (binding.enabled) 1 else 0)
                put("updated_at", binding.updatedAt)
            }
            db.insertWithOnConflict(MediaSchema.TABLE_SUBTITLES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 查找字幕绑定。有资源地址时优先按资源地址命中（媒体行重建/重复目录树都能命中同一份字幕），
     * 不把其它资源地址上的旧绑定按 media_id 回退误用；无地址时按媒体行 ID 查找。
     */
    fun find(mediaId: Long, resourceUrl: String?): SubtitleBinding? {
        val url = resourceUrl?.takeIf { it.isNotBlank() }
        if (url != null) {
            return query(
                "media_key = ? OR resource_url = ?",
                arrayOf(SubtitleMediaKey.of(mediaId, url), url),
                orderBy = "updated_at DESC",
            )
        }
        return query("media_key = ?", arrayOf(SubtitleMediaKey.of(mediaId, null)))
            ?: query("media_id = ?", arrayOf(mediaId.toString()), orderBy = "updated_at DESC")
    }

    fun updateOffset(mediaId: Long, resourceUrl: String?, offsetMs: Long, now: Long) {
        val values = ContentValues().apply {
            put("offset_ms", offsetMs)
            put("updated_at", now)
        }
        update(values, mediaId, resourceUrl)
    }

    fun disable(mediaId: Long, resourceUrl: String?, now: Long) {
        val values = ContentValues().apply {
            put("enabled", 0)
            put("updated_at", now)
        }
        update(values, mediaId, resourceUrl)
    }

    /** 清空全部字幕绑定（手动清理字幕缓存时同步清理，保证绑定与文件一致）。 */
    fun clear() {
        db.delete(MediaSchema.TABLE_SUBTITLES, null, null)
    }

    /** 按资源地址删除绑定（缓存回收删除字幕文件时同步清理绑定）。 */
    fun deleteByResourceUrls(urls: Collection<String>) {
        if (urls.isEmpty()) return
        val unique = urls.filter { it.isNotBlank() }.distinct()
        db.beginTransaction()
        try {
            for (chunk in unique.chunked(OR_DELETE_CHUNK)) {
                val placeholders = chunk.joinToString(",") { "?" }
                db.delete(
                    MediaSchema.TABLE_SUBTITLES,
                    "resource_url IN ($placeholders)",
                    chunk.toTypedArray(),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 按媒体行 ID 删除绑定（旧数据没有资源地址时缓存回收用）。 */
    fun deleteByMediaIds(mediaIds: Collection<Long>) {
        if (mediaIds.isEmpty()) return
        val unique = mediaIds.filter { it > 0 }.distinct()
        db.beginTransaction()
        try {
            for (chunk in unique.chunked(OR_DELETE_CHUNK)) {
                val placeholders = chunk.joinToString(",") { "?" }
                db.delete(
                    MediaSchema.TABLE_SUBTITLES,
                    "media_id IN ($placeholders)",
                    chunk.map { it.toString() }.toTypedArray(),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 全部绑定的文件路径 → 稳定媒体键（`url:` 键优先，旧 `id:` 键尽力还原）。 */
    fun storagePaths(): Map<String, String> {
        val result = mutableMapOf<String, String>()
        db.query(
            MediaSchema.TABLE_SUBTITLES,
            arrayOf("storage_path", "media_key", "resource_url"),
            null,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val path = if (cursor.isNull(0)) null else cursor.getString(0)
                if (path.isNullOrBlank()) continue
                val key = cursor.getString(1)
                val url = if (cursor.isNull(2)) null else cursor.getString(2)
                result[path] = if (!url.isNullOrBlank()) SubtitleMediaKey.of(0L, url) else key
            }
        }
        return result
    }

    private fun update(values: ContentValues, mediaId: Long, resourceUrl: String?) {
        val url = resourceUrl?.takeIf { it.isNotBlank() }
        if (url != null) {
            val updated = db.update(
                MediaSchema.TABLE_SUBTITLES,
                values,
                "media_key = ? OR resource_url = ?",
                arrayOf(SubtitleMediaKey.of(mediaId, url), url),
            )
            if (updated > 0) return
        } else {
            val updated = db.update(
                MediaSchema.TABLE_SUBTITLES,
                values,
                "media_key = ?",
                arrayOf(SubtitleMediaKey.of(mediaId, null)),
            )
            if (updated > 0) return
        }
        db.update(MediaSchema.TABLE_SUBTITLES, values, "media_id = ?", arrayOf(mediaId.toString()))
    }

    private fun SubtitleBinding.url(): String? =
        SubtitleMediaKey.resourceUrlOf(mediaKey)

    private fun query(
        selection: String,
        args: Array<String>,
        orderBy: String? = null,
    ): SubtitleBinding? =
        db.query(
            MediaSchema.TABLE_SUBTITLES,
            COLUMNS,
            selection,
            args,
            null,
            null,
            orderBy,
            "1",
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                SubtitleBinding(
                    mediaKey = cursor.getString(0),
                    mediaId = cursor.getLong(1),
                    provider = cursor.getString(2),
                    subtitleFileId = cursor.getString(3),
                    language = if (cursor.isNull(4)) null else cursor.getString(4),
                    displayName = if (cursor.isNull(5)) null else cursor.getString(5),
                    storagePath = if (cursor.isNull(6)) null else cursor.getString(6),
                    offsetMs = cursor.getLong(7),
                    enabled = cursor.getInt(8) != 0,
                    updatedAt = cursor.getLong(9),
                )
            }
        }

    private companion object {
        /** 分块删除，避免超出 SQLite 绑定参数上限。 */
        const val OR_DELETE_CHUNK = 500

        val COLUMNS = arrayOf(
            "media_key", "media_id", "provider", "subtitle_file_id", "language", "display_name",
            "storage_path", "offset_ms", "enabled", "updated_at",
        )
    }
}
