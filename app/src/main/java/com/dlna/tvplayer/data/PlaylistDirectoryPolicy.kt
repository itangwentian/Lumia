package com.dlna.tvplayer.data

/**
 * 播放列表同目录范围解析。
 * 媒体库通常同时暴露真实文件夹目录树与聚合索引目录（如 All Video / Recently Added），
 * 同一文件在多套目录树中各有一条媒体行；列表需要定位到真实文件夹，
 * 避免播放行来自聚合目录时把整库影片当作“同目录”内容展示。
 */
object PlaylistDirectoryPolicy {

    private const val ROOT_PARENT_ID = "0"

    /** 目录名命中即视为服务端聚合索引（如 All Video/Recently Added），不作为分组与同目录依据。 */
    private val VIRTUAL_DIRECTORY_TITLES = setOf(
        "all video",
        "all videos",
        "all video files",
        "recently added",
        "recently added videos",
    )

    fun isVirtualDirectoryTitle(title: String?): Boolean =
        title?.trim()?.lowercase() in VIRTUAL_DIRECTORY_TITLES

    /** 目录自身或任一级上级目录命中聚合索引标题。 */
    fun isVirtualDirectoryKey(
        key: String,
        titles: Map<String, String>,
        parents: Map<String, String>,
    ): Boolean {
        var current: String? = key
        val visited = mutableSetOf<String>()
        while (current != null && visited.add(current)) {
            if (isVirtualDirectoryTitle(titles[current])) return true
            current = parents[current]?.takeIf { it != current }
        }
        return false
    }

    /**
     * 解析当前影片所在真实目录的 parentId（设备内 objectId）。
     * 候选为同一设备下相同资源地址的所有媒体行；聚合目录及其子树不计入真实目录。
     * 多个真实目录候选时优先有目录标题、层级更浅、objectId 字典序，与首页分组保持一致。
     * 找不到真实目录时返回 null，避免把聚合目录下的整库内容当成同目录。
     */
    fun resolveRealParentId(
        deviceId: Long,
        candidates: List<StoredMedia>,
        titles: Map<String, String>,
        parents: Map<String, String>,
    ): String? =
        candidates
            .asSequence()
            .filter { it.deviceId == deviceId && !it.isContainer }
            .map { it.parentId }
            .distinct()
            .filterNot { isVirtualDirectoryKey(directoryKey(deviceId, it), titles, parents) }
            .minWithOrNull(
                compareBy<String> { titles[directoryKey(deviceId, it)]?.isNotBlank() != true }
                    .thenBy { directoryDepth(parents, directoryKey(deviceId, it)) }
                    .thenBy { it },
            )

    private fun directoryDepth(parents: Map<String, String>, key: String): Int {
        var current = key
        val visited = mutableSetOf(key)
        var depth = 0
        while (true) {
            val parent = parents[current]?.takeIf { it != current } ?: break
            if (!visited.add(parent)) break
            depth++
            current = parent
        }
        return depth
    }
}
