package com.dlna.tvplayer.cover

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.dlna.tvplayer.data.MediaSchema

/** 封面索引存储接口；文件写入与版本校验由 [CoverStore] 负责，索引替换必须在事务内完成。 */
interface CoverIndex {
    fun find(mediaKey: String): CoverRecord?
    fun findByDeviceFile(deviceUdn: String, fileName: String): List<CoverRecord>

    /** 一次性读取全部封面索引，供启动快照在内存中查找，避免逐条 SQLite 查询。 */
    fun all(): List<CoverRecord>

    /** 一次性读取全部失败记录，供启动快照在内存中判断自动重试冷却。 */
    fun failures(): List<CoverFailure>

    /** 原子写入索引并清除失败记录；当前记录版本不等于 [expectedVersion] 时拒绝写入并返回 false。 */
    fun replace(record: CoverRecord, expectedVersion: Int?): Boolean

    fun delete(mediaKey: String)
    fun failure(mediaKey: String): CoverFailure?
    fun recordFailure(failure: CoverFailure)
    fun clearFailure(mediaKey: String)

    /** 删除累计失败次数达到阈值的退避记录；只用于长期无匹配的封面，不影响已保存封面。 */
    fun deleteFailuresAtLeast(attempts: Int): Int
}

class SqliteCoverIndex(private val db: SQLiteDatabase) : CoverIndex {

    override fun find(mediaKey: String): CoverRecord? =
        db.query(
            MediaSchema.TABLE_COVERS,
            COLUMNS,
            "media_key = ?",
            arrayOf(mediaKey),
            null,
            null,
            null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toRecord() else null }

    override fun findByDeviceFile(deviceUdn: String, fileName: String): List<CoverRecord> =
        db.query(
            MediaSchema.TABLE_COVERS,
            COLUMNS,
            "device_udn = ? AND media_file_name = ?",
            arrayOf(deviceUdn, fileName),
            null,
            null,
            null,
        ).use { cursor ->
            val result = ArrayList<CoverRecord>(2)
            while (cursor.moveToNext()) result += cursor.toRecord()
            result
        }

    override fun all(): List<CoverRecord> =
        db.query(
            MediaSchema.TABLE_COVERS,
            COLUMNS,
            null,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toRecord())
            }
        }

    override fun failures(): List<CoverFailure> =
        db.query(
            MediaSchema.TABLE_COVER_FAILURES,
            arrayOf("media_key", "failed_at", "attempts", "last_reason"),
            null,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        CoverFailure(
                            mediaKey = cursor.getString(0),
                            failedAt = cursor.getLong(1),
                            attempts = cursor.getInt(2),
                            lastReason = if (cursor.isNull(3)) null else cursor.getString(3),
                        ),
                    )
                }
            }
        }

    /** 另查主键对应记录：用于识别同一 ObjectID 指向不同内容的冲突。 */
    fun findForIdentity(mediaKey: String, deviceUdn: String, fileName: String): List<CoverRecord> {
        val result = LinkedHashMap<String, CoverRecord>()
        find(mediaKey)?.let { result[it.mediaKey] = it }
        findByDeviceFile(deviceUdn, fileName).forEach { result[it.mediaKey] = it }
        return result.values.toList()
    }

    override fun replace(record: CoverRecord, expectedVersion: Int?): Boolean {
        db.beginTransaction()
        try {
            val current = find(record.mediaKey)
            val currentVersion = current?.version ?: 0
            if (expectedVersion != null && currentVersion != expectedVersion) {
                return false
            }
            val values = ContentValues().apply {
                put("media_key", record.mediaKey)
                put("file_name", record.fileName)
                put("source", record.source.name)
                put("version", record.version)
                put("updated_at", record.updatedAt)
                if (record.samplePositionMs != null) put("sample_position_ms", record.samplePositionMs) else putNull("sample_position_ms")
                put("device_udn", record.identity.deviceUdn)
                put("object_id", record.identity.objectId)
                put("dir_path", record.identity.dirPath)
                put("media_file_name", record.identity.fileName)
                if (record.identity.sizeBytes != null) put("size_bytes", record.identity.sizeBytes) else putNull("size_bytes")
                if (record.identity.durationMs != null) put("duration_ms", record.identity.durationMs) else putNull("duration_ms")
                put("width", record.width)
                put("height", record.height)
                if (record.landscapeFileName != null) put("landscape_file_name", record.landscapeFileName) else putNull("landscape_file_name")
                if (record.frameSignature != null) put("frame_signature", record.frameSignature) else putNull("frame_signature")
            }
            db.insertWithOnConflict(MediaSchema.TABLE_COVERS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.delete(MediaSchema.TABLE_COVER_FAILURES, "media_key = ?", arrayOf(record.mediaKey))
            db.setTransactionSuccessful()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            db.endTransaction()
        }
    }

    override fun delete(mediaKey: String) {
        db.delete(MediaSchema.TABLE_COVERS, "media_key = ?", arrayOf(mediaKey))
    }

    override fun failure(mediaKey: String): CoverFailure? =
        db.query(
            MediaSchema.TABLE_COVER_FAILURES,
            arrayOf("media_key", "failed_at", "attempts", "last_reason"),
            "media_key = ?",
            arrayOf(mediaKey),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            CoverFailure(
                mediaKey = cursor.getString(0),
                failedAt = cursor.getLong(1),
                attempts = cursor.getInt(2),
                lastReason = if (cursor.isNull(3)) null else cursor.getString(3),
            )
        }

    override fun recordFailure(failure: CoverFailure) {
        val values = ContentValues().apply {
            put("media_key", failure.mediaKey)
            put("failed_at", failure.failedAt)
            put("attempts", failure.attempts)
            put("last_reason", failure.lastReason)
        }
        db.insertWithOnConflict(MediaSchema.TABLE_COVER_FAILURES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun clearFailure(mediaKey: String) {
        db.delete(MediaSchema.TABLE_COVER_FAILURES, "media_key = ?", arrayOf(mediaKey))
    }

    override fun deleteFailuresAtLeast(attempts: Int): Int =
        db.delete(MediaSchema.TABLE_COVER_FAILURES, "attempts >= ?", arrayOf(attempts.toString()))

    private fun android.database.Cursor.toRecord(): CoverRecord {
        val source = CoverSource.fromName(getString(2)) ?: CoverSource.VIDEO_FRAME
        return CoverRecord(
            mediaKey = getString(0),
            fileName = getString(1),
            source = source,
            version = getInt(3),
            updatedAt = getLong(4),
            samplePositionMs = if (isNull(5)) null else getLong(5),
            identity = CoverIdentity(
                deviceUdn = getString(6).orEmpty(),
                objectId = getString(7).orEmpty(),
                dirPath = if (isNull(8)) null else getString(8),
                fileName = if (isNull(9)) null else getString(9),
                sizeBytes = if (isNull(10)) null else getLong(10),
                durationMs = if (isNull(11)) null else getLong(11),
            ),
            width = getInt(12),
            height = getInt(13),
            landscapeFileName = if (isNull(14)) null else getString(14),
            frameSignature = if (isNull(15)) null else getLong(15),
        )
    }

    private companion object {
        val COLUMNS = arrayOf(
            "media_key", "file_name", "source", "version", "updated_at", "sample_position_ms",
            "device_udn", "object_id", "dir_path", "media_file_name", "size_bytes", "duration_ms",
            "width", "height", "landscape_file_name", "frame_signature",
        )
    }
}
