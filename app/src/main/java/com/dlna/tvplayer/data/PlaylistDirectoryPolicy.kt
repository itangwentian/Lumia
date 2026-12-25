package com.dlna.tvplayer.data

/**
 * 服务端聚合索引目录（如 All Video / Recently Added）识别策略。
 * 媒体库通常同时暴露真实文件夹目录树与聚合索引目录，同一文件在多套目录树中各有一条媒体行；
 * 分组与列表只使用真实文件夹目录，聚合索引目录及其子树不参与分组。
 */
object PlaylistDirectoryPolicy {

    /** 目录名命中即视为服务端聚合索引（如 All Video/Recently Added），不作为分组依据。 */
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
}
