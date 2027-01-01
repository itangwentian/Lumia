package com.dlna.tvplayer.settings

import android.content.Context
import com.dlna.tvplayer.BuildConfig
import com.dlna.tvplayer.playback.color.ColorOutputMode
import org.json.JSONArray

/** 应用设置（OpenSubtitles 凭据等），仅本地 SharedPreferences。 */
class AppSettings(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("tvplayer_settings", Context.MODE_PRIVATE)

    var openSubtitlesApiKey: String
        get() = prefs.getString(KEY_API_KEY, "")?.trim().takeUnless { it.isNullOrEmpty() }
            ?: BuildConfig.OPEN_SUBTITLES_API_KEY.trim()
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    fun hasApiKey(): Boolean = openSubtitlesApiKey.isNotBlank()

    /** 首次在线搜索前展示隐私说明，确认后不再重复弹出（任务 6.2）。 */
    var subtitlePrivacyAccepted: Boolean
        get() = prefs.getBoolean(KEY_PRIVACY, false)
        set(value) = prefs.edit().putBoolean(KEY_PRIVACY, value).apply()

    /** 全局默认色彩输出模式；只保存请求模式，实际生效计划每次根据片源/设备/内核重新计算。 */
    var colorOutputDefault: ColorOutputMode
        get() = ColorOutputMode.fromStorageKey(prefs.getString(KEY_COLOR_DEFAULT, null))
        set(value) = prefs.edit().putString(KEY_COLOR_DEFAULT, value.storageKey).apply()

    /** 全屏返回是否切换为应用内小窗；默认开启。 */
    var miniPlayerEnabled: Boolean
        get() = prefs.getBoolean(KEY_MINI_PLAYER_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MINI_PLAYER_ENABLED, value).apply()

    /** 抓取到封面与简介的影视是否先进入影视介绍页；默认开启。 */
    var detailPageEnabled: Boolean
        get() = prefs.getBoolean(KEY_DETAIL_PAGE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_DETAIL_PAGE_ENABLED, value).apply()

    /** 影视详情页首屏长时间无操作时是否进入海报屏保；默认开启。 */
    var posterScreensaverEnabled: Boolean
        get() = prefs.getBoolean(KEY_POSTER_SCREENSAVER_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_POSTER_SCREENSAVER_ENABLED, value).apply()

    /** 主界面是否以当前选中影片的横版海报模糊图作为背景；默认开启。 */
    var homeBackdropEnabled: Boolean
        get() = prefs.getBoolean(KEY_HOME_BACKDROP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_HOME_BACKDROP_ENABLED, value).apply()

    /** 首页分组排序：按保存的目录分组 key 顺序展示，未记录的新分组排在后面。 */
    var homeGroupOrder: List<String>
        get() {
            val raw = prefs.getString(KEY_HOME_GROUP_ORDER, null) ?: return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                buildList {
                    for (i in 0 until array.length()) {
                        array.optString(i).takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }.getOrDefault(emptyList())
        }
        set(value) {
            val array = JSONArray()
            value.forEach(array::put)
            prefs.edit().putString(KEY_HOME_GROUP_ORDER, array.toString()).apply()
        }

    private companion object {
        const val KEY_API_KEY = "opensubtitles_api_key"
        const val KEY_PRIVACY = "subtitle_privacy_accepted"
        const val KEY_COLOR_DEFAULT = "color_output_default"
        const val KEY_MINI_PLAYER_ENABLED = "mini_player_enabled"
        const val KEY_DETAIL_PAGE_ENABLED = "detail_page_enabled"
        const val KEY_POSTER_SCREENSAVER_ENABLED = "poster_screensaver_enabled"
        const val KEY_HOME_BACKDROP_ENABLED = "home_backdrop_enabled"
        const val KEY_HOME_GROUP_ORDER = "home_group_order"
    }
}
