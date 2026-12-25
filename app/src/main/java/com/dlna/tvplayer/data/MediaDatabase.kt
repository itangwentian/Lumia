package com.dlna.tvplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** 表结构与版本常量，独立于 `SQLiteOpenHelper` 以便单元测试直接校验。 */
object MediaSchema {

    const val VERSION = 10

    /** 同一影片连续未命中达到该次数且从未成功匹配时，才允许清理其本地缓存。 */
    const val CACHE_MISS_CLEANUP_THRESHOLD = 50

    const val TABLE_DEVICES = "devices"
    const val TABLE_MEDIA = "media"
    const val TABLE_WATCH = "watch_history"
    const val TABLE_SUBTITLES = "subtitle_bindings"
    const val TABLE_SUBTITLE_OFFSETS = "subtitle_offsets"
    const val TABLE_DEVICE_SYNC = "device_sync"
    const val TABLE_COVERS = "covers"
    const val TABLE_COVER_FAILURES = "cover_failures"
    const val TABLE_CACHE_MISSES = "cache_misses"

    /** 已确认生效的封面索引：媒体身份字段用于 object_id 重建后的辅助确认。 */
    val CREATE_COVERS: String = """
        CREATE TABLE $TABLE_COVERS (
            media_key TEXT PRIMARY KEY,
            file_name TEXT NOT NULL,
            source TEXT NOT NULL,
            version INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            sample_position_ms INTEGER,
            device_udn TEXT,
            object_id TEXT,
            dir_path TEXT,
            media_file_name TEXT,
            size_bytes INTEGER,
            duration_ms INTEGER,
            width INTEGER NOT NULL DEFAULT 0,
            height INTEGER NOT NULL DEFAULT 0,
            landscape_file_name TEXT,
            frame_signature INTEGER
        )
    """.trimIndent()

    /** 自动获取失败的退避记录（至少 30 分钟后才自动重试；手动更新可立即重试）。 */
    val CREATE_COVER_FAILURES: String = """
        CREATE TABLE $TABLE_COVER_FAILURES (
            media_key TEXT PRIMARY KEY,
            failed_at INTEGER NOT NULL,
            attempts INTEGER NOT NULL DEFAULT 1,
            last_reason TEXT
        )
    """.trimIndent()

    val CREATE_DEVICE_SYNC: String = """
        CREATE TABLE $TABLE_DEVICE_SYNC (
            device_id INTEGER PRIMARY KEY REFERENCES $TABLE_DEVICES(id) ON DELETE CASCADE,
            control_url TEXT NOT NULL,
            last_synced_at INTEGER NOT NULL,
            system_update_id TEXT
        )
    """.trimIndent()

    /** 连续未命中计数：按影片缓存键持久化，跨进程与重启保留。 */
    val CREATE_CACHE_MISSES: String = """
        CREATE TABLE $TABLE_CACHE_MISSES (
            title_key TEXT PRIMARY KEY,
            miss_count INTEGER NOT NULL,
            last_attempt_at INTEGER NOT NULL
        )
    """.trimIndent()

    /** v9 升级只需新增未命中计数表；返回 null 表示该版本无需执行。 */
    fun cacheMissMigration(oldVersion: Int): String? =
        if (oldVersion < 9) CREATE_CACHE_MISSES else null

    /**
     * 观看记录以资源地址为真实身份：DLNA 的 object_id 会随服务端目录顺序变化而漂移，
     * 不能作为观看记录与影片的绑定键，因此不使用会在媒体行重建时级联删除的外键。
     */
    val CREATE_WATCH: String = """
        CREATE TABLE $TABLE_WATCH (
            media_id INTEGER PRIMARY KEY,
            position_ms INTEGER NOT NULL,
            duration_ms INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            resource_url TEXT
        )
    """.trimIndent()

    /**
     * 字幕绑定以稳定的资源地址（media_key）为主键，不使用会在媒体行重建时级联删除的外键：
     * DLNA 服务端 object_id 漂移或重扫会删除并重建媒体行，media_id 随之中断，
     * 绑定若挂在 media_id 上会在关闭应用后重扫时被一并清空。
     */
    val CREATE_SUBTITLES: String = """
        CREATE TABLE $TABLE_SUBTITLES (
            media_key TEXT PRIMARY KEY,
            media_id INTEGER NOT NULL,
            resource_url TEXT,
            provider TEXT NOT NULL,
            subtitle_file_id TEXT NOT NULL,
            language TEXT,
            display_name TEXT,
            storage_path TEXT,
            offset_ms INTEGER NOT NULL DEFAULT 0,
            enabled INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL
        )
    """.trimIndent()

    /** 独立于字幕来源保存的校时偏移：内嵌字幕、未下载字幕时同样可以按影片恢复。 */
    val CREATE_SUBTITLE_OFFSETS: String = """
        CREATE TABLE $TABLE_SUBTITLE_OFFSETS (
            media_key TEXT PRIMARY KEY,
            offset_ms INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL
        )
    """.trimIndent()

    val CREATE_STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE $TABLE_DEVICES (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            udn TEXT NOT NULL UNIQUE,
            friendly_name TEXT NOT NULL,
            description_url TEXT NOT NULL,
            control_url TEXT NOT NULL,
            model_name TEXT,
            last_seen_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE $TABLE_MEDIA (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            device_id INTEGER NOT NULL REFERENCES $TABLE_DEVICES(id) ON DELETE CASCADE,
            object_id TEXT NOT NULL,
            parent_id TEXT NOT NULL,
            title TEXT NOT NULL,
            is_container INTEGER NOT NULL,
            upnp_class TEXT,
            date TEXT,
            duration_ms INTEGER,
            resolution TEXT,
            size_bytes INTEGER,
            resource_url TEXT,
            album_art_url TEXT,
            scan_generation INTEGER NOT NULL,
            child_count INTEGER,
            thumbnail_url TEXT,
            declared_subtitles TEXT,
            UNIQUE(device_id, object_id)
        )
        """.trimIndent(),
        CREATE_WATCH,
        CREATE_SUBTITLES,
        CREATE_SUBTITLE_OFFSETS,
        CREATE_DEVICE_SYNC,
        CREATE_COVERS,
        CREATE_COVER_FAILURES,
        CREATE_CACHE_MISSES,
        "CREATE INDEX idx_covers_device_file ON $TABLE_COVERS(device_udn, media_file_name)",
        "CREATE INDEX idx_media_parent ON $TABLE_MEDIA(device_id, parent_id)",
        "CREATE INDEX idx_media_title ON $TABLE_MEDIA(title)",
        "CREATE INDEX idx_media_resource_url ON $TABLE_MEDIA(resource_url)",
        "CREATE INDEX idx_watch_resource_url ON $TABLE_WATCH(resource_url)",
        "CREATE INDEX idx_subtitles_media ON $TABLE_SUBTITLES(media_id)",
    )
}

class MediaDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    MediaSchema.VERSION,
) {

    private val appContext: Context = context.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        MediaSchema.CREATE_STATEMENTS.forEach(db::execSQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE ${MediaSchema.TABLE_MEDIA} ADD COLUMN child_count INTEGER")
            db.execSQL(MediaSchema.CREATE_DEVICE_SYNC)
        }
        if (oldVersion < 3) {
            migrateWatchHistory(db)
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE ${MediaSchema.TABLE_MEDIA} ADD COLUMN thumbnail_url TEXT")
            db.execSQL(MediaSchema.CREATE_COVERS)
            db.execSQL(MediaSchema.CREATE_COVER_FAILURES)
            db.execSQL("CREATE INDEX idx_covers_device_file ON ${MediaSchema.TABLE_COVERS}(device_udn, media_file_name)")
        }
        if (oldVersion < 5) {
            migrateSubtitleBindings(db)
        }
        if (oldVersion < 6) {
            migrateSubtitleOffsets(db)
        }
        if (oldVersion < 7) {
            db.execSQL("ALTER TABLE ${MediaSchema.TABLE_MEDIA} ADD COLUMN declared_subtitles TEXT")
        }
        if (oldVersion < 8) {
            migrateDlnaThumbnailCovers(db)
        }
        if (oldVersion < 9) {
            MediaSchema.cacheMissMigration(oldVersion)?.let(db::execSQL)
        }
        if (oldVersion < 10) {
            db.execSQL("ALTER TABLE ${MediaSchema.TABLE_COVERS} ADD COLUMN landscape_file_name TEXT")
            db.execSQL("ALTER TABLE ${MediaSchema.TABLE_COVERS} ADD COLUMN frame_signature INTEGER")
        }
    }

    /**
     * v7 -> v8：旧流程先采用 DLNA 服务器缩略图，部分服务器对该类片源返回下载站 Logo 等占位图。
     * 改为在线海报优先后，清空这些封面，让自动流程重新抓取；同时删除对应的本地图片文件。
     */
    private fun migrateDlnaThumbnailCovers(db: SQLiteDatabase) {
        val files = ArrayList<String>()
        db.query(
            MediaSchema.TABLE_COVERS,
            arrayOf("file_name"),
            "source = ?",
            arrayOf("DLNA_THUMBNAIL"),
            null,
            null,
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) files += cursor.getString(0)
        }
        db.delete(MediaSchema.TABLE_COVERS, "source = ?", arrayOf("DLNA_THUMBNAIL"))
        val directory = File(appContext.filesDir, "covers")
        files.forEach { name -> runCatching { File(directory, name).delete() } }
    }

    /** v5 -> v6：新增独立校时偏移表，并把旧字幕绑定里已保存的偏移迁移过来。 */
    private fun migrateSubtitleOffsets(db: SQLiteDatabase) {
        db.execSQL(MediaSchema.CREATE_SUBTITLE_OFFSETS)
        db.execSQL(
            """
            INSERT OR REPLACE INTO ${MediaSchema.TABLE_SUBTITLE_OFFSETS} (media_key, offset_ms, updated_at)
            SELECT media_key, offset_ms, updated_at
            FROM ${MediaSchema.TABLE_SUBTITLES}
            WHERE offset_ms != 0
            """.trimIndent(),
        )
    }

    /**
     * v4 -> v5：字幕绑定主键由 media_id 改为 media_key（优先资源地址），
     * 并移除指向媒体行的级联删除外键，避免重扫重建媒体行后字幕绑定被清空。
     * 旧记录的键格式需与 [SubtitleMediaKey.of] 保持一致。
     */
    private fun migrateSubtitleBindings(db: SQLiteDatabase) {
        val legacyTable = LEGACY_SUBTITLE_TABLE
        db.execSQL("ALTER TABLE ${MediaSchema.TABLE_SUBTITLES} RENAME TO $legacyTable")
        db.execSQL(MediaSchema.CREATE_SUBTITLES)
        db.execSQL(
            """
            INSERT INTO ${MediaSchema.TABLE_SUBTITLES} (
                media_key, media_id, resource_url, provider, subtitle_file_id, language,
                display_name, storage_path, offset_ms, enabled, updated_at
            )
            SELECT
                CASE
                    WHEN m.resource_url IS NOT NULL AND m.resource_url != '' THEN 'url:' || m.resource_url
                    ELSE 'id:' || s.media_id
                END,
                s.media_id, m.resource_url, s.provider, s.subtitle_file_id, s.language,
                s.display_name, s.storage_path, s.offset_ms, s.enabled, s.updated_at
            FROM $legacyTable s
            LEFT JOIN ${MediaSchema.TABLE_MEDIA} m ON m.id = s.media_id
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE $legacyTable")
        db.execSQL("CREATE INDEX idx_subtitles_media ON ${MediaSchema.TABLE_SUBTITLES}(media_id)")
    }

    /**
     * v2 -> v3：观看记录改为按 resource_url 绑定真实文件。
     * 旧版本以 (device_id, object_id) 为行身份原地覆盖媒体行；DLNA 的 object_id 漂移后，
     * 旧观看进度会被“移植”到同名槽位的新影片上。迁移时按时长把错挂的记录改绑回真实文件，
     * 无法唯一确定的错挂记录直接丢弃，避免从未播放的影片出现在“继续观看”。
     */
    private fun migrateWatchHistory(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE ${MediaSchema.TABLE_WATCH} RENAME TO $LEGACY_WATCH_TABLE")
        db.execSQL(MediaSchema.CREATE_WATCH)
        db.execSQL("CREATE INDEX idx_media_resource_url ON ${MediaSchema.TABLE_MEDIA}(resource_url)")
        db.execSQL("CREATE INDEX idx_watch_resource_url ON ${MediaSchema.TABLE_WATCH}(resource_url)")

        val rows = readLegacyWatchRows(db)
        val claimedMediaIds = rows
            .filterNot { WatchHistoryRepairPolicy.isDurationMismatch(it.watchDurationMs, it.mediaDurationMs) }
            .mapTo(mutableSetOf()) { it.mediaId }

        rows.forEach { row ->
            val target = resolveLegacyWatchTarget(db, row, claimedMediaIds) ?: return@forEach
            claimedMediaIds += target.mediaId
            val values = ContentValues().apply {
                put("media_id", target.mediaId)
                put("position_ms", row.positionMs)
                put("duration_ms", row.watchDurationMs)
                put("updated_at", row.updatedAt)
                val url = target.resourceUrl?.takeIf { it.isNotBlank() }
                if (url == null) putNull("resource_url") else put("resource_url", url)
            }
            db.insertWithOnConflict(
                MediaSchema.TABLE_WATCH,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }

        // 同一文件在重复目录树中可能残留多条旧记录：只保留最近播放的一条。
        db.execSQL(
            """
            DELETE FROM ${MediaSchema.TABLE_WATCH}
            WHERE resource_url IS NOT NULL AND resource_url != ''
              AND EXISTS (
                  SELECT 1 FROM ${MediaSchema.TABLE_WATCH} newer
                  WHERE newer.resource_url = ${MediaSchema.TABLE_WATCH}.resource_url
                    AND (newer.updated_at > ${MediaSchema.TABLE_WATCH}.updated_at
                         OR (newer.updated_at = ${MediaSchema.TABLE_WATCH}.updated_at
                             AND newer.media_id > ${MediaSchema.TABLE_WATCH}.media_id))
              )
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE $LEGACY_WATCH_TABLE")
    }

    private fun readLegacyWatchRows(db: SQLiteDatabase): List<LegacyWatchRow> =
        db.rawQuery(
            """
            SELECT w.media_id, w.position_ms, w.duration_ms, w.updated_at,
                   m.device_id, m.resource_url, m.duration_ms
            FROM $LEGACY_WATCH_TABLE w
            JOIN ${MediaSchema.TABLE_MEDIA} m ON m.id = w.media_id
            """.trimIndent(),
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        LegacyWatchRow(
                            mediaId = cursor.getLong(0),
                            positionMs = cursor.getLong(1),
                            watchDurationMs = cursor.getLong(2),
                            updatedAt = cursor.getLong(3),
                            deviceId = cursor.getLong(4),
                            resourceUrl = if (cursor.isNull(5)) null else cursor.getString(5),
                            mediaDurationMs = if (cursor.isNull(6)) null else cursor.getLong(6),
                        ),
                    )
                }
            }
        }

    private fun resolveLegacyWatchTarget(
        db: SQLiteDatabase,
        row: LegacyWatchRow,
        claimedMediaIds: Set<Long>,
    ): WatchTarget? {
        if (!WatchHistoryRepairPolicy.isDurationMismatch(row.watchDurationMs, row.mediaDurationMs)) {
            return WatchTarget(row.mediaId, row.resourceUrl)
        }
        val decision = WatchHistoryRepairPolicy.decideRepair(
            findRepairCandidates(db, row, claimedMediaIds),
        )
        return when (decision) {
            is WatchHistoryRepairPolicy.RepairDecision.Rebind ->
                WatchTarget(decision.mediaId, decision.resourceUrl)
            WatchHistoryRepairPolicy.RepairDecision.Drop -> null
        }
    }

    private fun findRepairCandidates(
        db: SQLiteDatabase,
        row: LegacyWatchRow,
        claimedMediaIds: Set<Long>,
    ): List<WatchHistoryRepairPolicy.Candidate> {
        val selection = buildString {
            append("device_id = ? AND is_container = 0")
            append(" AND resource_url IS NOT NULL AND resource_url != ''")
            // rawQuery 参数按 TEXT 绑定，数值比较需用数字字面量，避免 INTEGER 与 TEXT 比较恒为真。
            append(" AND duration_ms IS NOT NULL")
            append(" AND ABS(duration_ms - ${row.watchDurationMs}) <= ")
            append(WatchHistoryRepairPolicy.DURATION_MATCH_TOLERANCE_MS)
            if (claimedMediaIds.isNotEmpty()) {
                append(" AND id NOT IN (")
                append(claimedMediaIds.joinToString(","))
                append(")")
            }
        }
        return db.rawQuery(
            """
            SELECT MIN(id), resource_url
            FROM ${MediaSchema.TABLE_MEDIA}
            WHERE $selection
            GROUP BY resource_url
            """.trimIndent(),
            arrayOf(row.deviceId.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(WatchHistoryRepairPolicy.Candidate(cursor.getLong(0), cursor.getString(1)))
                }
            }
        }
    }

    private data class LegacyWatchRow(
        val mediaId: Long,
        val positionMs: Long,
        val watchDurationMs: Long,
        val updatedAt: Long,
        val deviceId: Long,
        val resourceUrl: String?,
        val mediaDurationMs: Long?,
    )

    private data class WatchTarget(val mediaId: Long, val resourceUrl: String?)

    private companion object {
        const val DATABASE_NAME = "tvplayer.db"
        const val LEGACY_WATCH_TABLE = "watch_history_v2_legacy"
        const val LEGACY_SUBTITLE_TABLE = "subtitle_bindings_v4_legacy"
    }
}
