package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.BuildConfig
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.ui.home.CoverMatcher
import com.dlna.tvplayer.ui.home.CoverRequest
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

internal object ThePornDb {
    private val gate = Mutex()
    private var nextRequestMs = 0L

    private suspend fun get(url: String, headers: Map<String, String>): String = gate.withLock {
        suspend fun attempt(): String {
            delay(nextRequestMs - System.nanoTime() / 1_000_000)
            nextRequestMs = System.nanoTime() / 1_000_000 + 2200
            try {
                return http.get(url, false, headers)
            } catch (e: java.io.IOException) {
                if (e.message?.startsWith("HTTP 429:") != true) throw e
                nextRequestMs = System.nanoTime() / 1_000_000 + 65_000
                throw e
            }
        }
        try {
            attempt()
        } catch (e: java.io.IOException) {
            if (e.message?.startsWith("HTTP 429:") != true) throw e
            attempt()
        }
    }

    private val http = LanHttpClient(
        maxBytes = 4 * 1024 * 1024, connectTimeoutMs = 5000, readTimeoutMs = 12000, maxRedirects = 0,
    )

    suspend fun fetch(request: CoverRequest, now: Long): MediaMetadata? {
        val token = BuildConfig.TPDB_API_KEY
        if (!request.adult || token.isBlank()) return null
        val query = URLEncoder.encode(request.title, "UTF-8")
        val headers = mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")
        val routes = if (request.hasProductCode) {
            listOf("jav", "scenes", "movies")
        } else listOf("scenes", "movies")
        for (type in routes) {
            try {
                val body = get("https://api.theporndb.net/$type?parse=$query", headers)
                val result = match(body, request, now)
                if (BuildConfig.DEBUG) android.util.Log.d("TPDB", "$type matched=${result != null}")
                if (result != null) return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) {
                    val status = e.message?.takeIf { it.startsWith("HTTP ") }?.take(8).orEmpty()
                    android.util.Log.w("TPDB", "$type ${e.javaClass.simpleName} $status")
                }
                coroutineContext.markFetchFailure()
                if (e.message?.startsWith("HTTP 429:") == true) return null
            }
        }
        return null
    }

    internal suspend fun byFingerprint(hash: String, now: Long): MediaMetadata? {
        val token = BuildConfig.TPDB_API_KEY
        require(token.isNotBlank() && hash.matches(Regex("[0-9a-f]{16}")))
        val headers = mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")
        for (type in listOf("scenes", "jav", "movies")) {
            val body = try {
                get("https://api.theporndb.net/$type/hash/$hash?type=OSHASH", headers)
            } catch (e: java.io.IOException) {
                if (e.message?.startsWith("HTTP 404:") == true) continue
                throw e
            }
            val row = MiniJson.parse(body).asJsonMap()?.jsonObject("data") ?: continue
            val name = row.jsonString("title")?.takeIf { it.isNotBlank() } ?: continue
            val request = CoverRequest(name, adult = true)
            matchRows(listOf(row), request, now)?.let { return it }
        }
        return null
    }

    internal fun match(body: String, request: CoverRequest, now: Long): MediaMetadata? {
        val items = MiniJson.parse(body).asJsonMap()?.jsonArray("data") ?: return null
        return matchRows(items, request, now)
    }

    private fun matchRows(items: List<Any?>, request: CoverRequest, now: Long): MediaMetadata? {
        for (item in items) {
            val row = item.asJsonMap() ?: continue
            fun field(key: String) = row.jsonString(key)?.trim()?.takeIf { it.isNotEmpty() }
            fun names(key: String) = row.jsonArray(key).orEmpty()
                .mapNotNull { it.asJsonMap()?.jsonString("name") }.distinct()
            val title = field("title") ?: continue
            val date = field("date")
            val year = date?.take(4)?.toIntOrNull()
            if (request.year != null && year != null && request.year != year) continue
            val site = row.jsonObject("site")?.jsonString("name")
            val aliases = listOfNotNull(field("sku"), field("external_id"), site?.let { "$it $title" })
            if ((aliases + title).none { CoverMatcher.matchLevel(it, request) == CoverMatcher.MATCH_EXACT }) continue
            val cover = listOfNotNull(field("poster_image"), field("poster"), field("image"))
                .firstOrNull { it.startsWith("https://") } ?: continue
            return MediaMetadata(
                key = request.cacheKey, title = title, aliases = aliases, year = year,
                coverUrl = cover, backdropUrl = field("image")?.takeIf { it.startsWith("https://") },
                intro = field("description"), pubdate = date, companies = listOfNotNull(site),
                actors = names("performers"), directors = names("directors"), genres = names("tags"),
                fetchedAt = now,
            )
        }
        return null
    }
}
