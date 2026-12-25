package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.cover.CoverIdentity
import com.dlna.tvplayer.cover.isAdult
import com.dlna.tvplayer.ui.home.CoverQuery
import com.dlna.tvplayer.ui.home.CoverRequest
import org.junit.Assert.*
import org.junit.Test

class ThePornDbTest {
    @Test fun javCodeMatchesExternalIdWithoutSynopsis() {
        val request = requireNotNull(CoverQuery.fromTitle("abc-123-UC.1080p.mp4", adult = true))
        assertEquals("ABC-123", request.title)
        assertTrue(request.hasProductCode)
        val body = """{"data":[{"title":"ABC-123: Example","external_id":"abc-123",
            "poster":"https://thumb.theporndb.net/example","date":"2024-04-11"}]}"""
        val meta = requireNotNull(ThePornDb.match(body, request, 1))
        assertTrue(meta.isDetailReady())
        assertTrue(meta.isAccurateForRequest(request))
        assertFalse(meta.copy(key = "normal").isDetailReady())
    }

    @Test fun directoryAndCacheIsolation() {
        val id = CoverIdentity("device", "object", "/Videos/ Adult /nested", null, null, null)
        assertTrue(id.isAdult)
        assertFalse(id.copy(dirPath = "/AdultComedy").isAdult)
        val normal = requireNotNull(CoverQuery.fromTitle("Example.mp4"))
        val adult = requireNotNull(CoverQuery.fromTitle("Example.mp4", adult = true))
        assertNotEquals(normal.cacheKey, adult.cacheKey)
        assertFalse(requireNotNull(CoverQuery.fromTitle("Example.mp4")).adult)
    }

    @Test fun matchesByCodeAndRejectsUnrelatedResults() {
        val body = """{"data":[
            {"title":"Other","poster":"https://example.org/wrong"},
            {"title":"Example","sku":"ABC-123","date":"2023-01-01","poster":"https://example.org/right",
             "performers":[{"name":"Alex"}],"description":"Synopsis","site":{"name":"Studio"}}
        ]}"""
        val request = CoverRequest("ABC-123", 2023, adult = true)
        val result = requireNotNull(ThePornDb.match(body, request, 1))
        assertTrue(result.isAccurateForRequest(request))
        assertEquals("https://example.org/right", result.coverUrl)
        assertEquals(listOf("Alex"), result.actors)
        assertEquals("Synopsis", result.intro)
        assertNull(ThePornDb.match(body, request.copy(year = 2021), 1))
        assertNull(ThePornDb.match(body, request.copy(title = "Unrelated"), 1))
    }
}
