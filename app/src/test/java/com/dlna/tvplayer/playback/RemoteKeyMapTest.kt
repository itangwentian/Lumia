package com.dlna.tvplayer.playback

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteKeyMapTest {

    @Test
    fun `确认键触发播放暂停`() {
        assertEquals(PlayerCommand.TogglePlayPause, RemoteKeyMap.map(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(PlayerCommand.TogglePlayPause, RemoteKeyMap.map(KeyEvent.KEYCODE_ENTER))
    }

    @Test
    fun `左右键为十秒跳转`() {
        assertEquals(PlayerCommand.SeekBy(-10_000), RemoteKeyMap.map(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(PlayerCommand.SeekBy(10_000), RemoteKeyMap.map(KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    @Test
    fun `上下菜单与返回映射`() {
        assertEquals(PlayerCommand.ShowControls, RemoteKeyMap.map(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(PlayerCommand.OpenPlaylist, RemoteKeyMap.map(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(PlayerCommand.OpenSubtitlePanel, RemoteKeyMap.map(KeyEvent.KEYCODE_MENU))
        assertEquals(PlayerCommand.Back, RemoteKeyMap.map(KeyEvent.KEYCODE_BACK))
        assertNull(RemoteKeyMap.map(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun `媒体键单独映射`() {
        assertEquals(PlayerCommand.TogglePlayPause, RemoteKeyMap.mapMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(PlayerCommand.TogglePlayPause, RemoteKeyMap.mapMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(PlayerCommand.SeekBy(-10_000), RemoteKeyMap.mapMediaKey(KeyEvent.KEYCODE_MEDIA_REWIND))
        assertEquals(PlayerCommand.SeekBy(10_000), RemoteKeyMap.mapMediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertNull(RemoteKeyMap.mapMediaKey(KeyEvent.KEYCODE_DPAD_LEFT))
    }
}
