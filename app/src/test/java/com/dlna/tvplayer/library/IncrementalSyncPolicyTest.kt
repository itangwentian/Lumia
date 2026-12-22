package com.dlna.tvplayer.library

import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.dlna.DidlEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncrementalSyncPolicyTest {

    private fun container(childCount: Int?) = DidlEntry(
        objectId = "dir",
        parentId = "0",
        title = "目录",
        isContainer = true,
        upnpClass = "object.container.storageFolder",
        date = null,
        albumArtUri = null,
        resources = emptyList(),
        childCount = childCount,
    )

    private fun video() = DidlEntry(
        objectId = "v1",
        parentId = "0",
        title = "影片",
        isContainer = false,
        upnpClass = "object.item.videoItem",
        date = null,
        albumArtUri = null,
        resources = emptyList(),
        childCount = null,
    )

    private fun cachedContainer(childCount: Int?) = StoredMedia(
        id = 1,
        deviceId = 1,
        objectId = "dir",
        parentId = "0",
        title = "目录",
        isContainer = true,
        upnpClass = "object.container.storageFolder",
        date = null,
        durationMs = null,
        resolution = null,
        sizeBytes = null,
        resourceUrl = null,
        albumArtUrl = null,
        scanGeneration = 1,
        childCount = childCount,
    )

    @Test
    fun `缓存中没有的新目录需要下钻`() {
        assertTrue(IncrementalSyncPolicy.shouldDescend(container(2), null, false))
    }

    @Test
    fun `childCount 不变且已有缓存子项时跳过子目录`() {
        assertFalse(IncrementalSyncPolicy.shouldDescend(container(5), cachedContainer(5), true))
    }

    @Test
    fun `childCount 变化时需要重新下钻`() {
        assertTrue(IncrementalSyncPolicy.shouldDescend(container(6), cachedContainer(5), true))
    }

    @Test
    fun `任意一侧缺少 childCount 时保守下钻`() {
        assertTrue(IncrementalSyncPolicy.shouldDescend(container(null), cachedContainer(5), true))
        assertTrue(IncrementalSyncPolicy.shouldDescend(container(5), cachedContainer(null), true))
    }

    @Test
    fun `childCount 相同但缓存没有子项时需要补扫`() {
        assertTrue(IncrementalSyncPolicy.shouldDescend(container(5), cachedContainer(5), false))
    }

    @Test
    fun `空目录指纹一致时无需重复浏览`() {
        assertFalse(IncrementalSyncPolicy.shouldDescend(container(0), cachedContainer(0), false))
    }

    @Test
    fun `视频条目不作为目录下钻`() {
        assertFalse(IncrementalSyncPolicy.shouldDescend(video(), null, false))
    }
}
