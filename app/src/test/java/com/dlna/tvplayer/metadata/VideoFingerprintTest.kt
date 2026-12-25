package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.ui.home.CoverQuery
import org.junit.Assert.*
import org.junit.Test

class VideoFingerprintTest {
    @Test fun littleEndianFirstAndLastBlocksOnly() {
        val size = 0x100000000L
        val offsets = mutableListOf<Long>()
        val hash = VideoFingerprint.compute(size) { offset ->
            offsets += offset
            ByteArray(65536).also { it[0] = 1; it[1] = 2 }
        }
        assertEquals(listOf(0L, size - 65536), offsets)
        assertEquals("0000000100000402", hash)
        assertNull(VideoFingerprint.compute(size) { ByteArray(1) })
        assertNull(VideoFingerprint.compute(1) { error("too short") })
    }

    @Test fun repeatedNamesAreSeparatedWithinAdultDirectory() {
        val videos = (1L..4L).map { id ->
            StoredMedia(id, 1L, id.toString(), "p", "Repeated", false, null, null,
                2000L, null, id * 1000000L, null, null, 0L)
        }
        val resolver = AdultNameResolver()
        val items = resolver.prepare(videos) { it.id != 4L }
        assertEquals(videos.last(), items.last())
        val requests = items.take(3).map { requireNotNull(CoverQuery.fromTitle(it.title, adult = true)) }
        assertTrue(requests.all { it.fingerprintOnly })
        assertEquals(3, requests.distinctBy { it.cacheKey }.size)
        assertEquals(videos, resolver.prepare(items) { false })
    }
}
