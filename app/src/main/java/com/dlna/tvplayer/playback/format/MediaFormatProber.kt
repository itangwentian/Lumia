package com.dlna.tvplayer.playback.format

import com.dlna.tvplayer.dlna.LanHttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

data class ProbeConfig(
    val maxTotalBytes: Int = 1024 * 1024,
    val timeoutMs: Long = 2500L,
    val cacheCapacity: Int = 16,
)

data class ProbeOutcome(
    val info: VideoFormatInfo,
    val failed: Boolean = false,
    val fromCache: Boolean = false,
    val error: String? = null,
)

interface VideoFormatProber {
    suspend fun probe(resourceUrl: String, hints: List<String> = emptyList()): ProbeOutcome
}

/** 基于 LanHttpClient 的受限范围字节源，累计读取量受预算限制。 */
class HttpRangeSource(
    private val url: String,
    private val client: LanHttpClient,
    private val config: ProbeConfig,
) : ByteRangeSource {
    private var readTotal = 0L
    override var totalLength: Long? = null
        private set
    override var lastModified: String? = null
        private set

    override fun read(offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        if (readTotal + length > config.maxTotalBytes) {
            throw IOException("探测读取超出字节预算 ${config.maxTotalBytes}")
        }
        val response = client.getRange(url, offset, length)
        readTotal += response.bytes.size
        if (totalLength == null) totalLength = response.totalLength
        if (response.lastModified != null) lastModified = response.lastModified
        return response.bytes
    }
}

private class BudgetedRangeSource(
    private val delegate: ByteRangeSource,
    private val budgetBytes: Int,
) : ByteRangeSource {
    private var readTotal = 0L
    override val totalLength: Long? get() = delegate.totalLength
    override val lastModified: String? get() = delegate.lastModified

    override fun read(offset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        if (readTotal + length > budgetBytes) {
            throw ProbeParseException("探测读取超出字节预算 $budgetBytes")
        }
        val result = delegate.read(offset, length)
        readTotal += result.size
        return result
    }

    override fun close() = delegate.close()
}

/**
 * 有界、可超时的格式探测：探测失败/超时返回未知格式，不阻塞起播；
 * 成功结果按地址散列 + 长度/Last-Modified 做内存 LRU 缓存，失败结果不缓存。
 */
class MediaFormatProber(
    private val sourceFactory: (String) -> ByteRangeSource,
    private val config: ProbeConfig = ProbeConfig(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : VideoFormatProber {

    private data class CacheEntry(
        val cacheKey: String,
        val info: VideoFormatInfo,
    )

    private val cache = object : LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > config.cacheCapacity
        }
    }
    private val latestKeyByUrl = HashMap<String, String>()

    override suspend fun probe(resourceUrl: String, hints: List<String>): ProbeOutcome {
        val urlKey = resourceUrl.hashCode().toString()
        val cached = synchronized(cache) { latestKeyByUrl[urlKey]?.let { cache[it] } }
        if (cached != null) {
            return ProbeOutcome(info = cached.info.copy(probeHints = hints), fromCache = true)
        }
        val outcome = withTimeoutOrNull(config.timeoutMs) {
            runInterruptible(dispatcher) { probeBlocking(resourceUrl, hints) }
        }
        if (outcome != null) return outcome
        return ProbeOutcome(
            info = VideoFormatInfo(
                status = ProbeStatus.FAILED,
                probeHints = hints,
                error = "探测超时（${config.timeoutMs}ms）",
            ),
            failed = true,
            error = "探测超时（${config.timeoutMs}ms）",
        )
    }

    private fun probeBlocking(resourceUrl: String, hints: List<String>): ProbeOutcome {
        var source: ByteRangeSource? = null
        return try {
            val raw = sourceFactory(resourceUrl)
            source = raw
            val head = raw.read(0, 16)
            val container = detectContainer(head)
            val budgeted = BudgetedRangeSource(raw, config.maxTotalBytes)
            val info = when (container) {
                ContainerFormat.MP4 -> Mp4ProbeParser.parse(budgeted)
                ContainerFormat.MKV -> MkvProbeParser.parse(budgeted)
                else -> VideoFormatInfo(
                    status = ProbeStatus.UNKNOWN_FORMAT,
                    sources = setOf(ProbeSource.NONE),
                    error = "无法识别的容器头",
                )
            }.copy(probeHints = hints)
            if (info.status != ProbeStatus.FAILED) {
                val urlKey = resourceUrl.hashCode().toString()
                val cacheKey = "$urlKey|${raw.totalLength ?: "?"}|${raw.lastModified ?: "?"}"
                synchronized(cache) {
                    latestKeyByUrl[urlKey]?.let { cache.remove(it) }
                    cache[cacheKey] = CacheEntry(cacheKey, info)
                    latestKeyByUrl[urlKey] = cacheKey
                    while (cache.size > config.cacheCapacity) {
                        val eldest = cache.entries.firstOrNull()?.key ?: break
                        cache.remove(eldest)
                    }
                }
            }
            ProbeOutcome(info = info, failed = false)
        } catch (e: ProbeParseException) {
            failedOutcome(resourceUrl, hints, e.message ?: "解析失败")
        } catch (e: IOException) {
            failedOutcome(resourceUrl, hints, e.message ?: "读取失败")
        } catch (e: RuntimeException) {
            failedOutcome(resourceUrl, hints, e.message ?: "探测异常")
        } finally {
            runCatching { source?.close() }
        }
    }

    private fun failedOutcome(url: String, hints: List<String>, message: String): ProbeOutcome {
        return ProbeOutcome(
            info = VideoFormatInfo(
                status = ProbeStatus.FAILED,
                probeHints = hints,
                sources = setOf(ProbeSource.NONE),
                error = message,
            ),
            failed = true,
            error = message,
        )
    }

    private fun detectContainer(head: ByteArray): ContainerFormat {
        if (head.size >= 4 && head.u32(0) == 0x1A45DFA3L) return ContainerFormat.MKV
        if (head.size >= 8) {
            val type = head.fourCc(4)
            if (type in setOf("ftyp", "moov", "mdat", "free", "wide", "skip")) return ContainerFormat.MP4
        }
        return ContainerFormat.UNKNOWN
    }

    companion object {
        fun forLanHttp(client: LanHttpClient, config: ProbeConfig = ProbeConfig()): MediaFormatProber =
            MediaFormatProber(
                sourceFactory = { url -> HttpRangeSource(url, client, config) },
                config = config,
            )
    }
}
