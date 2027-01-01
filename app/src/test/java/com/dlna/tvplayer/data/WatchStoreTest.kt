package com.dlna.tvplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.dlna.tvplayer.dlna.DlnaDevice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WatchStoreTest {

    private lateinit var context: Context
    private var database: MediaDatabase? = null
    private lateinit var db: SQLiteDatabase
    private lateinit var store: WatchStore
    private var deviceId = 0L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val helper = MediaDatabase(context)
        database = helper
        db = helper.writableDatabase
        store = WatchStore(db)
        deviceId = DeviceStore(db).upsert(
            DlnaDevice(
                udn = "uuid:test",
                friendlyName = "NAS",
                descriptionUrl = "http://192.168.1.2:8200/rootDesc.xml",
                controlUrl = "http://192.168.1.2:8200/control",
            ),
            now = 1L,
        )
    }

    @After
    fun tearDown() {
        database?.close()
    }

    private fun seedVideo(id: Long, url: String) {
        db.insertOrThrow(
            MediaSchema.TABLE_MEDIA,
            null,
            ContentValues().apply {
                put("id", id)
                put("device_id", deviceId)
                put("object_id", "obj$id")
                put("parent_id", "dir")
                put("title", "影片$id")
                put("is_container", 0)
                put("resource_url", url)
                put("scan_generation", 1L)
            },
        )
    }

    private fun urlOf(id: Long) = "http://192.168.1.2:8200/MediaItems/$id.mp4"

    @Test
    fun `看完与不足30秒的记录不会挤掉真正的继续观看历史`() {
        seedVideo(1L, urlOf(1L))
        store.save(1L, positionMs = 300_000, durationMs = 1_000_000, now = 1L, resourceUrl = urlOf(1L))

        // 模拟大量看完或短暂打开过的影片：这些记录不应把未看完的历史挤出保留名额。
        for (id in 2L..15L) {
            seedVideo(id, urlOf(id))
            store.save(id, positionMs = 1_000_000, durationMs = 1_000_000, now = id * 10L, resourceUrl = urlOf(id))
        }
        for (id in 16L..30L) {
            seedVideo(id, urlOf(id))
            store.save(id, positionMs = 5_000, durationMs = 1_000_000, now = id * 10L, resourceUrl = urlOf(id))
        }

        val items = MediaStore(db).continueWatching()
        assertTrue(items.any { it.media.id == 1L && it.watch.positionMs == 300_000L })
    }

    @Test
    fun `未完成的继续观看记录不被展示上限提前截断`() {
        for (id in 1L..12L) {
            seedVideo(id, urlOf(id))
            store.save(id, positionMs = 300_000, durationMs = 1_000_000, now = id * 10L, resourceUrl = urlOf(id))
        }

        val items = MediaStore(db).continueWatching()

        assertEquals(12, items.size)
        assertEquals((12L downTo 1L).toList(), items.map { it.media.id })
    }

    @Test
    fun `同一资源地址在重复媒体行间只保留最新一条进度`() {
        val url = urlOf(1L)
        seedVideo(1L, url)
        seedVideo(2L, url)
        store.save(1L, positionMs = 100_000, durationMs = 1_000_000, now = 1L, resourceUrl = url)
        store.save(2L, positionMs = 200_000, durationMs = 1_000_000, now = 2L, resourceUrl = url)

        val items = MediaStore(db).continueWatching()

        assertEquals(1, items.size)
        assertEquals(1L, items.single().media.id)
        assertEquals(1L, items.single().watch.mediaId)
        assertEquals(200_000L, items.single().watch.positionMs)
    }
}
