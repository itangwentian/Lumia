package com.dlna.tvplayer.settings

import android.content.Context
import com.dlna.tvplayer.playback.color.ColorOutputMode

/**
 * 单片色彩输出覆盖存储：以稳定 mediaId 为键只保存“请求模式”，
 * 实际计划仍由决策器按片源/设备/已验证内核路径重新计算。
 */
class ColorOutputOverrideStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("tvplayer_color_overrides", Context.MODE_PRIVATE)

    fun overrideFor(mediaId: Long): ColorOutputMode? {
        if (mediaId <= 0) return null
        val key = prefs.getString(key(mediaId), null) ?: return null
        return ColorOutputMode.entries.firstOrNull { it.storageKey == key }
    }

    fun setOverride(mediaId: Long, mode: ColorOutputMode) {
        if (mediaId <= 0) return
        prefs.edit().putString(key(mediaId), mode.storageKey).apply()
    }

    /** 恢复自动：删除该影片的单片覆盖键，回落到全局默认。 */
    fun restoreAuto(mediaId: Long) {
        if (mediaId <= 0) return
        prefs.edit().remove(key(mediaId)).apply()
    }

    fun allOverrides(): Map<Long, ColorOutputMode> =
        prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith(PREFIX)) return@mapNotNull null
            val mediaId = key.removePrefix(PREFIX).toLongOrNull() ?: return@mapNotNull null
            val mode = ColorOutputMode.entries.firstOrNull { it.storageKey == value as? String }
                ?: return@mapNotNull null
            mediaId to mode
        }.toMap()

    private fun key(mediaId: Long): String = "$PREFIX$mediaId"

    private companion object {
        const val PREFIX = "media_"
    }
}
