package com.dlna.tvplayer.ui.detail

import com.dlna.tvplayer.BuildConfig
import com.dlna.tvplayer.data.StoredMedia
import java.util.Random

/**
 * 影视详情页海报屏保的纯逻辑：无操作时长与同分组随机切换顺序。
 * 每组影视随机展示一遍，期间不重复当前影片；整组展示完后重新开始新一轮。
 */
object PosterScreensaverPolicy {

    /** 详情页首屏无操作进入屏保的等待时长，按构建类型由 BuildConfig 注入。 */
    val IDLE_TIMEOUT_MS: Long = BuildConfig.POSTER_SCREENSAVER_IDLE_TIMEOUT_MS

    /** 屏保状态下随机切换影视的间隔，按构建类型由 BuildConfig 注入。 */
    val SWITCH_INTERVAL_MS: Long = BuildConfig.POSTER_SCREENSAVER_SWITCH_INTERVAL_MS

    class Picker(private val random: Random = Random()) {

        private val shownIds = LinkedHashSet<Long>()

        fun reset(initialIds: Collection<Long> = emptyList()) {
            shownIds.clear()
            shownIds += initialIds
        }

        /** 从同分组候选中随机选下一部，排除当前影片；没有其他可选影片时返回 null。 */
        fun next(candidates: List<StoredMedia>, currentId: Long): StoredMedia? {
            if (candidates.size < 2) return null
            val candidateIds = candidates.mapTo(HashSet()) { it.id }
            shownIds.retainAll(candidateIds)
            shownIds += currentId
            val fresh = candidates.filter { it.id != currentId && it.id !in shownIds }
            val pool = if (fresh.isNotEmpty()) {
                fresh
            } else {
                shownIds.clear()
                shownIds += currentId
                candidates.filter { it.id != currentId }
            }
            val pick = pool[random.nextInt(pool.size)]
            shownIds += pick.id
            return pick
        }
    }
}
