package com.dlna.tvplayer.playback

import com.dlna.tvplayer.playback.color.EngineId

/** 跨内核重匹配用的轨道描述；不保存引擎内部 track id 作为匹配依据。 */
data class TrackDescriptor(
    val id: Int,
    val name: String,
    val language: String? = null,
    /** 同语言轨道中的序号（0 起），用于“同语言序号”兜底匹配。 */
    val ordinalInLanguage: Int = 0,
)

/** 切换色彩方案/引擎前的字幕来源；按来源重匹配而非沿用旧引擎 track id。 */
sealed interface SubtitleSourceState {
    data object Off : SubtitleSourceState
    data class Embedded(val track: TrackDescriptor) : SubtitleSourceState
    data class ExternalFile(val path: String) : SubtitleSourceState
    data class OnlineCache(val path: String) : SubtitleSourceState
}

/**
 * 播放状态快照：切换色彩方案/内核前保存、恢复后按描述符重匹配。
 * [resourceUrl] 仅保存在内存用于重载，禁止写入日志。
 */
data class PlaybackStateSnapshot(
    val mediaId: Long,
    val resourceUrl: String,
    val positionMs: Long,
    val paused: Boolean,
    val audioTrack: TrackDescriptor? = null,
    val subtitleSource: SubtitleSourceState = SubtitleSourceState.Off,
    val subtitleOffsetMs: Long = 0L,
    val cachePath: String? = null,
    val seekable: Boolean = true,
    val planLabel: String = "",
    val engineId: EngineId = EngineId.LIBVLC,
)
