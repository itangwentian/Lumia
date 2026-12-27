package com.dlna.tvplayer.subtitle

import android.content.Context
import com.dlna.tvplayer.data.MediaDatabase
import com.dlna.tvplayer.data.SubtitleBinding
import com.dlna.tvplayer.data.SubtitleStore
import com.dlna.tvplayer.settings.AppSettings
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class SubtitleRepositoryCacheTest {

    private lateinit var context: Context
    private var database: MediaDatabase? = null
    private lateinit var store: SubtitleStore
    private lateinit var repository: SubtitleRepository
    private val subtitleRoot: File get() = File(context.filesDir, "subtitles")

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val helper = MediaDatabase(context)
        database = helper
        store = SubtitleStore(helper.writableDatabase)
        File(context.filesDir, "subtitles").deleteRecursively()
        repository = SubtitleRepository(
            context = context,
            subtitleStore = store,
            settings = AppSettings(context),
            mediaKeyResolver = { mediaId ->
                when (mediaId) {
                    // 媒体行 10 已不存在：解析器退回 id: 键
                    10L -> "id:10"
                    // 媒体行 42、43 指向同一份资源地址（object_id 漂移产生的重复行）
                    42L, 43L -> "url:http://host/video/10.mp4"
                    else -> "url:http://host/video/$mediaId.mp4"
                }
            },
        )
    }

    @After
    fun tearDown() {
        database?.close()
        subtitleRoot.deleteRecursively()
    }

    private fun seedFile(
        mediaId: Long,
        name: String,
        sizeBytes: Long,
        modifiedAt: Long,
        url: String = "http://host/video/$mediaId.mp4",
    ): SubtitleBinding {
        val dir = File(subtitleRoot, "dir-$mediaId").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(ByteArray(sizeBytes.toInt()) { 1 })
        file.setLastModified(modifiedAt)
        val binding = SubtitleBinding(
            mediaKey = "url:$url",
            mediaId = mediaId,
            provider = "opensubtitles",
            subtitleFileId = "file-$mediaId",
            language = "zh-cn",
            displayName = name,
            storagePath = file.absolutePath,
            offsetMs = 0L,
            enabled = true,
            updatedAt = modifiedAt,
        )
        store.save(binding)
        return binding
    }

    private fun seedLegacyIdFile(mediaId: Long, name: String, sizeBytes: Long, modifiedAt: Long): SubtitleBinding {
        val dir = File(subtitleRoot, "dir-id-$mediaId").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(ByteArray(sizeBytes.toInt()) { 1 })
        file.setLastModified(modifiedAt)
        val binding = SubtitleBinding(
            mediaKey = "id:$mediaId",
            mediaId = mediaId,
            provider = "opensubtitles",
            subtitleFileId = "file-$mediaId",
            language = "zh-cn",
            displayName = name,
            storagePath = file.absolutePath,
            offsetMs = 0L,
            enabled = true,
            updatedAt = modifiedAt,
        )
        store.save(binding)
        return binding
    }

    @Test
    fun `缓存超限时先回收最旧的未绑定文件并保留绑定文件`() = runTest {
        repository.setCacheLimitBytesForTest(1000L)
        val bound = seedFile(1L, "bound.srt", 400L, modifiedAt = 10L)
        val boundFile = File(bound.storagePath!!)
        val orphanDir = File(subtitleRoot, "orphan").apply { mkdirs() }
        val orphan = File(orphanDir, "orphan.srt").apply { writeBytes(ByteArray(800) { 1 }) }

        repository.pruneCache(currentMediaId = 99L)

        // 800 字节的游离文件被优先回收，绑定的字幕文件保留
        assertFalse(orphan.exists())
        assertTrue(boundFile.isFile)
        assertNotNull(store.find(1L, "http://host/video/1.mp4"))
    }

    @Test
    fun `仍需回收时删除最旧的已绑定文件并同步删除其绑定`() = runTest {
        repository.setCacheLimitBytesForTest(600L)
        val oldest = seedFile(1L, "oldest.srt", 400L, modifiedAt = 10L)
        val newer = seedFile(2L, "newer.srt", 400L, modifiedAt = 20L)

        repository.pruneCache(currentMediaId = 99L)

        assertFalse(File(oldest.storagePath!!).exists())
        assertTrue(File(newer.storagePath!!).isFile)
        // 绑定与文件保持一致：不留指向已删除文件的悬空绑定
        assertNull(store.find(1L, "http://host/video/1.mp4"))
        assertNotNull(store.find(2L, "http://host/video/2.mp4"))
    }

    @Test
    fun `正在播放影片的字幕目录不参与回收`() = runTest {
        repository.setCacheLimitBytesForTest(1L)
        // 正在播放的影片绑定缺失（如刚清理过），但重搜后落盘在当前影片目录里的字幕文件仍受保护
        val dir = releaseDir(101L).apply { mkdirs() }
        val file = File(dir, "searching.srt").apply { writeBytes(ByteArray(500) { 1 }) }

        repository.pruneCache(currentMediaId = 101L)

        assertTrue(file.isFile)
        assertEquals(500L, file.length())
    }

    @Test
    fun `正在播放影片的绑定文件不参与回收`() = runTest {
        repository.setCacheLimitBytesForTest(1L)
        // 正在播放影片绑定的字幕文件落在它自己的目录里，回收时必须保留；
        // 目录名按解析器结果命名（与旧版行为一致）。
        val boundDir = releaseDir(42L, "url:http://host/video/42.mp4").apply { mkdirs() }
        val boundFile = File(boundDir, "bound.srt").apply { writeBytes(ByteArray(500) { 1 }) }
        seedBinding(42L, boundFile, "http://host/video/42.mp4")

        repository.pruneCache(currentMediaId = 42L)

        assertTrue(boundFile.isFile)
        assertEquals(500L, boundFile.length())
        assertNotNull(store.find(42L, "http://host/video/42.mp4"))
    }

    @Test
    fun `旧 id 键绑定对应的文件被回收时同步清理其绑定`() = runTest {
        repository.setCacheLimitBytesForTest(100L)
        val legacy = seedLegacyIdFile(5L, "legacy.srt", 400L, modifiedAt = 10L)
        val file = File(legacy.storagePath!!)

        repository.pruneCache(currentMediaId = 99L)

        assertFalse(file.exists())
        assertNull(store.find(5L, null))
    }

    @Test
    fun `清理全部缓存时同时清空绑定`() = runTest {
        seedFile(1L, "a.srt", 10L, modifiedAt = 10L)
        seedFile(2L, "b.srt", 10L, modifiedAt = 20L)

        repository.clearCache()

        assertTrue(subtitleRoot.listFiles().orEmpty().isEmpty())
        assertTrue(store.storagePaths().isEmpty())
        assertNull(store.find(1L, "http://host/video/1.mp4"))
    }

    @Test
    fun `同一媒体行重新下载时旧 id 键绑定升级为资源地址键`() = runTest {
        // 旧版本写入了 id: 键（媒体行当时缺失，没有资源地址列）
        store.save(
            SubtitleBinding(
                mediaKey = "id:77",
                mediaId = 77L,
                provider = "opensubtitles",
                subtitleFileId = "legacy",
                language = "zh-cn",
                displayName = "旧字幕.srt",
                storagePath = "/files/old.srt",
                offsetMs = 0L,
                enabled = false,
                updatedAt = 50L,
            ),
        )

        assertEquals("url:http://host/video/77.mp4", repository.resolveKeyForTest(77L))
    }

    @Test
    fun `重复媒体行按同一地址下载时沿用已有的稳定资源地址键`() {
        // 旧版本在媒体行缺失时写入了 id: 键；同一地址此后由媒体行 42 写入了 url: 键
        store.save(
            SubtitleBinding(
                mediaKey = "id:10",
                mediaId = 10L,
                provider = "opensubtitles",
                subtitleFileId = "legacy",
                language = "zh-cn",
                displayName = "旧字幕.srt",
                storagePath = "/files/old.srt",
                offsetMs = 0L,
                enabled = true,
                updatedAt = 50L,
            ),
        )
        store.save(
            SubtitleBinding(
                mediaKey = "url:http://host/video/10.mp4",
                mediaId = 42L,
                provider = "opensubtitles",
                subtitleFileId = "new",
                language = "zh-cn",
                displayName = "新字幕.srt",
                storagePath = "/files/new.srt",
                offsetMs = 0L,
                enabled = true,
                updatedAt = 200L,
            ),
        )

        // 媒体行 43 指向同一地址（重复目录树产生的新行）
        assertEquals("url:http://host/video/10.mp4", repository.resolveKeyForTest(43L))
    }

    @Test
    fun `资源地址已知且没有旧绑定时使用资源地址键`() {
        assertEquals("url:http://host/video/11.mp4", repository.resolveKeyForTest(11L))
    }

    private fun seedBinding(mediaId: Long, file: File, url: String) {
        store.save(
            SubtitleBinding(
                mediaKey = "url:$url",
                mediaId = mediaId,
                provider = "opensubtitles",
                subtitleFileId = "file-$mediaId",
                language = "zh-cn",
                displayName = file.name,
                storagePath = file.absolutePath,
                offsetMs = 0L,
                enabled = true,
                updatedAt = 1L,
            ),
        )
    }

    /** 与 [SubtitleRepository] 目录命名规则一致：`subtitles/<sha256(mediaKey)>`。 */
    private fun releaseDir(mediaId: Long, mediaKey: String = "url:http://host/video/$mediaId.mp4"): File =
        File(subtitleRoot, keyDirectoryName(mediaKey))

    private fun keyDirectoryName(mediaKey: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(mediaKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
