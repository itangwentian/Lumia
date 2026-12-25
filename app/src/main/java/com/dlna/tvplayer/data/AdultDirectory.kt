package com.dlna.tvplayer.data

/**
 * ADULT 隐藏目录规则：目录名忽略大小写与首尾空白命中即为成人目录，
 * 其下所有层级子目录中的视频归入隐藏分组（展示规则与常规影视一致）。
 */
object AdultDirectory {

    private const val DIRECTORY_TITLE = "adult"

    fun isAdultTitle(title: String?): Boolean =
        title?.trim()?.lowercase() == DIRECTORY_TITLE
}
