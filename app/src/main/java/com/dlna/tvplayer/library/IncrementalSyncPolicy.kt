package com.dlna.tvplayer.library

import com.dlna.tvplayer.data.StoredMedia
import com.dlna.tvplayer.dlna.DidlEntry

/**
 * 增量同步时判断是否需要继续下钻子目录：
 * 仅当子容器为缓存中不存在的新目录、childCount 不一致、缺少有效 childCount，
 * 或缓存中尚未索引到其子项时才浏览；否则复用缓存子树。
 */
object IncrementalSyncPolicy {

    fun shouldDescend(
        remote: DidlEntry,
        cached: StoredMedia?,
        hasCachedChildren: Boolean,
    ): Boolean {
        if (!remote.isContainer) return false
        if (cached == null || !cached.isContainer) return true
        val remoteCount = remote.childCount ?: return true
        val cachedCount = cached.childCount ?: return true
        if (remoteCount != cachedCount) return true
        if (remoteCount <= 0) return false
        return !hasCachedChildren
    }
}
