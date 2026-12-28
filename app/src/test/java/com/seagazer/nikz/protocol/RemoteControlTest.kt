package com.seagazer.nikz.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class RemoteControlTest {

    private fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())
    private fun u32(v: Long) = ByteArray(4) { ((v ushr (8 * it)) and 0xFF).toByte() }

    private fun descHeader(code: Int, type: Int, writable: Boolean): ByteArrayOutputStream {
        val out = ByteArrayOutputStream()
        out.write(u16(code)); out.write(u16(type)); out.write(if (writable) 1 else 0)
        return out
    }

    @Test
    fun devicePropDesc_parsesEnumAndRange_andEncodesScalars() {
        // Enum UINT16: aperture 0x5007 with values 280/400/560, writable, current 400.
        val enumOut = descHeader(PtpProp.F_NUMBER, PtpDataTypes.UINT16, true)
        enumOut.write(u16(400)); enumOut.write(u16(400))
        enumOut.write(2); enumOut.write(u16(3))
        listOf(280, 400, 560).forEach { enumOut.write(u16(it)) }
        val enumDesc = DevicePropDesc.parse(PtpProp.F_NUMBER, enumOut.toByteArray())
        assertNotNull(enumDesc)
        assertEquals(PtpDataTypes.UINT16, enumDesc!!.dataType)
        assertTrue(enumDesc.writable)
        assertEquals(400L, enumDesc.current)
        assertEquals(listOf(280L, 400L, 560L), enumDesc.choices())
        assertEquals(listOf(0x30.toByte(), 0x02.toByte()), enumDesc.encode(560)!!.toList())
        assertNull(enumDesc.encode(999))
        assertNull(enumDesc.encode(280L + 1))

        // Range INT16: exposure compensation 0x5010 min -1000 max 1000 step 500, current 0.
        val rangeOut = descHeader(PtpProp.EXPOSURE_BIAS_COMPENSATION, PtpDataTypes.INT16, true)
        rangeOut.write(u16(0)); rangeOut.write(u16(0))
        rangeOut.write(1)
        rangeOut.write(u16(-1000)); rangeOut.write(u16(1000)); rangeOut.write(u16(500))
        val rangeDesc = DevicePropDesc.parse(PtpProp.EXPOSURE_BIAS_COMPENSATION, rangeOut.toByteArray())
        assertNotNull(rangeDesc)
        assertEquals(listOf(-1000L, -500L, 0L, 500L, 1000L), rangeDesc!!.choices())
        assertEquals(listOf(0x18.toByte(), 0xFC.toByte()), rangeDesc.encode(-1000)!!.toList()) // 0xFC18 little-endian
        assertNull(rangeDesc.encode(250))

        // Get-only (GetSet=0) is not writable and does not encode.
        val roOut = descHeader(PtpProp.WHITE_BALANCE, PtpDataTypes.UINT16, false)
        roOut.write(u16(2)); roOut.write(u16(2)); roOut.write(2); roOut.write(u16(2)); roOut.write(u16(2)); roOut.write(u16(6))
        val ro = DevicePropDesc.parse(PtpProp.WHITE_BALANCE, roOut.toByteArray())!!
        assertEquals(false, ro.writable)
        assertNull(ro.encode(6))
    }

    @Test
    fun parseLiveViewFrame_extractsJpegAndUsesDisplayDomain() {
        val jpeg = MockNikonCamera.fakeJpeg(2048, "lv-frame")
        val header = ByteArray(512)
        fun be16(off: Int, v: Int) {
            header[off] = ((v ushr 8) and 0xFF).toByte()
            header[off + 1] = (v and 0xFF).toByte()
        }
        fun be32(off: Int, v: Int) {
            header[off] = ((v ushr 24) and 0xFF).toByte()
            header[off + 1] = ((v ushr 16) and 0xFF).toByte()
            header[off + 2] = ((v ushr 8) and 0xFF).toByte()
            header[off + 3] = (v and 0xFF).toByte()
        }
        be16(0, 1); be16(2, 0)
        be32(8, 512); be32(12, jpeg.size)
        be16(16, 4000); be16(18, 3000)
        be16(20, 2000); be16(22, 1500); be16(24, 2000); be16(26, 1500)
        be16(28, 1024); be16(30, 768)

        val frame = parseLiveViewFrame(header + jpeg)
        assertNotNull(frame)
        assertEquals(jpeg.size, frame!!.jpeg.size)
        assertTrue(isJpeg(frame.jpeg))
        assertEquals(1000, frame.afLeft)
        assertEquals(750, frame.afTop)
        assertEquals(2000, frame.afWidth)
        assertEquals(1500, frame.afHeight)
        assertEquals(4000, frame.wholeWidth)
        assertEquals(3000, frame.wholeHeight)
        assertEquals(1000 to 750, frame.afCoord(0f, 0f))
        assertEquals(3000 to 2250, frame.afCoord(1f, 1f))
        assertEquals(2000 to 1500, frame.afCoord(0.5f, 0.5f))

        // No Nikon header (raw JPEG): default 4000×3000 AF box.
        val bare = parseLiveViewFrame(jpeg)
        assertNotNull(bare)
        assertEquals(0, bare!!.afLeft)
        assertEquals(4000, bare.afWidth)
        assertEquals(3999 to 2999, bare.afCoord(1f, 1f))
        assertEquals(2000 to 1500, bare.afCoord(0.5f, 0.5f))
        assertNull(bare.cameraAfArea)

        assertNull(parseLiveViewFrame(ByteArray(64) { 0x11 }))
    }

    private fun liveViewHeader(
        jpegSize: Int,
        major: Int = 2,
        wholeW: Int = 6000,
        wholeH: Int = 4000,
        displayW: Int = 5400,
        displayH: Int = 3600,
        centerX: Int = 3000,
        centerY: Int = 2000,
        jpegW: Int = 1620,
        jpegH: Int = 1080,
        afMode: Int = 0,
        selected: Int = 0,
        tracking: Int = 0,
        count: Int = 0,
        areas: List<List<Int>> = emptyList(),
    ): ByteArray {
        val header = ByteArray(if (major == 1) 512 else 1024)
        fun be16(off: Int, v: Int) {
            header[off] = ((v ushr 8) and 0xFF).toByte()
            header[off + 1] = (v and 0xFF).toByte()
        }
        fun be32(off: Int, v: Int) {
            header[off] = ((v ushr 24) and 0xFF).toByte()
            header[off + 1] = ((v ushr 16) and 0xFF).toByte()
            header[off + 2] = ((v ushr 8) and 0xFF).toByte()
            header[off + 3] = (v and 0xFF).toByte()
        }
        be16(0, major); be16(2, 0)
        be32(8, header.size); be32(12, jpegSize)
        be16(16, wholeW); be16(18, wholeH)
        be16(20, displayW); be16(22, displayH); be16(24, centerX); be16(26, centerY)
        be16(28, jpegW); be16(30, jpegH)
        header[43] = afMode.toByte()
        header[44] = count.toByte()
        header[45] = selected.toByte()
        header[46] = tracking.toByte()
        areas.forEachIndexed { i, a ->
            val off = 48 + i * 8
            be16(off, a[0]); be16(off + 2, a[1]); be16(off + 4, a[2]); be16(off + 6, a[3])
        }
        return header
    }

    @Test
    fun parseLiveViewFrame_mapsCameraAfAreaBackToDisplayDomain() {
        val jpeg = MockNikonCamera.fakeJpeg(2048, "lv-af")
        // v2 header: whole 6000×4000, display 5400×3600 centered 3000,2000 (left 300, top 200).
        val header = liveViewHeader(
            jpegSize = jpeg.size,
            afMode = 0, selected = 0, tracking = 0, count = 1,
            areas = listOf(listOf(300, 200, 4350, 2900)),
        )
        val frame = parseLiveViewFrame(header + jpeg)
        assertNotNull(frame)
        assertEquals(300, frame!!.afLeft)
        assertEquals(200, frame.afTop)
        assertEquals(5400, frame.afWidth)
        assertEquals(3600, frame.afHeight)
        assertEquals(4350 to 2900, frame.afCoord(0.75f, 0.75f))
        assertEquals(300 to 200, frame.afCoord(0f, 0f))
        assertEquals(5700 to 3800, frame.afCoord(1f, 1f))

        val area = frame.cameraAfArea
        assertNotNull(area)
        // (4350-300)/5400 = (2900-200)/3600 = 0.75; width 300/5400, height 200/3600.
        assertEquals(0.75f, area!!.centerX, 1e-4f)
        assertEquals(0.75f, area.centerY, 1e-4f)
        assertEquals(300f / 5400f, area.width, 1e-4f)
        assertEquals(200f / 3600f, area.height, 1e-4f)
    }

    @Test
    fun parseLiveViewFrame_picksActiveAfAreaAndRejectsStaleSlots() {
        val jpeg = MockNikonCamera.fakeJpeg(1024, "lv-af-roles")
        // Selected primary control area wins over an earlier secondary area.
        val selectedPrimary = parseLiveViewFrame(
            liveViewHeader(
                jpegSize = jpeg.size,
                afMode = 0, selected = 1, tracking = 0, count = 2,
                areas = listOf(listOf(100, 100, 1000, 1000), listOf(200, 200, 4000, 3000)),
            ) + jpeg
        )!!
        assertNotNull(selectedPrimary.cameraAfArea)
        // Primary centered at (4000, 3000) → normalized ((4000-300)/5400, (3000-200)/3600).
        assertEquals((4000f - 300f) / 5400f, selectedPrimary.cameraAfArea!!.centerX, 1e-4f)
        assertEquals((3000f - 200f) / 3600f, selectedPrimary.cameraAfArea!!.centerY, 1e-4f)

        // Tracking area beats subject detection when the camera reports tracking state.
        val tracking = parseLiveViewFrame(
            liveViewHeader(
                jpegSize = jpeg.size,
                afMode = 2, selected = 0, tracking = 2, count = 2,
                areas = listOf(listOf(100, 100, 1000, 1000), listOf(200, 200, 4000, 3000)),
            ) + jpeg
        )!!
        assertEquals((1000f - 300f) / 5400f, tracking.cameraAfArea!!.centerX, 1e-4f)

        // A record whose box falls outside the whole domain is stale residue and ignored.
        val staleOnly = parseLiveViewFrame(
            liveViewHeader(jpegSize = jpeg.size, count = 1, areas = listOf(listOf(400, 200, 5900, 2000))) + jpeg
        )!!
        assertNull(staleOnly.cameraAfArea)

        // Zero AF count / insane count → no camera AF area.
        assertNull(parseLiveViewFrame(liveViewHeader(jpegSize = jpeg.size, count = 0) + jpeg)!!.cameraAfArea)
        assertNull(parseLiveViewFrame(liveViewHeader(jpegSize = jpeg.size, count = 200) + jpeg)!!.cameraAfArea)
    }

    @Test
    fun parseLiveViewFrame_fallsBackToJpegCenteredAndV1Domains() {
        val jpeg = MockNikonCamera.fakeJpeg(1024, "lv-af-fallback")
        // v1 header without a display rect: JPEG 1620×1080 is centered inside whole 6000×4000.
        val header = liveViewHeader(
            jpegSize = jpeg.size,
            major = 1,
            displayW = 0, displayH = 0, centerX = 0, centerY = 0,
            count = 1, areas = listOf(listOf(300, 200, 3000, 2000)),
        )
        val frame = parseLiveViewFrame(header + jpeg)!!
        assertEquals(2190, frame.afLeft)
        assertEquals(1460, frame.afTop)
        assertEquals(1620, frame.afWidth)
        assertEquals(1080, frame.afHeight)
        assertEquals(2190 to 1460, frame.afCoord(0f, 0f))
        assertEquals(3810 to 2540, frame.afCoord(1f, 1f))
        // Area centered at whole (3000, 2000) → centered in the JPEG-centered domain.
        assertEquals(0.5f, frame.cameraAfArea!!.centerX, 1e-4f)
        assertEquals(0.5f, frame.cameraAfArea!!.centerY, 1e-4f)

        // Display rect partially outside the whole domain is unusable → same JPEG-centered fallback.
        val badDisplay = parseLiveViewFrame(
            liveViewHeader(
                jpegSize = jpeg.size,
                displayW = 5400, displayH = 3600, centerX = 100, centerY = 2000,
                count = 0,
            ) + jpeg
        )!!
        assertEquals(2190, badDisplay.afLeft)
        assertEquals(1460, badDisplay.afTop)
    }

    @Test
    fun shutterValues_formatPackAndParseNikonFraction() {
        assertEquals("1/125", ShutterValues.formatStd(80))
        assertEquals("1/2.5", ShutterValues.formatStd(4000))
        assertEquals("1.3s", ShutterValues.formatStd(13000))
        assertEquals("30s", ShutterValues.formatStd(300000))
        assertEquals("B门", ShutterValues.formatStd(0xFFFFFFFFL))
        assertEquals("T门", ShutterValues.formatStd(0xFFFFFFFEL))
        assertEquals("自动", ShutterValues.formatStd(0))

        assertEquals(0x0001_007DL, ShutterValues.packNikon(80))
        assertEquals((30L shl 16) or 1L, ShutterValues.packNikon(300000))
        assertEquals((1L shl 16) or 250L, ShutterValues.packNikon(40))
        val composed = ShutterValues.parseNikonPacked(ShutterValues.packNikon(80)!!)!!
        assertTrue(abs(composed - 1.0 / 125.0) < 1e-9)
        assertNull(ShutterValues.parseNikonPacked(0))
        assertNull(ShutterValues.parseNikonPacked(0xFFFFFFFFL))

        assertEquals(80L, ShutterValues.matchStd(1.0 / 125.0))
        assertEquals(40L, ShutterValues.matchStd(1.0 / 250.0))
        assertEquals(160L, ShutterValues.matchStd(1.0 / 60.0))
        assertEquals(300000L, ShutterValues.matchStd(30.0))
        assertEquals(52, ShutterValues.stopsRaw().size)
    }

    @Test
    fun remoteValues_humanReadableLabels() {
        assertEquals("f/4", RemoteValues.formatAperture(400))
        assertEquals("f/2.8", RemoteValues.formatAperture(280))
        assertEquals("f/1.4", RemoteValues.formatAperture(140))
        assertEquals("ISO 800", RemoteValues.formatIso(800))
        assertEquals("自动", RemoteValues.formatIso(0xFFFF))
        assertEquals("+0.0 EV", RemoteValues.formatExposureComp(0))
        assertEquals("-1.0 EV", RemoteValues.formatExposureComp(-1000))
        assertEquals("+0.7 EV", RemoteValues.formatExposureComp(667))
        assertEquals("M 手动", RemoteValues.formatExposureProgram(1))
        assertEquals("P 程序自动", RemoteValues.formatExposureProgram(2))
        assertEquals("A 光圈优先", RemoteValues.formatExposureProgram(3))
        assertEquals("S 快门优先", RemoteValues.formatExposureProgram(4))
        assertEquals("自动", RemoteValues.formatWhiteBalance(2))
        assertEquals("白炽灯", RemoteValues.formatWhiteBalance(6))
        assertTrue(remoteErrorText(PtpRc.NIKON_NOT_LIVE_VIEW).contains("实时取景"))
    }

    @Test
    fun exposureModeRules_lockAutoControlledParameters() {
        // A auto-controls shutter speed, S auto-controls aperture, P and AUTO lock both.
        assertNotNull(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, ExposureModeRules.PROGRAM_A))
        assertNull(ExposureModeRules.lockReason(PtpProp.F_NUMBER, ExposureModeRules.PROGRAM_A))
        assertNotNull(ExposureModeRules.lockReason(PtpProp.F_NUMBER, ExposureModeRules.PROGRAM_S))
        assertNull(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, ExposureModeRules.PROGRAM_S))
        for (mode in listOf(ExposureModeRules.PROGRAM_P, ExposureModeRules.PROGRAM_AUTO)) {
            assertNotNull(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, mode))
            assertNotNull(ExposureModeRules.lockReason(PtpProp.F_NUMBER, mode))
        }
        // Vendor shutter slot is gated too so the 0xD100 write path cannot bypass the lock.
        assertNotNull(ExposureModeRules.lockReason(PtpProp.NIKON_SHUTTER_SPEED, ExposureModeRules.PROGRAM_A))
        assertTrue(ExposureModeRules.isModeGated(PtpProp.NIKON_SHUTTER_SPEED))

        // M leaves shutter and aperture to the user.
        assertNull(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, ExposureModeRules.PROGRAM_M))
        assertNull(ExposureModeRules.lockReason(PtpProp.F_NUMBER, ExposureModeRules.PROGRAM_M))

        // ISO / exposure compensation / white balance / the mode selector stay under device-prop control.
        for (code in listOf(
            PtpProp.EXPOSURE_INDEX,
            PtpProp.EXPOSURE_BIAS_COMPENSATION,
            PtpProp.WHITE_BALANCE,
            PtpProp.EXPOSURE_PROGRAM_MODE,
        )) {
            assertNull(ExposureModeRules.lockReason(code, ExposureModeRules.PROGRAM_P))
            assertFalse(ExposureModeRules.isModeGated(code))
        }

        // Missing or unknown mode values rely on the camera's GetSet flag only.
        assertNull(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, null))
        assertNull(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, 0x9999L))
        assertTrue(ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, ExposureModeRules.PROGRAM_A)!!.contains("A"))
    }
}
