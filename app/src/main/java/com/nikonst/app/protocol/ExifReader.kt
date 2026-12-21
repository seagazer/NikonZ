package com.nikonst.app.protocol

/** EXIF metadata extracted from a JPEG or TIFF/NEF header. */
data class PhotoExif(
    val orientation: Int = 1,
    val make: String? = null,
    val model: String? = null,
    val lens: String? = null,
    val dateTimeOriginal: String? = null,
    val exposureTimeSeconds: Double? = null,
    val fNumber: Double? = null,
    val iso: Int? = null,
    val focalLengthMm: Double? = null,
    val pixelWidth: Int? = null,
    val pixelHeight: Int? = null,
) {
    val cameraLabel: String?
        get() = model?.takeIf { it.isNotBlank() } ?: make?.takeIf { it.isNotBlank() }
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
        fun ifdEntries(rel: Long): Pair<Int, List<Pair<Int, Entry>>>? {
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
            return count to entries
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

        val (_, ifd0) = ifdEntries(u32(base + 4)) ?: return PhotoExif()
        var orientation = 1
        var make: String? = null
        var model: String? = null
        var exifIfdRel = 0L
        for ((tag, e) in ifd0) {
            when (tag) {
                0x0112 -> readUnsigned(e)?.let { if (it in 1..8) orientation = it }
                0x010F -> make = readAscii(e)
                0x0110 -> model = readAscii(e)
                0x8769 -> exifIfdRel = readUnsigned(e)?.toLong() ?: 0L
            }
        }
        if (exifIfdRel == 0L) return PhotoExif(orientation = orientation, make = make, model = model)
        val (_, exifEntries) = ifdEntries(exifIfdRel) ?: return PhotoExif(orientation = orientation, make = make, model = model)
        var date: String? = null
        var exposure: Double? = null
        var fNumber: Double? = null
        var iso: Int? = null
        var focal: Double? = null
        var lens: String? = null
        var pixelW: Int? = null
        var pixelH: Int? = null
        for ((tag, e) in exifEntries) {
            when (tag) {
                0x9003 -> date = readAscii(e)
                0x829A -> exposure = readRational(e)?.takeIf { it > 0.0 }
                0x829D -> fNumber = readRational(e)?.takeIf { it > 0.0 }
                0x8827 -> iso = readUnsigned(e)?.takeIf { it > 0 }
                0x920A -> focal = readRational(e)?.takeIf { it > 0.0 }
                0xA434 -> lens = readAscii(e)
                0xA002 -> pixelW = readUnsigned(e)?.takeIf { it > 0 }
                0xA003 -> pixelH = readUnsigned(e)?.takeIf { it > 0 }
            }
        }
        return PhotoExif(
            orientation = orientation,
            make = make,
            model = model,
            lens = lens,
            dateTimeOriginal = date,
            exposureTimeSeconds = exposure,
            fNumber = fNumber,
            iso = iso,
            focalLengthMm = focal,
            pixelWidth = pixelW,
            pixelHeight = pixelH,
        )
    }
}
