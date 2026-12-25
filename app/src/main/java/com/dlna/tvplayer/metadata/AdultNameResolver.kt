package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.data.StoredMedia

/** 隔离具有同一广告标题的不同视频，不改写 DLNA 数据库。 */
class AdultNameResolver {
    @Volatile private var repeated = emptySet<Long>()

    internal fun prepare(videos: List<StoredMedia>, isAdult: (StoredMedia) -> Boolean): List<StoredMedia> {
        val originals = videos.map { it.originalDlnaTitle?.let { name ->
            it.copy(title = name, originalDlnaTitle = null)
        } ?: it }
        repeated = originals.filter(isAdult)
            .groupBy { Triple(it.deviceId, it.parentId, it.title.trim()) }
            .values.filter { group -> group.distinctBy { it.sizeBytes to it.durationMs }.size >= 3 }
            .flatten().mapTo(hashSetOf()) { it.id }
        return originals.map(::display)
    }

    fun display(media: StoredMedia): StoredMedia {
        if (media.isContainer || media.id !in repeated) return media
        return media.copy(title = "$UNKNOWN${media.id}", originalDlnaTitle = media.title)
    }

    internal companion object {
        const val UNKNOWN = "未识别视频 · #"
    }
}
