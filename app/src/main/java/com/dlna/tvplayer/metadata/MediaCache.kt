package com.dlna.tvplayer.metadata

import java.io.File
import java.security.MessageDigest

/**
 * 封面与影视元数据的本地磁盘缓存。
 * 封面原图字节与元数据 JSON 分开存放，key 经 SHA-256 映射为稳定文件名；命中时不再发起网络请求。
 */
class MediaCache(private val root: File) {

    private val coversDir = File(root, "covers")
    private val metaDir = File(root, "meta")

    fun readCover(key: String): ByteArray? {
        val file = coverFile(key)
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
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

    fun readMeta(key: String): MediaMetadata? = MediaMetadata.readFrom(metaFile(key))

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

    private fun coverFile(key: String): File = File(coversDir, nameFor(key))

    private fun metaFile(key: String): File = File(metaDir, nameFor(key) + ".json")

    private fun nameFor(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (byte in digest) append("%02x".format(byte.toInt() and 0xFF))
        }
        return hex.take(40)
    }
}
