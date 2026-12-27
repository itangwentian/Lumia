package com.dlna.tvplayer.data

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SubtitleStoreTest {

    private lateinit var context: Context
    private var database: MediaDatabase? = null
    private lateinit var store: SubtitleStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val helper = MediaDatabase(context)
        database = helper
        store = SubtitleStore(helper.writableDatabase)
    }

    @After
    fun tearDown() {
        database?.close()
    }

    private fun binding(
        mediaKey: String,
        mediaId: Long,
        path: String = "/files/subtitles/$mediaId.srt",
        enabled: Boolean = true,
        offsetMs: Long = 0L,
        updatedAt: Long = 100L,
        provider: String = "opensubtitles",
    ) = SubtitleBinding(
        mediaKey = mediaKey,
        mediaId = mediaId,
        provider = provider,
        subtitleFileId = "file-$mediaId",
        language = "zh-cn",
        displayName = "中文字幕.srt",
        storagePath = path,
        offsetMs = offsetMs,
        enabled = enabled,
        updatedAt = updatedAt,
    )

    @Test
    fun `媒体行重建后按资源地址仍能找到原绑定`() {
        val url = "http://192.168.1.2:8200/Resources/755.mp4"
        store.save(binding("url:$url", mediaId = 10L, path = "/files/a.srt", offsetMs = 300L))

        // 重扫后同一影片有了新的 media_id，甚至 object_id 漂移产生多条重复媒体行
        val found = store.find(mediaId = 42L, resourceUrl = url)

        assertNotNull(found)
        assertEquals("url:$url", found!!.mediaKey)
        assertEquals(10L, found.mediaId)
        assertEquals(300L, found.offsetMs)
    }

    @Test
    fun `旧 id 键绑定不再命中新下载的同一地址绑定`() {
        val url = "http://192.168.1.2:8200/Resources/755.mp4"
        // 旧版本在媒体行缺失时写入了 id: 键（没有资源地址列）
        store.save(binding("id:10", mediaId = 10L, path = "/files/old.srt", updatedAt = 50L))

        // 新的媒体行（id=42）重新下载同一地址的字幕
        store.save(binding("url:$url", mediaId = 42L, path = "/files/new.srt", updatedAt = 200L))

        val found = store.find(mediaId = 42L, resourceUrl = url)
        assertNotNull(found)
        assertEquals("url:$url", found!!.mediaKey)
        assertEquals("/files/new.srt", found.storagePath)
    }

    @Test
    fun `旧 id 键绑定带资源地址时写入新绑定会被清理`() {
        val url = "http://192.168.1.2:8200/Resources/755.mp4"
        // 旧版本下载时媒体行存在、但媒体键退化为 id: 且记录了资源地址
        storeRaw(
            mediaKey = "id:10",
            mediaId = 10L,
            resourceUrl = url,
            path = "/files/old.srt",
            updatedAt = 50L,
        )

        store.save(binding("url:$url", mediaId = 42L, path = "/files/new.srt", updatedAt = 200L))

        assertEquals(mapOf("/files/new.srt" to "url:$url"), store.storagePaths())
    }

    private fun storeRaw(
        mediaKey: String,
        mediaId: Long,
        resourceUrl: String?,
        path: String,
        updatedAt: Long,
    ) {
        val values = android.content.ContentValues().apply {
            put("media_key", mediaKey)
            put("media_id", mediaId)
            put("resource_url", resourceUrl)
            put("provider", "opensubtitles")
            put("subtitle_file_id", "file-$mediaId")
            put("language", "zh-cn")
            put("display_name", "中文字幕.srt")
            put("storage_path", path)
            put("offset_ms", 0L)
            put("enabled", 1)
            put("updated_at", updatedAt)
        }
        database!!.writableDatabase.insertWithOnConflict(
            MediaSchema.TABLE_SUBTITLES,
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Test
    fun `重复媒体行下载同一地址只保留一条绑定`() {
        val url = "http://192.168.1.2:8200/Resources/755.mp4"
        store.save(binding("url:$url", mediaId = 42L, path = "/files/a.srt", updatedAt = 100L))
        store.save(binding("url:$url", mediaId = 43L, path = "/files/b.srt", updatedAt = 200L))

        val paths = store.storagePaths()
        assertEquals(1, paths.size)
        assertEquals("/files/b.srt", paths.keys.single())
        assertEquals(url, SubtitleMediaKey.resourceUrlOf(paths.values.single()))
    }

    @Test
    fun `同一媒体行换了资源地址后新绑定清理旧地址记录`() {
        val oldUrl = "http://192.168.1.2:8200/Resources/old.mp4"
        val newUrl = "http://192.168.1.2:8200/Resources/new.mp4"
        store.save(binding("url:$oldUrl", mediaId = 42L, path = "/files/old.srt"))
        store.save(binding("url:$newUrl", mediaId = 42L, path = "/files/new.srt"))

        assertNull(store.find(mediaId = 42L, resourceUrl = oldUrl))
        assertEquals("/files/new.srt", store.find(42L, newUrl)?.storagePath)
        assertEquals(1, store.storagePaths().size)
    }

    @Test
    fun `有资源地址时不会把别的地址上的旧绑定按媒体行 id 误用`() {
        store.save(binding("url:http://host/other.mp4", mediaId = 7L, path = "/files/other.srt"))

        assertNull(store.find(mediaId = 7L, resourceUrl = "http://host/current.mp4"))
    }

    @Test
    fun `偏移与关闭按资源地址作用于对应绑定`() {
        val url = "http://192.168.1.2:8200/Resources/755.mp4"
        store.save(binding("url:$url", mediaId = 10L))

        store.updateOffset(mediaId = 42L, resourceUrl = url, offsetMs = -500L, now = 150L)
        assertEquals(-500L, store.find(42L, url)?.offsetMs)
        assertEquals(150L, store.find(10L, url)?.updatedAt)

        store.disable(mediaId = 42L, resourceUrl = url, now = 200L)
        val disabled = store.find(10L, url)
        assertEquals(false, disabled?.enabled)
        assertEquals(200L, disabled?.updatedAt)
    }

    @Test
    fun `没有资源地址的旧绑定按媒体行 id 更新`() {
        store.save(binding("id:10", mediaId = 10L))

        store.updateOffset(mediaId = 10L, resourceUrl = null, offsetMs = 800L, now = 150L)

        assertEquals(800L, store.find(mediaId = 10L, resourceUrl = null)?.offsetMs)
    }

    @Test
    fun `按资源地址批量删除绑定`() {
        store.save(binding("url:http://host/a.mp4", mediaId = 1L, path = "/files/a.srt"))
        store.save(binding("url:http://host/b.mp4", mediaId = 2L, path = "/files/b.srt"))
        store.save(binding("url:http://host/c.mp4", mediaId = 3L, path = "/files/c.srt"))

        store.deleteByResourceUrls(listOf("http://host/a.mp4", "http://host/b.mp4", "http://host/missing.mp4"))

        assertEquals(mapOf("/files/c.srt" to "url:http://host/c.mp4"), store.storagePaths())
    }

    @Test
    fun `按媒体行 id 批量删除绑定`() {
        store.save(binding("id:1", mediaId = 1L, path = "/files/a.srt"))
        store.save(binding("id:2", mediaId = 2L, path = "/files/b.srt"))

        store.deleteByMediaIds(listOf(1L, 999L))

        assertEquals(mapOf("/files/b.srt" to "id:2"), store.storagePaths())
    }

    @Test
    fun `清空后不残留任何绑定`() {
        store.save(binding("url:http://host/a.mp4", mediaId = 1L, path = "/files/a.srt"))
        store.save(binding("url:http://host/b.mp4", mediaId = 2L, path = "/files/b.srt"))

        store.clear()

        assertTrue(store.storagePaths().isEmpty())
        assertNull(store.find(1L, "http://host/a.mp4"))
    }

    @Test
    fun `没有资源地址的绑定写入时清理同一媒体行的旧键`() {
        store.save(binding("id:10", mediaId = 10L, path = "/files/old.srt", updatedAt = 50L))
        store.save(binding("id:10", mediaId = 10L, path = "/files/new.srt", updatedAt = 100L))

        assertEquals(mapOf("/files/new.srt" to "id:10"), store.storagePaths())
    }
}
