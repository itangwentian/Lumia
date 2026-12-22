package com.dlna.tvplayer.playback

import android.view.KeyEvent

/** 播放器内由遥控器触发的语义化命令。 */
sealed interface PlayerCommand {
    data object TogglePlayPause : PlayerCommand
    data class SeekBy(val deltaMs: Long) : PlayerCommand
    data object ShowControls : PlayerCommand
    data object OpenPlaylist : PlayerCommand
    data object OpenSubtitlePanel : PlayerCommand
    data object Back : PlayerCommand
}

/**
 * 遥控器按键基础映射（任务 5.3 / 5.10）：
 * - 确认：隐藏态呼出控制栏；控制栏可见时激活焦点项（见 PlayerActivity）；
 * - 左右：隐藏态单击 ±10 秒、长按逐级加速并实时预览画面（[HoldSeekPolicy] / [SeekPreviewThrottle]），松开时提交最终跳转；控制栏可见时移动焦点；
 * - 上：呼出控制栏；下：呼出/收起同目录播放列表；菜单：呼出/收起字幕与音轨面板；
 * - 返回：逐层退出（面板/播放列表 → 控制栏 → 播放页）；
 * - 媒体键（播放/暂停/播放/暂停）由调用方做去重后复用同一命令。
 */
object RemoteKeyMap {

    const val SEEK_STEP_MS = 10_000L

    fun map(keyCode: Int): PlayerCommand? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        -> PlayerCommand.TogglePlayPause

        KeyEvent.KEYCODE_DPAD_LEFT -> PlayerCommand.SeekBy(-SEEK_STEP_MS)
        KeyEvent.KEYCODE_DPAD_RIGHT -> PlayerCommand.SeekBy(SEEK_STEP_MS)
        KeyEvent.KEYCODE_DPAD_UP -> PlayerCommand.ShowControls
        KeyEvent.KEYCODE_DPAD_DOWN -> PlayerCommand.OpenPlaylist
        KeyEvent.KEYCODE_MENU -> PlayerCommand.OpenSubtitlePanel
        KeyEvent.KEYCODE_BACK -> PlayerCommand.Back
        else -> null
    }

    /** 媒体键单独映射，避免与确认键重复触发。 */
    fun mapMediaKey(keyCode: Int): PlayerCommand? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        -> PlayerCommand.TogglePlayPause

        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> PlayerCommand.SeekBy(SEEK_STEP_MS)
        KeyEvent.KEYCODE_MEDIA_REWIND -> PlayerCommand.SeekBy(-SEEK_STEP_MS)
        else -> null
    }
}
