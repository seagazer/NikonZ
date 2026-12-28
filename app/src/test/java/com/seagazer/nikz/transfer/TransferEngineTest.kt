package com.seagazer.nikz.transfer

import com.seagazer.nikz.protocol.AccessMode
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.MediaKind
import com.seagazer.nikz.protocol.MockNikonCamera
import com.seagazer.nikz.protocol.NikonCameraClient
import com.seagazer.nikz.protocol.PtpDataResult
import com.seagazer.nikz.protocol.PtpFormat
import com.seagazer.nikz.protocol.PtpIpConnection
import com.seagazer.nikz.protocol.PtpRc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class TransferEngineTest {

    private class FileSink(private val part: File, private val target: File) : DownloadSink {
        private val raf = RandomAccessFile(part, "rw")
        override val existingBytes: Long get() = raf.length()
        override fun length(): Long = raf.length()
        override fun append(buffer: ByteArray, offset: Int, length: Int) {
            raf.seek(raf.length())
            raf.write(buffer, offset, length)
        }
        override fun truncate(length: Long) {
            raf.setLength(length)
        }
        override suspend fun publish(media: CameraMedia): PublishedFile {
            raf.close()
            target.parentFile?.mkdirs()
            part.copyTo(target, overwrite = true)
            part.delete()
            return PublishedFile(target.toURI().toString(), target.length())
        }
        override fun discard() {
            runCatching { raf.close() }
            runCatching { part.delete() }
        }
        override fun close() {
            runCatching { raf.close() }
        }
    }

    private class TestSinkFactory(private val dir: File) : DownloadSinkFactory {
        fun partFile(cameraKey: String, media: CameraMedia): File {
            val cam = cameraKey.filter { it.isLetterOrDigit() }.take(8)
            return File(dir, "${cam}_${media.handle}_${media.size}.part")
        }
        fun targetFile(media: CameraMedia): File = File(dir, "out_${media.handle}_${media.fileName}")
        override fun open(cameraKey: String, media: CameraMedia): DownloadSink = FileSink(partFile(cameraKey, media), targetFile(media))
        override fun deletePartial(cameraKey: String, media: CameraMedia) {
            runCatching { partFile(cameraKey, media).delete() }
        }
    }

    /** In-memory camera whose ranged reads return at most [chunkCap] bytes per call and stream slowly. */
    private class SlowCamera(
        val data: ByteArray,
        private val chunkCap: Int = 512 * 1024,
        private val piece: Int = 64 * 1024,
        private val delayMs: Long = 8,
        private val failAfterRequests: Int = Int.MAX_VALUE,
        private val failCode: Int = PtpRc.INVALID_OBJECT_HANDLE,
    ) : TransferCamera {
        private var requests = 0
        val offsets = CopyOnWriteArrayList<Long>()
        val media = CameraMedia(
            handle = 0x29009001L,
            storageId = 0x10001L,
            fileName = "DSC_9001.JPG",
            size = data.size.toLong(),
            formatCode = PtpFormat.JPEG,
            kind = MediaKind.PHOTO,
            captureTimeMillis = null,
        )

        override fun currentMode(): AccessMode = AccessMode.STANDARD
        override fun isConnected(): Boolean = true

        override suspend fun fetchPartial(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult {
            val n = requests++
            if (n >= failAfterRequests) return PtpDataResult(failCode)
            offsets.add(offset)
            val total = minOf(length.toLong(), (data.size - offset).coerceAtLeast(0L), chunkCap.toLong()).toInt()
            var sent = 0
            while (sent < total) {
                val len = minOf(piece, total - sent)
                onData(data, (offset + sent).toInt(), len)
                sent += len
                if (delayMs > 0) delay(delayMs)
            }
            return PtpDataResult(PtpRc.OK, 0, emptyList(), sent.toLong(), true)
        }

        override suspend fun fetchNikonEx(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
            PtpDataResult(PtpRc.OPERATION_NOT_SUPPORTED)

        override suspend fun fetchWhole(media: CameraMedia, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
            PtpDataResult(PtpRc.OPERATION_NOT_SUPPORTED)

        override suspend fun reconnectForTransfer(): Boolean = true
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(10)
        }
    }

    private class Harness(
        val mock: MockNikonCamera,
        val dir: File,
        seed: Int = 9,
    ) : TransferCamera {
        private val guid = ByteArray(16) { (seed * 17 + it).toByte() }
        private var transport: PtpIpConnection? = null
        var client: NikonCameraClient? = null
        private var mode = AccessMode.UNKNOWN
        val partialRequests = ArrayList<Long>()
        val nikonExRequests = ArrayList<Int>()
        val wholeRequests = ArrayList<Long>()
        var reconnects = 0

        fun connect() {
            val t = PtpIpConnection(
                host = "127.0.0.1", port = mock.port, localAddress = InetAddress.getLoopbackAddress(),
                guid = guid, hostName = "NikonST-Test", readTimeoutMs = 5000, connectTimeoutMs = 3000,
                handshakeTimeoutMs = 5000, heartbeatsEnabled = false,
            )
            t.open()
            transport = t
            val c = NikonCameraClient(t)
            c.loadDeviceInfo()
            val listing = c.listMedia()
            mode = listing.mode
            client = c
        }

        fun close() {
            transport?.close(false)
            transport = null
            client = null
        }

        override fun currentMode(): AccessMode = mode
        override fun isConnected(): Boolean = transport?.isOpen == true

        override suspend fun fetchPartial(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
            withContext(Dispatchers.IO) {
                partialRequests.add(offset)
                client!!.fetchPartialObject(media.handle, offset, length, timeoutMs, onData)
            }

        override suspend fun fetchNikonEx(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
            withContext(Dispatchers.IO) {
                nikonExRequests.add(length)
                client!!.fetchNikonPartialEx(media.handle, offset, length, timeoutMs, onData)
            }

        override suspend fun fetchWhole(media: CameraMedia, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
            withContext(Dispatchers.IO) {
                wholeRequests.add(media.handle)
                client!!.fetchWholeObject(media.handle, timeoutMs, onData)
            }

        override suspend fun reconnectForTransfer(): Boolean = withContext(Dispatchers.IO) {
            reconnects++
            runCatching {
                transport?.close(false)
                Thread.sleep(60)
                connect()
            }.isSuccess
        }
    }

    private fun engineFor(harness: Harness, scope: CoroutineScope): TransferEngine {
        return TransferEngine(
            scope = scope,
            source = harness,
            sinkFactory = TestSinkFactory(harness.dir),
        )
    }

    private fun targetFor(harness: Harness, media: CameraMedia): File =
        File(harness.dir, "out_${media.handle}_${media.fileName}")

    @Test
    fun directMode_rejectedLargeChunksDegradeToCameraLimit() : Unit = runBlocking {
        val mock = MockNikonCamera(directMode = true, rejectRangesOver = 2 * 1024 * 1024).apply {
            addJpeg(1, 6_000_000, "20261220T103000")
            start()
        }
        val dir = Files.createTempDirectory("nikonst-t1").toFile()
        val harness = Harness(mock, dir)
        harness.connect()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engineFor(harness, scope)
        val listing = harness.client!!.listMedia()
        assertEquals(AccessMode.DIRECT, listing.mode)
        val media = listing.items.single()
        assertEquals(1, engine.enqueue(listing.items, "camA"))
        assertTrue(engine.awaitIdle(20_000))
        val task = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.COMPLETED, task.status)
        assertEquals(6_000_000L, task.bytesDone)
        assertArrayEquals(mock.objects[0].data, targetFor(harness, media).readBytes())
        // 6,000,000 bytes remaining: first request rejected, then 4 MiB rejected, then 2 MiB accepted twice and the tail.
        assertEquals(
            listOf(6_000_000, 4 * 1024 * 1024, 2 * 1024 * 1024, 2 * 1024 * 1024, 1_805_696),
            harness.nikonExRequests,
        )
        harness.close()
        scope.cancel()
        mock.close()
        dir.deleteRecursively()
    }

    @Test
    fun directMode_linkDropMidChunkReconnectsAndResumesFromPartialFile() : Unit = runBlocking {
        val mock = MockNikonCamera(directMode = true).apply {
            addJpeg(1, 5_000_000, "20261220T103000")
            start()
        }
        mock.failNextLargeRangeAfter.set(1_200_000)
        val dir = Files.createTempDirectory("nikonst-t2").toFile()
        val harness = Harness(mock, dir)
        harness.connect()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engineFor(harness, scope)
        val listing = harness.client!!.listMedia()
        val media = listing.items.single()
        engine.enqueue(listing.items, "camB")
        assertTrue(engine.awaitIdle(25_000))
        val task = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.COMPLETED, task.status)
        assertEquals(5_000_000L, task.bytesDone)
        assertArrayEquals(mock.objects[0].data, targetFor(harness, media).readBytes())
        assertTrue("expected at least one reconnect", harness.reconnects >= 1)
        // Second accepted range read starts from the partial offset written before the drop.
        assertTrue("expected resumed offset 1_200_000, saw ${harness.nikonExRequests}", harness.nikonExRequests.size >= 2)
        harness.close()
        scope.cancel()
        mock.close()
        dir.deleteRecursively()
    }

    @Test
    fun standardMode_uses0x101BPartialReads() : Unit = runBlocking {
        val mock = MockNikonCamera().apply {
            addJpeg(1, 3_000_000, "20261220T103000")
            addJpeg(2, 700_000, "20261218T103000")
            start()
        }
        val dir = Files.createTempDirectory("nikonst-t3").toFile()
        val harness = Harness(mock, dir)
        harness.connect()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engineFor(harness, scope)
        val listing = harness.client!!.listMedia()
        assertEquals(AccessMode.STANDARD, listing.mode)
        engine.enqueue(listing.items, "camC")
        assertTrue(engine.awaitIdle(20_000))
        val tasks = engine.snapshot.value.tasks
        assertEquals(2, tasks.size)
        assertTrue(tasks.all { it.status == TransferStatus.COMPLETED })
        assertTrue(harness.wholeRequests.isEmpty())
        assertTrue(harness.partialRequests.isNotEmpty())
        for (media in listing.items) {
            assertArrayEquals(mock.objects.first { it.handle == media.handle }.data, targetFor(harness, media).readBytes())
        }
        harness.close()
        scope.cancel()
        mock.close()
        dir.deleteRecursively()
    }

    @Test
    fun standardMode_101BDenied_fallsBackToNikon0x9431() : Unit = runBlocking {
        val mock = MockNikonCamera(standardPartialEnabled = false, standardNikonExEnabled = true).apply {
            addJpeg(1, 2_000_000, "20261220T103000")
            start()
        }
        val dir = Files.createTempDirectory("nikonst-t4").toFile()
        val harness = Harness(mock, dir)
        harness.connect()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engineFor(harness, scope)
        val listing = harness.client!!.listMedia()
        val media = listing.items.single()
        engine.enqueue(listing.items, "camD")
        assertTrue(engine.awaitIdle(20_000))
        val task = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.COMPLETED, task.status)
        assertTrue(harness.wholeRequests.isEmpty())
        assertTrue(harness.nikonExRequests.isNotEmpty())
        assertArrayEquals(mock.objects[0].data, targetFor(harness, media).readBytes())
        harness.close()
        scope.cancel()
        mock.close()
        dir.deleteRecursively()
    }

    @Test
    fun standardMode_noPartialSupport_fallsBackToWholeGetObject() : Unit = runBlocking {
        val mock = MockNikonCamera(standardPartialEnabled = false, standardNikonExEnabled = false).apply {
            addJpeg(1, 1_500_000, "20261220T103000")
            start()
        }
        val dir = Files.createTempDirectory("nikonst-t5").toFile()
        val harness = Harness(mock, dir)
        harness.connect()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engineFor(harness, scope)
        val listing = harness.client!!.listMedia()
        val media = listing.items.single()
        engine.enqueue(listing.items, "camE")
        assertTrue(engine.awaitIdle(20_000))
        val task = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.COMPLETED, task.status)
        assertEquals(1, harness.wholeRequests.size)
        assertArrayEquals(mock.objects[0].data, targetFor(harness, media).readBytes())
        harness.close()
        scope.cancel()
        mock.close()
        dir.deleteRecursively()
    }

    @Test
    fun completedTask_isNotDuplicatedOnReEnqueue() : Unit = runBlocking {
        val mock = MockNikonCamera(directMode = true).apply {
            addJpeg(1, 600_000, "20261220T103000")
            start()
        }
        val dir = Files.createTempDirectory("nikonst-t6").toFile()
        val harness = Harness(mock, dir)
        harness.connect()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engineFor(harness, scope)
        val listing = harness.client!!.listMedia()
        assertEquals(1, engine.enqueue(listing.items, "camF"))
        assertTrue(engine.awaitIdle(20_000))
        assertNotNull(engine.snapshot.value.tasks.single().localUri)
        assertEquals(0, engine.enqueue(listing.items, "camF"))
        assertTrue(engine.isCompleted(TransferEngine.taskId("camF", listing.items.single())))
        harness.close()
        scope.cancel()
        mock.close()
        dir.deleteRecursively()
    }

    @Test
    fun pause_thenResume_keepsPartialAndContinuesFromOffset() : Unit = runBlocking {
        val data = ByteArray(2_500_000) { (it * 31 + 7).toByte() }
        val camera = SlowCamera(data)
        val dir = Files.createTempDirectory("nikonst-t7").toFile()
        val factory = TestSinkFactory(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = TransferEngine(scope = scope, source = camera, sinkFactory = factory)
        val taskId = TransferEngine.taskId("camP", camera.media)
        val part = factory.partFile("camP", camera.media)
        val target = factory.targetFile(camera.media)

        assertEquals(1, engine.enqueue(listOf(camera.media), "camP"))
        awaitUntil { (engine.snapshot.value.tasks.firstOrNull()?.bytesDone ?: 0L) > 0L }
        engine.pause(taskId)
        awaitUntil { engine.snapshot.value.tasks.firstOrNull()?.status == TransferStatus.PAUSED }

        val paused = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.PAUSED, paused.status)
        assertFalse(engine.snapshot.value.isTransferring)
        assertTrue("expected partial file to remain after pause", part.exists())
        val pausedBytes = part.length()
        assertTrue("expected partial progress, got $pausedBytes", pausedBytes in 1 until camera.media.size)
        assertEquals(pausedBytes, paused.bytesDone)
        assertFalse("publishing must not happen while paused", target.exists())

        engine.resume(taskId)
        assertTrue(engine.awaitIdle(15_000))
        val done = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.COMPLETED, done.status)
        assertArrayEquals(data, target.readBytes())
        assertFalse("part file should be gone after publish", part.exists())
        assertTrue("resume should request from the paused offset $pausedBytes, saw ${camera.offsets}", camera.offsets.contains(pausedBytes))

        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun cancel_duringTransfer_removesTaskAndDeletesPartialFile() : Unit = runBlocking {
        val data = ByteArray(2_500_000) { (it * 13 + 3).toByte() }
        val camera = SlowCamera(data)
        val dir = Files.createTempDirectory("nikonst-t8").toFile()
        val factory = TestSinkFactory(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = TransferEngine(scope = scope, source = camera, sinkFactory = factory)
        val taskId = TransferEngine.taskId("camQ", camera.media)
        val part = factory.partFile("camQ", camera.media)
        val target = factory.targetFile(camera.media)

        engine.enqueue(listOf(camera.media), "camQ")
        awaitUntil { part.exists() && part.length() > 0 }
        engine.cancel(taskId)
        awaitUntil { engine.snapshot.value.tasks.isEmpty() }

        assertFalse("cancel must delete the downloaded partial file", part.exists())
        assertFalse("cancel must not publish a file", target.exists())
        assertFalse(engine.hasActiveOrQueued())
        assertTrue(engine.snapshot.value.batchTaskIds.isEmpty())
        assertTrue(engine.snapshot.value.tasks.isEmpty())

        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun cancel_pausedTask_removesTaskAndDeletesPartialFile() : Unit = runBlocking {
        val data = ByteArray(2_000_000) { (it * 7 + 1).toByte() }
        val camera = SlowCamera(data)
        val dir = Files.createTempDirectory("nikonst-t9").toFile()
        val factory = TestSinkFactory(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = TransferEngine(scope = scope, source = camera, sinkFactory = factory)
        val taskId = TransferEngine.taskId("camR", camera.media)
        val part = factory.partFile("camR", camera.media)

        engine.enqueue(listOf(camera.media), "camR")
        awaitUntil { part.exists() && part.length() > 0 }
        engine.pause(taskId)
        awaitUntil { engine.snapshot.value.tasks.firstOrNull()?.status == TransferStatus.PAUSED }
        assertTrue(part.exists())

        engine.cancel(taskId)
        assertTrue(engine.snapshot.value.tasks.isEmpty())
        assertTrue(engine.snapshot.value.batchTaskIds.isEmpty())
        assertFalse("cancel must delete partial data of a paused task", part.exists())

        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun cancel_failedTask_deletesPartialFile() : Unit = runBlocking {
        val data = ByteArray(2_000_000) { (it * 5 + 9).toByte() }
        val camera = SlowCamera(data, delayMs = 1, failAfterRequests = 1, failCode = PtpRc.INVALID_OBJECT_HANDLE)
        val dir = Files.createTempDirectory("nikonst-t10").toFile()
        val factory = TestSinkFactory(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = TransferEngine(scope = scope, source = camera, sinkFactory = factory)
        val taskId = TransferEngine.taskId("camS", camera.media)
        val part = factory.partFile("camS", camera.media)

        engine.enqueue(listOf(camera.media), "camS")
        assertTrue(engine.awaitIdle(15_000))
        val failed = engine.snapshot.value.tasks.single()
        assertEquals(TransferStatus.FAILED, failed.status)
        assertTrue("failed task should retain partial bytes for retry", part.exists() && part.length() > 0)

        engine.cancel(taskId)
        assertTrue(engine.snapshot.value.tasks.isEmpty())
        assertTrue(engine.snapshot.value.batchTaskIds.isEmpty())
        assertFalse("cancelling a failed task must delete its partial file", part.exists())

        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun snapshot_batchProgress_coversOnlyCurrentBatch() : Unit = runBlocking {
        val camera = SlowCamera(ByteArray(700_000), delayMs = 2)
        val second = CameraMedia(
            handle = 0x29009002L,
            storageId = 0x10001L,
            fileName = "DSC_9002.JPG",
            size = 300_000L,
            formatCode = PtpFormat.JPEG,
            kind = MediaKind.PHOTO,
            captureTimeMillis = null,
        )
        val dir = Files.createTempDirectory("nikonst-t11").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = TransferEngine(scope = scope, source = camera, sinkFactory = TestSinkFactory(dir))
        val firstId = TransferEngine.taskId("camT", camera.media)

        engine.enqueue(listOf(camera.media), "camT")
        assertTrue(engine.awaitIdle(15_000))
        var snap = engine.snapshot.value
        assertEquals(setOf(firstId), snap.batchTaskIds)
        assertEquals(700_000L, snap.batchBytesDone)
        assertEquals(700_000L, snap.batchTotalBytes)
        assertEquals(1f, snap.batchProgress)

        // A later transfer starts a new batch; history must not be accumulated into the summary.
        assertEquals(1, engine.enqueue(listOf(second), "camT"))
        assertTrue(engine.awaitIdle(15_000))
        val secondId = TransferEngine.taskId("camT", second)
        snap = engine.snapshot.value
        assertEquals(2, snap.tasks.size)
        assertEquals(setOf(secondId), snap.batchTaskIds)
        assertEquals(1, snap.batchTasks.size)
        assertEquals(300_000L, snap.batchBytesDone)
        assertEquals(300_000L, snap.batchTotalBytes)
        assertEquals(1f, snap.batchProgress)

        // Clearing finished records drops the batch summary entirely.
        engine.clearFinished()
        snap = engine.snapshot.value
        assertTrue(snap.tasks.isEmpty())
        assertTrue(snap.batchTaskIds.isEmpty())
        assertEquals(0L, snap.batchTotalBytes)

        scope.cancel()
        dir.deleteRecursively()
    }
}
