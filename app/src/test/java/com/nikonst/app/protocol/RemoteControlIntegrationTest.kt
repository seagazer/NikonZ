package com.nikonst.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class RemoteControlIntegrationTest {

    private fun openClient(mock: MockNikonCamera): Pair<PtpIpConnection, NikonCameraClient> {
        mock.start()
        val transport = PtpIpConnection(
            host = "127.0.0.1",
            port = mock.port,
            localAddress = InetAddress.getLoopbackAddress(),
            guid = ByteArray(16) { (it * 7).toByte() },
            hostName = "NikonST-Remote-Test",
            eventSettleMs = 0,
            connectTimeoutMs = 3_000,
            handshakeTimeoutMs = 5_000,
            readTimeoutMs = 5_000,
            heartbeatsEnabled = false,
        )
        transport.open()
        return transport to NikonCameraClient(transport)
    }

    private fun remote(client: NikonCameraClient) =
        RemoteControlClient(client, afSettleMs = 30, afAreaSettleMs = 5)

    @Test
    fun remoteControl_liveViewFocusPropertiesShutterCaptureAndMovie() {
        val mock = MockNikonCamera().apply { addJpeg(1, 120_000, "20261220T103000") }
        val (transport, client) = openClient(mock)
        val rc = remote(client)
        try {
            // Live view start -> frame -> tap focus.
            assertTrue(rc.startLiveView().ok)
            assertTrue(mock.liveViewOn)
            val frame = rc.fetchLiveView()
            assertTrue(frame.ok)
            assertNotNull(frame.frame)
            assertTrue(isJpeg(frame.frame!!.jpeg))
            assertEquals(4000, frame.frame!!.wholeWidth)
            assertEquals(1, mock.liveViewRequests)

            assertTrue(rc.touchFocus(0.25f, 0.5f, frame.frame).ok)
            assertEquals(1000 to 1500, mock.lastAfArea)
            assertTrue(mock.afDriveCount >= 1)
            // The next frame's header echoes the camera's active AF area in the display domain.
            val afEcho = rc.fetchLiveView()
            assertTrue(afEcho.ok)
            val afArea = afEcho.frame!!.cameraAfArea
            assertNotNull(afArea)
            assertEquals(0.25f, afArea!!.centerX, 1e-3f)
            assertEquals(0.5f, afArea.centerY, 1e-3f)

            // Exposure properties from DevicePropDesc + vendor shutter.
            val props = rc.loadProperties().associateBy { it.title }
            assertEquals(
                listOf("拍摄模式", "快门速度", "光圈", "ISO", "曝光补偿", "白平衡"),
                props.keys.toList(),
            )
            assertEquals("A 光圈优先", props["拍摄模式"]!!.valueText)
            assertEquals("1/125", props["快门速度"]!!.valueText)
            assertEquals(80L, props["快门速度"]!!.valueRaw)
            assertEquals("f/4", props["光圈"]!!.valueText)
            assertEquals("ISO 800", props["ISO"]!!.valueText)
            assertEquals("+0.0 EV", props["曝光补偿"]!!.valueText)
            assertEquals("自动", props["白平衡"]!!.valueText)
            assertTrue(props.values.all { it.writable && it.choices.isNotEmpty() })

            // Write aperture / ISO / EV / WB / program through data-out SetDevicePropValue.
            assertTrue(rc.setProperty(PtpProp.F_NUMBER, 560).ok)
            assertEquals(560L, mock.propCurrent(PtpProp.F_NUMBER))
            assertTrue(rc.setProperty(PtpProp.EXPOSURE_INDEX, 1600).ok)
            assertEquals(1600L, mock.propCurrent(PtpProp.EXPOSURE_INDEX))
            assertTrue(rc.setProperty(PtpProp.EXPOSURE_BIAS_COMPENSATION, -1000).ok)
            assertEquals(-1000L, mock.propCurrent(PtpProp.EXPOSURE_BIAS_COMPENSATION))
            assertTrue(rc.setProperty(PtpProp.WHITE_BALANCE, 6).ok)
            assertEquals(6L, mock.propCurrent(PtpProp.WHITE_BALANCE))
            assertTrue(rc.setProperty(PtpProp.EXPOSURE_PROGRAM_MODE, 1).ok)
            assertEquals(1L, mock.propCurrent(PtpProp.EXPOSURE_PROGRAM_MODE))

            val rejected = rc.setProperty(PtpProp.F_NUMBER, 999)
            assertFalse(rejected.ok)
            assertEquals(PtpRc.INVALID_DEVICE_PROP_VALUE, rejected.code)
            assertNotNull(rejected.message)

            // Shutter: dual write 0x500D + vendor 0xD100, readback verified.
            assertTrue(rc.setProperty(PtpProp.EXPOSURE_TIME, 40).ok)
            assertEquals(40L, mock.propCurrent(PtpProp.EXPOSURE_TIME))
            assertEquals(ShutterValues.packNikon(40), mock.propCurrent(PtpProp.NIKON_SHUTTER_SPEED))
            val afterShutter = rc.loadProperties().associateBy { it.title }
            assertEquals("1/250", afterShutter["快门速度"]!!.valueText)
            assertEquals(40L, afterShutter["快门速度"]!!.valueRaw)
            assertEquals("f/5.6", afterShutter["光圈"]!!.valueText)
            assertEquals("-1.0 EV", afterShutter["曝光补偿"]!!.valueText)

            // Capture with autofocus (0x90C1 then 0x9207) adds a new object to the listing.
            val beforeObjects = mock.objects.size
            val afBefore = mock.afDriveCount
            assertTrue(rc.capture(autofocus = true).ok)
            assertEquals(1, mock.captures)
            assertEquals(beforeObjects + 1, mock.objects.size)
            assertTrue(mock.afDriveCount > afBefore)
            assertTrue(mock.objects.last().fileName.startsWith("DSC_"))

            // Movie start/stop with best-effort application mode.
            assertTrue(rc.startMovie().ok)
            assertTrue(mock.movieRecording)
            assertEquals(1, mock.applicationMode)
            assertTrue(rc.stopMovie().ok)
            assertFalse(mock.movieRecording)
            assertEquals(0, mock.applicationMode)

            // End live view: subsequent frame fetches report NotLiveView.
            rc.endLiveView()
            assertFalse(mock.liveViewOn)
            val notLive = rc.fetchLiveView()
            assertEquals(PtpRc.NIKON_NOT_LIVE_VIEW, notLive.code)
            assertFalse(notLive.ok)
            assertTrue(notLive.message.orEmpty().contains("实时取景"))
        } finally {
            transport.close()
            mock.close()
        }
    }

    @Test
    fun capture_fallsBackToSingleParamAndStandardInitiateCapture() {
        val single = MockNikonCamera(captureSingleParamOnly = true)
        val (t1, c1) = openClient(single)
        try {
            assertTrue(remote(c1).capture(autofocus = false).ok)
            assertEquals(1, single.captures)
            assertEquals(1, single.objects.size)
            assertTrue(single.commands.contains(PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA))
        } finally {
            t1.close()
            single.close()
        }

        val fallback = MockNikonCamera(captureMediaSupported = false)
        val (t2, c2) = openClient(fallback)
        try {
            assertTrue(remote(c2).capture(autofocus = false).ok)
            assertEquals(1, fallback.captures)
            assertEquals(1, fallback.objects.size)
            assertTrue(fallback.commands.contains(PtpOp.INITIATE_CAPTURE))
        } finally {
            t2.close()
            fallback.close()
        }
    }

    @Test
    fun remoteControl_reportsUnsupportedLiveViewAndReadOnlyProperties() {
        val noLive = MockNikonCamera(liveViewSupported = false)
        val (t1, c1) = openClient(noLive)
        try {
            val res = remote(c1).startLiveView()
            assertFalse(res.ok)
            assertEquals(PtpRc.OPERATION_NOT_SUPPORTED, res.code)
            assertTrue(res.message.orEmpty().contains("不支持"))
        } finally {
            t1.close()
            noLive.close()
        }

        val ro = MockNikonCamera()
        ro.props[PtpProp.F_NUMBER] = ro.props[PtpProp.F_NUMBER]!!.copy(writable = false)
        val (t2, c2) = openClient(ro)
        val rc = remote(c2)
        try {
            assertTrue(rc.startLiveView().ok)
            val aperture = rc.loadProperties().first { it.code == PtpProp.F_NUMBER }
            assertFalse(aperture.writable)
            val res = rc.setProperty(PtpProp.F_NUMBER, 560)
            assertFalse(res.ok)
            assertEquals(PtpRc.ACCESS_DENIED, res.code)
        } finally {
            t2.close()
            ro.close()
        }
    }

    @Test
    fun shutter_succeedsViaVendorD100WhenStandardPropIsReadOnly() {
        val mock = MockNikonCamera()
        mock.props[PtpProp.EXPOSURE_TIME] = mock.props[PtpProp.EXPOSURE_TIME]!!.copy(writable = false)
        val (transport, client) = openClient(mock)
        val rc = remote(client)
        try {
            assertTrue(rc.startLiveView().ok)
            val shutter = rc.loadProperties().first { it.code == PtpProp.EXPOSURE_TIME }
            assertTrue(shutter.writable) // vendor 0xD100 remains readable/writable
            val res = rc.setProperty(PtpProp.EXPOSURE_TIME, 13) // 1/800
            assertTrue(res.ok)
            assertEquals(13L, mock.propCurrent(PtpProp.EXPOSURE_TIME))
            assertEquals(ShutterValues.packNikon(13), mock.propCurrent(PtpProp.NIKON_SHUTTER_SPEED))
            val refreshed = rc.loadProperties().first { it.code == PtpProp.EXPOSURE_TIME }
            assertEquals("1/800", refreshed.valueText)
        } finally {
            transport.close()
            mock.close()
        }
    }
}
