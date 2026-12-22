package com.dlna.tvplayer.dlna

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowsePagerTest {

    private fun entries(range: IntRange) = range.map { index ->
        DidlEntry(
            objectId = "id$index",
            parentId = "0",
            title = "影片 $index",
            isContainer = false,
            upnpClass = "object.item.videoItem",
            date = null,
            albumArtUri = null,
            resources = emptyList(),
            childCount = 0,
        )
    }

    @Test
    fun `TotalMatches 不可信时由空页停止`() = runBlocking {
        val loadedStarts = mutableListOf<Int>()
        val pager = BrowsePager(
            loadPage = { startIndex, count ->
                loadedStarts.add(startIndex)
                when (startIndex) {
                    0 -> BrowseResult(entries(0 until 50), 50, 0)
                    50 -> BrowseResult(entries(50 until 80), 30, 0)
                    else -> BrowseResult(emptyList(), 0, 0)
                }
            },
            pageSize = 50,
        )
        val total = pager.collect()
        assertEquals(80, total)
        assertEquals(listOf(0, 50, 80), loadedStarts)
    }

    @Test
    fun `重复页立即停止`() = runBlocking {
        val pager = BrowsePager(
            loadPage = { _, _ -> BrowseResult(entries(0 until 50), 50, 999) },
            pageSize = 50,
        )
        val total = pager.collect()
        assertEquals(50, total)
    }

    @Test
    fun `TotalMatches 生效时提前停止`() = runBlocking {
        val pager = BrowsePager(
            loadPage = { startIndex, _ ->
                when (startIndex) {
                    0 -> BrowseResult(entries(0 until 50), 50, 60)
                    else -> BrowseResult(entries(50 until 60), 10, 60)
                }
            },
            pageSize = 50,
        )
        val total = pager.collect()
        assertEquals(60, total)
    }

    @Test
    fun `页数上限防止死循环`() = runBlocking {
        var counter = 0
        val pager = BrowsePager(
            loadPage = { _, _ ->
                counter++
                BrowseResult(
                    entries(0 until 50).map { it.copy(objectId = "page$counter-${it.objectId}") },
                    50,
                    Int.MAX_VALUE,
                )
            },
            pageSize = 50,
            maxPages = 3,
        )
        assertEquals(150, pager.collect())
        assertEquals(3, counter)
    }
}
