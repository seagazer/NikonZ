package com.seagazer.nikz.protocol

/** EXIF metadata extracted from a JPEG or TIFF/NEF header. */
data class PhotoExif(
    val orientation: Int = 1,
    val make: String? = null,
    val model: String? = null,
    val software: String? = null,
    val lens: String? = null,
    val dateTimeOriginal: String? = null,
    val offsetTimeOriginal: String? = null,
    val exposureTimeSeconds: Double? = null,
    val fNumber: Double? = null,
    val iso: Int? = null,
    val focalLengthMm: Double? = null,
    val focalLength35mm: Int? = null,
    val exposureBias: Double? = null,
    val exposureProgram: Int? = null,
    val meteringMode: Int? = null,
    val flash: Int? = null,
    val whiteBalance: Int? = null,
    val colorSpace: Int? = null,
    val pixelWidth: Int? = null,
    val pixelHeight: Int? = null,
    val bodySerial: String? = null,
    val lensSerial: String? = null,
    val gpsLatitude: Double? = null,
    val gpsLongitude: Double? = null,
    val gpsAltitude: Double? = null,
) {
    val cameraLabel: String?
        get() = model?.takeIf { it.isNotBlank() } ?: make?.takeIf { it.isNotBlank() }

    /** Fills missing fields from [fallback]; fields present in this object win (including [orientation]). */
    fun withFallback(fallback: PhotoExif?): PhotoExif {
        if (fallback == null) return this
        if (this == PhotoExif()) return fallback
        return PhotoExif(
            orientation = orientation,
            make = make ?: fallback.make,
            model = model ?: fallback.model,
            software = software ?: fallback.software,
            lens = lens ?: fallback.lens,
            dateTimeOriginal = dateTimeOriginal ?: fallback.dateTimeOriginal,
            offsetTimeOriginal = offsetTimeOriginal ?: fallback.offsetTimeOriginal,
            exposureTimeSeconds = exposureTimeSeconds ?: fallback.exposureTimeSeconds,
            fNumber = fNumber ?: fallback.fNumber,
            iso = iso ?: fallback.iso,
            focalLengthMm = focalLengthMm ?: fallback.focalLengthMm,
            focalLength35mm = focalLength35mm ?: fallback.focalLength35mm,
            exposureBias = exposureBias ?: fallback.exposureBias,
            exposureProgram = exposureProgram ?: fallback.exposureProgram,
            meteringMode = meteringMode ?: fallback.meteringMode,
            flash = flash ?: fallback.flash,
            whiteBalance = whiteBalance ?: fallback.whiteBalance,
            colorSpace = colorSpace ?: fallback.colorSpace,
            pixelWidth = pixelWidth ?: fallback.pixelWidth,
            pixelHeight = pixelHeight ?: fallback.pixelHeight,
            bodySerial = bodySerial ?: fallback.bodySerial,
            lensSerial = lensSerial ?: fallback.lensSerial,
            gpsLatitude = gpsLatitude ?: fallback.gpsLatitude,
            gpsLongitude = gpsLongitude ?: fallback.gpsLongitude,
            gpsAltitude = gpsAltitude ?: fallback.gpsAltitude,
        )
    }
}

/**
 * Minimal EXIF reader for orientation and shooting details. Accepts JPEG bytes (APP1 Exif segment) or TIFF/NEF
 * bytes starting with a TIFF header. Every offset is bounds-checked so truncated prefixes are safe.
 */
object ExifReader {
    fun read(bytes: ByteArray): PhotoExif {
        if (bytes.size < 8) return PhotoExif()
        val base = findTiffBase(bytes) ?: return PhotoExif()
        return runCatching { parseTiff(bytes, base) }.getOrElse { PhotoExif() }
    }

    fun orientation(bytes: ByteArray): Int = read(bytes).orientation

    /** True when [bytes] carry an EXIF/TIFF structure (JPEG APP1 Exif segment or a TIFF header at offset 0). */
    fun hasExif(bytes: ByteArray): Boolean = findTiffBase(bytes) != null

    private fun findTiffBase(d: ByteArray): Int? {
        if (DirectPreviewParser.isTiffHeader(d, 0)) return 0
        if (d.size < 4 || (d[0].toInt() and 0xFF) != 0xFF || (d[1].toInt() and 0xFF) != 0xD8) return null
        var i = 2
        while (i + 3 < d.size) {
            if ((d[i].toInt() and 0xFF) != 0xFF) return null
            val marker = d[i + 1].toInt() and 0xFF
            if (marker == 0xFF) {
                i++
                continue
            }
            if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7) {
                i += 2
                continue
            }
            if (marker == 0xDA) return null
            if (i + 4 > d.size) return null
            val len = ((d[i + 2].toInt() and 0xFF) shl 8) or (d[i + 3].toInt() and 0xFF)
            if (len < 2) return null
            if (marker == 0xE1 && i + 10 <= d.size) {
                val seg = i + 4
                if (d[seg] == 'E'.code.toByte() && d[seg + 1] == 'x'.code.toByte() && d[seg + 2] == 'i'.code.toByte() &&
                    d[seg + 3] == 'f'.code.toByte() && d[seg + 4] == 0.toByte() && d[seg + 5] == 0.toByte()
                ) {
                    val tiffBase = seg + 6
                    if (DirectPreviewParser.isTiffHeader(d, tiffBase)) return tiffBase
                }
            }
            val next = i + 2 + len
            if (next <= i) return null
            i = next
        }
        return null
    }

    private data class Entry(val type: Int, val count: Long, val valuePos: Int, val totalSize: Long)

    private fun parseTiff(d: ByteArray, base: Int): PhotoExif {
        val little = d[base] == 'I'.code.toByte()
        fun u16(o: Int): Int {
            if (o < 0 || o + 2 > d.size) return 0
            val a = d[o].toInt() and 0xFF
            val b = d[o + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }
        fun u32(o: Int): Long {
            if (o < 0 || o + 4 > d.size) return 0
            val b0 = d[o].toLong() and 0xFF
            val b1 = d[o + 1].toLong() and 0xFF
            val b2 = d[o + 2].toLong() and 0xFF
            val b3 = d[o + 3].toLong() and 0xFF
            return if (little) b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24) else (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
        fun typeSize(type: Int): Int = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11, 13 -> 4
            5, 10, 12 -> 8
            else -> 1
        }
        fun ifdEntries(rel: Long): List<Pair<Int, Entry>>? {
            if (rel <= 0 || rel > Int.MAX_VALUE) return null
            val ifd = base + rel.toInt()
            if (ifd < base || ifd + 2 > d.size) return null
            val count = u16(ifd)
            if (count > 512) return null
            val entries = ArrayList<Pair<Int, Entry>>(count)
            for (i in 0 until count) {
                val p = ifd + 2 + i * 12
                if (p + 12 > d.size) break
                val tag = u16(p)
                val type = u16(p + 2)
                val n = u32(p + 4)
                val total = n * typeSize(type)
                if (total < 0 || total > 16L * 1024 * 1024) continue
                entries.add(tag to Entry(type, n, p + 8, total))
            }
            return entries
        }
        fun valueOffset(e: Entry): Int? {
            if (e.totalSize <= 4) return e.valuePos
            val rel = u32(e.valuePos)
            if (rel <= 0 || rel > Int.MAX_VALUE) return null
            val abs = base + rel.toInt()
            if (abs < 0 || abs >= d.size) return null
            return abs
        }
        fun readAscii(e: Entry): String? {
            if (e.type != 2 || e.count <= 0 || e.count > 4096) return null
            val off = valueOffset(e) ?: return null
            val len = e.count.toInt()
            if (off + len > d.size) return null
            val raw = String(d, off, len, Charsets.US_ASCII)
            return raw.substringBefore('\u0000').trim().takeIf { it.isNotEmpty() }
        }
        fun readUnsigned(e: Entry): Int? {
            val off = valueOffset(e) ?: return null
            return when (e.type) {
                1, 7 -> if (off < d.size) d[off].toInt() and 0xFF else null
                3, 8 -> u16(off)
                4, 13 -> u32(off).toInt()
                else -> null
            }
        }
        fun readRational(e: Entry): Double? {
            if (e.type != 5 && e.type != 10) return null
            val off = valueOffset(e) ?: return null
            if (off + 8 > d.size) return null
            val num = u32(off).toDouble()
            val den = u32(off + 4).toDouble()
            return if (den != 0.0) num / den else null
        }
        fun readSRational(e: Entry): Double? {
            if (e.type != 10) return null
            val off = valueOffset(e) ?: return null
            if (off + 8 > d.size) return null
            val num = u32(off).toInt().toDouble()
            val den = u32(off + 4).toInt().toDouble()
            return if (den != 0.0) num / den else null
        }
        fun readRationals(e: Entry, maxCount: Int): List<Double> {
            if (e.type != 5) return emptyList()
            val off = valueOffset(e) ?: return emptyList()
            val n = e.count.coerceIn(0, maxCount.toLong()).toInt()
            if (n <= 0 || off + n * 8 > d.size) return emptyList()
            val out = ArrayList<Double>(n)
            for (i in 0 until n) {
                val num = u32(off + i * 8).toDouble()
                val den = u32(off + i * 8 + 4).toDouble()
                if (den == 0.0) return emptyList()
                out.add(num / den)
            }
            return out
        }

        val ifd0 = ifdEntries(u32(base + 4)) ?: return PhotoExif()
        var orientation = 1
        var make: String? = null
        var model: String? = null
        var software: String? = null
        var exifIfdRel = 0L
        var gpsIfdRel = 0L
        for ((tag, e) in ifd0) {
            when (tag) {
                0x0112 -> readUnsigned(e)?.let { if (it in 1..8) orientation = it }
                0x010F -> make = readAscii(e)
                0x0110 -> model = readAscii(e)
                0x0131 -> software = readAscii(e)
                0x8769 -> exifIfdRel = readUnsigned(e)?.toLong() ?: 0L
                0x8825 -> gpsIfdRel = readUnsigned(e)?.toLong() ?: 0L
            }
        }
        var date: String? = null
        var offsetTime: String? = null
        var exposure: Double? = null
        var fNumber: Double? = null
        var iso: Int? = null
        var focal: Double? = null
        var focal35: Int? = null
        var lens: String? = null
        var pixelW: Int? = null
        var pixelH: Int? = null
        var exposureBias: Double? = null
        var exposureProgram: Int? = null
        var meteringMode: Int? = null
        var flash: Int? = null
        var whiteBalance: Int? = null
        var colorSpace: Int? = null
        var bodySerial: String? = null
        var lensSerial: String? = null
        if (exifIfdRel != 0L) {
            val exifEntries = ifdEntries(exifIfdRel).orEmpty()
            for ((tag, e) in exifEntries) {
                when (tag) {
                    0x9003 -> date = readAscii(e)
                    0x9011 -> offsetTime = readAscii(e)
                    0x829A -> exposure = readRational(e)?.takeIf { it > 0.0 }
                    0x829D -> fNumber = readRational(e)?.takeIf { it > 0.0 }
                    0x8827 -> iso = readUnsigned(e)?.takeIf { it > 0 }
                    0x920A -> focal = readRational(e)?.takeIf { it > 0.0 }
                    0x9204 -> exposureBias = readSRational(e)?.takeIf { it.isFinite() }
                    0x8822 -> exposureProgram = readUnsigned(e)
                    0x9207 -> meteringMode = readUnsigned(e)
                    0x9209 -> flash = readUnsigned(e)
                    0xA403 -> whiteBalance = readUnsigned(e)
                    0xA001 -> colorSpace = readUnsigned(e)
                    0xA405 -> focal35 = readUnsigned(e)?.takeIf { it > 0 }
                    0xA434 -> lens = readAscii(e)
                    0xA431 -> bodySerial = readAscii(e)
                    0xA435 -> lensSerial = readAscii(e)
                    0xA002 -> pixelW = readUnsigned(e)?.takeIf { it > 0 }
                    0xA003 -> pixelH = readUnsigned(e)?.takeIf { it > 0 }
                }
            }
        }
        var gpsLat: Double? = null
        var gpsLon: Double? = null
        var gpsAlt: Double? = null
        if (gpsIfdRel != 0L) {
            val gpsEntries = ifdEntries(gpsIfdRel).orEmpty()
            var latRef: String? = null
            var lonRef: String? = null
            var latDms: List<Double> = emptyList()
            var lonDms: List<Double> = emptyList()
            var altRef = 0
            var alt: Double? = null
            for ((tag, e) in gpsEntries) {
                when (tag) {
                    0x0001 -> latRef = readAscii(e)
                    0x0002 -> latDms = readRationals(e, 3)
                    0x0003 -> lonRef = readAscii(e)
                    0x0004 -> lonDms = readRationals(e, 3)
                    0x0005 -> altRef = readUnsigned(e) ?: 0
                    0x0006 -> alt = readRational(e)
                }
            }
            gpsLat = dmsToDegrees(latDms)?.let { if (latRef?.uppercase()?.startsWith("S") == true) -it else it }
            gpsLon = dmsToDegrees(lonDms)?.let { if (lonRef?.uppercase()?.startsWith("W") == true) -it else it }
            gpsAlt = alt?.takeIf { it.isFinite() }?.let { if (altRef == 1) -it else it }
        }
        return PhotoExif(
            orientation = orientation,
            make = make,
            model = model,
            software = software,
            lens = lens,
            dateTimeOriginal = date,
            offsetTimeOriginal = offsetTime,
            exposureTimeSeconds = exposure,
            fNumber = fNumber,
            iso = iso,
            focalLengthMm = focal,
            focalLength35mm = focal35,
            exposureBias = exposureBias,
            exposureProgram = exposureProgram,
            meteringMode = meteringMode,
            flash = flash,
            whiteBalance = whiteBalance,
            colorSpace = colorSpace,
            pixelWidth = pixelW,
            pixelHeight = pixelH,
            bodySerial = bodySerial,
            lensSerial = lensSerial,
            gpsLatitude = gpsLat,
            gpsLongitude = gpsLon,
            gpsAltitude = gpsAlt,
        )
    }

    private fun dmsToDegrees(v: List<Double>): Double? {
        if (v.size < 3) return null
        val deg = v[0] + v[1] / 60.0 + v[2] / 3600.0
        return deg.takeIf { it.isFinite() && it in -180.0..360.0 }
    }
}
