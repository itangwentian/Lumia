package com.dlna.tvplayer.ui.detail

import com.dlna.tvplayer.BuildConfig
import com.dlna.tvplayer.data.StoredMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PosterScreensaverPolicyTest {

    @Test
    fun `无操作与切换间隔符合预期`() {
        assertEquals(
            BuildConfig.POSTER_SCREENSAVER_IDLE_TIMEOUT_MS,
            PosterScreensaverPolicy.IDLE_TIMEOUT_MS,
        )
        assertEquals(
            BuildConfig.POSTER_SCREENSAVER_SWITCH_INTERVAL_MS,
            PosterScreensaverPolicy.SWITCH_INTERVAL_MS,
        )
        assertTrue(PosterScreensaverPolicy.IDLE_TIMEOUT_MS > PosterScreensaverPolicy.SWITCH_INTERVAL_MS)
    }

    @Test
    fun `同分组不足两部时不切换`() {
        val picker = PosterScreensaverPolicy.Picker(Random(1))
        assertNull(picker.next(emptyList(), 1L))
        assertNull(picker.next(listOf(media(1L)), 1L))
    }

    @Test
    fun `整组随机轮换且不重复当前影片`() {
        val candidates = listOf(media(1L), media(2L), media(3L), media(4L))
        val picker = PosterScreensaverPolicy.Picker(Random(7))
        picker.reset(listOf(1L))

        var currentId = 1L
        val firstRound = mutableListOf<Long>()
        repeat(3) {
            val next = picker.next(candidates, currentId)
            assertNotNull(next)
            val id = next!!.id
            assertTrue(id != currentId)
            firstRound += id
            currentId = id
        }
        // 第一轮展示完除初始影片外的全部影片，不重复。
        assertEquals(setOf(2L, 3L, 4L), firstRound.toSet())

        // 第一轮结束后重新轮换，仍不会停留在当前影片。
        val secondRound = picker.next(candidates, currentId)
        assertNotNull(secondRound)
        assertTrue(secondRound!!.id != currentId)
    }

    @Test
    fun `只排除当前影片时按随机顺序选择`() {
        val candidates = listOf(media(10L), media(11L))
        val picker = PosterScreensaverPolicy.Picker(Random(3))
        repeat(5) {
            val next = picker.next(candidates, 10L)
            assertEquals(11L, next?.id)
        }
    }

    private fun media(id: Long): StoredMedia = StoredMedia(
        id = id,
        deviceId = 1L,
        objectId = "obj-$id",
        parentId = "dir",
        title = "movie-$id",
        isContainer = false,
        upnpClass = "object.item.videoItem",
        date = null,
        durationMs = null,
        resolution = null,
        sizeBytes = null,
        resourceUrl = "http://example.com/$id.mp4",
        albumArtUrl = null,
        scanGeneration = 1L,
    )
}
