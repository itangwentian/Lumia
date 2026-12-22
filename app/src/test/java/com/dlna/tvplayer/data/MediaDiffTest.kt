package com.dlna.tvplayer.data

import com.dlna.tvplayer.dlna.DidlEntry
import com.dlna.tvplayer.dlna.DidlResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDiffTest {

    private fun entry(
        objectId: String,
        title: String = "影片 $objectId",
        isContainer: Boolean = false,
        childCount: Int? = null,
        size: Long? = 1000L,
    ) = DidlEntry(
        objectId = objectId,
        parentId = "0",
        title = title,
        isContainer = isContainer,
        upnpClass = if (isContainer) "object.container.storageFolder" else "object.item.videoItem",
        date = "2026-01-01",
        albumArtUri = null,
        resources = if (isContainer) {
            emptyList()
        } else {
            listOf(
                DidlResource(
                    url = "http://192.168.1.10/media/$objectId.mp4",
                    protocolInfo = "http-get:*:video/mp4:*",
                    durationMs = 600_000L,
                    sizeBytes = size,
                    resolution = "1920x1080",
                    bitrate = null,
                ),
            )
        },
        childCount = childCount,
    )

    private fun cached(
        objectId: String,
        title: String = "影片 $objectId",
        isContainer: Boolean = false,
        childCount: Int? = null,
        size: Long? = 1000L,
        parentId: String = "0",
    ) = StoredMedia(
        id = 1,
        deviceId = 1,
        objectId = objectId,
        parentId = parentId,
        title = title,
        isContainer = isContainer,
        upnpClass = if (isContainer) "object.container.storageFolder" else "object.item.videoItem",
        date = "2026-01-01",
        durationMs = if (isContainer) null else 600_000L,
        resolution = if (isContainer) null else "1920x1080",
        sizeBytes = if (isContainer) null else size,
        resourceUrl = if (isContainer) null else "http://192.168.1.10/media/$objectId.mp4",
        albumArtUrl = null,
        scanGeneration = 1,
        childCount = childCount,
    )

    @Test
    fun `完全一致的缓存不产生任何写入`() {
        val existing = mapOf("1" to cached("1"), "dir" to cached("dir", isContainer = true, childCount = 3))
        val diff = MediaDiffer.diff(
            existing = existing,
            entries = listOf(entry("1"), entry("dir", isContainer = true, childCount = 3)),
            parentId = "0",
        )
        assertFalse(diff.hasChanges)
        assertEquals(2, diff.unchanged)
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.updated.isEmpty())
        assertTrue(diff.removedObjectIds.isEmpty())
    }

    @Test
    fun `只标记新增变化和消失的条目`() {
        val existing = mapOf(
            "same" to cached("same"),
            "changed" to cached("changed", title = "旧标题"),
            "gone" to cached("gone"),
        )
        val diff = MediaDiffer.diff(
            existing = existing,
            entries = listOf(
                entry("same"),
                entry("changed", title = "新标题"),
                entry("new"),
            ),
            parentId = "0",
        )
        assertEquals(1, diff.unchanged)
        assertEquals(listOf("new"), diff.added.map { it.objectId })
        assertEquals(listOf("changed"), diff.updated.map { it.objectId })
        assertEquals(setOf("gone"), diff.removedObjectIds)
        assertTrue(diff.hasChanges)
    }

    @Test
    fun `目录 childCount 变化会被识别为变化项`() {
        val existing = mapOf("dir" to cached("dir", isContainer = true, childCount = 3))
        val diff = MediaDiffer.diff(
            existing = existing,
            entries = listOf(entry("dir", isContainer = true, childCount = 4)),
            parentId = "0",
        )
        assertEquals(listOf("dir"), diff.updated.map { it.objectId })
        assertEquals(4, diff.updated.single().childCount)
    }

    @Test
    fun `条目移动到新目录会被识别为变化而非删除`() {
        val existing = mapOf("moved" to cached("moved", parentId = "old"))
        val diff = MediaDiffer.diff(
            existing = existing,
            entries = listOf(entry("moved")),
            parentId = "new",
        )
        assertEquals(listOf("moved"), diff.updated.map { it.objectId })
        assertEquals("new", diff.updated.single().parentId)
        assertTrue(diff.removedObjectIds.isEmpty())
    }
}
