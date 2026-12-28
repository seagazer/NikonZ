package com.seagazer.nikz.transfer

import com.seagazer.nikz.protocol.AccessMode
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.PtpRc
import com.seagazer.nikz.protocol.PtpProtocolException
import com.seagazer.nikz.protocol.PtpSinkException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Sequential, resumable camera-to-phone download queue.
 *
 * - Chunked reads use 8 MiB chunks, halving down to 512 KiB when the camera rejects a size.
 * - Partial bytes are kept across link drops and pauses; after reconnecting/resuming, transfers resume from the partial file.
 * - Cancel is destructive: it removes the task and deletes its partial file to free storage.
 * - Standard-mode 0x101B failures fall back to Nikon 0x9431 and finally to whole-object 0x1009.
 * - One active transfer at a time: the PTP/IP command channel is a single serial pipe.
 */
class TransferEngine(
    private val scope: CoroutineScope,
    private val source: TransferCamera,
    private val sinkFactory: DownloadSinkFactory,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nanoTime: () -> Long = System::nanoTime,
    private val onCompleted: (CameraMedia, PublishedFile) -> Unit = { _, _ -> },
) {
    companion object {
        const val INITIAL_CHUNK = 8 * 1024 * 1024
        const val MIN_CHUNK = 512 * 1024
        const val CHUNK_TIMEOUT_MS = 30_000
        const val WHOLE_TIMEOUT_MS = 35_000
        const val RECONNECT_TIMEOUT_MS = 25_000L
        private const val MAX_RECONNECTS_PER_TASK = 4
        private const val MAX_WHOLE_RETRIES = 2
        private const val MAX_BUSY_RETRIES = 6
        private const val EMIT_INTERVAL_NS = 80_000_000L
        private const val SPEED_WINDOW_NS = 2_000_000_000L

        fun taskId(cameraKey: String, media: CameraMedia): String =
            "$cameraKey|${media.handle}|${media.size}|${media.fileName}"
    }

    private enum class Method { PARTIAL_101B, NIKON_EX }

    private sealed interface Outcome {
        data object Complete : Outcome
        data object Cancelled : Outcome
        data object Paused : Outcome
        data object NeedWhole : Outcome
        data class Failed(val message: String) : Outcome
    }

    private val stateLock = Any()
    private val tasks = LinkedHashMap<String, TransferTask>()
    /** Tasks of the current transfer batch ("本次传输"); shown in the summary instead of accumulated history. */
    private val batchIds = LinkedHashSet<String>()
    private val cancelRequests = ConcurrentHashMap.newKeySet<String>()
    private val pauseRequests = ConcurrentHashMap.newKeySet<String>()
    private val workerMutex = Mutex()
    private val emitLock = Any()
    private val speedLock = Any()
    private val speedSamples = ArrayDeque<Pair<Long, Long>>()
    private var speedCounter = 0L
    private var lastEmitNs = 0L

    @Volatile private var activeTaskId: String? = null

    private val _snapshot = MutableStateFlow(TransferSnapshot())
    val snapshot: StateFlow<TransferSnapshot> = _snapshot.asStateFlow()

    // ---------------------------------------------------------------- public queue API

    fun enqueue(items: List<CameraMedia>, cameraKey: String): Int {
        var changed = 0
        synchronized(stateLock) {
            val joined = ArrayList<String>(items.size)
            for (media in items) {
                val id = taskId(cameraKey, media)
                val existing = tasks[id]
                when {
                    existing == null -> {
                        tasks[id] = TransferTask(id = id, media = media, cameraKey = cameraKey)
                        joined.add(id)
                        changed++
                    }
                    existing.status == TransferStatus.FAILED || existing.status == TransferStatus.PAUSED -> {
                        cancelRequests.remove(id)
                        pauseRequests.remove(id)
                        tasks[id] = existing.copy(status = TransferStatus.QUEUED, error = null, speedBps = 0.0)
                        joined.add(id)
                        changed++
                    }
                }
            }
            if (joined.isNotEmpty()) joinBatchLocked(joined)
        }
        if (changed > 0) {
            emit(true)
            kick()
        }
        return changed
    }

    fun pause(taskId: String) {
        var changed = false
        synchronized(stateLock) {
            val t = tasks[taskId] ?: return
            when (t.status) {
                TransferStatus.QUEUED -> {
                    tasks[taskId] = t.copy(status = TransferStatus.PAUSED, error = null, speedBps = 0.0)
                    changed = true
                }
                TransferStatus.PREPARING, TransferStatus.DOWNLOADING, TransferStatus.RETRYING -> {
                    if (taskId !in cancelRequests) pauseRequests.add(taskId)
                }
                else -> Unit
            }
        }
        if (changed) emit(true)
    }

    fun resume(taskId: String) {
        var changed = false
        synchronized(stateLock) {
            val t = tasks[taskId] ?: return
            if (t.status != TransferStatus.PAUSED) return
            cancelRequests.remove(taskId)
            pauseRequests.remove(taskId)
            tasks[taskId] = t.copy(status = TransferStatus.QUEUED, error = null, speedBps = 0.0)
            joinBatchLocked(listOf(taskId))
            changed = true
        }
        if (changed) {
            emit(true)
            kick()
        }
    }

    /** Cancels a task and cleans up: removes it from the queue and deletes its partially downloaded file. */
    fun cancel(taskId: String) {
        var discarded: TransferTask? = null
        synchronized(stateLock) {
            val t = tasks[taskId] ?: return
            when (t.status) {
                TransferStatus.PREPARING, TransferStatus.DOWNLOADING, TransferStatus.RETRYING, TransferStatus.PUBLISHING -> {
                    pauseRequests.remove(taskId)
                    cancelRequests.add(taskId)
                    return
                }
                TransferStatus.QUEUED, TransferStatus.PAUSED, TransferStatus.FAILED -> {
                    tasks.remove(taskId)
                    cancelRequests.remove(taskId)
                    pauseRequests.remove(taskId)
                    batchIds.remove(taskId)
                    discarded = t
                }
                TransferStatus.COMPLETED -> return
            }
        }
        discarded?.let { deletePartialQuietly(it) }
        emit(true)
    }

    fun retry(taskId: String) {
        var updated = false
        synchronized(stateLock) {
            val t = tasks[taskId] ?: return@synchronized
            if (t.status != TransferStatus.FAILED) return@synchronized
            cancelRequests.remove(taskId)
            pauseRequests.remove(taskId)
            tasks[taskId] = t.copy(status = TransferStatus.QUEUED, error = null, speedBps = 0.0)
            joinBatchLocked(listOf(taskId))
            updated = true
        }
        if (updated) {
            emit(true)
            kick()
        }
    }

    fun retryAllFailed(): Int {
        var n = 0
        synchronized(stateLock) {
            val joined = ArrayList<String>()
            tasks.forEach { (id, t) ->
                if (t.status == TransferStatus.FAILED) {
                    cancelRequests.remove(id)
                    pauseRequests.remove(id)
                    tasks[id] = t.copy(status = TransferStatus.QUEUED, error = null, speedBps = 0.0)
                    joined.add(id)
                    n++
                }
            }
            if (joined.isNotEmpty()) joinBatchLocked(joined)
        }
        if (n > 0) {
            emit(true)
            kick()
        }
        return n
    }

    /** Removes a completed task record from the list (files already published to the gallery are untouched). */
    fun remove(taskId: String) {
        val removed = synchronized(stateLock) {
            val t = tasks[taskId] ?: return@synchronized false
            if (t.status != TransferStatus.COMPLETED) return@synchronized false
            tasks.remove(taskId)
            batchIds.remove(taskId)
            true
        }
        if (removed) emit(true)
    }

    /** Clears finished records; failed tasks also drop their partial files since they can no longer be resumed. */
    fun clearFinished() {
        val failed = ArrayList<TransferTask>()
        synchronized(stateLock) {
            val finished = tasks.values.filter { it.isFinished }
            for (t in finished) {
                tasks.remove(t.id)
                batchIds.remove(t.id)
                if (t.status == TransferStatus.FAILED) failed.add(t)
            }
        }
        failed.forEach { deletePartialQuietly(it) }
        emit(true)
    }

    fun isCompleted(taskId: String): Boolean = synchronized(stateLock) { tasks[taskId]?.status == TransferStatus.COMPLETED }
    fun completedTaskIds(): Set<String> = synchronized(stateLock) {
        tasks.values.filter { it.status == TransferStatus.COMPLETED }.map { it.id }.toSet()
    }
    fun hasActiveOrQueued(): Boolean = synchronized(stateLock) { tasks.values.any { it.isActive || it.status == TransferStatus.QUEUED } }

    /** Test/automation helper: waits until no queued or active task remains. */
    suspend fun awaitIdle(timeoutMs: Long = 20_000): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (hasActiveOrQueued()) delay(20)
            true
        } ?: false

    /** Adds [ids] to the current batch; starts a fresh batch when the previous one has no pending work left. */
    private fun joinBatchLocked(ids: Collection<String>) {
        val batchStillOpen = batchIds.any { id ->
            val t = tasks[id]
            t != null && (t.isActive || t.status == TransferStatus.QUEUED || t.status == TransferStatus.PAUSED)
        }
        if (!batchStillOpen) batchIds.clear()
        batchIds.addAll(ids)
    }

    private fun deletePartialQuietly(task: TransferTask) {
        runCatching { sinkFactory.deletePartial(task.cameraKey, task.media) }
    }

    // ---------------------------------------------------------------- worker

    private fun kick() {
        scope.launch {
            workerMutex.withLock { drainQueue() }
        }
    }

    private suspend fun drainQueue() {
        while (true) {
            val nextId = synchronized(stateLock) { tasks.values.firstOrNull { it.status == TransferStatus.QUEUED }?.id } ?: break
            processTask(nextId)
        }
        activeTaskId = null
        resetSpeed()
        emit(true)
    }

    private suspend fun processTask(taskId: String) {
        val task = synchronized(stateLock) { tasks[taskId] } ?: return
        if (task.status != TransferStatus.QUEUED) return
        val media = task.media
        val sink = try {
            sinkFactory.open(task.cameraKey, media)
        } catch (e: Exception) {
            failTask(taskId, "无法创建本地临时文件：${e.message ?: e.javaClass.simpleName}", task.bytesDone)
            return
        }
        activeTaskId = taskId
        resetSpeed()
        try {
            if (cancelRequests.remove(taskId)) {
                discardActiveTask(taskId, sink)
                return
            }
            if (pauseRequests.remove(taskId)) {
                pauseActiveTask(taskId, sink)
                return
            }
            var existing = sink.existingBytes.coerceAtLeast(0)
            if (media.size > 0 && existing > media.size) {
                sink.truncate(0)
                existing = 0
            }
            mutateTask(taskId) { it.copy(status = TransferStatus.PREPARING, bytesDone = existing, error = null, speedBps = 0.0) }
            emit(true)

            val outcome: Outcome = when {
                media.size > 0 && existing >= media.size -> Outcome.Complete
                media.size <= 0 -> downloadWhole(taskId, media, sink)
                else -> {
                    val initial = if (source.currentMode() == AccessMode.DIRECT) Method.NIKON_EX else Method.PARTIAL_101B
                    val chunked = downloadChunked(taskId, media, sink, initial)
                    if (chunked is Outcome.NeedWhole) {
                        mutateTask(taskId) { it.copy(status = TransferStatus.PREPARING, error = "分段读取不可用，改用整文件下载…", speedBps = 0.0) }
                        emit(true)
                        downloadWhole(taskId, media, sink)
                    } else chunked
                }
            }
            when (outcome) {
                Outcome.Complete -> publishTask(taskId, media, sink)
                Outcome.Cancelled -> discardActiveTask(taskId, sink)
                Outcome.Paused -> pauseActiveTask(taskId, sink)
                Outcome.NeedWhole -> failTask(taskId, "当前连接无法下载该文件，请重试", runCatching { sink.length() }.getOrDefault(0))
                is Outcome.Failed -> failTask(taskId, outcome.message, runCatching { sink.length() }.getOrDefault(0))
            }
        } catch (e: CancellationException) {
            failTask(taskId, "下载已中断，点击重试可续传", runCatching { sink.length() }.getOrDefault(task.bytesDone))
            throw e
        } catch (e: Exception) {
            failTask(taskId, "下载失败：${e.message ?: e.javaClass.simpleName}", runCatching { sink.length() }.getOrDefault(0))
        } finally {
            runCatching { sink.close() }
            activeTaskId = null
            resetSpeed()
            emit(true)
        }
    }

    private fun discardActiveTask(taskId: String, sink: DownloadSink) {
        runCatching { sink.discard() }
        val removed = synchronized(stateLock) {
            val t = tasks.remove(taskId)
            cancelRequests.remove(taskId)
            pauseRequests.remove(taskId)
            batchIds.remove(taskId)
            t
        }
        if (removed != null) deletePartialQuietly(removed)
        emit(true)
    }

    private fun pauseActiveTask(taskId: String, sink: DownloadSink) {
        val bytes = runCatching { sink.length() }.getOrNull()
        mutateTask(taskId) {
            it.copy(
                status = TransferStatus.PAUSED,
                bytesDone = (bytes ?: it.bytesDone).coerceAtLeast(0),
                speedBps = 0.0,
                error = null,
            )
        }
        emit(true)
    }

    private suspend fun downloadChunked(taskId: String, media: CameraMedia, sink: DownloadSink, initialMethod: Method): Outcome {
        var method = initialMethod
        var chunk = INITIAL_CHUNK
        var reconnectLeft = MAX_RECONNECTS_PER_TASK
        var busyRetries = 0
        var existing = sink.length()
        updateStatus(taskId, TransferStatus.DOWNLOADING, bytesDone = existing, error = null)
        emit(true)

        while (true) {
            if (cancelRequests.remove(taskId)) return Outcome.Cancelled
            if (pauseRequests.remove(taskId)) return Outcome.Paused
            if (existing >= media.size) return Outcome.Complete
            val requested = minOf(chunk.toLong(), media.size - existing).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val startOffset = existing
            var written = 0L
            val callback: (ByteArray, Int, Int) -> Unit = { b, o, l ->
                sink.append(b, o, l)
                written += l
                onBytes(taskId, startOffset + written)
            }
            try {
                val res = if (method == Method.PARTIAL_101B) {
                    source.fetchPartial(media, existing, requested, CHUNK_TIMEOUT_MS, callback)
                } else {
                    source.fetchNikonEx(media, existing, requested, CHUNK_TIMEOUT_MS, callback)
                }
                if (res.isOk) {
                    if (written <= 0) return Outcome.Failed("相机未返回数据（已下载 $existing / ${media.size} 字节）")
                    existing = startOffset + written
                    busyRetries = 0
                    if (written < requested) {
                        // The camera clamped the chunk size; adapt instead of repeatedly over-asking.
                        chunk = maxOf(MIN_CHUNK, written.toInt().coerceAtLeast(1))
                    }
                    mutateTask(taskId) { it.copy(status = TransferStatus.DOWNLOADING, bytesDone = existing, error = null) }
                    emit(false)
                    continue
                }

                // PTP-level error: discard a partially written chunk so the next attempt starts at the same offset.
                if (written > 0) {
                    sink.truncate(startOffset)
                    existing = startOffset
                }
                mutateTask(taskId) { it.copy(bytesDone = existing) }
                val code = res.code
                if (code == PtpRc.DEVICE_BUSY) {
                    busyRetries++
                    if (busyRetries > MAX_BUSY_RETRIES) return Outcome.Failed("相机忙，请稍后重试")
                    updateStatus(taskId, TransferStatus.RETRYING, bytesDone = existing, error = "相机忙，稍后重试（$busyRetries/$MAX_BUSY_RETRIES）")
                    emit(true)
                    delay(400L * busyRetries)
                    continue
                }
                busyRetries = 0
                if (code == PtpRc.INVALID_OBJECT_HANDLE) return Outcome.Failed("文件句柄已失效，请刷新相机相册后重试")
                when (method) {
                    Method.PARTIAL_101B -> {
                        method = Method.NIKON_EX
                        updateStatus(taskId, TransferStatus.RETRYING, bytesDone = existing, error = "0x101B 分段读取不可用，切换尼康分段读取…")
                        emit(true)
                        continue
                    }
                    Method.NIKON_EX -> {
                        if (source.currentMode() == AccessMode.DIRECT) {
                            if (chunk > MIN_CHUNK) {
                                chunk /= 2
                                updateStatus(taskId, TransferStatus.RETRYING, bytesDone = existing, error = "相机限制分块大小，降为 ${chunk / 1024} KB 重试")
                                emit(true)
                                continue
                            }
                            return Outcome.Failed("分段读取失败：${PtpRc.describe(code)}（0x%04X）".format(code))
                        }
                        return Outcome.NeedWhole
                    }
                }
            } catch (e: PtpSinkException) {
                if (written > 0) runCatching { sink.truncate(startOffset) }
                return Outcome.Failed("写入本地文件失败：${e.message ?: "存储空间不足"}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: PtpProtocolException) {
                if (written > 0) runCatching { sink.truncate(startOffset) }
                existing = startOffset
                if (cancelRequests.remove(taskId)) return Outcome.Cancelled
                if (pauseRequests.remove(taskId)) return Outcome.Paused
                reconnectLeft--
                if (reconnectLeft < 0) return Outcome.Failed("传输协议错误：${e.message}（已保留 $existing 字节）")
                updateStatus(taskId, TransferStatus.RETRYING, bytesDone = existing, error = "数据校验异常，正在恢复连接（剩余 $reconnectLeft 次）…")
                emit(true)
                if (!reconnectCamera()) return Outcome.Failed("连接已断开（已保留 $existing 字节），重新连接后可点击重试续传")
                if (source.currentMode() == AccessMode.DIRECT) method = Method.NIKON_EX
                updateStatus(taskId, TransferStatus.DOWNLOADING, bytesDone = existing, error = null)
                emit(true)
            } catch (e: Exception) {
                // Link dropped mid-stream: bytes already written are a verified prefix and are kept for resume.
                existing = startOffset + written
                mutateTask(taskId) { it.copy(bytesDone = existing) }
                if (cancelRequests.remove(taskId)) return Outcome.Cancelled
                if (pauseRequests.remove(taskId)) return Outcome.Paused
                reconnectLeft--
                if (reconnectLeft < 0) return Outcome.Failed("网络中断（已下载 $existing / ${media.size} 字节），点击重试可续传")
                resetSpeed()
                updateStatus(taskId, TransferStatus.RETRYING, bytesDone = existing, error = "连接中断，正在重连并续传（剩余 $reconnectLeft 次）…")
                emit(true)
                if (!reconnectCamera()) return Outcome.Failed("连接已断开（已下载 $existing / ${media.size} 字节），重新连接后可点击重试续传")
                if (source.currentMode() == AccessMode.DIRECT) {
                    method = Method.NIKON_EX
                    chunk = INITIAL_CHUNK
                }
                updateStatus(taskId, TransferStatus.DOWNLOADING, bytesDone = existing, error = null)
                emit(true)
            }
        }
    }

    private suspend fun downloadWhole(taskId: String, media: CameraMedia, sink: DownloadSink): Outcome {
        var tries = 0
        while (true) {
            sink.truncate(0)
            mutateTask(taskId) { it.copy(bytesDone = 0, status = TransferStatus.DOWNLOADING, error = null, speedBps = 0.0) }
            emit(true)
            if (cancelRequests.remove(taskId)) return Outcome.Cancelled
            if (pauseRequests.remove(taskId)) return Outcome.Paused
            var written = 0L
            try {
                val res = source.fetchWhole(media, WHOLE_TIMEOUT_MS) { b, o, l ->
                    sink.append(b, o, l)
                    written += l
                    onBytes(taskId, written)
                }
                if (!res.isOk) return Outcome.Failed("相机拒绝下载：${PtpRc.describe(res.code)}")
                if (media.size > 0 && written != media.size) {
                    return Outcome.Failed("文件大小不一致（收到 $written / 期望 ${media.size} 字节）")
                }
                if (written <= 0) return Outcome.Failed("相机未返回文件内容")
                mutateTask(taskId) { it.copy(bytesDone = written, totalBytes = if (it.totalBytes > 0) it.totalBytes else written) }
                emit(true)
                return Outcome.Complete
            } catch (e: PtpSinkException) {
                return Outcome.Failed("写入本地文件失败：${e.message ?: "存储空间不足"}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cancelRequests.remove(taskId)) return Outcome.Cancelled
                if (pauseRequests.remove(taskId)) return Outcome.Paused
                tries++
                val got = runCatching { sink.length() }.getOrDefault(written)
                if (tries > MAX_WHOLE_RETRIES) return Outcome.Failed("下载中断（已收到 $got 字节），点击重试将重新下载")
                resetSpeed()
                updateStatus(taskId, TransferStatus.RETRYING, bytesDone = got, error = "连接中断，正在重试整文件下载（$tries/$MAX_WHOLE_RETRIES）…")
                emit(true)
                if (!reconnectCamera()) return Outcome.Failed("连接已断开，重新连接后可点击重试")
            }
        }
    }

    private suspend fun publishTask(taskId: String, media: CameraMedia, sink: DownloadSink) {
        if (cancelRequests.remove(taskId)) {
            discardActiveTask(taskId, sink)
            return
        }
        if (pauseRequests.remove(taskId)) {
            pauseActiveTask(taskId, sink)
            return
        }
        val length = sink.length()
        if (media.size > 0 && length != media.size) {
            failTask(taskId, "文件大小校验失败（$length / ${media.size} 字节），请点击重试续传", length)
            return
        }
        if (length <= 0) {
            failTask(taskId, "下载内容为空", length)
            return
        }
        mutateTask(taskId) { it.copy(status = TransferStatus.PUBLISHING, bytesDone = length, totalBytes = if (it.totalBytes > 0) it.totalBytes else length, error = null) }
        emit(true)
        val published: PublishedFile? = try {
            sink.publish(media)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failTask(taskId, "保存到系统图库失败：${e.message ?: e.javaClass.simpleName}", length)
            return
        }
        if (published == null) {
            failTask(taskId, "保存到系统图库失败", length)
            return
        }
        cancelRequests.remove(taskId)
        pauseRequests.remove(taskId)
        mutateTask(taskId) {
            it.copy(
                status = TransferStatus.COMPLETED,
                bytesDone = length,
                totalBytes = if (it.totalBytes > 0) it.totalBytes else length,
                localUri = published.uri,
                localMediaId = published.id,
                completedAt = clock(),
                error = null,
                speedBps = 0.0,
            )
        }
        runCatching { onCompleted(media, published) }
        emit(true)
    }

    private fun failTask(taskId: String, message: String, bytesDone: Long) {
        mutateTask(taskId) {
            it.copy(
                status = TransferStatus.FAILED,
                error = message,
                bytesDone = bytesDone.coerceAtLeast(0),
                speedBps = 0.0,
            )
        }
        emit(true)
    }

    private fun updateStatus(taskId: String, status: TransferStatus, bytesDone: Long? = null, error: String? = null) {
        mutateTask(taskId) {
            it.copy(status = status, bytesDone = bytesDone ?: it.bytesDone, error = error ?: if (status == TransferStatus.RETRYING) it.error else null)
        }
    }

    private fun mutateTask(taskId: String, transform: (TransferTask) -> TransferTask) {
        synchronized(stateLock) {
            val t = tasks[taskId] ?: return
            tasks[taskId] = transform(t)
        }
    }

    private suspend fun reconnectCamera(): Boolean = try {
        withTimeoutOrNull(RECONNECT_TIMEOUT_MS) { source.reconnectForTransfer() } ?: source.isConnected()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    // ---------------------------------------------------------------- progress & snapshot

    private fun onBytes(taskId: String, newBytes: Long) {
        var delta = 0L
        synchronized(stateLock) {
            val t = tasks[taskId] ?: return
            val clamped = if (t.totalBytes > 0) newBytes.coerceAtMost(t.totalBytes) else newBytes
            delta = clamped - t.bytesDone
            if (delta <= 0) return
            tasks[taskId] = t.copy(bytesDone = clamped)
        }
        if (delta > 0) {
            synchronized(speedLock) {
                speedCounter += delta
                speedSamples.addLast(nanoTime() to speedCounter)
                while (speedSamples.size > 256) speedSamples.removeFirst()
            }
            emit(false)
        }
    }

    private fun resetSpeed() {
        synchronized(speedLock) {
            speedSamples.clear()
        }
    }

    private fun currentSpeedBps(now: Long): Double = synchronized(speedLock) {
        while (speedSamples.isNotEmpty() && now - speedSamples.first().first > SPEED_WINDOW_NS) speedSamples.removeFirst()
        if (speedSamples.size < 2) return 0.0
        val last = speedSamples.last()
        if (now - last.first > SPEED_WINDOW_NS) return 0.0
        val first = speedSamples.first()
        val dt = (last.first - first.first) / 1_000_000_000.0
        if (dt <= 0.02) 0.0 else (last.second - first.second) / dt
    }

    private fun emit(force: Boolean) {
        synchronized(emitLock) {
            val now = nanoTime()
            if (!force && now - lastEmitNs < EMIT_INTERVAL_NS) return
            lastEmitNs = now
            val activeId = activeTaskId
            val speed = if (activeId != null) currentSpeedBps(now) else 0.0
            val list: List<TransferTask>
            val activeCount: Int
            val batchDone: Long
            val batchTotal: Long
            val batchTaskIds: Set<String>
            synchronized(stateLock) {
                list = tasks.values.map { t ->
                    if (t.isActive) t.copy(speedBps = if (t.id == activeId) speed else 0.0) else if (t.speedBps != 0.0) t.copy(speedBps = 0.0) else t
                }
                activeCount = list.count { it.isActive }
                batchTaskIds = batchIds.toSet()
                val batchTasks = list.filter { it.id in batchTaskIds }
                batchDone = batchTasks.sumOf { it.bytesDone.coerceAtLeast(0) }
                batchTotal = batchTasks.sumOf { it.totalBytes.coerceAtLeast(0) }
            }
            _snapshot.value = TransferSnapshot(
                tasks = list,
                activeCount = activeCount,
                speedBps = speed,
                batchTaskIds = batchTaskIds,
                batchBytesDone = batchDone,
                batchTotalBytes = batchTotal,
                activeTaskId = activeId,
            )
        }
    }
}
