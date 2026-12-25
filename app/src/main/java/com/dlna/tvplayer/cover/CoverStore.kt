package com.dlna.tvplayer.cover

import java.io.File
import java.io.FileOutputStream

/**
 * 已确认封面的本地持久化：图片位于应用私有 filesDir/covers/，索引独立持久化。
 *
 * 提交顺序：同目录临时文件 → 校验（调用方已校验 + 写入后再次校验）→ 重命名为新版本文件
 * → 事务更新索引（校验 expectedVersion）→ 成功后清理旧文件。
 * 任意步骤失败都保留上一个有效版本；禁止定时过期或按访问频率清理已确认封面。
 */
class CoverStore(
    private val directory: File,
    private val index: CoverIndex,
    private val validator: (ByteArray) -> Boolean = { bytes -> CoverImageCodec.isDecodable(bytes) },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    /** 批量读取封面索引与失败记录构建只读快照：首页快照在内存中解析键/版本/重试冷却，避免逐条 SQLite 查询。 */
    fun snapshot(now: Long = clock()): CoverSnapshot {
        val records = index.all()
        val byKey = HashMap<String, CoverRecord>(records.size * 2)
        val byFile = HashMap<CoverDeviceFile, MutableList<CoverRecord>>()
        records.forEach { record ->
            byKey[record.mediaKey] = record
            val fileName = record.identity.fileName ?: return@forEach
            byFile.getOrPut(CoverDeviceFile(record.identity.deviceUdn, fileName)) { ArrayList(2) } += record
        }
        val failures = HashMap<String, CoverFailure>()
        index.failures().forEach { failures[it.mediaKey] = it }
        return CoverSnapshot(byKey, byFile, failures, now)
    }

    /** 根据身份信息解析稳定的封面键（仅在身份字段完整且唯一确认时复用旧键）。 */
    fun resolveMediaKey(identity: CoverIdentity): String {
        if (identity.deviceUdn.isBlank() || identity.objectId.isBlank()) {
            return CoverIdentityPolicy.resolve(identity, emptyList())
        }
        val primary = CoverIdentityPolicy.primaryKey(identity.deviceUdn, identity.objectId)
        val candidates = LinkedHashMap<String, CoverRecord>()
        index.find(primary)?.let { candidates[it.mediaKey] = it }
        val fileName = identity.fileName
        if (!fileName.isNullOrBlank()) {
            index.findByDeviceFile(identity.deviceUdn, fileName).forEach { candidates[it.mediaKey] = it }
        }
        return CoverIdentityPolicy.resolve(identity, candidates.values.toList())
    }

    fun record(mediaKey: String): CoverRecord? = index.find(mediaKey)

    fun version(mediaKey: String): Int = index.find(mediaKey)?.version ?: 0

    /** 清理累计失败达到阈值的退避记录；已保存封面与其索引不受影响。 */
    fun purgeStaleFailures(threshold: Int): Int = index.deleteFailuresAtLeast(threshold)

    /**
     * 读取校验通过的封面字节；[landscape] 为 true 时读取截帧附带的横版详情页海报。
     * 主封面文件丢失/损坏时视为无有效缓存并清理索引，允许重建；横版缺失仅返回 null，不影响主封面。
     */
    fun readValid(mediaKey: String, landscape: Boolean = false): Pair<CoverRecord, ByteArray>? {
        val record = index.find(mediaKey) ?: return null
        if (landscape) {
            val landscapeName = record.landscapeFileName ?: return null
            val file = File(directory, landscapeName)
            if (!file.isFile) return null
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
            if (bytes.isEmpty() || !runCatching { validator(bytes) }.getOrDefault(false)) {
                runCatching { file.delete() }
                return null
            }
            return record to bytes
        }
        val file = File(directory, record.fileName)
        if (!file.isFile) {
            index.delete(mediaKey)
            return null
        }
        val bytes = runCatching { file.readBytes() }.getOrNull()
        if (bytes == null || bytes.isEmpty() || !runCatching { validator(bytes) }.getOrDefault(false)) {
            runCatching { file.delete() }
            index.delete(mediaKey)
            return null
        }
        return record to bytes
    }

    /** 读取当前已保存封面（不校验版本），供界面只读显示；[landscape] 读取横版详情页海报。 */
    fun readBytes(mediaKey: String, landscape: Boolean = false): ByteArray? = readValid(mediaKey, landscape)?.second

    /**
     * 保存新封面。expectedVersion 为任务开始前读取的版本，用于防止旧任务结果覆盖新图。
     * [landscapeBytes] 为截帧封面的横版图（详情页海报）；[frameSignature] 为整帧签名。
     * 返回 null 表示版本过期、校验失败或写盘失败（旧版本保持不变）。
     */
    fun save(
        mediaKey: String,
        expectedVersion: Int?,
        bytes: ByteArray,
        source: CoverSource,
        width: Int,
        height: Int,
        samplePositionMs: Long?,
        identity: CoverIdentity,
        landscapeBytes: ByteArray? = null,
        frameSignature: Long? = null,
    ): CoverRecord? {
        if (bytes.isEmpty()) return null
        if (!runCatching { validator(bytes) }.getOrDefault(false)) return null
        val validLandscape = landscapeBytes?.takeIf {
            it.isNotEmpty() && runCatching { validator(it) }.getOrDefault(false)
        }
        val current = index.find(mediaKey)
        val currentVersion = current?.version ?: 0
        if (expectedVersion != null && currentVersion != expectedVersion) return null
        if (!directory.exists() && !directory.mkdirs()) return null
        val nextVersion = currentVersion + 1
        val fileName = buildFileName(mediaKey, nextVersion)
        val target = File(directory, fileName)
        val written = writeFile(target, bytes)
        if (!written) return null
        val landscapeFileName = validLandscape?.let { buildLandscapeFileName(mediaKey, nextVersion) }
        val landscapeTarget = landscapeFileName?.let { File(directory, it) }
        if (validLandscape != null && landscapeTarget != null && !writeFile(landscapeTarget, validLandscape)) {
            runCatching { target.delete() }
            return null
        }
        val record = CoverRecord(
            mediaKey = mediaKey,
            fileName = fileName,
            source = source,
            version = nextVersion,
            updatedAt = clock(),
            samplePositionMs = samplePositionMs,
            width = width,
            height = height,
            identity = identity,
            landscapeFileName = landscapeFileName,
            frameSignature = frameSignature,
        )
        val committed = runCatching { index.replace(record, expectedVersion) }.getOrDefault(false)
        if (!committed) {
            // 事务失败：删除新文件，保留旧版本与旧索引。
            runCatching { target.delete() }
            landscapeTarget?.let { runCatching { it.delete() } }
            return null
        }
        // 提交成功后再清理旧文件。
        if (current != null && current.fileName != fileName) {
            runCatching { File(directory, current.fileName).delete() }
        }
        current?.landscapeFileName?.takeIf { it != landscapeFileName }?.let {
            if (it != current?.fileName) runCatching { File(directory, it).delete() }
        }
        return record
    }

    /** 同目录临时文件写入并同步后重命名为目标文件；失败时清理临时文件。 */
    private fun writeFile(target: File, bytes: ByteArray): Boolean {
        val temp = File(target.parentFile, "${target.name}.tmp")
        val written = runCatching {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            true
        }.getOrDefault(false)
        if (!written || !temp.isFile || temp.length().toLong() != bytes.size.toLong()) {
            runCatching { temp.delete() }
            return false
        }
        if (target.exists()) runCatching { target.delete() }
        val renamed = runCatching { temp.renameTo(target) }.getOrDefault(false)
        if (!renamed || !target.isFile) {
            runCatching { temp.delete() }
            return false
        }
        return true
    }

    fun markFailure(mediaKey: String, reason: String) {
        val previous = index.failure(mediaKey)
        index.recordFailure(
            CoverFailure(
                mediaKey = mediaKey,
                failedAt = clock(),
                attempts = (previous?.attempts ?: 0) + 1,
                lastReason = reason.take(200),
            ),
        )
    }

    fun failure(mediaKey: String): CoverFailure? = index.failure(mediaKey)

    fun clearFailure(mediaKey: String) {
        index.clearFailure(mediaKey)
    }

    /** 自动重试冷却：失败后至少间隔 [retryAfterMs] 才再次自动尝试；手动更新不受限制。 */
    fun canAutoRetry(mediaKey: String, now: Long = clock(), retryAfterMs: Long = AUTO_RETRY_MS): Boolean {
        val failure = index.failure(mediaKey) ?: return true
        return now - failure.failedAt >= retryAfterMs
    }

    private fun buildFileName(mediaKey: String, version: Int): String {
        val hash = sha256Hex(mediaKey).take(24)
        return "cover_${hash}_v$version.webp"
    }

    private fun buildLandscapeFileName(mediaKey: String, version: Int): String {
        val hash = sha256Hex(mediaKey).take(24)
        return "cover_${hash}_v${version}_landscape.webp"
    }

    companion object {
        const val AUTO_RETRY_MS = 30 * 60 * 1000L
    }
}

/** 封面索引中“同服务器同文件名”的查找键。 */
data class CoverDeviceFile(val deviceUdn: String, val fileName: String)

/**
 * 封面索引的内存只读快照：与 [CoverStore.resolveMediaKey]/[CoverStore.version]/[CoverStore.canAutoRetry]
 * 语义一致，但不再逐条访问 SQLite；写入路径仍以 [CoverStore] 为准。
 */
class CoverSnapshot(
    private val recordsByKey: Map<String, CoverRecord>,
    private val recordsByDeviceFile: Map<CoverDeviceFile, List<CoverRecord>>,
    private val failuresByKey: Map<String, CoverFailure>,
    private val now: Long,
) {

    fun resolveMediaKey(identity: CoverIdentity): String {
        if (identity.deviceUdn.isBlank() || identity.objectId.isBlank()) {
            return CoverIdentityPolicy.resolve(identity, emptyList())
        }
        val primary = CoverIdentityPolicy.primaryKey(identity.deviceUdn, identity.objectId)
        val candidates = LinkedHashMap<String, CoverRecord>()
        recordsByKey[primary]?.let { candidates[it.mediaKey] = it }
        val fileName = identity.fileName
        if (!fileName.isNullOrBlank()) {
            recordsByDeviceFile[CoverDeviceFile(identity.deviceUdn, fileName)]
                ?.forEach { candidates[it.mediaKey] = it }
        }
        return CoverIdentityPolicy.resolve(identity, candidates.values.toList())
    }

    fun record(mediaKey: String): CoverRecord? = recordsByKey[mediaKey]

    fun version(mediaKey: String): Int = recordsByKey[mediaKey]?.version ?: 0

    fun canAutoRetry(mediaKey: String, retryAfterMs: Long = CoverStore.AUTO_RETRY_MS): Boolean {
        val failure = failuresByKey[mediaKey] ?: return true
        return now - failure.failedAt >= retryAfterMs
    }
}
