package com.dlna.tvplayer.cover

import android.os.Build
import android.util.Log
import com.dlna.tvplayer.dlna.LanHttpClient
import com.dlna.tvplayer.dlna.LanHttpPolicy
import com.dlna.tvplayer.metadata.MediaMetadataRepository
import com.dlna.tvplayer.metadata.ThePornDb
import com.dlna.tvplayer.metadata.VideoFingerprint
import com.dlna.tvplayer.ui.home.CoverQuery
import com.dlna.tvplayer.ui.home.OnlineCoverFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.PriorityQueue
import java.util.Random
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * 封面获取引擎：按规格顺序逐级获取并持久化到 [CoverStore]。
 *
 * 顺序：0 本地已保存（自动命中立即结束，无网络/取帧）→ 1 DLNA albumArtURI → 2 在线影视海报
 * （复用元数据与多站检索）→ 3 DLNA 缩略图 → 4 媒体内嵌封面 → 5 视频典型帧 → 6 失败。
 *
 * 调度：单 worker 串行处理（取帧内部全局并发 1），可见卡片优先；快速滚动暂停自动派发；
 * 播放中中止取帧并重新排队，播放结束恢复；同一视频请求合并，手动更新优先并可抢占未完成的自动任务。
 */
class CoverEngine(
    private val store: CoverStore,
    private val metadataRepository: MediaMetadataRepository,
    private val onlineFetcher: OnlineCoverFetcher,
    private val scope: CoroutineScope,
    private val isPlaybackActive: () -> Boolean = { false },
    private val imageHttp: LanHttpClient = LanHttpClient(
        maxBytes = 6 * 1024 * 1024,
        connectTimeoutMs = 5_000,
        readTimeoutMs = 8_000,
    ),
    private val frameExtractor: FrameCoverExtractor = FrameCoverExtractor(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: () -> Random = { Random() },
    /** 封面成功（或已存在）时回调影片缓存键，用于把连续未命中计数归零。 */
    private val onTitleMatched: (String) -> Unit = {},
) {

    private val _updates = MutableSharedFlow<CoverUpdate>(extraBufferCapacity = 128)
    val updates: SharedFlow<CoverUpdate> = _updates

    private val lock = Any()
    private val queue = PriorityQueue<PendingTask>(
        compareByDescending<PendingTask> { it.priority }.thenBy { it.sequence },
    )
    private val pendingByKey = HashMap<String, PendingTask>()
    private val runningByKey = HashMap<String, RunningTask>()
    private val sequence = AtomicLong(0L)
    private val signal = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var scrollPaused = false

    private val worker = scope.launch { workerLoop() }

    /** 快速滚动开始/结束时调用：暂停或恢复自动任务派发（手动更新不受影响）。 */
    fun setScrollPaused(paused: Boolean) {
        if (scrollPaused == paused) return
        scrollPaused = paused
        if (!paused) signal.trySend(Unit)
    }

    /** 自动获取（后台）：命中已保存封面立即返回；失败后 30 分钟内不自动重试。 */
    suspend fun requestAuto(target: CoverTarget, priority: Long = 0L, metadataFetchedAt: Long = 0L): CoverOutcome? {
        val key = target.mediaKey
        val saved = withContext(Dispatchers.IO) { store.readValid(key) }
        if (saved != null) return CoverOutcome.Success(key, saved.first, 0L, 0L)
        // 新封面地址取得前的失败记录不应阻止这次下载。
        if (!store.canAutoRetry(key)) {
            val failure = store.failure(key)
            val changedSource = target.identity.isAdult &&
                failure?.lastReason?.startsWith(ADULT_FAILURE_PREFIX) == false
            if (!changedSource && metadataFetchedAt <= (failure?.failedAt ?: 0L)) return null
        }
        return submit(target, manual = false, priority = priority).await()
    }

    /** 非阻塞自动请求入口：由引擎 scope 托管，不阻塞界面线程。 */
    fun enqueueAuto(target: CoverTarget, priority: Long = 0L, metadataFetchedAt: Long = 0L) {
        scope.launch {
            runCatching { requestAuto(target, priority, metadataFetchedAt) }
        }
    }

    /**
     * 用户主动「更新封面」：跳过缓存命中判断，保留旧图直到新图提交成功；可立即重试。
     * [allowFrameFallback] 为 false 时只尝试在线/内嵌来源，失败不会用视频截帧替换现有封面。
     */
    suspend fun updateCover(target: CoverTarget, allowFrameFallback: Boolean = true): CoverOutcome {
        val deferred = submit(target, manual = true, priority = MANUAL_PRIORITY, allowFrame = allowFrameFallback)
        return deferred.await()
    }

    /**
     * ADULT 截帧保底视频手动更新失败后的兜底：跳过在线来源与内嵌图，
     * 强制按手动采样策略避开当前封面，用不同的关键帧重新截取封面。
     */
    suspend fun recaptureFrameCover(target: CoverTarget): CoverOutcome {
        val deferred = submit(target, manual = true, priority = MANUAL_PRIORITY, frameOnly = true)
        return deferred.await()
    }

    /** 非阻塞刷新封面（元数据纠错后同步替换旧封面），由引擎 scope 托管。 */
    fun enqueueUpdate(target: CoverTarget) {
        scope.launch {
            runCatching { updateCover(target) }
        }
    }

    /** 某视频当前是否有进行中的任务（用于禁用重复点击与合并提示）。 */
    fun isRunning(mediaKey: String): Boolean = synchronized(lock) {
        mediaKey in pendingByKey || mediaKey in runningByKey
    }

    private fun submit(
        target: CoverTarget,
        manual: Boolean,
        priority: Long,
        frameOnly: Boolean = false,
        allowFrame: Boolean = true,
    ): CompletableDeferred<CoverOutcome> {
        val key = target.mediaKey
        synchronized(lock) {
            val pending = pendingByKey[key]
            if (pending != null) {
                if (!manual || pending.manual) {
                    if (manual) return pending.deferred
                    // 自动请求重复进入：仅提升优先级
                    if (priority > pending.priority) {
                        queue.remove(pending)
                        val promoted = PendingTask(
                            target, false, priority, pending.sequence, pending.deferred, pending.frameOnly,
                            pending.allowFrame,
                        )
                        pendingByKey[key] = promoted
                        queue.add(promoted)
                        signal.trySend(Unit)
                    }
                    return pending.deferred
                }
                // 手动优先：移除未开始的自动任务
                queue.remove(pending)
                pendingByKey.remove(key)
                pending.deferred.complete(CoverOutcome.Failure(key, "superseded", false, 0L))
            }
            val running = runningByKey[key]
            if (running != null) {
                if (!manual || running.task.manual) return running.deferred
                // 手动抢占正在进行的自动任务；旧任务提交前会做版本核对，不会覆盖新图
                running.superseded = true
                running.job?.cancel()
                running.deferred.complete(CoverOutcome.Failure(key, "superseded", false, 0L))
            }
            val task = PendingTask(
                target = target,
                manual = manual,
                priority = if (manual) MANUAL_PRIORITY else priority,
                sequence = sequence.getAndIncrement(),
                frameOnly = frameOnly,
                allowFrame = allowFrame,
            )
            queue.add(task)
            pendingByKey[key] = task
            signal.trySend(Unit)
            return task.deferred
        }
    }

    private suspend fun workerLoop() {
        while (scope.isActive) {
            val task = takeNextTask()
            if (task == null) {
                withTimeoutOrNull(IDLE_WAIT_MS) { signal.receive() }
                continue
            }
            runTask(task)
        }
    }

    private fun takeNextTask(): PendingTask? = synchronized(lock) {
        val next = queue.peek() ?: return null
        if (isPlaybackActive()) return null
        if (scrollPaused && !next.manual) return null
        queue.poll()
        pendingByKey.remove(next.target.mediaKey)
        next
    }

    private suspend fun runTask(task: PendingTask) = coroutineScope {
        val key = task.target.mediaKey
        val running = RunningTask(task)
        synchronized(lock) { runningByKey[key] = running }
        var outcome: PipelineOutcome? = null
        val startedAt = clock()
        val job = launch(Dispatchers.IO) {
            outcome = runCatching { executePipeline(task, running) }.getOrElse { error ->
                if (error is CancellationException) throw error
                PipelineOutcome.Failed("pipeline_error:${error.javaClass.simpleName}", clock() - startedAt, 0L, false)
            }
        }
        synchronized(lock) {
            running.job = job
            if (running.superseded) job.cancel()
        }
        job.join()
        synchronized(lock) {
            if (runningByKey[key] === running) runningByKey.remove(key)
        }
        if (running.superseded) return@coroutineScope
        val result = outcome ?: return@coroutineScope
        when (result) {
            is PipelineOutcome.Saved -> {
                store.clearFailure(key)
                notifyCoverMatched(task.target, onTitleMatched)
                _updates.tryEmit(CoverUpdate(key, result.record.version, result.record.source))
                task.deferred.complete(
                    CoverOutcome.Success(key, result.record, result.totalMs, result.bytesRead),
                )
            }

            is PipelineOutcome.UpToDate -> {
                notifyCoverMatched(task.target, onTitleMatched)
                task.deferred.complete(CoverOutcome.Success(key, result.record, 0L, 0L))
            }

            is PipelineOutcome.NoDifferent -> {
                task.deferred.complete(CoverOutcome.NoDifferentFrame(key, result.totalMs))
            }

            is PipelineOutcome.PlaybackPaused -> {
                // 起播中止取帧：重新排队等待播放结束，不记失败
                val requeued = synchronized(lock) {
                    if (key in pendingByKey || key in runningByKey) {
                        false
                    } else {
                        val again = PendingTask(
                            target = task.target,
                            manual = task.manual,
                            priority = task.priority,
                            sequence = sequence.getAndIncrement(),
                            deferred = task.deferred,
                            frameOnly = task.frameOnly,
                            allowFrame = task.allowFrame,
                        )
                        queue.add(again)
                        pendingByKey[key] = again
                        true
                    }
                }
                if (!requeued) {
                    task.deferred.complete(CoverOutcome.Failure(key, "playback", false, result.totalMs))
                }
            }

            is PipelineOutcome.Failed -> {
                val reason = if (task.target.identity.isAdult) ADULT_FAILURE_PREFIX + result.reason else result.reason
                runCatching { store.markFailure(key, reason) }
                task.deferred.complete(
                    CoverOutcome.Failure(key, result.reason, result.hadPrevious, result.totalMs),
                )
            }

            is PipelineOutcome.Superseded -> {
                // 结果可能由新任务提供；此 deferred 已完成或忽略
                task.deferred.complete(CoverOutcome.Failure(key, "superseded", false, 0L))
            }
        }
    }

    private suspend fun executePipeline(task: PendingTask, running: RunningTask): PipelineOutcome {
        val startedAt = clock()
        val target = task.target
        val key = target.mediaKey
        val manual = task.manual
        val frameOnly = task.frameOnly
        val allowFrame = task.allowFrame
        val attempts = ArrayList<CoverAttemptLog>()
        var totalBytes = 0L

        try {
            // 阶段 0：已保存封面
            val previous = withContext(Dispatchers.IO) { store.readValid(key) }
            if (!manual && previous != null) {
                return PipelineOutcome.UpToDate(previous.first)
            }
            val expectedVersion = previous?.first?.version ?: withContext(Dispatchers.IO) { store.version(key) }
            val hadPrevious = previous != null
            // 截帧封面优先使用整帧签名；旧版封面没有整帧签名时退回到竖版裁切签名比对。
            val previousSignature = if (manual && previous != null &&
                previous.first.source == CoverSource.VIDEO_FRAME
            ) {
                previous.first.frameSignature
            } else {
                null
            }
            val previousPortraitSignature = if (manual && previous != null &&
                previous.first.source == CoverSource.VIDEO_FRAME && previous.first.frameSignature == null
            ) {
                CoverImageCodec.signatureOf(previous.second)
            } else {
                null
            }
            val previousSampleMs = previous?.first?.samplePositionMs
            val job = coroutineContext[Job]
            val cancellationCheck = { job?.isActive == false || isPlaybackActive() }
            val request = CoverQuery.fromTitle(target.title, target.identity.durationMs, target.identity.isAdult)

            suspend fun commit(
                processed: ProcessedCover,
                source: CoverSource,
                samplePositionMs: Long?,
                stageLogs: List<CoverAttemptLog>,
                landscape: ProcessedCover? = null,
                frameSignature: Long? = null,
            ): PipelineOutcome {
                val record = withContext(Dispatchers.IO) {
                    store.save(
                        mediaKey = key,
                        expectedVersion = expectedVersion,
                        bytes = processed.bytes,
                        source = source,
                        width = processed.width,
                        height = processed.height,
                        samplePositionMs = samplePositionMs,
                        identity = target.identity,
                        landscapeBytes = landscape?.bytes,
                        frameSignature = frameSignature,
                    )
                }
                if (record == null) {
                    val currentVersion = withContext(Dispatchers.IO) { store.version(key) }
                    val reason = if (currentVersion != expectedVersion) "stale" else "storage_failed"
                    logSummary(key, null, startedAt, totalBytes, stageLogs + CoverAttemptLog(key, reason, 0, 0, false, reason))
                    return PipelineOutcome.Failed(reason, clock() - startedAt, totalBytes, hadPrevious)
                }
                val totalMs = clock() - startedAt
                logSummary(key, source, startedAt, totalBytes, stageLogs)
                return PipelineOutcome.Saved(record, totalMs, totalBytes)
            }

            suspend fun tryRemoteImage(
                source: CoverSource,
                url: String?,
                lan: Boolean,
                headers: Map<String, String> = emptyMap(),
            ): PipelineOutcome? {
                if (url.isNullOrBlank()) return null
                val stageStart = clock()
                val bytes = try {
                    withContext(Dispatchers.IO) {
                        imageHttp.getBytes(url, allowCleartextLan = lan, headers = headers)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    attempts += CoverAttemptLog(key, source.name, clock() - stageStart, 0, false, "fetch_failed")
                    null
                } ?: return null
                totalBytes += bytes.size
                val processed = CoverImageCodec.process(bytes)
                if (processed == null) {
                    attempts += CoverAttemptLog(
                        key, source.name, clock() - stageStart, bytes.size.toLong(), false, "invalid_image",
                    )
                    return null
                }
                if (manual && previous != null && previous.first.source == source &&
                    CoverImageCodec.isSameImage(processed.bytes, previous.second)
                ) {
                    attempts += CoverAttemptLog(
                        key, source.name, clock() - stageStart, bytes.size.toLong(), false, "same_as_current",
                    )
                    return null
                }
                attempts += CoverAttemptLog(
                    key, source.name, clock() - stageStart, bytes.size.toLong(), true, null,
                )
                return commit(processed, source, null, attempts.toList())
            }

            // 用户手动固定的候选：直接使用该候选的封面，不回退 DLNA/多站检索，避免固定后又被换回错误封面。
            val pinnedMeta = if (frameOnly || request == null) {
                null
            } else {
                try {
                    metadataRepository.peek(request)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }?.takeIf { it.pinned }
            if (pinnedMeta != null) {
                val url = pinnedMeta.coverUrl?.takeIf { it.isNotBlank() }
                if (url == null) {
                    attempts += CoverAttemptLog(key, CoverSource.ONLINE_METADATA.name, 0, 0, false, "pinned_no_cover")
                    return finishFailure(startedAt, totalBytes, attempts, hadPrevious, "pinned_no_cover")
                }
                val outcome = tryRemoteImage(CoverSource.ONLINE_METADATA, url, false, onlineHeaders())
                if (outcome is PipelineOutcome.Saved) return outcome
                return finishFailure(startedAt, totalBytes, attempts, hadPrevious, "pinned_cover_failed")
            }

            // 阶段 1：DLNA albumArtURI
            val lanHeaders = mapOf("User-Agent" to COVER_USER_AGENT, "Accept" to "image/*,*/*;q=0.8")
            if (!frameOnly && !target.identity.isAdult) {
                tryRemoteImage(CoverSource.DLNA_ALBUM_ART, target.albumArtUrl, true, lanHeaders)?.let { return it }
            }

            // 阶段 2：在线影视海报（仅发送片名/年份/时长等影视信息）
            if (!frameOnly && request != null) {
                val onlineStart = clock()
                val meta = try {
                    if (request.fingerprintOnly) metadataRepository.peek(request)
                    else metadataRepository.getOrFetch(request)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                val metaUrl = meta?.coverUrl?.takeIf { it.isNotBlank() }
                if (metaUrl != null) {
                    val outcome = tryRemoteImage(CoverSource.ONLINE_METADATA, metaUrl, false, onlineHeaders())
                    if (outcome != null) {
                        if (outcome is PipelineOutcome.Saved) return outcome
                    }
                }
                // 元数据未提供可用封面时回退多站检索
                if (request.adult) {
                    if (metaUrl?.startsWith("https://thumb.theporndb.net/") == true &&
                        meta.backdropUrl != metaUrl
                    ) {
                        tryRemoteImage(CoverSource.ONLINE_METADATA, meta.backdropUrl, false, onlineHeaders())
                            ?.let { return it }
                    }
                    val size = target.identity.sizeBytes
                    val url = target.resourceUrl
                    if (size != null && !url.isNullOrBlank() && !cancellationCheck()) {
                        val matched = try {
                            val hash = withContext(Dispatchers.IO) { VideoFingerprint.fromDlna(url, size) }
                            if (hash != null && !cancellationCheck()) ThePornDb.byFingerprint(hash, clock()) else null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        if (matched != null) {
                            metadataRepository.saveFingerprintMatch(request, matched)
                            tryRemoteImage(CoverSource.ONLINE_METADATA, matched.coverUrl, false, onlineHeaders())
                                ?.let { return it }
                        }
                    }
                }
                if (!request.adult && onlineStart > 0 && !isPlaybackOrCancelled(cancellationCheck)) {
                    val searchStart = clock()
                    val accept: (ByteArray) -> Boolean = { bytes -> CoverImageCodec.validateCover(bytes).acceptable }
                    val bytes = try {
                        onlineFetcher.fetchRankedBytes(request, accept)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    if (bytes != null) {
                        totalBytes += bytes.size
                        val processed = CoverImageCodec.process(bytes)
                        if (processed != null) {
                            if (manual && previous != null &&
                                previous.first.source == CoverSource.ONLINE_SEARCH &&
                                CoverImageCodec.isSameImage(processed.bytes, previous.second)
                            ) {
                                attempts += CoverAttemptLog(
                                    key, CoverSource.ONLINE_SEARCH.name, clock() - searchStart,
                                    bytes.size.toLong(), false, "same_as_current",
                                )
                            } else {
                                attempts += CoverAttemptLog(
                                    key, CoverSource.ONLINE_SEARCH.name, clock() - searchStart,
                                    bytes.size.toLong(), true, null,
                                )
                                return commit(processed, CoverSource.ONLINE_SEARCH, null, attempts.toList())
                            }
                        } else {
                            attempts += CoverAttemptLog(
                                key, CoverSource.ONLINE_SEARCH.name, clock() - searchStart,
                                bytes.size.toLong(), false, "invalid_image",
                            )
                        }
                    } else {
                        attempts += CoverAttemptLog(
                            key, CoverSource.ONLINE_SEARCH.name, clock() - searchStart,
                            0, false, "no_match",
                        )
                    }
                }
            } else if (!frameOnly) {
                attempts += CoverAttemptLog(key, "ONLINE", 0, 0, false, "no_query")
            }

            // 阶段 2.5：DLNA 缩略图（部分服务器会返回下载站 Logo、片头截图等占位图，故放在在线海报之后）
            if (!frameOnly && !target.identity.isAdult && !target.thumbnailUrl.isNullOrBlank() &&
                target.thumbnailUrl != target.albumArtUrl
            ) {
                tryRemoteImage(CoverSource.DLNA_THUMBNAIL, target.thumbnailUrl, true, lanHeaders)?.let { return it }
            }

            // 阶段 4/5：内嵌封面与视频典型帧（Range-only、共享预算、播放中暂停）
            val videoUrl = target.resourceUrl?.takeIf {
                !it.isNullOrBlank() && LanHttpPolicy.isAllowed(it, allowCleartextLan = true)
            }
            if (videoUrl == null) {
                attempts += CoverAttemptLog(key, "VIDEO", 0, 0, false, "no_video_url")
                return finishFailure(startedAt, totalBytes, attempts, hadPrevious, "no_video_url")
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                attempts += CoverAttemptLog(key, "VIDEO", 0, 0, false, "unsupported_api")
                return finishFailure(startedAt, totalBytes, attempts, hadPrevious, "unsupported_api")
            }
            if (isPlaybackActive()) return PipelineOutcome.PlaybackPaused(clock() - startedAt)

            // 阶段 3：内嵌封面
            if (!frameOnly) {
                val embeddedStart = clock()
                val embeddedBudget = FrameBudget(
                    deadlineAtMs = clock() + EMBEDDED_BUDGET_MS,
                    byteLimit = EMBEDDED_BYTE_LIMIT,
                    isCancelled = cancellationCheck,
                )
                val embedded = if (target.identity.isAdult) EmbeddedResult.Missing("skip_untrusted_art")
                    else frameExtractor.extractEmbeddedPicture(videoUrl, embeddedBudget)
                totalBytes += embeddedBudget.bytesRead()
                when (embedded) {
                    is EmbeddedResult.Found -> {
                        val processed = CoverImageCodec.process(embedded.bytes)
                        if (processed != null) {
                            if (manual && previous != null &&
                                previous.first.source == CoverSource.EMBEDDED &&
                                CoverImageCodec.isSameImage(processed.bytes, previous.second)
                            ) {
                                attempts += CoverAttemptLog(
                                    key, CoverSource.EMBEDDED.name, clock() - embeddedStart,
                                    embeddedBudget.bytesRead(), false, "same_as_current",
                                )
                            } else {
                                attempts += CoverAttemptLog(
                                    key, CoverSource.EMBEDDED.name, clock() - embeddedStart,
                                    embeddedBudget.bytesRead(), true, null,
                                )
                                return commit(processed, CoverSource.EMBEDDED, null, attempts.toList())
                            }
                        } else {
                            attempts += CoverAttemptLog(
                                key, CoverSource.EMBEDDED.name, clock() - embeddedStart,
                                embeddedBudget.bytesRead(), false, "invalid_image",
                            )
                        }
                    }

                    EmbeddedResult.Cancelled -> {
                        attempts += CoverAttemptLog(
                            key, CoverSource.EMBEDDED.name, clock() - embeddedStart,
                            embeddedBudget.bytesRead(), false, "cancelled",
                        )
                        if (!isPlaybackOrCancelled(cancellationCheck)) {
                            return PipelineOutcome.PlaybackPaused(clock() - startedAt)
                        }
                        return PipelineOutcome.Superseded(clock() - startedAt)
                    }

                    is EmbeddedResult.Missing -> {
                        attempts += CoverAttemptLog(
                            key, CoverSource.EMBEDDED.name, clock() - embeddedStart,
                            embeddedBudget.bytesRead(), false, embedded.reason,
                        )
                    }
                }
            }

            // 阶段 4：视频典型帧
            if (!allowFrame) {
                attempts += CoverAttemptLog(key, CoverSource.VIDEO_FRAME.name, 0, 0, false, "frame_fallback_disabled")
                return finishFailure(startedAt, totalBytes, attempts, hadPrevious, "no_online_cover")
            }
            if (isPlaybackActive()) return PipelineOutcome.PlaybackPaused(clock() - startedAt)
            if (cancellationCheck()) return PipelineOutcome.Superseded(clock() - startedAt)
            val frameStart = clock()
            val frameBudget = FrameBudget(
                deadlineAtMs = clock() + FrameSamplePolicy.FRAME_BUDGET_MS,
                byteLimit = FrameSamplePolicy.BYTE_BUDGET,
                isCancelled = cancellationCheck,
            )
            val frames = frameExtractor.extractBestFrame(
                resourceUrl = videoUrl,
                durationHintMs = target.identity.durationMs,
                manual = manual,
                previousSampleMs = previousSampleMs,
                previousSignature = previousSignature,
                random = random(),
                budget = frameBudget,
                previousPortraitSignature = previousPortraitSignature,
            )
            totalBytes += frameBudget.bytesRead()
            return when (frames) {
                is FrameExtractionResult.Best -> {
                    // 截帧同时生成竖版（首页封面）与横版（详情页海报）两个版本。
                    val processed = CoverImageCodec.processFrame(frames.bytes)
                    if (processed == null) {
                        attempts += CoverAttemptLog(
                            key, CoverSource.VIDEO_FRAME.name, clock() - frameStart,
                            frames.bytesRead, false, "invalid_frame",
                        )
                        finishFailure(startedAt, totalBytes, attempts, hadPrevious, "invalid_frame")
                    } else {
                        attempts += CoverAttemptLog(
                            key, CoverSource.VIDEO_FRAME.name, clock() - frameStart,
                            frames.bytesRead, true, null,
                        )
                        commit(
                            processed = processed.portrait,
                            source = CoverSource.VIDEO_FRAME,
                            samplePositionMs = frames.samplePositionMs,
                            stageLogs = attempts.toList(),
                            landscape = processed.landscape,
                            frameSignature = processed.portrait.signature,
                        )
                    }
                }

                is FrameExtractionResult.NoDifferent -> {
                    attempts += CoverAttemptLog(
                        key, CoverSource.VIDEO_FRAME.name, clock() - frameStart,
                        frames.bytesRead, false, "duplicate_of_existing",
                    )
                    logSummary(key, null, startedAt, totalBytes, attempts)
                    PipelineOutcome.NoDifferent(clock() - startedAt)
                }

                is FrameExtractionResult.Cancelled -> {
                    if (isPlaybackActive()) {
                        PipelineOutcome.PlaybackPaused(clock() - startedAt)
                    } else {
                        PipelineOutcome.Superseded(clock() - startedAt)
                    }
                }

                is FrameExtractionResult.Failed -> {
                    attempts += CoverAttemptLog(
                        key, CoverSource.VIDEO_FRAME.name, clock() - frameStart,
                        frames.bytesRead, false, frames.reason,
                    )
                    finishFailure(startedAt, totalBytes, attempts, hadPrevious, frames.reason)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return finishFailure(startedAt, totalBytes, attempts, false, "error:${e.javaClass.simpleName}")
        }
    }

    private fun isPlaybackOrCancelled(cancellationCheck: () -> Boolean): Boolean {
        if (isPlaybackActive()) return false
        return cancellationCheck()
    }

    private fun finishFailure(
        startedAt: Long,
        totalBytes: Long,
        attempts: List<CoverAttemptLog>,
        hadPrevious: Boolean,
        reason: String,
    ): PipelineOutcome.Failed {
        val totalMs = clock() - startedAt
        logSummary(null, null, startedAt, totalBytes, attempts)
        return PipelineOutcome.Failed(reason, totalMs, totalBytes, hadPrevious)
    }

    private fun logSummary(
        mediaKey: String?,
        source: CoverSource?,
        startedAt: Long,
        totalBytes: Long,
        attempts: List<CoverAttemptLog>,
    ) {
        val stages = attempts.joinToString("; ") { attempt ->
            val reason = attempt.reason?.let { ",reason=${sanitizeReasonForLog(it)}" }.orEmpty()
            "${attempt.stage}:${if (attempt.success) "ok" else "fail"}(${attempt.durationMs}ms/${attempt.bytesRead}B$reason)"
        }
        val keyPrefix = mediaKey?.take(16)?.let { sanitizeUrlForLog(it) } ?: "-"
        Log.i(
            TAG,
            "cover key=$keyPrefix final=${source?.label ?: "none"} total=${clock() - startedAt}ms " +
                "bytes=$totalBytes stages=[$stages]",
        )
    }

    /** 失败原因可能来自网络异常信息，统一去掉其中的 URL，避免日志泄露带凭证地址。 */
    private fun sanitizeReasonForLog(text: String): String =
        text.replace(URL_IN_TEXT, "<url>").take(160)

    private fun onlineHeaders(): Map<String, String> = mapOf(
        "User-Agent" to COVER_USER_AGENT,
        "Accept" to "image/*,*/*;q=0.8",
        "Referer" to "https://movie.douban.com/",
    )

    private class PendingTask(
        val target: CoverTarget,
        val manual: Boolean,
        val priority: Long,
        val sequence: Long,
        val deferred: CompletableDeferred<CoverOutcome> = CompletableDeferred(),
        val frameOnly: Boolean = false,
        val allowFrame: Boolean = true,
    )

    private class RunningTask(val task: PendingTask) {
        @Volatile
        var job: Job? = null

        @Volatile
        var superseded: Boolean = false

        val deferred: CompletableDeferred<CoverOutcome>
            get() = task.deferred
    }

    private sealed class PipelineOutcome {
        data class Saved(val record: CoverRecord, val totalMs: Long, val bytesRead: Long) : PipelineOutcome()
        data class UpToDate(val record: CoverRecord) : PipelineOutcome()
        data class NoDifferent(val totalMs: Long) : PipelineOutcome()
        data class PlaybackPaused(val totalMs: Long) : PipelineOutcome()
        data class Failed(
            val reason: String,
            val totalMs: Long,
            val bytesRead: Long,
            val hadPrevious: Boolean,
        ) : PipelineOutcome()

        data class Superseded(val totalMs: Long) : PipelineOutcome()
    }

    companion object {
        private const val ADULT_FAILURE_PREFIX = "adult-frame-v2:"
        const val MANUAL_PRIORITY = Long.MAX_VALUE / 2
        private const val IDLE_WAIT_MS = 250L
        private const val EMBEDDED_BUDGET_MS = 6_000L
        private const val EMBEDDED_BYTE_LIMIT = 8L * 1024 * 1024
        private const val COVER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        private const val TAG = "CoverEngine"
        private val URL_IN_TEXT = Regex("""https?://\S+""")
    }
}
