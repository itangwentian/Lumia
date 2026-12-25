package com.dlna.tvplayer.cover

import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.data.directoryKey

/**
 * 媒体库条目 → 封面身份/目标。首页、详情页与播放列表共用，保证同一影片解析出相同 mediaKey。
 * 身份仅使用服务器 UDN + ObjectID 及目录路径/文件名/大小/时长，不使用 IP 或带签名的资源 URL。
 */
internal val CoverIdentity.isAdult: Boolean
    get() = dirPath?.split('/')?.any(com.dlna.tvplayer.data.AdultDirectory::isAdultTitle) == true

object CoverTargets {

    private const val ROOT_PARENT_ID = "0"

    fun identityOf(
        media: StoredMedia,
        deviceUdn: String?,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        dirPathCache: MutableMap<String, String?>? = null,
    ): CoverIdentity? {
        val udn = deviceUdn?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val objectId = media.objectId.trim().takeIf { it.isNotEmpty() } ?: return null
        return CoverIdentity(
            deviceUdn = udn,
            objectId = objectId,
            dirPath = dirPathOf(media, directoryTitles, directoryParents, dirPathCache),
            fileName = media.title.trim().takeIf { it.isNotEmpty() },
            sizeBytes = media.sizeBytes?.takeIf { it > 0L },
            durationMs = media.durationMs?.takeIf { it > 0L },
        )
    }

    /** 同服务器目录路径（从根到直接父目录，以 "/" 连接）；根目录下的文件记为 "/"，未知目录返回 null。 */
    fun dirPathOf(
        media: StoredMedia,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        dirPathCache: MutableMap<String, String?>? = null,
    ): String? {
        val parentId = media.parentId.trim()
        if (parentId.isEmpty()) return null
        if (parentId == ROOT_PARENT_ID) return "/"
        val cacheKey = directoryKey(media.deviceId, parentId)
        if (dirPathCache != null && cacheKey in dirPathCache) return dirPathCache[cacheKey]
        val segments = ArrayList<String>()
        // directoryMaps 的键和值都已包含设备 ID，只对初始 parentId 拼接一次。
        val rootKey = directoryKey(media.deviceId, ROOT_PARENT_ID)
        var current: String? = cacheKey
        val visited = HashSet<String>()
        var result: String? = null
        while (current != null && current != rootKey && visited.add(current)) {
            val title = directoryTitles[current]?.trim()?.takeIf { it.isNotEmpty() } ?: break
            segments += title
            current = directoryParents[current]
        }
        if (segments.isNotEmpty()) {
            result = "/" + segments.asReversed().joinToString("/")
        }
        dirPathCache?.put(cacheKey, result)
        return result
    }

    fun targetOf(
        media: StoredMedia,
        identity: CoverIdentity,
        mediaKey: String,
        controlUrl: String? = null,
        titleKey: String? = null,
    ): CoverTarget = CoverTarget(
        mediaKey = mediaKey,
        identity = identity,
        title = media.title,
        resourceUrl = media.resourceUrl,
        albumArtUrl = media.albumArtUrl,
        thumbnailUrl = media.thumbnailUrl,
        controlUrl = controlUrl,
        titleKey = titleKey,
    )

    /** 解析稳定 mediaKey 并构造封面目标；缺少稳定身份时返回 null。 */
    fun resolve(
        coverStore: CoverStore,
        media: StoredMedia,
        deviceUdn: String?,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
        controlUrl: String? = null,
        titleKey: String? = null,
    ): Pair<String, CoverTarget>? {
        val identity = identityOf(media, deviceUdn, directoryTitles, directoryParents) ?: return null
        val mediaKey = coverStore.resolveMediaKey(identity)
        return mediaKey to targetOf(media, identity, mediaKey, controlUrl, titleKey)
    }
}
