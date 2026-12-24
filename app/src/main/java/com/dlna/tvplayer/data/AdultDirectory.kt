package com.dlna.tvplayer.data

/**
 * ADULT 隐藏目录规则：目录名忽略大小写与首尾空白命中即为成人目录，
 * 其下所有层级子目录中的视频同样视为成人内容（隐藏且名称只显示原始文件名）。
 */
object AdultDirectory {

    private const val DIRECTORY_TITLE = "adult"

    fun isAdultTitle(title: String?): Boolean =
        title?.trim()?.lowercase() == DIRECTORY_TITLE

    fun contains(
        deviceId: Long,
        parentId: String,
        directoryTitles: Map<String, String>,
        directoryParents: Map<String, String>,
    ): Boolean {
        var current: String? = directoryKey(deviceId, parentId)
        val visited = mutableSetOf<String>()
        while (current != null && visited.add(current)) {
            if (isAdultTitle(directoryTitles[current])) return true
            current = directoryParents[current]?.takeIf { it != current }
        }
        return false
    }
}
