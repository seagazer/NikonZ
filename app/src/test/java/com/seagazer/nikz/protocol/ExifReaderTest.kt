package com.seagazer.nikz.protocol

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

    @Test
    fun richExif_parsesCompleteShootingDetailsAndGps() {
        val b = ByteArray(4096)
        b[0] = 'I'.code.toByte(); b[1] = 'I'.code.toByte()
        System.arraycopy(le16(42), 0, b, 2, 2)
        System.arraycopy(le32(8), 0, b, 4, 4)
        var data = 1024
        fun putAscii(s: String): Int {
            val bytes = "$s\u0000".toByteArray(Charsets.US_ASCII)
            System.arraycopy(bytes, 0, b, data, bytes.size)
            val at = data
            data += bytes.size
            return at
        }
        fun putRationals(vararg pairs: Pair<Int, Int>): Int {
            val at = data
            pairs.forEachIndexed { i, (num, den) ->
                System.arraycopy(le32(num), 0, b, at + i * 8, 4)
                System.arraycopy(le32(den), 0, b, at + i * 8 + 4, 4)
            }
            data += pairs.size * 8
            return at
        }
        val makeOff = putAscii("NIKON CORPORATION")
        val modelOff = putAscii("NIKON Z 6_2")
        val swOff = putAscii("Ver.01.70")
        val dateOff = putAscii("2026:12:19 22:52:04")
        val offsetOff = putAscii("+08:00")
        val lensOff = putAscii("NIKKOR Z 24-70mm f/4 S")
        val serialOff = putAscii("8095782")
        val lensSerialOff = putAscii("20478260")
        val exposureOff = putRationals(10 to 600)
        val fNumberOff = putRationals(400 to 100)
        val biasOff = putRationals(-3 to 10)
        val focalOff = putRationals(700 to 10)
        val latOff = putRationals(31 to 1, 13 to 1, 3000 to 100)
        val lonOff = putRationals(121 to 1, 28 to 1, 5000 to 100)
        val altOff = putRationals(12 to 1)

        // IFD0 at 8: Make, Model, Software, Orientation, ExifIFD, GPS IFD
        System.arraycopy(le16(6), 0, b, 8, 2)
        var p = 10
        putEntry(b, p, 0x010F, 2, 18, makeOff); p += 12
        putEntry(b, p, 0x0110, 2, 12, modelOff); p += 12
        putEntry(b, p, 0x0131, 2, 10, swOff); p += 12
        putEntry(b, p, 0x0112, 3, 1, 8, shortInline = true); p += 12
        putEntry(b, p, 0x8769, 4, 1, 512); p += 12
        putEntry(b, p, 0x8825, 4, 1, 800)

        // ExifIFD at 512
        System.arraycopy(le16(18), 0, b, 512, 2)
        p = 514
        putEntry(b, p, 0x829A, 5, 1, exposureOff); p += 12
        putEntry(b, p, 0x829D, 5, 1, fNumberOff); p += 12
        putEntry(b, p, 0x8822, 3, 1, 3, shortInline = true); p += 12
        putEntry(b, p, 0x8827, 3, 1, 800, shortInline = true); p += 12
        putEntry(b, p, 0x9003, 2, 20, dateOff); p += 12
        putEntry(b, p, 0x9011, 2, 7, offsetOff); p += 12
        putEntry(b, p, 0x9204, 10, 1, biasOff); p += 12
        putEntry(b, p, 0x9207, 3, 1, 5, shortInline = true); p += 12
        putEntry(b, p, 0x9209, 3, 1, 0x19, shortInline = true); p += 12
        putEntry(b, p, 0x920A, 5, 1, focalOff); p += 12
        putEntry(b, p, 0xA001, 3, 1, 1, shortInline = true); p += 12
        putEntry(b, p, 0xA002, 4, 1, 6048); p += 12
        putEntry(b, p, 0xA003, 4, 1, 4024); p += 12
        putEntry(b, p, 0xA403, 3, 1, 0, shortInline = true); p += 12
        putEntry(b, p, 0xA405, 3, 1, 70, shortInline = true); p += 12
        putEntry(b, p, 0xA431, 2, 8, serialOff); p += 12
        putEntry(b, p, 0xA434, 2, 23, lensOff); p += 12
        putEntry(b, p, 0xA435, 2, 9, lensSerialOff)

        // GPS IFD at 800: N 31°13'30", W 121°28'50", altitude 12 m
        System.arraycopy(le16(6), 0, b, 800, 2)
        p = 802
        putEntry(b, p, 0x0001, 2, 2, 'N'.code, shortInline = true); p += 12
        putEntry(b, p, 0x0002, 5, 3, latOff); p += 12
        putEntry(b, p, 0x0003, 2, 2, 'W'.code, shortInline = true); p += 12
        putEntry(b, p, 0x0004, 5, 3, lonOff); p += 12
        putEntry(b, p, 0x0005, 1, 1, 0); p += 12
        putEntry(b, p, 0x0006, 5, 1, altOff)

        val exif = ExifReader.read(b)
        assertEquals(8, exif.orientation)
        assertEquals("Ver.01.70", exif.software)
        assertEquals("+08:00", exif.offsetTimeOriginal)
        assertEquals(-0.3, exif.exposureBias!!, 1e-9)
        assertEquals(3, exif.exposureProgram)
        assertEquals(5, exif.meteringMode)
        assertEquals(0x19, exif.flash)
        assertEquals(1, exif.colorSpace)
        assertEquals(0, exif.whiteBalance)
        assertEquals(70, exif.focalLength35mm)
        assertEquals("8095782", exif.bodySerial)
        assertEquals("20478260", exif.lensSerial)
        assertEquals(31 + 13 / 60.0 + 30 / 3600.0, exif.gpsLatitude!!, 1e-9)
        assertEquals(-(121 + 28 / 60.0 + 50 / 3600.0), exif.gpsLongitude!!, 1e-9)
        assertEquals(12.0, exif.gpsAltitude!!, 1e-9)
    }

    @Test
    fun withFallback_fillsMissingFieldsAndKeepsOrientation() {
        val main = PhotoExif(orientation = 8, model = "NIKON Z 6_2", pixelWidth = 6048, pixelHeight = 4024)
        val fallback = PhotoExif(orientation = 1, make = "NIKON CORPORATION", lens = "NIKKOR Z 24-70mm f/4 S", iso = 800)
        val merged = main.withFallback(fallback)
        assertEquals(8, merged.orientation)
        assertEquals("NIKON Z 6_2", merged.model)
        assertEquals("NIKON CORPORATION", merged.make)
        assertEquals("NIKKOR Z 24-70mm f/4 S", merged.lens)
        assertEquals(800, merged.iso)
        assertEquals(6048, merged.pixelWidth)
        assertEquals(fallback, PhotoExif().withFallback(fallback))
        assertEquals(main, main.withFallback(null))
    }
}
