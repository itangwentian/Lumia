package com.dlna.tvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaOrphanPolicyTest {

    private var nextId = 1L

    private fun media(objectId: String, parentId: String, isContainer: Boolean = false) = StoredMedia(
        id = nextId++,
        deviceId = 1,
        objectId = objectId,
        parentId = parentId,
        title = objectId,
        isContainer = isContainer,
        upnpClass = if (isContainer) "object.container.storageFolder" else "object.item.videoItem",
        date = null,
        durationMs = null,
        resolution = null,
        sizeBytes = null,
        resourceUrl = if (isContainer) null else "http://192.168.1.10/media/$objectId.mp4",
        albumArtUrl = null,
        scanGeneration = 1,
    )

    @Test
    fun `可达目录树与根目录影片全部保留`() {
        val entries = listOf(
            media("root-video", "0"),
            media("folder", "0", isContainer = true),
            media("sub", "folder", isContainer = true),
            media("movie", "sub"),
        )

        assertTrue(MediaOrphanPolicy.orphanObjectIds(entries).isEmpty())
    }

    @Test
    fun `父容器已不存在的旧代次影片判定为残留`() {
        val entries = listOf(
            media("adult", "0", isContainer = true),
            media("adult-video", "adult"),
            media("stale-video", "2\$15\$0\$8"),
        )

        assertEquals(setOf("stale-video"), MediaOrphanPolicy.orphanObjectIds(entries))
    }

    @Test
    fun `父 id 被复用成普通影片时其下条目判定为残留`() {
        val entries = listOf(
            media("movies", "0", isContainer = true),
            media("64\$0\$10", "movies"),
            media("64\$0\$10\$5", "64\$0\$10"),
        )

        assertEquals(setOf("64\$0\$10\$5"), MediaOrphanPolicy.orphanObjectIds(entries))
    }

    @Test
    fun `失效容器及其整棵子树一并判定为残留`() {
        val entries = listOf(
            media("adult", "0", isContainer = true),
            media("movie", "adult"),
            media("old-folder", "gone-folder", isContainer = true),
            media("old-sub", "old-folder", isContainer = true),
            media("old-video", "old-sub"),
        )

        assertEquals(
            setOf("old-folder", "old-sub", "old-video"),
            MediaOrphanPolicy.orphanObjectIds(entries),
        )
    }
}
