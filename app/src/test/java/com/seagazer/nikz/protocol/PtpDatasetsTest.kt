package com.seagazer.nikz.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.ZoneId
import java.time.ZoneOffset

class PtpDatasetsTest {

    @Test
    fun ptpString_roundTrip() {
        val bytes = buildPtpString("DSC_0001.JPG")
        val (text, next) = readPtpString(bytes, 0)!!
        assertEquals("DSC_0001.JPG", text)
        assertEquals(bytes.size, next)
        assertEquals("", readPtpString(byteArrayOf(0), 0)!!.first)
    }

    @Test
    fun deviceInfo_parsesFieldsAndCapabilities() {
        val out = ByteArrayOutputStream()
        out.write(le16(100)); out.write(le32(6)); out.write(le16(100))
        out.write(buildPtpString("microsoft.com: 1.0")); out.write(le16(0))
        fun arr(v: Collection<Int>) { out.write(le32(v.size.toLong())); v.forEach { out.write(le16(it)) } }
        arr(listOf(0x1001, 0x1002, 0x1007, 0x9805, 0x9431))
        arr(listOf(0x4008))
        arr(listOf(0x500F))
        arr(emptyList())
        arr(listOf(0x3801, 0xB103))
        out.write(buildPtpString("Nikon Corporation"))
        out.write(buildPtpString("Z 8"))
        out.write(buildPtpString("V3.00"))
        out.write(buildPtpString("0001234"))
        val info = parseDeviceInfo(out.toByteArray())!!
        assertEquals("Nikon Corporation", info.manufacturer)
        assertEquals("Z 8", info.model)
        assertEquals("V3.00", info.deviceVersion)
        assertEquals("0001234", info.serialNumber)
        assertTrue(info.operations.containsAll(listOf(0x1007, 0x9805, 0x9431)))
        assertTrue(info.events.contains(0x4008))
        assertEquals("Z 8", info.displayModel)
    }

    @Test
    fun objectInfo_parsesFixedFieldsAtCorrectOffsets() {
        val out = ByteArrayOutputStream()
        out.write(le32(0x00010001)); out.write(le16(PtpFormat.JPEG)); out.write(le16(1)); out.write(le32(123456))
        out.write(le16(0x3801)); out.write(le32(9000)); out.write(le32(160)); out.write(le32(120))
        out.write(le32(6000)); out.write(le32(4000)); out.write(le32(24))
        out.write(le32(0x00010002)); out.write(le16(0)); out.write(le32(0)); out.write(le32(77))
        out.write(buildPtpString("DSC_0042.JPG")); out.write(buildPtpString("20261220T103000"))
        out.write(buildPtpString("20261220T103500")); out.write(buildPtpString(""))
        val info = parseObjectInfo(out.toByteArray())!!
        assertEquals(0x00010001L, info.storageId)
        assertEquals(PtpFormat.JPEG, info.formatCode)
        assertEquals(1, info.protectionStatus)
        assertEquals(123456L, info.compressedSize)
        assertEquals(9000L, info.thumbSize)
        assertEquals(6000L, info.imageWidth)
        assertEquals(4000L, info.imageHeight)
        assertEquals(0x00010002L, info.parentObject)
        assertEquals(0, info.associationType)
        assertEquals("DSC_0042.JPG", info.filename)
        assertEquals("20261220T103000", info.captureDateRaw)
        assertEquals("20261220T103500", info.modificationDateRaw)
        assertFalse(info.isAssociation)
        assertNull(parseObjectInfo(ByteArray(20)))
    }

    @Test
    fun mtpPropList_parsesPlainAndCountPrefixedPayloads() {
        val out = ByteArrayOutputStream()
        fun entry(handle: Long, prop: Int, type: Int, value: ByteArray) {
            out.write(le32(handle)); out.write(le16(prop)); out.write(le16(type)); out.write(value)
        }
        entry(0x29000001, MtpProp.OBJECT_FORMAT, 0x0004, le16(PtpFormat.JPEG))
        entry(0x29000001, MtpProp.OBJECT_SIZE, 0x0006, le32(123456))
        entry(0x29000001, MtpProp.OBJECT_FILE_NAME, 0xFFFF, mtpString("DSC_0001.JPG"))
        entry(0x29000001, MtpProp.DATE_CREATED, 0xFFFF, mtpString("20261220T103000"))
        entry(0x09000003, MtpProp.OBJECT_FORMAT, 0x0004, le16(PtpFormat.NEF))
        entry(0x09000003, MtpProp.OBJECT_SIZE, 0x0008, le64(9_000_000_000L))
        entry(0x09000003, MtpProp.OBJECT_FILE_NAME, 0xFFFF, mtpString("DSC_0003.NEF"))
        entry(0x09000003, MtpProp.PROTECTION_STATUS, 0x0004, le16(1))
        val plain = out.toByteArray()
        val parsed = MtpPropListParser.parse(plain, setOf(0x29000001, 0x09000003))!!
        assertEquals(2, parsed.size)
        val jpg = parsed.first { it.handle == 0x29000001L }
        assertEquals("DSC_0001.JPG", jpg.fileName)
        assertEquals(123456L, jpg.size)
        assertEquals(PtpFormat.JPEG, jpg.formatCode)
        assertEquals("20261220T103000", jpg.dateCreated)
        val nef = parsed.first { it.handle == 0x09000003L }
        assertEquals(9_000_000_000L, nef.size)
        assertEquals(1, nef.protectionStatus)

        val prefixed = le32(8) + plain
        val parsed2 = MtpPropListParser.parse(prefixed, setOf(0x29000001, 0x09000003))!!
        assertEquals(2, parsed2.size)
        assertEquals("DSC_0003.NEF", parsed2.first { it.handle == 0x09000003L }.fileName)
        assertNull(MtpPropListParser.parse(plain.copyOf(plain.size - 5)))
    }

    @Test
    fun pairingDigits_andText() {
        assertEquals("1652", decodePairingDigits(byteArrayOf(4, 0, 0, 0, 1, 6, 5, 2)))
        assertNull(decodePairingDigits(byteArrayOf(4, 0, 0, 0, 1, 6, 5, 42)))
        assertNull(decodePairingDigits(byteArrayOf(0, 0, 0, 0)))
        assertNull(decodePairingDigits(byteArrayOf(4, 0, 0, 0, 1)))
        val text = ByteArray(8) + "Confirm on camera\u0000".toByteArray(StandardCharsets.UTF_16LE)
        assertEquals("Confirm on camera", decodePairingText(text))
        assertNull(decodePairingText(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4)))
    }

    @Test
    fun directMetadata_parsesEntries() {
        val out = ByteArrayOutputStream()
        out.write(le32(1)); out.write(le32(2))
        out.write(le32(0x29000001)); out.write(le32(123456)); out.write(0)
        out.write(0x0F); out.write(0x1E); out.write(0x0A); out.write(20); out.write(12); out.write(le16(2026)) // 10:30:15? sec=0x0F=15, min=0x1E=30, hour=10
        out.write(le32(0x09000003)); out.write(le32(999)); out.write(0)
        out.write(0x00); out.write(0x00); out.write(0x0C); out.write(1); out.write(1); out.write(le16(2025))
        val meta = parseObjectsMetaData(out.toByteArray(), ZoneOffset.UTC)!!
        assertEquals(2, meta.size)
        assertEquals(0x29000001L, meta[0].handle)
        assertEquals(123456L, meta[0].size)
        assertEquals(localTimeMillis(2026, 12, 20, 10, 30, 15, ZoneOffset.UTC), meta[0].captureTimeMillis)
        assertEquals(999L, meta[1].size)
        assertNull(parseObjectsMetaData(byteArrayOf(1, 0, 0, 0, 2, 0, 0, 0)))
    }

    @Test
    fun ptpDate_formats() {
        val utc = ZoneOffset.UTC
        assertEquals(localTimeMillis(2026, 12, 20, 10, 30, 0, utc), parsePtpDate("20261220T103000", utc))
        assertEquals(localTimeMillis(2026, 12, 20, 10, 30, 0, utc), parsePtpDate("20261220T103000.5+08:00", utc))
        assertEquals(localTimeMillis(2026, 12, 20, 10, 30, 0, utc), parsePtpDate("2026:12:20 10:30:00", utc))
        assertNull(parsePtpDate("garbage", utc))
        assertNull(parsePtpDate("20261340T999999", utc))
    }

    @Test
    fun mediaKind_classification() {
        assertEquals(MediaKind.PHOTO, mediaKindFor("DSC_0001.JPG", PtpFormat.JPEG))
        assertEquals(MediaKind.RAW, mediaKindFor("DSC_0001.NEF", PtpFormat.NEF))
        assertEquals(MediaKind.VIDEO, mediaKindFor("DSC_0001.MOV", PtpFormat.MOV))
        assertEquals(MediaKind.PHOTO, mediaKindFor("DSC_0001.HEIC", 0))
        assertEquals(MediaKind.OTHER, mediaKindFor("DCIM", PtpFormat.ASSOCIATION))
        assertEquals("DSC_0001.JPG", DirectHandles.placeholderName(0x29000001))
        assertEquals("DSC_0003.NEF", DirectHandles.placeholderName(0x09000003))
        assertEquals("DSC_0004.MOV", DirectHandles.placeholderName(0x59000004))
    }

    @Test
    fun embeddedPreview_jpegWithExifIfd1Thumbnail() {
        val preview = MockNikonCamera.fakeJpeg(12_000, "exif-thumb")
        val d = ByteArray(20_000)
        // SOI + Exif marker, TIFF header at offset 10
        d[0] = 0xFF.toByte(); d[1] = 0xD8.toByte(); d[2] = 0xFF.toByte(); d[3] = 0xE1.toByte()
        val exif = "Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(exif, 0, d, 4, 6)
        val tiff = 10
        d[tiff] = 'I'.code.toByte(); d[tiff + 1] = 'I'.code.toByte(); d[tiff + 2] = 42; d[tiff + 3] = 0
        Le.put32(d, tiff + 4, 8) // IFD0 at tiff+8
        Le.put16(d, tiff + 8, 0) // 0 entries
        Le.put32(d, tiff + 10, 48) // next IFD at tiff+48
        val ifd1 = tiff + 48
        Le.put16(d, ifd1, 2)
        putEntry(d, ifd1 + 2, 0x0201, 4, 1, 4096L - tiff)
        putEntry(d, ifd1 + 14, 0x0202, 4, 1, preview.size.toLong())
        Le.put32(d, ifd1 + 26, 0)
        System.arraycopy(preview, 0, d, 4096, preview.size)
        val ranges = DirectPreviewParser.findEmbeddedJpegs(d)
        assertTrue(ranges.any { it.first == 4096L && it.last == 4096L + preview.size - 1 })
        val pick = DirectPreviewParser.pickGridJpeg(ranges, d.size.toLong())
        assertEquals(4096L..(4096L + preview.size - 1), pick)
    }

    @Test
    fun embeddedPreview_nefMakerNotePreviewBeyondHead() {
        val previewLen = 60_000
        val headSize = 1024
        val data = MockNikonCamera.buildTiffWithEmbeddedPreview(headSize, MockNikonCamera.fakeJpeg(previewLen, "p"), previewOffset = 4096)
        // Only the first [headSize] bytes are assumed to be read from the camera; the preview range extends beyond it.
        val ranges = DirectPreviewParser.findEmbeddedJpegs(data.copyOf(headSize))
        assertTrue(ranges.any { it.first == 4096L && it.last == 4096L + previewLen - 1 })
        val pick = DirectPreviewParser.pickGridJpeg(ranges, 100_000L)
        assertEquals(4096L..(4096L + previewLen - 1), pick)
    }

    @Test
    fun embeddedPreview_closedJpegRunAndGridChoice() {
        val small = MockNikonCamera.fakeJpeg(12_000, "small")
        val medium = MockNikonCamera.fakeJpeg(150_000, "medium")
        val big = MockNikonCamera.fakeJpeg(600_000, "big")
        val buf = ByteArrayOutputStream()
        buf.write("ftypmp42-moov-video-header".toByteArray(StandardCharsets.US_ASCII)) // non-JPEG container with embedded previews
        val m = buf.size(); buf.write(medium)
        val b = buf.size(); buf.write(big)
        val s = buf.size(); buf.write(small)
        val head = buf.toByteArray()
        val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
        assertTrue(ranges.isNotEmpty())
        val pick = DirectPreviewParser.pickGridJpeg(ranges, 10_000_000L)
        assertNotNull(pick)
        assertEquals(m.toLong(), pick!!.first)
        assertEquals((m + medium.size - 1).toLong(), pick.last)
        // big exceeds GRID_MAX_BYTES; pickGridJpeg falls back to the largest <=400KB when no 8..400KB? medium is in range, so medium wins.
        assertTrue(ranges.any { it.first == b.toLong() && it.last == (b + big.size - 1).toLong() })
        assertTrue(ranges.any { it.first == s.toLong() && it.last == (s + small.size - 1).toLong() })
        assertEquals(b.toLong()..(b + big.size - 1).toLong(), DirectPreviewParser.pickLargestJpeg(ranges, 10_000_000L))
    }

    @Test
    fun embeddedPreview_mpfEntryTableAndStandaloneEoi() {
        // MPF: SOI + APP2("MPF\0" + TIFF). IFD0 has NumberOfImages and MPEntry(2 x 16 bytes).
        val d = ByteArray(9000)
        d[0] = 0xFF.toByte(); d[1] = 0xD8.toByte()
        d[2] = 0xFF.toByte(); d[3] = 0xE2.toByte()
        val mpf = 6 // "MPF\0" at 6..9, TIFF header at 10
        System.arraycopy("MPF\u0000".toByteArray(StandardCharsets.US_ASCII), 0, d, mpf, 4)
        val base = mpf + 4
        d[base] = 'I'.code.toByte(); d[base + 1] = 'I'.code.toByte(); d[base + 2] = 42; d[base + 3] = 0
        Le.put32(d, base + 4, 8) // IFD0 at base+8
        val ifd = base + 8
        Le.put16(d, ifd, 2)
        putEntry(d, ifd + 2, 0xB001, 4, 1, 2L) // NumberOfImages
        // MPEntry: type UNDEFINED(7), 2*16 bytes at offset 64 relative to base
        putEntry(d, ifd + 14, 0xB002, 7, 32, 64L)
        Le.put32(d, ifd + 26, 0)
        val mpEntry = base + 64
        // image 0: main image (offset 0 -> ignored); image 1: preview 7000 bytes at offset 128 relative to MP header start
        Le.put32(d, mpEntry + 4, 7000)
        Le.put32(d, mpEntry + 8, 0)
        Le.put32(d, mpEntry + 20, 7000)
        Le.put32(d, mpEntry + 24, 128)
        val ranges = DirectPreviewParser.findEmbeddedJpegs(d)
        assertTrue("MPF range missing: $ranges", ranges.any { it.first == (base + 128).toLong() && it.last == (base + 128 + 7000 - 1).toLong() })

        // Standalone EOI right after SOI (empty JPEG stream) must include the trailing 0xD9.
        val emptyJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte(), 0, 0)
        val eoiRanges = DirectPreviewParser.findEmbeddedJpegs(emptyJpeg)
        assertTrue("standalone EOI not detected: $eoiRanges", eoiRanges.any { it.first == 0L && it.last == 3L })
    }

    @Test
    fun extractJpeg_trimsWrapperBytes() {
        val jpeg = MockNikonCamera.fakeJpeg(1000, "x")
        val wrapped = byteArrayOf(1, 2, 3, 4, 5) + jpeg + byteArrayOf(9, 9)
        assertArrayEquals(jpeg, extractJpeg(wrapped))
        assertNull(extractJpeg(byteArrayOf(1, 2, 3)))
        assertTrue(isJpeg(jpeg))
        assertFalse(isJpeg(wrapped))
    }

    @Test
    fun jpegDimensions_readsSofMarker() {
        // SOI, SOF0 (len 0x11), precision 8, height 4024 (0x0FB8), width 6048 (0x17A0)
        val sof = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08, 0x0F, 0xB8.toByte(), 0x17, 0xA0.toByte(), 0x03, 0x01,
        )
        assertEquals(6048 to 4024, jpegDimensions(sof))
        assertNull(jpegDimensions(MockNikonCamera.fakeJpeg(500, "no-sof")))
        assertNull(jpegDimensions(byteArrayOf(1, 2, 3)))
    }

    /**
     * Real Z6II JPEG layout: SOI + APP2 MPF table (+ SOS) followed by a 640×424 grid preview and a ~1620×1080
     * preview near the tail, both outside the 256 KB head slice.
     */
    @Test
    fun embeddedPreview_nikonJpegMpf_picks1620PreviewAnd640Grid() {
        val small = MockNikonCamera.fakeJpeg(12_000, "p640")
        val large = MockNikonCamera.fakeJpeg(500_000, "p1620")
        val file = buildMpfJpeg(800_000, listOf(70_000 to small, 160_000 to large))
        val head = file.copyOf(64 * 1024)
        val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
        assertTrue("640 range missing: $ranges", ranges.any { it.first == 70_000L && it.last == 81_999L })
        assertTrue("1620 range missing: $ranges", ranges.any { it.first == 160_000L && it.last == 659_999L })
        assertEquals(160_000L..659_999L, DirectPreviewParser.pickLargestJpeg(ranges, file.size.toLong()))
        assertEquals(70_000L..81_999L, DirectPreviewParser.pickGridJpeg(ranges, file.size.toLong()))
        val pick = DirectPreviewParser.pickLargestJpeg(ranges, file.size.toLong())!!
        assertArrayEquals(large, file.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt()))
    }

    /**
     * Real Z6II NEF layout: the 1620 px and 6048 px preview IFDs live in SubIFDs at ~289 KB, past the 256 KB
     * thumbnail head; the 512 KB preview head exposes them so the full-size preview can be picked.
     */
    @Test
    fun embeddedPreview_nefSubIfdsBeyond256Kb_requirePreviewHead() {
        val head = ByteArray(DirectPreviewParser.PREVIEW_HEAD_BYTES)
        head[0] = 'I'.code.toByte(); head[1] = 'I'.code.toByte(); head[2] = 42; head[3] = 0
        Le.put32(head, 4, 8)
        Le.put16(head, 8, 1)
        putEntry(head, 10, 0x014A, 4, 3, 64L)
        Le.put32(head, 22, 0)
        Le.put32(head, 64, 290_000)
        Le.put32(head, 68, 290_120)
        Le.put32(head, 72, 290_240)
        fun subIfd(at: Int, offset: Long, length: Long) {
            Le.put16(head, at, 2)
            putEntry(head, at + 2, 0x0201, 4, 1, offset)
            putEntry(head, at + 14, 0x0202, 4, 1, length)
            Le.put32(head, at + 26, 0)
        }
        subIfd(290_000, 1_200_000, 3_000_000) // full-size preview (e.g. 6048×4024)
        subIfd(290_120, 400_000, 700_000) // mid preview (e.g. 1620×1080)
        subIfd(290_240, 3_800_000, 130_000) // small preview

        assertTrue(DirectPreviewParser.findEmbeddedJpegs(head.copyOf(DirectPreviewParser.HEAD_BYTES)).isEmpty())
        val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
        assertTrue("full range missing: $ranges", ranges.any { it.first == 1_200_000L && it.last == 4_199_999L })
        val fileSize = 10_000_000L
        assertEquals(1_200_000L..4_199_999L, DirectPreviewParser.pickLargestJpeg(ranges, fileSize))
        assertEquals(400_000L..1_099_999L, DirectPreviewParser.pickRawFastPreview(ranges, fileSize))
    }

    private fun buildMpfJpeg(total: Int, previews: List<Pair<Int, ByteArray>>): ByteArray {
        val d = ByteArray(total)
        d[0] = 0xFF.toByte(); d[1] = 0xD8.toByte()
        d[2] = 0xFF.toByte(); d[3] = 0xE2.toByte()
        val mpf = 6 // "MPF\0" at 6..9, TIFF header (MPF base) at 10
        System.arraycopy("MPF\u0000".toByteArray(StandardCharsets.US_ASCII), 0, d, mpf, 4)
        val base = mpf + 4
        d[base] = 'I'.code.toByte(); d[base + 1] = 'I'.code.toByte(); d[base + 2] = 42; d[base + 3] = 0
        Le.put32(d, base + 4, 8)
        val ifd = base + 8
        val count = previews.size + 1
        Le.put16(d, ifd, 2)
        putEntry(d, ifd + 2, 0xB001, 4, 1, count.toLong())
        putEntry(d, ifd + 14, 0xB002, 7, count * 16L, 64L)
        Le.put32(d, ifd + 26, 0)
        val mpEntry = base + 64
        // image 0: main image (offset 0 -> ignored by the parser)
        Le.put32(d, mpEntry + 4, total.toLong())
        previews.forEachIndexed { i, (offset, bytes) ->
            val e = mpEntry + (i + 1) * 16
            Le.put32(d, e + 4, bytes.size.toLong())
            Le.put32(d, e + 8, (offset - base).toLong())
            System.arraycopy(bytes, 0, d, offset, bytes.size)
        }
        val payload = 4 + 64 + count * 16
        Le.put16(d, 4, payload + 2)
        // Main JPEG scan starts right after the APP2 segment but has no EOI inside the head slice.
        val sos = 6 + payload
        d[sos] = 0xFF.toByte(); d[sos + 1] = 0xDA.toByte(); Le.put16(d, sos + 2, 8)
        return d
    }

    private fun putEntry(d: ByteArray, at: Int, tag: Int, type: Int, count: Long, value: Long) {
        Le.put16(d, at, tag); Le.put16(d, at + 2, type); Le.put32(d, at + 4, count); Le.put32(d, at + 8, value)
    }

    private fun le16(v: Int) = ByteArray(2).also { Le.put16(it, 0, v) }
    private fun le32(v: Long) = ByteArray(4).also { Le.put32(it, 0, v) }
    private fun le64(v: Long) = ByteArray(8).also { Le.put64(it, 0, v) }
    private fun mtpString(s: String): ByteArray {
        val chars = s + "\u0000"
        return byteArrayOf(chars.length.toByte()) + chars.toByteArray(StandardCharsets.UTF_16LE)
    }
}
