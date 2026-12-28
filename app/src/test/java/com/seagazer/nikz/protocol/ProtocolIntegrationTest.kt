package com.seagazer.nikz.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class ProtocolIntegrationTest {

    private fun guid(seed: Int): ByteArray = ByteArray(16) { (seed * 31 + it).toByte() }

    private fun openClient(
        port: Int,
        hostGuid: ByteArray,
        events: MutableList<PtpEvent>? = null,
    ): Pair<PtpIpConnection, NikonCameraClient> {
        val transport = PtpIpConnection(
            host = "127.0.0.1",
            port = port,
            localAddress = InetAddress.getLoopbackAddress(),
            guid = hostGuid,
            hostName = "NikonST-Test",
            eventSettleMs = 0,
            connectTimeoutMs = 3000,
            handshakeTimeoutMs = 5000,
            readTimeoutMs = 5000,
            heartbeatsEnabled = false,
            log = {},
            onEvent = { events?.add(it) },
        )
        transport.open()
        return transport to NikonCameraClient(transport)
    }

    @Test
    fun standardMode_bulkMetadata_listPreviewAndWholeDownload() {
        val mock = MockNikonCamera().apply {
            addJpeg(1, 180_000, "20261220T103000")
            addJpeg(2, 220_000, "20261220T113000")
            addNef(3, 260_000, "20261219T154500")
            start()
        }
        val (transport, client) = openClient(mock.port, guid(1))
        try {
            val info = client.loadDeviceInfo()
            assertNotNull(info)
            assertEquals("Z 8", info!!.model)
            assertEquals("Nikon Corporation", info.manufacturer)
            assertTrue(client.supportsOp(PtpOp.MTP_GET_OBJECT_PROP_LIST))

            val listing = client.listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertTrue(listing.bulkMetadata)
            assertEquals(3, listing.items.size)
            assertEquals(listOf("DSC_0002.JPG", "DSC_0001.JPG", "DSC_0003.NEF"), listing.items.map { it.fileName })
            assertEquals(MediaKind.PHOTO, listing.items[0].kind)
            assertEquals(MediaKind.RAW, listing.items[2].kind)
            assertEquals(parsePtpDate("20261220T113000"), listing.items[0].captureTimeMillis)
            assertEquals(mock.objects[1].data.size.toLong(), listing.items[0].size)

            val photo = listing.items[1]
            val thumb = client.getThumbnail(photo)
            assertNotNull(thumb)
            assertTrue(isJpeg(thumb!!))
            assertEquals(120_000, thumb.size) // 0x90C4 large thumbnail preferred
            val preview = client.getPreview(photo)
            assertNotNull(preview)
            assertTrue(isJpeg(preview!!))

            val out = ByteArrayOutputStream()
            val res = client.fetchWholeObject(photo.handle, 5000) { b, o, l -> out.write(b, o, l) }
            assertTrue(res.isOk)
            assertEquals(mock.objects[0].data.size.toLong(), res.bytes)
            assertArrayEquals(mock.objects[0].data, out.toByteArray())

            val partial = ByteArrayOutputStream()
            val part = client.fetchPartialObject(photo.handle, 1000, 4096, 5000) { b, o, l -> partial.write(b, o, l) }
            assertTrue(part.isOk)
            assertEquals(4096L, part.bytes)
            assertArrayEquals(mock.objects[0].data.copyOfRange(1000, 5096), partial.toByteArray())
        } finally {
            transport.close()
            mock.close()
        }
    }

    @Test
    fun standardMode_withoutBulkProperties_fallsBackToObjectInfo() {
        val mock = MockNikonCamera(bulkPropsEnabled = false).apply {
            addJpeg(1, 90_000, "20261220T103000")
            addJpeg(2, 95_000, "20261218T083000")
            start()
        }
        val (transport, client) = openClient(mock.port, guid(2))
        try {
            val listing = client.listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertFalse(listing.bulkMetadata)
            assertEquals(2, listing.items.size)
            assertEquals(listOf("DSC_0001.JPG", "DSC_0002.JPG"), listing.items.map { it.fileName })
            val thumb = client.getThumbnail(listing.items[0])
            assertTrue(isJpeg(thumb!!))
        } finally {
            transport.close()
            mock.close()
        }
    }

    @Test
    fun directMode_lockedStandardOps_listsWith0x9434AndReadsPreviewsAndRanges() {
        val generated = MockNikonCamera.fakeJpeg(50_000, "generated-9530")
        val mock = MockNikonCamera(directMode = true).apply {
            addJpeg(1, 200_000, "20261220T103000") // complete JPEG inside head
            addJpeg(2, 1_500_000, "20261220T113000", withGeneratedPreview = true) // needs 0x9530
            addNef(3, 260_000, "20261219T154500", generatedPreview = generated)
            start()
        }
        val (transport, client) = openClient(mock.port, guid(3))
        try {
            val listing = client.listMedia()
            assertEquals(AccessMode.DIRECT, listing.mode)
            assertTrue(listing.bulkMetadata)
            assertEquals(listOf("DSC_0002.JPG", "DSC_0001.JPG", "DSC_0003.NEF"), listing.items.map { it.fileName })
            assertTrue(listing.items.all { it.directPlaceholder })
            assertEquals(1_500_000L, listing.items[0].size)
            assertEquals(parsePtpDate("20261220T113000"), listing.items[0].captureTimeMillis)

            val jpg1 = listing.items[1]
            val nef = listing.items[2]
            val jpg2 = listing.items[0]

            val nefThumb = client.getThumbnail(nef)
            assertNotNull(nefThumb)
            assertTrue(isJpeg(nefThumb!!))
            assertEquals(60_000, nefThumb.size)
            assertArrayEquals(mock.objects[2].data.copyOfRange(512, 512 + 60_000), nefThumb)

            val jpg2Thumb = client.getThumbnail(jpg2)
            assertNotNull(jpg2Thumb)
            assertTrue(isJpeg(jpg2Thumb!!))
            assertEquals(60_000, jpg2Thumb.size)

            val jpg1Preview = client.getPreview(jpg1)
            assertNotNull(jpg1Preview)
            assertTrue(isJpeg(jpg1Preview!!))

            // ranged read
            val range = ByteArrayOutputStream()
            val start = 500_000L
            val length = 300_000
            val rr = client.fetchNikonPartialEx(jpg2.handle, start, length, 5000) { b, o, l -> range.write(b, o, l) }
            assertTrue(rr.isOk)
            assertArrayEquals(mock.objects[1].data.copyOfRange(start.toInt(), start.toInt() + length), range.toByteArray())

            // sequential chunked download
            val rebuilt = ByteArrayOutputStream()
            var offset = 0L
            val chunk = 256 * 1024
            while (offset < jpg2.size) {
                val n = minOf(chunk.toLong(), jpg2.size - offset).toInt()
                val r = client.fetchNikonPartialEx(jpg2.handle, offset, n, 5000) { b, o, l -> rebuilt.write(b, o, l) }
                assertTrue(r.isOk)
                assertEquals(n.toLong(), r.bytes)
                offset += n
            }
            assertArrayEquals(mock.objects[1].data, rebuilt.toByteArray())
        } finally {
            transport.close()
            mock.close()
        }
    }

    @Test
    fun pairingDigits_retainsGuidAndRejectsOtherHosts() {
        val mock = MockNikonCamera(pairingMode = MockNikonCamera.PairingMode.DIGITS, pairingCode = "4821").apply {
            addJpeg(1, 80_000, "20261220T103000")
            start()
        }
        val events = CopyOnWriteArrayList<PtpEvent>()
        val (t1, c1) = openClient(mock.port, guid(4), events)
        try {
            val probe = c1.probePairing()
            assertTrue(probe.available)
            assertEquals(PairingPrompt.EnterCode("4821"), probe.prompt)
            assertEquals(PtpRc.OK, c1.confirmPairing())
            val deadline = System.currentTimeMillis() + 2000
            while (events.none { it.code == 0x4008 } && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue("expected DeviceInfoChanged event", events.any { it.code == 0x4008 })
        } finally {
            t1.close(closeSession = false)
        }
        Thread.sleep(220)

        val (t2, c2) = openClient(mock.port, guid(4), events)
        try {
            val info = c2.loadDeviceInfo()
            assertEquals("Z 8", info?.model)
            val listing = c2.listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertEquals(1, listing.items.size)
        } finally {
            t2.close()
        }

        try {
            val (t3, _) = openClient(mock.port, guid(5), events)
            t3.close()
            fail("different GUID must be rejected after pairing")
        } catch (e: PtpInitFailException) {
            assertEquals(1, e.reason)
        } finally {
            mock.close()
        }
    }

    @Test
    fun pairingText_returnsCameraConfirmPrompt() {
        val mock = MockNikonCamera(pairingMode = MockNikonCamera.PairingMode.TEXT).apply { start() }
        val events = CopyOnWriteArrayList<PtpEvent>()
        val (t1, c1) = openClient(mock.port, guid(6), events)
        try {
            val probe = c1.probePairing()
            assertTrue(probe.available)
            assertEquals(PairingPrompt.CameraConfirm("Confirm on camera"), probe.prompt)
            assertEquals(PtpRc.OK, c1.confirmPairing())
        } finally {
            t1.close(closeSession = false)
        }
        mock.close()
    }

    @Test
    fun pairingDisabled_probeReturnsNotAvailable_andStandardListingWorksLikeCameraAp() {
        // Camera Wi-Fi AP style (primary NikonST flow): 0x952B is unsupported; standard object listing works without pairing.
        val mock = MockNikonCamera(pairingMode = MockNikonCamera.PairingMode.DISABLED).apply {
            addJpeg(1, 120_000, "20261221T091200")
            addJpeg(2, 90_000, "20261220T180000")
            start()
        }
        val (t1, c1) = openClient(mock.port, guid(7))
        try {
            val probe = c1.probePairing()
            assertFalse(probe.available)
            assertEquals(PtpRc.OPERATION_NOT_SUPPORTED, probe.code)
            val info = c1.loadDeviceInfo()
            assertEquals("Z 8", info?.model)
            val listing = c1.listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertTrue(listing.bulkMetadata)
            assertEquals(listOf("DSC_0001.JPG", "DSC_0002.JPG"), listing.items.map { it.fileName })
            val thumb = c1.getThumbnail(listing.items.first())
            assertTrue(isJpeg(thumb!!))
        } finally {
            t1.close()
            mock.close()
        }
    }

    @Test
    fun networkBoundSocketFactory_isUsedForBothChannels_andHandshakeProbeGetsPong() {
        val mock = MockNikonCamera().apply {
            addJpeg(1, 80_000, "20261220T103000")
            start()
        }
        val created = CopyOnWriteArrayList<Socket>()
        val factory = object : SocketFactory() {
            override fun createSocket(): Socket = Socket().also { created.add(it) }
            override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): Socket =
                throw UnsupportedOperationException()
            override fun createSocket(host: java.net.InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): Socket =
                throw UnsupportedOperationException()
        }
        val logs = CopyOnWriteArrayList<String>()
        val transport = PtpIpConnection(
            host = "127.0.0.1", port = mock.port,
            guid = guid(9), hostName = "NikonST-Test",
            eventSettleMs = 0, connectTimeoutMs = 3000, handshakeTimeoutMs = 5000, readTimeoutMs = 5000,
            heartbeatsEnabled = false, socketFactory = factory,
            log = { logs.add(it) },
        )
        try {
            transport.open()
            val listing = NikonCameraClient(transport).listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertEquals(1, listing.items.size)
            assertEquals(2, created.size)
            assertTrue(logs.any { it.contains("wifiNetworkBound=true") })
            assertTrue(logs.any { it.contains("initPong=true") })
        } finally {
            transport.close()
            mock.close()
        }
    }

    /**
     * Viewer preview primitives: reading a 512 KB preview head and range-reading an embedded JPEG at an
     * arbitrary offset with progress (as used for MPF 1620 px JPEG / NEF embedded previews).
     */
    @Test
    fun standardMode_previewHeadAndRangedEmbeddedPreviewReads() {
        val embedded = MockNikonCamera.fakeJpeg(120_000, "embedded-1620")
        val headBytes = 512 * 1024
        val data = ByteArray(600_000)
        for (i in 0 until headBytes) data[i] = (i % 251).toByte()
        System.arraycopy(embedded, 0, data, 450_000, embedded.size)
        val mock = MockNikonCamera().apply {
            addJpeg(1, 180_000, "20261220T103000")
            objects.add(
                MockNikonCamera.Obj(
                    handle = 0x29000099L,
                    formatCode = PtpFormat.JPEG,
                    fileName = "DSC_0099.JPG",
                    data = data,
                    captureDate = "20261220T123000",
                    thumb = MockNikonCamera.fakeJpeg(9000, "t99"),
                    largeThumb = MockNikonCamera.fakeJpeg(40_000, "l99"),
                )
            )
            start()
        }
        val (transport, client) = openClient(mock.port, guid(9))
        try {
            val listing = client.listMedia()
            val media = listing.items.first { it.handle == 0x29000099L }
            val head = client.readPreviewHead(media, headBytes)
            assertNotNull(head)
            assertEquals(headBytes, head!!.size)
            assertArrayEquals(data.copyOfRange(0, headBytes), head)
            val progress = ArrayList<Float>()
            val range = client.readRangeWithProgress(media, 450_000, embedded.size, 5000) { progress.add(it) }
            assertNotNull(range)
            assertArrayEquals(embedded, range)
            assertTrue(progress.isNotEmpty())
            assertEquals(1f, progress.last())
            // A later 256 KB head request is served from the cached 512 KB prefix.
            val smaller = client.readPreviewHead(media, 256 * 1024)
            assertEquals(headBytes, smaller!!.size)
        } finally {
            transport.close()
            mock.close()
        }
    }

    @Test
    fun pairingEventWait_helper() {
        // Latch pattern used by the session manager: wait for 0x4008 with timeout.
        val latch = CountDownLatch(1)
        val mock = MockNikonCamera(pairingMode = MockNikonCamera.PairingMode.DIGITS, pairingCode = "1234").apply { start() }
        val transport = PtpIpConnection(
            host = "127.0.0.1", port = mock.port, localAddress = InetAddress.getLoopbackAddress(),
            guid = guid(8), hostName = "NikonST-Test", heartbeatsEnabled = false,
            onEvent = { if (it.code == 0x4008) latch.countDown() },
        )
        transport.open()
        val client = NikonCameraClient(transport)
        try {
            assertEquals(PairingPrompt.EnterCode("1234"), client.probePairing().prompt)
            assertEquals(PtpRc.OK, client.confirmPairing())
            assertTrue(latch.await(2, TimeUnit.SECONDS))
        } finally {
            transport.close(closeSession = false)
            mock.close()
        }
    }
}
