package com.dlna.tvplayer.ui

import android.view.View
import android.widget.TextView
import com.dlna.tvplayer.subtitle.SubtitleFileName

/**
 * 影视剧名的统一排版：主名（中文名）加粗、字号更大，副行用常规小字显示原始文件名；
 * 拿不到中文名时只显示原始名称。
 */
object MediaTitleUi {

    data class Display(val name: String, val fileName: String?)

    fun show(titleView: TextView, fileNameView: TextView, display: Display) {
        titleView.text = display.name
        val fileName = display.fileName
        fileNameView.text = fileName.orEmpty()
        fileNameView.visibility = if (fileName.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    fun bind(
        titleView: TextView,
        fileNameView: TextView,
        rawTitle: String,
        onlineTitle: String? = null,
    ) = show(titleView, fileNameView, crossDisplay(rawTitle, onlineTitle))

    /** 只用视频资料（文件名）得到的展示名。 */
    fun localDisplay(rawTitle: String): Display = crossDisplay(rawTitle, null)

    /** 原样显示原始文件名：不解析中文名、不采用网络元数据标题，也不重复展示副行文件名。 */
    fun rawDisplay(rawTitle: String): Display = Display(rawTitle.trim(), null)

    /**
     * 把文件名解析出的中文名与抓取到的网络片名交叉对比，取最优结果：
     * 网络片名已按片名/年份与文件名校验过，为中文时优先采用；否则使用文件名解析出的中文名；
     * 两者都拿不到中文名时只显示原始名。
     */
    fun crossDisplay(rawTitle: String, onlineTitle: String? = null): Display {
        val raw = rawTitle.trim()
        if (raw.isEmpty()) return Display("", null)
        val online = onlineTitle?.trim()?.takeIf { it.isNotEmpty() && containsCjk(it) }
        val name = online ?: localChineseName(raw) ?: raw
        // 与显示名完全相同的原始名称不再重复展示。
        val fileName = raw.takeIf { it != name }
        return Display(name, fileName)
    }

    /** 文件名解析出的中文名；解析不到时返回 null。 */
    private fun localChineseName(rawTitle: String): String? =
        SubtitleFileName.parse(rawTitle).titles.firstOrNull { it != rawTitle && containsCjk(it) }

    fun containsCjk(text: String): Boolean =
        text.any { it.code in 0x3400..0x9FFF || it.code in 0x3040..0x30FF || it.code in 0xAC00..0xD7AF }
}
