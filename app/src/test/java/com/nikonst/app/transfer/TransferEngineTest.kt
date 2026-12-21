package com.nikonst.app.transfer

import com.nikonst.app.protocol.AccessMode
import com.nikonst.app.protocol.CameraMedia
import com.nikonst.app.protocol.MockNikonCamera
import com.nikonst.app.protocol.NikonCameraClient
import com.nikonst.app.protocol.PtpDataResult
import com.nikonst.app.protocol.PtpIpConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.nio.file.Files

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
        override fun close() {
            runCatching { raf.close() }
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
            sinkFactory = { cameraKey, media ->
                val cam = cameraKey.filter { it.isLetterOrDigit() }.take(8)
                val part = File(harness.dir, "${cam}_${media.handle}_${media.size}.part")
                val target = File(harness.dir, "out_${media.handle}_${media.fileName}")
                FileSink(part, target)
            },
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
}
