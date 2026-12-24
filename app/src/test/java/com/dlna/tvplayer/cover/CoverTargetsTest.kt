package com.dlna.tvplayer.cover

import com.dlna.tvplayer.data.StoredMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverTargetsTest {

    private fun media() = StoredMedia(
        id = 1L,
        deviceId = 1L,
        objectId = "obj-1",
        parentId = "0",
        title = "捕风追影",
        isContainer = false,
        upnpClass = "object.item.videoItem",
        date = null,
        durationMs = 8_460_000L,
        resolution = "1920x1080",
        sizeBytes = 1024L,
        resourceUrl = "http://192.168.1.2/video.mp4",
        albumArtUrl = null,
        scanGeneration = 1L,
    )

    private fun identity() = CoverIdentity(
        deviceUdn = "uuid:device-1",
        objectId = "obj-1",
        dirPath = "/",
        fileName = "捕风追影",
        sizeBytes = 1024L,
        durationMs = 8_460_000L,
    )

    @Test
    fun `封面目标携带影片缓存键供成功匹配归零`() {
        val target = CoverTargets.targetOf(
            media = media(),
            identity = identity(),
            mediaKey = "dlna:key",
            controlUrl = "http://192.168.1.2/control",
            titleKey = "捕风追影#2025",
        )

        assertEquals("捕风追影#2025", target.titleKey)
        assertEquals("dlna:key", target.mediaKey)
    }

    @Test
    fun `封面成功时用影片缓存键通知归零`() {
        val notified = mutableListOf<String>()
        val target = CoverTargets.targetOf(media(), identity(), "dlna:key", titleKey = "捕风追影#2025")

        notifyCoverMatched(target, notified::add)
        notifyCoverMatched(target.copy(titleKey = null), notified::add)

        assertEquals(listOf("捕风追影#2025"), notified)
    }

    @Test
    fun `未提供缓存键时封面目标不携带该字段`() {
        val target = CoverTargets.targetOf(media(), identity(), "dlna:key")
        assertNull(target.titleKey)
    }
}
