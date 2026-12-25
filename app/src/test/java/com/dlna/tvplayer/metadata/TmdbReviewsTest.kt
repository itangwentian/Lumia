package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TmdbReviewsTest {
    private val request = CoverRequest("ABC-123", adult = true)
    private val meta = MediaMetadata(
        key = request.cacheKey, title = "ABC-123: Example", year = 2024,
        reviewsRevision = 2, reviewsExhausted = true,
    )

    @Test fun oldCacheAndSearch() = runBlocking {
        assertTrue(meta.needsReviews)
        assertFalse(meta.copy(key = "Example#2024").needsReviews)
        val result = TmdbReviews.fetch(meta, request, 1) { path, params ->
            when (path) {
                "search/movie" -> {
                    assertEquals("true", params.toMap()["include_adult"])
                    """{"results":[{"id":1,"title":"Wrong"},{"id":2,"title":"Example","release_date":"2023-03-01"},
                        {"id":3,"title":"Example","release_date":"2024-03-01"}]}"""
                }
                "movie/3/reviews" -> """{"total_pages":2,"results":[
                    {"author":"Sam","content":"Review","created_at":"2024-05-02T12:00","author_details":{"rating":8}},
                    {"content":" "},{"content":"Review"}]}"""
                else -> error(path)
            }
        }!!
        assertEquals(3, result.tmdbId)
        assertFalse(result.exhausted)
        assertEquals(1, result.tmdbPage)
        val review = result.reviews.single()
        assertEquals("TMDB", review.source)
        assertEquals(4, review.stars)
        assertEquals("2024-05-02", review.time)
    }

    @Test fun tvPageAndEmptyResults() = runBlocking {
        val result = TmdbReviews.fetch(meta.copy(tmdbId = 4, tmdbType = "tv"), request, 2) { path, params ->
            assertEquals("tv/4/reviews", path)
            assertEquals("2", params.toMap()["page"])
            """{"total_pages":2,"results":[]}"""
        }!!
        assertTrue(result.exhausted)
        assertEquals(2, result.tmdbPage)
        assertTrue(result.reviews.isEmpty())
    }

    @Test fun noMatchAndNetworkFailureAreDistinct() = runBlocking {
        val result = TmdbReviews.fetch(meta, request, 1) { _, _ -> """{"results":[]}""" }
        assertTrue(result!!.exhausted)
        assertNull(TmdbReviews.fetch(meta, request, 1) { _, _ -> null })
    }
}
