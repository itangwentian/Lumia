package com.dlna.tvplayer.metadata

import com.dlna.tvplayer.ui.home.CoverRequest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 单次元数据抓取的结果分类：区分"确实没有匹配"与"临时网络故障"。 */
enum class MetadataFetchStatus { MATCHED, NO_MATCH, TRANSIENT_ERROR }

/** 元数据抓取结果；[meta] 仅在 [MetadataFetchStatus.MATCHED] 时非空。 */
data class MetadataFetchResult(
    val meta: MediaMetadata?,
    val status: MetadataFetchStatus,
) {
    companion object {
        fun matched(meta: MediaMetadata) = MetadataFetchResult(meta, MetadataFetchStatus.MATCHED)
        fun noMatch() = MetadataFetchResult(null, MetadataFetchStatus.NO_MATCH)
        fun transient() = MetadataFetchResult(null, MetadataFetchStatus.TRANSIENT_ERROR)
    }
}

/** 元数据抓取器抽象：便于在缓存策略测试中注入可控结果。 */
interface MetadataFetcher {
    suspend fun fetchBasicDetailed(request: CoverRequest): MetadataFetchResult
    suspend fun fetchAdditionalReviews(meta: MediaMetadata, request: CoverRequest?): ReviewFetchResult?
    suspend fun fetchMoreReviews(
        meta: MediaMetadata,
        request: CoverRequest?,
        doubanStart: Int,
        maoyanOffset: Int,
    ): ReviewFetchResult?

    /** 手动更新时列出可选的同名候选；默认不支持，由多来源抓取器实现。 */
    suspend fun searchCandidates(request: CoverRequest): List<MetadataCandidate> = emptyList()

    /** 抓取用户选定的候选并标记为固定；默认不支持。 */
    suspend fun fetchCandidate(request: CoverRequest, candidate: MetadataCandidate): MediaMetadata? = null
}

/**
 * 抓取过程中的网络故障信号：随协程上下文传递，供上层区分临时故障与确定性无匹配。
 * 断网、超时、HTTP 错误只置位该信号，不会累加未命中计数，避免误删可用缓存。
 */
class FetchErrorSignal : AbstractCoroutineContextElement(Key) {

    companion object Key : CoroutineContext.Key<FetchErrorSignal>

    @Volatile
    var failed: Boolean = false
        private set

    fun markFailed() {
        failed = true
    }
}

internal fun CoroutineContext.markFetchFailure() {
    this[FetchErrorSignal]?.markFailed()
}

/** 依据合并结果与故障信号判定抓取状态。 */
internal fun classifyFetch(meta: MediaMetadata?, signal: FetchErrorSignal): MetadataFetchStatus = when {
    meta != null -> MetadataFetchStatus.MATCHED
    signal.failed -> MetadataFetchStatus.TRANSIENT_ERROR
    else -> MetadataFetchStatus.NO_MATCH
}
