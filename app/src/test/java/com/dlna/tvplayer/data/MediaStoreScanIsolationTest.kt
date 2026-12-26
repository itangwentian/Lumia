package com.dlna.tvplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.dlna.tvplayer.cover.SqliteCoverIndex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaStoreScanIsolationTest {

    private lateinit var context: Context
    private var database: MediaDatabase? = null
    private lateinit var db: SQLiteDatabase

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @After
    fun tearDown() {
        database?.close()
    }

    @Test
    fun `重扫删除媒体条目后封面索引与封面文件保持不变`() {
        val helper = MediaDatabase(context)
        database = helper
        db = helper.writableDatabase
        val deviceId = seedDevice()
        seedMedia(deviceId, objectId = "dir1", parentId = "0", title = "电影目录", isContainer = true)
        seedMedia(deviceId, objectId = "v1", parentId = "dir1", title = "影片一", isContainer = false)
        seedMedia(deviceId, objectId = "orphan", parentId = "missing-dir", title = "孤儿影片", isContainer = false)
        seedCover(mediaKey = "url:http://host/v1.mkv", fileName = "v1.jpg")
        val coverFile = File(context.filesDir, "covers/v1.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val store = MediaStore(db)
        val before = countRows(MediaSchema.TABLE_COVERS)

        store.deleteRemoved(deviceId, listOf(RemovedMedia(parentId = "dir1", objectId = "v1")))
        store.deleteOrphans(deviceId)

        assertEquals(1, countRows(MediaSchema.TABLE_MEDIA))
        assertEquals(before, countRows(MediaSchema.TABLE_COVERS))
        assertTrue(SqliteCoverIndex(db).find("url:http://host/v1.mkv") != null)
        assertTrue(coverFile.isFile)
        assertEquals(3, coverFile.length())
    }

    @Test
    fun `v8 升级到当前版本新增计数表与横版封面字段且既有封面数据不受影响`() {
        val helper = MediaDatabase(context)
        database = helper
        val upgraded = helper.writableDatabase
        db = upgraded
        // 模拟 v8 状态：封面表尚无 v10 的横版图与整帧签名字段，也不存在未命中计数表。
        upgraded.execSQL("DROP TABLE IF EXISTS ${MediaSchema.TABLE_CACHE_MISSES}")
        upgraded.execSQL("DROP TABLE IF EXISTS ${MediaSchema.TABLE_COVERS}")
        upgraded.execSQL(
            """
            CREATE TABLE ${MediaSchema.TABLE_COVERS} (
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
                height INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        upgraded.execSQL(
            "CREATE INDEX idx_covers_device_file ON ${MediaSchema.TABLE_COVERS}(device_udn, media_file_name)",
        )
        seedCover(mediaKey = "url:http://host/v1.mkv", fileName = "v1.jpg")
        upgraded.insertOrThrow(
            MediaSchema.TABLE_COVER_FAILURES,
            null,
            ContentValues().apply {
                put("media_key", "url:http://host/v2.mkv")
                put("failed_at", 11L)
                put("attempts", 2)
            },
        )

        helper.onUpgrade(upgraded, 8, MediaSchema.VERSION)

        assertEquals(1, countRows(MediaSchema.TABLE_COVERS))
        assertEquals(1, countRows(MediaSchema.TABLE_COVER_FAILURES))
        val tableExists = upgraded.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(MediaSchema.TABLE_CACHE_MISSES),
        ).use { cursor -> cursor.moveToFirst() }
        assertTrue(tableExists)
        assertEquals(0, countRows(MediaSchema.TABLE_CACHE_MISSES))
        val coverColumns = tableColumns(MediaSchema.TABLE_COVERS)
        assertTrue("landscape_file_name" in coverColumns)
        assertTrue("frame_signature" in coverColumns)
    }

    private fun tableColumns(table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }

    private fun seedDevice(): Long {
        val values = ContentValues().apply {
            put("udn", "uuid:test-device")
            put("friendly_name", "测试设备")
            put("description_url", "http://192.168.1.2/desc.xml")
            put("control_url", "http://192.168.1.2/ctrl")
            put("last_seen_at", 1L)
        }
        return db.insertOrThrow(MediaSchema.TABLE_DEVICES, null, values)
    }

    private fun seedMedia(
        deviceId: Long,
        objectId: String,
        parentId: String,
        title: String,
        isContainer: Boolean,
        generation: Long = 1L,
    ) {
        val values = ContentValues().apply {
            put("device_id", deviceId)
            put("object_id", objectId)
            put("parent_id", parentId)
            put("title", title)
            put("is_container", if (isContainer) 1 else 0)
            put("scan_generation", generation)
        }
        db.insertOrThrow(MediaSchema.TABLE_MEDIA, null, values)
    }

    private fun seedCover(mediaKey: String, fileName: String) {
        val values = ContentValues().apply {
            put("media_key", mediaKey)
            put("file_name", fileName)
            put("source", "ONLINE_METADATA")
            put("version", 1)
            put("updated_at", 10L)
            put("width", 300)
            put("height", 450)
        }
        db.insertOrThrow(MediaSchema.TABLE_COVERS, null, values)
    }

    private fun countRows(table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
}
