package com.dlna.tvplayer.metadata

import java.io.File
import java.security.MessageDigest

/**
 * 封面与影视元数据的本地磁盘缓存。
 * 封面原图字节与元数据 JSON 分开存放，key 经 SHA-256 映射为稳定文件名；命中时不再发起网络请求。
 *
 * 缓存键不再带版本前缀。首次读取新键未命中时会查找历史 `vNN:` 键下的成功/失败条目并迁移，
 * 校验通过后再删除旧文件，避免升级后旧数据不可达而被等同于丢失。
 */
class MediaCache(private val root: File) {

    private val coversDir = File(root, "covers")
    private val metaDir = File(root, "meta")

    private val legacyLock = Any()

    private class LegacyEntry(val file: File, val legacyKey: String)

    /** 稳定键 → 历史带版本前缀键的元数据文件；首次读取时扫描一次，迁移成功后移除。 */
    @Volatile
    private var legacyIndex: Map<String, LegacyEntry>? = null

    fun readCover(key: String): ByteArray? {
        val file = coverFile(key)
        if (file.isFile) {
            return runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        val legacy = legacyEntryForCover(key) ?: return null
        val oldFile = coverFile(legacy)
        val bytes = runCatching { oldFile.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        if (writeCover(key, bytes)) {
            runCatching { oldFile.delete() }
        }
        return bytes
    }

    fun writeCover(key: String, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return runCatching {
            coversDir.mkdirs()
            val target = coverFile(key)
            val tmp = File(coversDir, target.name + ".tmp")
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        }.getOrDefault(false)
    }

    fun readMeta(key: String): MediaMetadata? {
        readMetaFile(metaFile(key))?.let { return it }
        return migrateLegacyMeta(key)
    }

    fun readAllMeta(): List<MediaMetadata> =
        metaDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { MediaMetadata.readFrom(it) }

    fun writeMeta(meta: MediaMetadata): Boolean {
        return runCatching {
            metaDir.mkdirs()
            meta.writeTo(metaFile(meta.key))
        }.getOrDefault(false)
    }

    /** 删除指定条目的元数据缓存。 */
    fun removeMeta(key: String) {
        runCatching { metaFile(key).delete() }
    }

    /** 删除指定条目的封面缓存。 */
    fun removeCover(key: String) {
        runCatching { coverFile(key).delete() }
    }

    /** 清空所有封面与元数据缓存文件。 */
    fun clear() = prune(emptySet(), emptySet())

    /** 只保留 [keepMetaKeys] 对应的元数据与 [keepCoverKeys] 对应的封面，其余文件删除。 */
    fun prune(keepMetaKeys: Set<String>, keepCoverKeys: Set<String>) {
        val metaNames = keepMetaKeys.mapTo(HashSet()) { nameFor(it) + ".json" }
        val coverNames = keepCoverKeys.mapTo(HashSet()) { nameFor(it) }
        runCatching {
            metaDir.listFiles()?.forEach { file ->
                if (file.name !in metaNames) file.deleteRecursively()
            }
        }
        runCatching {
            coversDir.listFiles()?.forEach { file ->
                if (file.name !in coverNames) file.deleteRecursively()
            }
        }
    }

    private fun readMetaFile(file: File): MediaMetadata? {
        if (!file.isFile) return null
        return MediaMetadata.readFrom(file)
    }

    /**
     * 迁移历史版本键的缓存：读取旧文件、改写为新键写入并校验可读后，再迁移 `online:` 封面字节，
     * 最后删除旧文件。写入或封面迁移失败时保留旧文件，下次读取继续重试，不留下半成品。
     */
    private fun migrateLegacyMeta(key: String): MediaMetadata? {
        val legacy = legacyEntry(key) ?: return null
        val loaded = MediaMetadata.readFrom(legacy.file) ?: return null
        val migrated = loaded.copy(key = key)
        if (!writeMeta(migrated)) return migrated
        val coverMigrated = migrateLegacyCover(legacy.legacyKey, key)
        if (readMetaFile(metaFile(key)) == null) return migrated
        if (!coverMigrated) return migrated
        runCatching { legacy.file.delete() }
        synchronized(legacyLock) {
            legacyIndex = legacyIndex?.minus(key)
        }
        return migrated
    }

    /** 复制 `online:<旧键>` 封面字节到新键；没有旧封面时视为迁移成功。 */
    private fun migrateLegacyCover(legacyKey: String, newKey: String): Boolean {
        val old = coverFile(ONLINE_PREFIX + legacyKey)
        if (!old.isFile) return true
        val bytes = runCatching { old.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return false
        if (!writeCover(ONLINE_PREFIX + newKey, bytes)) return false
        runCatching { old.delete() }
        return true
    }

    private fun legacyEntry(key: String): LegacyEntry? {
        val index = ensureLegacyIndex()
        val entry = index[key] ?: return null
        if (entry.file.isFile) return entry
        synchronized(legacyLock) {
            legacyIndex = legacyIndex?.minus(key)
        }
        return null
    }

    /** 从 `online:<新键>` 找到历史 `online:<旧键>` 对应的旧封面键。 */
    private fun legacyEntryForCover(coverKey: String): String? {
        if (!coverKey.startsWith(ONLINE_PREFIX)) return null
        val titleKey = coverKey.removePrefix(ONLINE_PREFIX)
        val entry = legacyEntry(titleKey) ?: return null
        return ONLINE_PREFIX + entry.legacyKey
    }

    private fun ensureLegacyIndex(): Map<String, LegacyEntry> {
        legacyIndex?.let { return it }
        return synchronized(legacyLock) {
            legacyIndex ?: run {
                val index = HashMap<String, LegacyEntry>()
                metaDir.listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".json") }
                    .forEach { file ->
                        val meta = MediaMetadata.readFrom(file) ?: return@forEach
                        val stable = stableKeyOf(meta.key) ?: return@forEach
                        if (stable == meta.key) return@forEach
                        val existing = index[stable]
                        // 同一片名存在多个历史版本时优先使用最近写入的文件。
                        if (existing == null || file.lastModified() >= existing.file.lastModified()) {
                            index[stable] = LegacyEntry(file, meta.key)
                        }
                    }
                index.also { legacyIndex = it }
            }
        }
    }

    private fun coverFile(key: String): File = File(coversDir, nameFor(key))

    private fun metaFile(key: String): File = File(metaDir, nameFor(key) + ".json")

    private fun nameFor(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (byte in digest) append("%02x".format(byte.toInt() and 0xFF))
        }
        return hex.take(40)
    }

    private companion object {
        const val ONLINE_PREFIX = "online:"
        val VERSIONED_KEY = Regex("^v\\d+:")

        /** 去掉历史缓存键的 `vNN:` 版本前缀；不含版本前缀时返回 null。 */
        fun stableKeyOf(key: String): String? =
            if (VERSIONED_KEY.containsMatchIn(key)) key.substringAfter(':') else null
    }
}
