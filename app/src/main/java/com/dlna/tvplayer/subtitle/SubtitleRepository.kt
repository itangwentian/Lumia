package com.dlna.tvplayer.subtitle

import android.content.Context
import com.dlna.tvplayer.data.SubtitleBinding
import com.dlna.tvplayer.data.SubtitleMediaKey
import com.dlna.tvplayer.data.SubtitleStore
import com.dlna.tvplayer.dlna.DidlDeclaredSubtitle
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.dlna.LanHttpPolicy
import com.dlna.tvplayer.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

sealed interface SubtitleSearchResult {
    data class Success(
        val matches: List<RankedSubtitle>,
        val attemptsUsed: Int = 1,
        val lastQuery: String = "",
    ) : SubtitleSearchResult

    data object MissingKey : SubtitleSearchResult
    data class Failure(val message: String) : SubtitleSearchResult
}

sealed interface SubtitleDownloadResult {
    data class Success(val binding: SubtitleBinding, val charset: String) : SubtitleDownloadResult

    /** 压缩包内仍有多个匹配字幕，需要用户选择后以 selection 下标继续（任务 7.2）。 */
    data class NeedsChoice(val choices: List<String>) : SubtitleDownloadResult
    data class Failure(val message: String) : SubtitleDownloadResult
}

/**
 * 字幕闭环的数据层（任务 6.2–6.7 / 7.3 / 7.5）：
 * 搜索（含降级与 15 分钟缓存）→ 下载 → 解压 → 编码标准化 → 落盘 → 写绑定表。
 * 文件放在应用私有目录，卸载即清理；重进影片由绑定表恢复。
 */
class SubtitleRepository(
    context: Context,
    private val subtitleStore: SubtitleStore,
    private val settings: AppSettings,
    private val providerFactory: (String) -> SubtitleProvider = { OpenSubtitlesClient(it) },
    private val mediaKeyResolver: (Long) -> String = { "id:$it" },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val appContext = context.applicationContext
    private val http = LanHttpClient()
    @Volatile
    private var cacheLimitBytes: Long = CACHE_LIMIT_BYTES
    private val downloadMutex = Mutex()
    private val cache = object : LinkedHashMap<String, CachedResult>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResult>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val pendingPacks = object : LinkedHashMap<String, PendingPack>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PendingPack>?): Boolean =
            size > MAX_PENDING_PACKS
    }

    fun existingBinding(mediaId: Long): SubtitleBinding? {
        val key = resolveMediaKey(mediaId)
        return subtitleStore.find(mediaId, SubtitleMediaKey.resourceUrlOf(key))
    }

    /** 结构化检索：按主查询、去年份、别名顺序最多发起 3 次请求（任务 6.4）。 */
    suspend fun search(media: MediaQuery): SubtitleSearchResult = withContext(Dispatchers.IO) {
        val provider = providerOrNull() ?: return@withContext SubtitleSearchResult.MissingKey
        val attempts = SubtitleQueryPlanner.attempts(media)
        if (attempts.isEmpty()) return@withContext SubtitleSearchResult.Failure("缺少片名，无法搜索字幕")
        var lastUsed = 0
        for (attempt in attempts) {
            lastUsed++
            val candidates = runCatching { requestCached(provider, attempt.text) }
                .getOrElse { return@withContext SubtitleSearchResult.Failure(it.readableMessage()) }
            if (candidates.isNotEmpty()) {
                return@withContext SubtitleSearchResult.Success(
                    matches = rank(media, candidates),
                    attemptsUsed = lastUsed,
                    lastQuery = attempt.text,
                )
            }
        }
        SubtitleSearchResult.Success(matches = emptyList(), attemptsUsed = lastUsed, lastQuery = attempts.last().text)
    }

    /** 用户手动改词后只发一次请求，不再自动降级。 */
    suspend fun search(query: String): SubtitleSearchResult = withContext(Dispatchers.IO) {
        val provider = providerOrNull() ?: return@withContext SubtitleSearchResult.MissingKey
        runCatching { requestCached(provider, query) }
            .fold(
                onSuccess = { candidates ->
                    SubtitleSearchResult.Success(rank(SubtitleFileName.parse(query), candidates), 1, query)
                },
                onFailure = { SubtitleSearchResult.Failure(it.readableMessage()) },
            )
    }

    /**
     * 下载并落地字幕。压缩包内多个候选经季集/语言过滤后仍不唯一时返回 [SubtitleDownloadResult.NeedsChoice]，
     * 调用方带上用户选择的 `selection` 下标再次调用即可复用已下载的压缩包，不重复请求网络。
     */
    suspend fun download(
        mediaId: Long,
        candidate: SubtitleCandidate,
        media: MediaQuery? = null,
        selection: Int? = null,
    ): SubtitleDownloadResult =
        downloadMutex.withLock {
            withContext(Dispatchers.IO) {
                val provider = providerOrNull()
                    ?: return@withContext SubtitleDownloadResult.Failure("未配置 OpenSubtitles API Key")
                val now = clock()
                val picked: ExtractedSubtitle
                if (selection != null) {
                    val pending = synchronized(pendingPacks) { pendingPacks.remove(candidate.fileId) }
                    if (pending == null || now - pending.at > PACK_TTL_MS) {
                        return@withContext SubtitleDownloadResult.Failure("候选字幕已过期，请重新下载")
                    }
                    picked = pending.entries.getOrNull(selection)
                        ?: return@withContext SubtitleDownloadResult.Failure("选择的字幕无效")
                } else {
                    val payload = runCatching { provider.download(candidate) }
                        .getOrElse { return@withContext SubtitleDownloadResult.Failure(it.readableMessage()) }

                    val extracted = SubtitleArchive.extractAll(payload.bytes, payload.fileName)
                    if (extracted.isEmpty()) {
                        return@withContext SubtitleDownloadResult.Failure("字幕文件格式不支持")
                    }
                    val choice = SubtitlePackSelector.select(extracted, media, candidate.language)
                    if (choice.needsChoice) {
                        synchronized(pendingPacks) {
                            pendingPacks[candidate.fileId] = PendingPack(choice.matched, now)
                        }
                        return@withContext SubtitleDownloadResult.NeedsChoice(
                            choice.matched.map { it.fileName },
                        )
                    }
                    picked = choice.matched.firstOrNull() ?: extracted.first()
                }

                val normalized = SubtitleEncoding.normalizeToUtf8(picked.bytes)
                val mediaKey = resolveMediaKey(mediaId)
                val target = File(directoryFor(mediaKey), safeFileName(candidate.fileName ?: picked.fileName))
                if (!SubtitleFileWriter.validate(normalized.first, target.name)) {
                    return@withContext SubtitleDownloadResult.Failure("字幕内容无效或时间轴损坏")
                }
                SubtitleFileWriter.writeAtomic(target, normalized.first).getOrElse {
                    return@withContext SubtitleDownloadResult.Failure("字幕写入失败：${it.readableMessage()}")
                }

                val binding = SubtitleBinding(
                    mediaKey = mediaKey,
                    mediaId = mediaId,
                    provider = provider.id,
                    subtitleFileId = candidate.fileId,
                    language = candidate.language,
                    displayName = candidate.fileName ?: picked.fileName,
                    storagePath = target.absolutePath,
                    offsetMs = 0,
                    enabled = true,
                    updatedAt = now,
                )
                subtitleStore.save(binding)
                pruneCache(mediaId)
                SubtitleDownloadResult.Success(binding, normalized.second)
            }
        }

    /**
     * 导入 DLNA 服务端在条目元数据中明确声明的外挂字幕：
     * 只从声明地址下载（不猜测同名字幕 URL），沿用解压/编码标准化/校验/原子落盘/绑定流程。
     */
    suspend fun importDeclared(mediaId: Long, subtitle: DidlDeclaredSubtitle): SubtitleDownloadResult =
        downloadMutex.withLock {
            withContext(Dispatchers.IO) {
                if (!LanHttpPolicy.isAllowed(subtitle.url)) {
                    return@withContext SubtitleDownloadResult.Failure("外挂字幕地址不在允许范围内")
                }
                val now = clock()
                val sourceName = declaredFileName(subtitle.url)
                val bytes = runCatching { http.getBytes(subtitle.url) }
                    .getOrElse { return@withContext SubtitleDownloadResult.Failure("外挂字幕下载失败：${it.readableMessage()}") }
                val extracted = SubtitleArchive.extractAll(bytes, sourceName)
                if (extracted.isEmpty()) {
                    return@withContext SubtitleDownloadResult.Failure("字幕文件格式不支持")
                }
                val picked = extracted.firstOrNull {
                    val language = subtitle.language?.trim().orEmpty()
                    language.isNotEmpty() && it.fileName.contains(language, ignoreCase = true)
                } ?: extracted.first()
                val displayName = picked.fileName.takeIf { SubtitleArchive.isSubtitleName(it) } ?: sourceName

                val normalized = SubtitleEncoding.normalizeToUtf8(picked.bytes)
                val mediaKey = resolveMediaKey(mediaId)
                val target = File(directoryFor(mediaKey), safeFileName(displayName))
                if (!SubtitleFileWriter.validate(normalized.first, target.name)) {
                    return@withContext SubtitleDownloadResult.Failure("字幕内容无效或时间轴损坏")
                }
                SubtitleFileWriter.writeAtomic(target, normalized.first).getOrElse {
                    return@withContext SubtitleDownloadResult.Failure("字幕写入失败：${it.readableMessage()}")
                }
                val binding = SubtitleBinding(
                    mediaKey = mediaKey,
                    mediaId = mediaId,
                    provider = "dlna",
                    subtitleFileId = subtitle.url,
                    language = subtitle.language,
                    displayName = displayName,
                    storagePath = target.absolutePath,
                    offsetMs = 0,
                    enabled = true,
                    updatedAt = now,
                )
                subtitleStore.save(binding)
                pruneCache(mediaId)
                SubtitleDownloadResult.Success(binding, normalized.second)
            }
        }

    /** 删除某影片已下载的字幕文件（绑定表由字幕关闭逻辑处理）。 */
    fun clearFiles(mediaId: Long) {
        directoryFor(resolveMediaKey(mediaId)).listFiles()?.forEach { it.delete() }
        // 兼容旧版按媒体 ID 命名的目录。
        File(appContext.filesDir, "$SUBTITLE_DIR/$mediaId").listFiles()?.forEach { it.delete() }
    }

    /**
     * 字幕缓存上限 100MB（任务 7.10）：超出时按最近使用时间删除最旧文件，
     * 当前正在播放影片的字幕目录不参与清理。
     *
     * 删除文件时同步清理对应绑定，保证"文件在 → 绑定在 → 字幕可恢复"：
     * 不再留下指向已删除文件的绑定（否则下次起播会被当作字幕丢失），
     * 也无文件可删时优先回收没有绑定的游离文件。
     */
    suspend fun pruneCache(currentMediaId: Long? = null) = withContext(Dispatchers.IO) {
        val protectedNames = buildSet {
            currentMediaId?.let { mediaId ->
                // 兼容旧版按媒体 ID 命名的目录。
                add(mediaId.toString())
                // 当前影片解析出的键与已有绑定对应的键都保护。
                val resolved = mediaKeyResolver(mediaId)
                add(keyDirectoryName(resolved))
                subtitleStore.find(mediaId, null)?.mediaKey?.let { add(keyDirectoryName(it)) }
            }
        }
        val root = File(appContext.filesDir, SUBTITLE_DIR)
        val directories = root.listFiles()?.filter { it.isDirectory } ?: return@withContext
        val allFiles = directories.flatMap { it.listFiles()?.toList().orEmpty() }.filter { it.isFile }
        var total = allFiles.sumOf { it.length() }
        if (total <= cacheLimitBytes) return@withContext
        val boundKeys = subtitleStore.storagePaths()
        val removable = allFiles
            .filter { it.parentFile?.name !in protectedNames }
            .sortedWith(
                // 先回收没有绑定的游离文件，再按最近使用时间回收已绑定的字幕。
                compareBy<File> { it.absolutePath in boundKeys }.thenBy { it.lastModified() },
            )
        val removedUrls = mutableSetOf<String>()
        val removedIds = mutableSetOf<Long>()
        for (file in removable) {
            if (total <= cacheLimitBytes) break
            val size = file.length()
            if (!file.delete()) continue
            total -= size
            boundKeys[file.absolutePath]?.let { bindingKey ->
                val url = SubtitleMediaKey.resourceUrlOf(bindingKey)
                if (url != null) {
                    removedUrls += url
                } else {
                    bindingKey.removePrefix("id:").toLongOrNull()?.let { removedIds += it }
                }
            }
        }
        if (removedUrls.isNotEmpty()) subtitleStore.deleteByResourceUrls(removedUrls)
        if (removedIds.isNotEmpty()) subtitleStore.deleteByMediaIds(removedIds)
    }

    @androidx.annotation.VisibleForTesting
    internal fun setCacheLimitBytesForTest(bytes: Long) {
        cacheLimitBytes = bytes
    }

    @androidx.annotation.VisibleForTesting
    internal fun resolveKeyForTest(mediaId: Long): String = resolveMediaKey(mediaId)

    /**
     * 设置页手动清理全部字幕缓存（任务 7.10）。
     * 文件与绑定一并清理：清除后重进影片会重新自动搜索/下载，而不是留下"字幕丢失"的悬空绑定。
     */
    suspend fun clearCache() = withContext(Dispatchers.IO) {
        File(appContext.filesDir, SUBTITLE_DIR).listFiles()?.forEach { it.deleteRecursively() }
        subtitleStore.clear()
    }

    /**
     * 解析稳定媒体键：优先资源地址；媒体行已重建、地址缺失但已有绑定时沿用原键，
     * 避免把旧键的绑定改写成无法命中的 `id:` 键。
     */
    private fun resolveMediaKey(mediaId: Long): String {
        val resolved = mediaKeyResolver(mediaId)
        val url = SubtitleMediaKey.resourceUrlOf(resolved)
        if (url != null) {
            // 同一地址已有稳定 `url:` 绑定（旧媒体行或重复目录树上的另一行）：沿用原键，避免重复绑定。
            val byUrl = subtitleStore.find(0L, url)
            if (byUrl != null && byUrl.mediaKey.startsWith("url:")) return byUrl.mediaKey
            // 没有 `url:` 绑定时使用稳定的资源地址键；同媒体行上的旧 `id:` 记录会因键不同被新绑定清理。
            return resolved
        }
        val existing = subtitleStore.find(mediaId, null) ?: return resolved
        if (existing.mediaId != mediaId) return resolved
        return if (existing.mediaKey.startsWith("url:")) existing.mediaKey else resolved
    }

    private suspend fun requestCached(provider: SubtitleProvider, query: String): List<SubtitleCandidate> {
        val key = "${query.lowercase()}|${CANDIDATE_LANGUAGES.joinToString(",")}"
        val now = clock()
        synchronized(cache) {
            cache[key]?.takeIf { now - it.at <= CACHE_TTL_MS }?.let { return it.candidates }
        }
        val candidates = provider.search(query, CANDIDATE_LANGUAGES)
            .filter(SubtitleLanguages::isAcceptable)
        synchronized(cache) { cache[key] = CachedResult(now, candidates) }
        return candidates
    }

    private fun rank(media: MediaQuery, candidates: List<SubtitleCandidate>): List<RankedSubtitle> =
        SubtitleRanker.rank(media, candidates, CANDIDATE_LANGUAGES)

    private fun providerOrNull(): SubtitleProvider? {
        val key = settings.openSubtitlesApiKey
        return if (key.isNotBlank()) providerFactory(key) else null
    }

    /** 目录按稳定媒体键的哈希命名，媒体库重扫重建 media_id 后仍命中同一份已下载字幕。 */
    private fun directoryFor(mediaKey: String): File =
        File(appContext.filesDir, "$SUBTITLE_DIR/${keyDirectoryName(mediaKey)}").apply { mkdirs() }

    private fun keyDirectoryName(mediaKey: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(mediaKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun declaredFileName(url: String): String {
        val raw = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val decoded = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val name = decoded.trim().takeIf { it.isNotBlank() } ?: "subtitle"
        return if (name.contains('.')) name else "$name.srt"
    }

    private fun safeFileName(raw: String): String {
        val cleaned = raw.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        val name = cleaned.ifBlank { "subtitle.srt" }
        return if (SubtitleArchive.isSubtitleName(name)) name else "$name.srt"
    }

    private fun Throwable.readableMessage(): String =
        (this as? IOException)?.message?.takeIf { it.isNotBlank() }
            ?: message?.takeIf { it.isNotBlank() }
            ?: "字幕服务请求失败"

    private data class CachedResult(val at: Long, val candidates: List<SubtitleCandidate>)
    private data class PendingPack(val entries: List<ExtractedSubtitle>, val at: Long)

    companion object {
        private const val SUBTITLE_DIR = "subtitles"
        private const val CACHE_TTL_MS = 15 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 20
        private const val MAX_PENDING_PACKS = 4
        private const val PACK_TTL_MS = 10 * 60 * 1000L
        private const val CACHE_LIMIT_BYTES = 100L * 1024 * 1024
        private val CANDIDATE_LANGUAGES = SubtitleLanguages.CANDIDATE_LANGUAGES
    }
}
