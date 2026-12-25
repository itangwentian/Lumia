package com.dlna.tvplayer.cover

import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.data.directoryKey
import com.dlna.tvplayer.ui.home.shouldRecaptureFrameCover
import org.junit.Assert.*
import org.junit.Test

class CoverDirectoryTest {
    @Test fun nestedDirectoryUsesQualifiedParentKeysOnce() {
        val media = StoredMedia(
            id = 1, deviceId = 7, objectId = "video", parentId = "leaf", title = "test",
            isContainer = false, upnpClass = null, date = null, durationMs = null,
            resolution = null, sizeBytes = null, resourceUrl = null, albumArtUrl = null, scanGeneration = 0,
        )
        fun key(id: String) = directoryKey(media.deviceId, id)
        val titles = mapOf(key("leaf") to "Films", key("parent") to " Adult ", key("top") to "Video")
        val parents = mapOf(key("leaf") to key("parent"), key("parent") to key("top"), key("top") to key("0"))
        val cache = mutableMapOf<String, String?>()
        val identity = requireNotNull(CoverTargets.identityOf(media, "server", titles, parents, cache))
        assertEquals("/Video/Adult/Films", identity.dirPath)
        assertTrue(identity.isAdult)
        assertEquals(identity.dirPath, CoverTargets.dirPathOf(media, titles, parents, cache))
        assertFalse(requireNotNull(CoverTargets.identityOf(media, "server", titles, emptyMap())).isAdult)
    }

    @Test fun adultWithoutCoverOrWithFrameCoverFallsBackToRecapture() {
        assertTrue(shouldRecaptureFrameCover(currentSource = null))
        assertTrue(shouldRecaptureFrameCover(currentSource = CoverSource.VIDEO_FRAME))
        assertFalse(shouldRecaptureFrameCover(currentSource = CoverSource.ONLINE_METADATA))
        assertFalse(shouldRecaptureFrameCover(currentSource = CoverSource.EMBEDDED))
    }
}
