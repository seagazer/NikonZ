package com.nikonst.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExifReaderTest {
    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun putEntry(buf: ByteArray, at: Int, tag: Int, type: Int, count: Int, valueOrOffset: Int, shortInline: Boolean = false) {
        System.arraycopy(le16(tag), 0, buf, at, 2)
        System.arraycopy(le16(type), 0, buf, at + 2, 2)
        System.arraycopy(le32(count), 0, buf, at + 4, 4)
        if (shortInline) {
            System.arraycopy(le16(valueOrOffset), 0, buf, at + 8, 2)
            System.arraycopy(le16(0), 0, buf, at + 10, 2)
        } else {
            System.arraycopy(le32(valueOrOffset), 0, buf, at + 8, 4)
        }
    }

    /** Builds a little-endian TIFF blob modeled on a Nikon Z6II JPEG: 6048x4024, f/4, 1/8 s, ISO 800, 70 mm. */
    private fun buildTiff(orientation: Int): ByteArray {
        val make = "NIKON CORPORATION\u0000"
        val model = "NIKON Z 6_2\u0000"
        val date = "2026:12:06 17:33:45\u0000"
        val lens = "NIKKOR Z 24-70mm f/4 S\u0000"
        val ifd0 = 8
        val makeOff = 62
        val modelOff = makeOff + make.length
        val exifIfd = modelOff + model.length
        val exifEntries = 8
        val data2 = exifIfd + 2 + exifEntries * 12 + 4
        val exposureOff = data2
        val fNumberOff = exposureOff + 8
        val dateOff = fNumberOff + 8
        val focalOff = dateOff + date.length
        val lensOff = focalOff + 8
        val total = lensOff + lens.length
        val b = ByteArray(total)
        // TIFF header: II, 42, IFD0 offset
        b[0] = 'I'.code.toByte(); b[1] = 'I'.code.toByte()
        System.arraycopy(le16(42), 0, b, 2, 2)
        System.arraycopy(le32(ifd0), 0, b, 4, 4)
        // IFD0: Make, Model, Orientation, ExifIFD
        System.arraycopy(le16(4), 0, b, ifd0, 2)
        var p = ifd0 + 2
        putEntry(b, p, 0x010F, 2, make.length, makeOff); p += 12
        putEntry(b, p, 0x0110, 2, model.length, modelOff); p += 12
        putEntry(b, p, 0x0112, 3, 1, orientation, shortInline = true); p += 12
        putEntry(b, p, 0x8769, 4, 1, exifIfd)
        // next IFD = 0 (already zero)
        make.toByteArray(Charsets.US_ASCII).copyInto(b, makeOff)
        model.toByteArray(Charsets.US_ASCII).copyInto(b, modelOff)
        // ExifIFD
        System.arraycopy(le16(exifEntries), 0, b, exifIfd, 2)
        p = exifIfd + 2
        putEntry(b, p, 0x829A, 5, 1, exposureOff); p += 12
        putEntry(b, p, 0x829D, 5, 1, fNumberOff); p += 12
        putEntry(b, p, 0x8827, 3, 1, 800, shortInline = true); p += 12
        putEntry(b, p, 0x9003, 2, date.length, dateOff); p += 12
        putEntry(b, p, 0x920A, 5, 1, focalOff); p += 12
        putEntry(b, p, 0xA434, 2, lens.length, lensOff); p += 12
        putEntry(b, p, 0xA002, 4, 1, 6048); p += 12
        putEntry(b, p, 0xA003, 4, 1, 4024)
        // Rationals: 10/80 s, 400/100.
        System.arraycopy(le32(10), 0, b, exposureOff, 4); System.arraycopy(le32(80), 0, b, exposureOff + 4, 4)
        System.arraycopy(le32(400), 0, b, fNumberOff, 4); System.arraycopy(le32(100), 0, b, fNumberOff + 4, 4)
        date.toByteArray(Charsets.US_ASCII).copyInto(b, dateOff)
        System.arraycopy(le32(700), 0, b, focalOff, 4); System.arraycopy(le32(10), 0, b, focalOff + 4, 4)
        lens.toByteArray(Charsets.US_ASCII).copyInto(b, lensOff)
        return b
    }

    private fun wrapJpeg(tiff: ByteArray): ByteArray {
        val app1Len = 2 + 6 + tiff.size
        val out = ByteArray(2 + 2 + 2 + 6 + tiff.size + 2)
        var p = 0
        out[p++] = 0xFF.toByte(); out[p++] = 0xD8.toByte()
        out[p++] = 0xFF.toByte(); out[p++] = 0xE1.toByte()
        out[p++] = ((app1Len shr 8) and 0xFF).toByte(); out[p++] = (app1Len and 0xFF).toByte()
        "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII).copyInto(out, p); p += 6
        tiff.copyInto(out, p); p += tiff.size
        out[p++] = 0xFF.toByte(); out[p] = 0xD9.toByte()
        return out
    }

    @Test
    fun jpegExif_parsesOrientationAndShootingDetails() {
        val exif = ExifReader.read(wrapJpeg(buildTiff(orientation = 8)))
        assertEquals(8, exif.orientation)
        assertEquals("NIKON CORPORATION", exif.make)
        assertEquals("NIKON Z 6_2", exif.model)
        assertEquals("NIKON Z 6_2", exif.cameraLabel)
        assertEquals("NIKKOR Z 24-70mm f/4 S", exif.lens)
        assertEquals("2026:12:06 17:33:45", exif.dateTimeOriginal)
        assertEquals(0.125, exif.exposureTimeSeconds!!, 1e-9)
        assertEquals(4.0, exif.fNumber!!, 1e-9)
        assertEquals(800, exif.iso)
        assertEquals(70.0, exif.focalLengthMm!!, 1e-9)
        assertEquals(6048, exif.pixelWidth)
        assertEquals(4024, exif.pixelHeight)
    }

    @Test
    fun rawTiffHeader_parsesWithoutJpegWrapper() {
        val exif = ExifReader.read(buildTiff(orientation = 6))
        assertEquals(6, exif.orientation)
        assertEquals("NIKON Z 6_2", exif.model)
        assertEquals(6048, exif.pixelWidth)
        assertNull(exif.make?.takeIf { it.isEmpty() })
    }

    @Test
    fun truncatedAndInvalidBytes_areSafeAndDefaultToOrientationOne() {
        val jpeg = wrapJpeg(buildTiff(orientation = 8))
        assertEquals(1, ExifReader.orientation(jpeg.copyOf(30)))
        assertEquals(1, ExifReader.orientation(ByteArray(0)))
        assertEquals(1, ExifReader.orientation("not an image".toByteArray()))
        assertEquals(PhotoExif(), ExifReader.read(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())))
    }
}
