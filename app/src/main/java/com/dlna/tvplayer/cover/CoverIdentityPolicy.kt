package com.dlna.tvplayer.cover

/**
 * 媒体身份与封面索引键策略：
 * 1. 主键 = SHA-256(UDN + ObjectID)，与服务器地址/IP/临时签名 URL 无关；
 * 2. 同一 ObjectID 若被重建为不同内容（目录/文件名/大小/时长冲突），改用内容确认键，避免串图；
 * 3. 对象 ID 重建后，若同服务器下目录路径、文件名、大小、时长全部一致且唯一，则复用旧键。
 */
object CoverIdentityPolicy {

    fun primaryKey(udn: String, objectId: String): String = "dlna:" + sha256Hex("$udn\n$objectId")

    fun conflictKey(identity: CoverIdentity): String = "dlna:" + sha256Hex(
        listOf(
            identity.deviceUdn,
            identity.objectId,
            identity.dirPath.orEmpty(),
            identity.fileName.orEmpty(),
            identity.sizeBytes?.toString().orEmpty(),
            identity.durationMs?.toString().orEmpty(),
        ).joinToString("\n"),
    )

    /**
     * 解析封面使用的稳定 mediaKey。
     * @param existing 当前索引中同服务器同文件名的记录（以及主键对应记录）
     */
    fun resolve(identity: CoverIdentity, existing: List<CoverRecord>): String {
        if (identity.deviceUdn.isBlank() || identity.objectId.isBlank()) {
            // 缺少稳定身份时退化为内容确认键；不同影片不会共享同一键。
            return conflictKey(identity)
        }
        val primary = primaryKey(identity.deviceUdn, identity.objectId)
        val byPrimary = existing.firstOrNull { it.mediaKey == primary }
        if (byPrimary != null && !conflicts(byPrimary.identity, identity)) return primary
        // ObjectID 可能被重建或顺移：身份字段完整且内容一致时复用旧键。
        // 同一内容存在多条历史记录时取最近更新的一条，避免重复抓取与封面丢失。
        val matches = existing.filter { record ->
            record.mediaKey != primary && confirmsSameContent(record.identity, identity)
        }
        matches.maxWithOrNull(
            compareBy<CoverRecord> { it.updatedAt }.thenBy { it.version }.thenBy { it.mediaKey },
        )?.let { return it.mediaKey }
        // 主键记录指向了不同内容且没有可确认的旧封面：改用内容确认键，避免串图。
        return if (byPrimary != null) conflictKey(identity) else primary
    }

    /** 同服务器下四项辅助信息完整一致且不冲突。 */
    fun confirmsSameContent(cached: CoverIdentity, incoming: CoverIdentity): Boolean {
        if (cached.deviceUdn != incoming.deviceUdn) return false
        val cachedFile = cached.fileName?.takeIf { it.isNotBlank() } ?: return false
        val incomingFile = incoming.fileName?.takeIf { it.isNotBlank() } ?: return false
        if (cachedFile != incomingFile) return false
        val cachedDir = cached.dirPath ?: return false
        val incomingDir = incoming.dirPath ?: return false
        if (cachedDir != incomingDir) return false
        val cachedSize = cached.sizeBytes?.takeIf { it > 0 } ?: return false
        val incomingSize = incoming.sizeBytes?.takeIf { it > 0 } ?: return false
        if (cachedSize != incomingSize) return false
        val cachedDuration = cached.durationMs?.takeIf { it > 0 } ?: return false
        val incomingDuration = incoming.durationMs?.takeIf { it > 0 } ?: return false
        return cachedDuration == incomingDuration
    }

    /** 任一方已知且不一致即冲突；未知字段不视为冲突。 */
    private fun conflicts(cached: CoverIdentity, incoming: CoverIdentity): Boolean {
        if (cached.fileName != null && incoming.fileName != null && cached.fileName != incoming.fileName) return true
        if (cached.dirPath != null && incoming.dirPath != null && cached.dirPath != incoming.dirPath) {
            // 旧索引只存直接父目录。同一 ObjectID 且文件信息齐全一致时复用原图。
            val legacyPath = cached.dirPath == "/" + incoming.dirPath.substringAfterLast('/') &&
                cached.fileName != null && cached.sizeBytes != null && cached.durationMs != null &&
                confirmsSameContent(cached.copy(dirPath = incoming.dirPath), incoming)
            if (!legacyPath) return true
        }
        if (cached.sizeBytes != null && cached.sizeBytes > 0 && incoming.sizeBytes != null && incoming.sizeBytes > 0 &&
            cached.sizeBytes != incoming.sizeBytes
        ) {
            return true
        }
        if (cached.durationMs != null && cached.durationMs > 0 && incoming.durationMs != null && incoming.durationMs > 0 &&
            cached.durationMs != incoming.durationMs
        ) {
            return true
        }
        return false
    }
}
