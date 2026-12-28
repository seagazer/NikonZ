package com.seagazer.nikz.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

class PtpUsbConnectionTest {

    private fun guid(seed: Int): ByteArray = ByteArray(16) { (seed * 17 + it).toByte() }

    private fun openUsb(
        camera: MockUsbPtpCamera,
        lost: AtomicInteger = AtomicInteger(0),
        events: MutableList<String> = ArrayList(),
    ): PtpUsbConnection {
        val conn = PtpUsbConnection(
            pipe = camera,
            guid = guid(1),
            cameraName = "Z 6_2 MOCK",
            host = "usb-test",
            readTimeoutMs = 5_000,
            writeTimeoutMs = 5_000,
            log = { events.add(it) },
            onLinkLost = { lost.incrementAndGet() },
        )
        conn.open()
        return conn
    }

    @Test
    fun z6IILikeUsbSession_listsWithObjectInfo_readsLargeThumbPreviewAndPartialDownloads() {
        // Z 6_2 V1.50 over USB: no 0x9805 prop list; GetObjectInfo / 0x90C4 / 0x101B / 0x9431 available.
        val camera = MockUsbPtpCamera(inChunkSize = 1024).apply {
            addJpeg(1, 190_000, "20261220T103000")
            addJpeg(2, 220_000, "20261220T113000")
            addNef(3, 260_000, "20261219T154500")
        }
        val conn = openUsb(camera)
        val client = NikonCameraClient(conn)
        try {
            assertTrue(conn.isOpen)
            assertTrue("first PTP/USB transaction must use txid 0", camera.txIdLog.first() == 0)
            assertEquals(PtpOp.OPEN_SESSION, camera.opLog.first())
            assertTrue("USB session must not send 0x952B host registration", PtpOp.NIKON_HOST_REG_PREPARE !in camera.opLog)

            val info = client.loadDeviceInfo()
            assertNotNull(info)
            assertEquals("Z 6_2", info!!.model)
            assertEquals("Nikon Corporation", info.manufacturer)
            assertEquals("V1.50", info.deviceVersion)
            assertFalse("Z6II USB does not advertise 0x9805", client.supportsOp(PtpOp.MTP_GET_OBJECT_PROP_LIST))
            assertTrue(client.supportsOp(PtpOp.NIKON_GET_LARGE_THUMB))

            val listing = client.listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertFalse("0x9805 is rejected -> fall back to GetObjectInfo", listing.bulkMetadata)
            assertEquals(3, listing.items.size)
            assertEquals(listOf("DSC_0002.JPG", "DSC_0001.JPG", "DSC_0003.NEF"), listing.items.map { it.fileName })
            assertEquals(listOf(MediaKind.PHOTO, MediaKind.PHOTO, MediaKind.RAW), listing.items.map { it.kind })
            assertEquals(camera.objects[0].data.size.toLong(), listing.items[1].size)

            val photo = listing.items[1]
            val nef = listing.items[2]

            // Large thumbnail (0x90C4) works over USB.
            val thumb = client.getThumbnail(photo)
            assertNotNull(thumb)
            assertArrayEquals(camera.objects[0].largeThumb, thumb)

            // Viewer head / preview reads (0x101B with 0x9431 fallback).
            val head = client.readPreviewHead(photo, 4096)
            assertNotNull(head)
            assertArrayEquals(camera.objects[0].data.copyOfRange(0, 4096), head)
            val prefix = client.readPrefix(nef, 512)
            assertArrayEquals(camera.objects[2].data.copyOfRange(0, 512), prefix)

            // Chunked "0x101B" download over a pipe that returns 1 KB per bulk transfer.
            val rebuilt = ByteArrayOutputStream()
            var offset = 0L
            val chunk = 64 * 1024
            while (offset < photo.size) {
                val n = minOf(chunk.toLong(), photo.size - offset).toInt()
                val res = client.fetchPartialObject(photo.handle, offset, n, 5_000) { b, o, l -> rebuilt.write(b, o, l) }
                assertTrue(res.isOk)
                assertEquals(n.toLong(), res.bytes)
                assertTrue(res.hadDataPhase)
                offset += n
            }
            assertArrayEquals(camera.objects[0].data, rebuilt.toByteArray())

            // Vendor ranged read 0x9431 (used as fallback) also works.
            val range = ByteArrayOutputStream()
            val rr = client.fetchNikonPartialEx(nef.handle, 1200, 30_000, 5_000) { b, o, l -> range.write(b, o, l) }
            assertTrue(rr.isOk)
            assertArrayEquals(camera.objects[2].data.copyOfRange(1200, 31_200), range.toByteArray())

            // Whole-object fallback (0x1009).
            val whole = ByteArrayOutputStream()
            val wr = client.fetchWholeObject(photo.handle, 5_000) { b, o, l -> whole.write(b, o, l) }
            assertTrue(wr.isOk)
            assertArrayEquals(camera.objects[0].data, whole.toByteArray())
        } finally {
            conn.close(true)
        }
        assertFalse(conn.isOpen)
        assertEquals("close(true) must send CloseSession over USB", 1, camera.closeSessionCount)
        assertFalse(camera.sessionOpen)
    }

    @Test
    fun errorResponseWithoutDataPhase_isReturnedAndLinkRemainsUsable() {
        val camera = MockUsbPtpCamera().apply { addJpeg(1, 90_000) }
        val lost = AtomicInteger(0)
        val conn = openUsb(camera, lost)
        val client = NikonCameraClient(conn)
        try {
            val bad = client.fetchPartialObject(0xDEAD_BEEF, 0, 1024, 5_000) { _, _, _ -> fail("no data expected") }
            assertFalse(bad.isOk)
            assertEquals(PtpRc.INVALID_OBJECT_HANDLE, bad.code)
            assertFalse(bad.hadDataPhase)
            assertEquals(0, lost.get())

            // No host pairing over USB: 0x952B is rejected as an ordinary PTP error, link stays open.
            val probe = client.probePairing()
            assertFalse(probe.available)
            assertEquals(PtpRc.OPERATION_NOT_SUPPORTED, probe.code)
            assertTrue(conn.isOpen)
            assertEquals(0, lost.get())

            // Next transaction still works and transaction ids keep increasing.
            val listing = client.listMedia()
            assertEquals(1, listing.items.size)
            val txids = camera.txIdLog.toList()
            assertEquals("OpenSession uses txid 0, all later transactions use unique ids", 0, txids.first())
            assertEquals(txids.size, txids.distinct().size)
            assertEquals(txids.drop(1), txids.drop(1).sorted())
        } finally {
            conn.close(true)
        }
    }

    @Test
    fun partiallyReadRange_fallsBackToNikonExWhenStandardPartialIsRejected() {
        val camera = MockUsbPtpCamera(standardPartialEnabled = false).apply { addJpeg(1, 120_000) }
        val conn = openUsb(camera)
        val client = NikonCameraClient(conn)
        try {
            val listing = client.listMedia()
            val media = listing.items.first()
            val bytes = client.readRange(media, 1000, 5000, 5_000)
            assertNotNull(bytes)
            assertEquals(5000, bytes!!.size)
            assertArrayEquals(camera.objects[0].data.copyOfRange(1000, 6000), bytes)
            assertTrue(camera.opLog.contains(PtpOp.GET_PARTIAL_OBJECT))
            assertTrue(camera.opLog.contains(PtpOp.NIKON_GET_PARTIAL_OBJECT_EX))
        } finally {
            conn.close(true)
        }
    }

    @Test
    fun propListCapableFirmware_usesBulkMetadataOverUsb() {
        val camera = MockUsbPtpCamera(propListSupported = true).apply {
            addJpeg(1, 80_000, "20261220T103000")
            addJpeg(2, 85_000, "20261219T083000")
        }
        val conn = openUsb(camera)
        val client = NikonCameraClient(conn)
        try {
            assertTrue(client.loadDeviceInfo()!!.operations.contains(PtpOp.MTP_GET_OBJECT_PROP_LIST))
            val listing = client.listMedia()
            assertEquals(AccessMode.STANDARD, listing.mode)
            assertTrue(listing.bulkMetadata)
            assertEquals(listOf("DSC_0001.JPG", "DSC_0002.JPG"), listing.items.map { it.fileName })
        } finally {
            conn.close(true)
        }
    }

    @Test
    fun dropMidData_throwsLinkExceptionAndNotifiesLinkLostOnce() {
        val camera = MockUsbPtpCamera().apply {
            addJpeg(1, 180_000)
            failNextDataAfter = 50_000
        }
        val lost = AtomicInteger(0)
        val conn = openUsb(camera, lost)
        val client = NikonCameraClient(conn)
        val received = ByteArrayOutputStream()
        try {
            client.fetchPartialObject(0x29000001L, 0, 180_000, 5_000) { b, o, l -> received.write(b, o, l) }
            fail("expected a link failure after the injected USB disconnect")
        } catch (e: PtpLinkException) {
            assertTrue(e.message.orEmpty().contains("USB") || e.message.orEmpty().contains("读取"))
        }
        assertEquals(50_000, received.size())
        assertEquals(1, lost.get())
        assertFalse(conn.isOpen)

        // Further calls fail fast without notifying link-lost again.
        try {
            conn.command(PtpOp.GET_DEVICE_INFO)
            fail("link must stay unusable")
        } catch (e: PtpLinkException) {
            assertTrue(e.message.orEmpty().contains("不可用"))
        }
        assertEquals(1, lost.get())
    }

    @Test
    fun declaredLengthOverMaxBytes_failsProtocolTransactionAndReportsLinkLost() {
        val camera = MockUsbPtpCamera()
        val lost = AtomicInteger(0)
        val conn = openUsb(camera, lost)
        try {
            conn.dataIn(PtpOp.GET_DEVICE_INFO, emptyList(), 16L, 5_000) { _, _, _ -> }
            fail("declared data length must be rejected")
        } catch (e: PtpProtocolException) {
            assertTrue(e.message.orEmpty().contains("超限"))
        }
        assertEquals(1, lost.get())
        assertFalse(conn.isOpen)
    }

    @Test
    fun staleCameraSession_closesThenRetriesOpenSession() {
        val camera = MockUsbPtpCamera().apply { forceNextSessionAlreadyOpen = true }
        val conn = openUsb(camera)
        try {
            assertTrue(conn.isOpen)
            assertEquals(1, camera.closeSessionCount)
            assertEquals(
                listOf(PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION, PtpOp.OPEN_SESSION),
                camera.opLog.take(3),
            )
        } finally {
            conn.close(true)
        }
    }

    @Test
    fun externalDetach_mapsToLinkLost() {
        val camera = MockUsbPtpCamera()
        val lost = AtomicInteger(0)
        val conn = openUsb(camera, lost)
        conn.notifyExternalLinkLost("USB 相机已断开")
        assertEquals(1, lost.get())
        assertFalse(conn.isOpen)
        conn.notifyExternalLinkLost("USB 相机已断开")
        assertEquals(1, lost.get())
    }

    @Test
    fun usbRemoteControl_supportsDataOutPropertiesLiveViewFocusCaptureAndMovie() {
        val camera = MockUsbPtpCamera(inChunkSize = 1024).apply { addJpeg(1, 120_000, "20261220T103000") }
        val conn = openUsb(camera)
        val client = NikonCameraClient(conn)
        val rc = RemoteControlClient(client, afSettleMs = 30, afAreaSettleMs = 5)
        try {
            // Properties (GetDevicePropDesc 0x1014 + SetDevicePropValue 0x1016 data-out over USB).
            val props = rc.loadProperties().associateBy { it.title }
            assertEquals("f/4", props["光圈"]!!.valueText)
            assertFalse(props["快门速度"]!!.writable) // default A mode auto-controls shutter speed
            assertTrue(rc.setProperty(PtpProp.F_NUMBER, 560).ok)
            assertEquals(560L, camera.propCurrent(PtpProp.F_NUMBER))
            assertTrue(rc.setProperty(PtpProp.EXPOSURE_PROGRAM_MODE, 1).ok) // switch to M to unlock shutter
            assertTrue(rc.setProperty(PtpProp.EXPOSURE_TIME, 40).ok)
            assertEquals(40L, camera.propCurrent(PtpProp.EXPOSURE_TIME))
            assertEquals(ShutterValues.packNikon(40), camera.propCurrent(PtpProp.NIKON_SHUTTER_SPEED))
            assertEquals("f/5.6", rc.loadProperties().first { it.code == PtpProp.F_NUMBER }.valueText)
            assertTrue(PtpOp.SET_DEVICE_PROP_VALUE in camera.opLog)

            // Live view over USB: start, fetch frame, tap focus.
            assertTrue(rc.startLiveView().ok)
            val frame = rc.fetchLiveView()
            assertTrue(frame.ok)
            assertTrue(isJpeg(frame.frame!!.jpeg))
            assertEquals(1, camera.liveViewRequests)
            assertTrue(rc.touchFocus(0.5f, 0.5f, frame.frame).ok)
            assertEquals(2000 to 1500, camera.lastAfArea)
            assertTrue(camera.afDriveCount >= 1)

            // Capture adds an object; movie toggles.
            assertTrue(rc.capture(autofocus = false).ok)
            assertEquals(1, camera.captures)
            assertEquals(2, camera.objects.size)
            assertTrue(rc.startMovie().ok)
            assertTrue(camera.movieRecording)
            assertTrue(rc.stopMovie().ok)
            assertFalse(camera.movieRecording)

            rc.endLiveView()
            assertFalse(camera.liveViewOn)
        } finally {
            conn.close(true)
        }
    }

    @Test
    fun usbCameraIdentity_isStable16BytesAndDistinctPerCamera() {
        val a1 = UsbCameraIdentity.guid(0x04B0, 0x0410, "00000000000000000000000006066971")
        val a2 = UsbCameraIdentity.guid(0x04B0, 0x0410, "00000000000000000000000006066971")
        val b = UsbCameraIdentity.guid(0x04B0, 0x0410, "00000000000000000000000006066972")
        assertEquals(16, a1.size)
        assertArrayEquals(a1, a2)
        assertFalse(a1.contentEquals(b))
    }
}
