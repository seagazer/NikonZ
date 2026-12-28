package com.seagazer.nikz.transfer

import com.seagazer.nikz.protocol.AccessMode
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.PtpDataResult

enum class TransferStatus { QUEUED, PREPARING, DOWNLOADING, RETRYING, PUBLISHING, PAUSED, COMPLETED, FAILED }

data class TransferTask(
    val id: String,
    val media: CameraMedia,
    val cameraKey: String,
    val status: TransferStatus = TransferStatus.QUEUED,
    val bytesDone: Long = 0L,
    val totalBytes: Long = media.size,
    val speedBps: Double = 0.0,
    val error: String? = null,
    val localUri: String? = null,
    val localMediaId: Long? = null,
    val completedAt: Long = 0L,
) {
    val isActive: Boolean
        get() = status == TransferStatus.PREPARING || status == TransferStatus.DOWNLOADING ||
            status == TransferStatus.RETRYING || status == TransferStatus.PUBLISHING
    val isFinished: Boolean
        get() = status == TransferStatus.COMPLETED || status == TransferStatus.FAILED
    val progress: Float
        get() = if (totalBytes > 0) (bytesDone.toDouble() / totalBytes).coerceIn(0.0, 1.0).toFloat() else 0f
}

data class TransferSnapshot(
    val tasks: List<TransferTask> = emptyList(),
    val activeCount: Int = 0,
    val speedBps: Double = 0.0,
    /** Tasks belonging to the current transfer batch (the most recent enqueue/resume wave), not history. */
    val batchTaskIds: Set<String> = emptySet(),
    val batchBytesDone: Long = 0L,
    val batchTotalBytes: Long = 0L,
    val activeTaskId: String? = null,
) {
    val isTransferring: Boolean get() = activeCount > 0
    val hasQueued: Boolean get() = tasks.any { it.status == TransferStatus.QUEUED }
    val hasPaused: Boolean get() = tasks.any { it.status == TransferStatus.PAUSED }
    val batchTasks: List<TransferTask> get() = tasks.filter { it.id in batchTaskIds }
    val batchProgress: Float
        get() = if (batchTotalBytes > 0) (batchBytesDone.toDouble() / batchTotalBytes).coerceIn(0.0, 1.0).toFloat() else 0f
}

data class PublishedFile(val uri: String, val id: Long)

/** Durable target for one download: a resumable partial file plus publishing into the user's gallery. */
interface DownloadSink {
    val existingBytes: Long
    fun length(): Long
    fun append(buffer: ByteArray, offset: Int, length: Int)
    fun truncate(length: Long)
    suspend fun publish(media: CameraMedia): PublishedFile?
    /** Closes the sink and deletes its partial file (cancel cleanup). */
    fun discard()
    fun close()
}

interface DownloadSinkFactory {
    fun open(cameraKey: String, media: CameraMedia): DownloadSink

    /** Deletes any partial file for [media] when no sink is currently open. */
    fun deletePartial(cameraKey: String, media: CameraMedia)
}

/** Camera operations used by [TransferEngine]; implemented on-device by the session manager. */
interface TransferCamera {
    fun currentMode(): AccessMode
    fun isConnected(): Boolean
    suspend fun fetchPartial(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult
    suspend fun fetchNikonEx(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult
    suspend fun fetchWhole(media: CameraMedia, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult
    suspend fun reconnectForTransfer(): Boolean
}
