package com.seagazer.nikz.protocol

/**
 * Finds embedded JPEG previews in the first bytes of a JPEG/NEF/MOV object.
 * Used by the PC-connection (STA) direct-read path where standard thumbnail operations are locked.
 */
object DirectPreviewParser {
    const val HEAD_BYTES = 256 * 1024

    /**
     * Larger head used when locating full-size embedded previews: Z-series NEFs keep the IFDs that point at the
     * 1620 px and full-resolution JPEG previews (SubIFD 0x014A) around 289 KB into the file, past [HEAD_BYTES].
     */
    const val PREVIEW_HEAD_BYTES = 512 * 1024

    const val MAX_EMBEDDED_BYTES = 6 * 1024 * 1024
    const val GRID_MIN_BYTES = 8 * 1024L
    const val GRID_MAX_BYTES = 400 * 1024L

    fun findEmbeddedJpegs(head: ByteArray): List<LongRange> {
        val ranges = ArrayList<LongRange>()
        if (head.size >= 4 && isTiffHeader(head, 0)) {
            TiffWalker(head).walk(0, ranges, depth = 0, makerNoteTiff = false)
        } else if (isJpeg(head)) {
            val exif = indexOf(head, "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII), 0, minOf(head.size, 64 * 1024))
            if (exif >= 0) {
                val tiffBase = exif + 6
                if (isTiffHeader(head, tiffBase)) TiffWalker(head).walk(tiffBase, ranges, depth = 0, makerNoteTiff = false)
            }
            val mpf = indexOf(head, "MPF\u0000".toByteArray(Charsets.US_ASCII), 0, minOf(head.size, 256 * 1024))
            if (mpf >= 0) {
                val segmentStart = mpf - 4
                val mpfBase = mpf + 4
                if (segmentStart >= 0 && head[segmentStart] == 0xFF.toByte() && head[segmentStart + 1] == 0xE2.toByte() &&
                    isTiffHeader(head, mpfBase)
                ) {
                    TiffWalker(head).walkMpf(mpfBase, ranges)
                }
            }
            findMainJpegEnd(head)?.let { ranges.add(0L..it.toLong()) }
            addClosedJpegRuns(head, ranges, startAt = 2)
        } else {
            addClosedJpegRuns(head, ranges, startAt = 0)
        }
        return ranges
            .filter { it.first >= 0 && it.last >= it.first }
            .filter { it.last - it.first + 1 <= MAX_EMBEDDED_BYTES }
            .distinctBy { it.first to it.last }
            .sortedByDescending { it.last - it.first }
    }

    fun pickGridJpeg(ranges: List<LongRange>, fileSize: Long): LongRange? {
        val withinFile = ranges.filter { it.last < fileSize }
        return withinFile.filter { it.length() in GRID_MIN_BYTES..GRID_MAX_BYTES }.maxByOrNull { it.length() }
            ?: withinFile.filter { it.length() in 1..GRID_MAX_BYTES }.maxByOrNull { it.length() }
    }

    fun pickLargestJpeg(ranges: List<LongRange>, fileSize: Long): LongRange? =
        ranges.filter { it.last < fileSize && it.length() in 1..MAX_EMBEDDED_BYTES }.maxByOrNull { it.length() }

    /**
     * Picks the mid-size embedded preview of a RAW file for instant display: a clearly smaller JPEG than the
     * largest embedded preview (e.g. Z6II NEF 1620×1080 next to its 6048×4024 preview), larger than a grid thumb.
     */
    fun pickRawFastPreview(ranges: List<LongRange>, fileSize: Long): LongRange? {
        val eligible = ranges.filter { it.last < fileSize && it.length() in 1..MAX_EMBEDDED_BYTES }
        val fullLen = eligible.maxByOrNull { it.length() }?.length() ?: return null
        return eligible.filter { it.length() > GRID_MAX_BYTES && it.length() * 2 <= fullLen }.maxByOrNull { it.length() }
    }

    private fun LongRange.length(): Long = last - first + 1

    fun isTiffHeader(d: ByteArray, o: Int): Boolean =
        o >= 0 && o + 8 <= d.size &&
            ((d[o] == 'I'.code.toByte() && d[o + 1] == 'I'.code.toByte() && d[o + 2] == 42.toByte() && d[o + 3] == 0.toByte()) ||
                (d[o] == 'M'.code.toByte() && d[o + 1] == 'M'.code.toByte() && d[o + 2] == 0.toByte() && d[o + 3] == 42.toByte()))

    /**
     * Finds the end of a main JPEG stream starting at offset 0 by walking markers up to SOS,
     * then scanning entropy data for EOI. Returns -1 when the stream is truncated (no EOI in head).
     */
    private fun findMainJpegEnd(head: ByteArray): Int? {
        var p = 2
        while (p + 1 < head.size) {
            if ((head[p].toInt() and 0xFF) != 0xFF) return null
            var q = p + 1
            while (q < head.size && (head[q].toInt() and 0xFF) == 0xFF) q++
            if (q >= head.size) return null
            val marker = head[q].toInt() and 0xFF
            p = q + 1
            when {
                marker == 0xD9 -> return p - 1
                marker == 0x01 || marker in 0xD0..0xD7 -> continue
                marker == 0xDA -> {
                    if (p + 2 > head.size) return null
                    val segLen = ((head[p].toInt() and 0xFF) shl 8) or (head[p + 1].toInt() and 0xFF)
                    if (segLen < 2) return null
                    var i = p + segLen
                    while (i + 1 < head.size) {
                        if ((head[i].toInt() and 0xFF) == 0xFF && (head[i + 1].toInt() and 0xFF) == 0xD9) return i + 1
                        i++
                    }
                    return null
                }
                else -> {
                    if (p + 2 > head.size) return null
                    val segLen = ((head[p].toInt() and 0xFF) shl 8) or (head[p + 1].toInt() and 0xFF)
                    if (segLen < 2) return null
                    p += segLen
                }
            }
        }
        return null
    }

    private fun addClosedJpegRuns(head: ByteArray, out: MutableList<LongRange>, startAt: Int) {
        var i = startAt
        while (i + 3 < head.size) {
            if ((head[i].toInt() and 0xFF) == 0xFF && (head[i + 1].toInt() and 0xFF) == 0xD8 &&
                (head[i + 2].toInt() and 0xFF) == 0xFF
            ) {
                var j = i + 2
                var end = -1
                while (j + 1 < head.size) {
                    if ((head[j].toInt() and 0xFF) == 0xFF && (head[j + 1].toInt() and 0xFF) == 0xD9) {
                        end = j + 1
                        break
                    }
                    j++
                }
                if (end > i + 3) {
                    out.add(i.toLong()..end.toLong())
                    i = end + 1
                    continue
                }
            }
            i++
        }
    }

    private fun indexOf(data: ByteArray, needle: ByteArray, from: Int, to: Int): Int {
        val limit = minOf(to, data.size - needle.size)
        var i = from.coerceAtLeast(0)
        outer@ while (i <= limit) {
            for (j in needle.indices) {
                if (data[i + j] != needle[j]) {
                    i++
                    continue@outer
                }
            }
            return i
        }
        return -1
    }

    private class TiffWalker(private val d: ByteArray) {
        private val visitedIfds = HashSet<Long>()
        private var makerNoteDone = false

        fun walk(base: Int, out: MutableList<LongRange>, depth: Int, makerNoteTiff: Boolean) {
            if (depth > 3 || !isTiffHeader(d, base)) return
            val little = d[base] == 'I'.code.toByte()
            val queue = ArrayDeque<Long>()
            val first = u32(base + 4, little)
            if (first > 0) queue.add(first)
            var processed = 0
            while (queue.isNotEmpty() && processed < 32) {
                val rel = queue.removeFirst()
                if (rel <= 0 || rel > Int.MAX_VALUE || !visitedIfds.add((base.toLong() shl 32) xor rel)) continue
                val ifd = base + rel.toInt()
                if (ifd < base || ifd + 2 > d.size) continue
                val count = u16(ifd, little)
                if (count > 512) continue
                val entriesStart = ifd + 2
                if (entriesStart + count * 12 + 4 > d.size) continue
                processed++
                var jpegOffset: Long? = null
                var jpegLength: Long? = null
                for (i in 0 until count) {
                    val e = entriesStart + i * 12
                    val tag = u16(e, little)
                    val type = u16(e + 2, little)
                    val n = u32(e + 4, little)
                    val valueSize = n * typeSize(type)
                    if (valueSize < 0) continue
                    fun inlineValue(): Long = when (type) {
                        3 -> u16(e + 8, little).toLong()
                        4, 13 -> u32(e + 8, little)
                        else -> u32(e + 8, little)
                    }
                    fun valueAbs(): Int = if (valueSize <= 4) e + 8 else base + u32(e + 8, little).toInt()
                    when (tag) {
                        0x0201 -> jpegOffset = inlineValue()
                        0x0202 -> jpegLength = inlineValue()
                        0x014A -> { // SubIFDs
                            val values = subIfdValues(type, n, e, base, little)
                            values.forEach { if (it > 0) queue.add(it) }
                        }
                        0x8769 -> { // ExifIFD
                            val v = inlineValue()
                            if (v > 0) queue.add(v)
                        }
                        0x927C -> if (!makerNoteDone && n in 16..(4 * 1024 * 1024)) {
                            makerNoteDone = true
                            val abs = valueAbs()
                            val size = valueSize.toInt()
                            if (abs >= 0 && abs + size <= d.size) {
                                val text = String(d, abs, 5, Charsets.US_ASCII)
                                if (text == "Nikon") {
                                    if (isTiffHeader(d, abs + 10)) {
                                        walk(abs + 10, out, depth + 1, makerNoteTiff = true)
                                    } else if (isTiffHeader(d, abs)) {
                                        walk(abs, out, depth + 1, makerNoteTiff = true)
                                    }
                                }
                            }
                        }
                        0x0011 -> if (makerNoteTiff) {
                            val v = inlineValue()
                            if (v > 0) queue.add(v)
                        }
                    }
                }
                if (jpegOffset != null && jpegLength != null) {
                    val start = base.toLong() + jpegOffset
                    val len = jpegLength
                    if (len in 256..MAX_EMBEDDED_BYTES && start >= 0 && start + len <= Long.MAX_VALUE) {
                        out.add(start..(start + len - 1))
                    }
                }
                val next = u32(entriesStart + count * 12, little)
                if (next > 0 && next < 0x7FFFFFFF) queue.add(next)
            }
        }

        fun walkMpf(base: Int, out: MutableList<LongRange>) {
            if (!isTiffHeader(d, base)) return
            val little = d[base] == 'I'.code.toByte()
            val outRanges = ArrayList<LongRange>()
            // Reuse the generic walker for EXIF-style ranges, then decode MPEntry separately.
            walk(base, outRanges, depth = 3, makerNoteTiff = false)
            out.addAll(outRanges)
            val ifd = base + u32(base + 4, little).toInt()
            if (ifd + 2 > d.size) return
            val count = u16(ifd, little).coerceAtMost(128)
            val entriesStart = ifd + 2
            if (entriesStart + count * 12 > d.size) return
            for (i in 0 until count) {
                val e = entriesStart + i * 12
                if (u16(e, little) != 0xB002) continue
                val n = u32(e + 4, little)
                if (n < 16 || n > 1024 * 1024 || (n % 16L) != 0L) continue
                val abs = base + u32(e + 8, little).toInt()
                if (abs < 0 || abs + n > d.size) continue
                var p = abs
                while (p + 16 <= abs + n) {
                    val size = u32(p + 4, little)
                    val offset = u32(p + 8, little)
                    if (size in 1024..MAX_EMBEDDED_BYTES && offset > 0) {
                        val start = base.toLong() + offset
                        out.add(start..(start + size - 1))
                    }
                    p += 16
                }
            }
        }

        private fun subIfdValues(type: Int, n: Long, entry: Int, base: Int, little: Boolean): List<Long> {
            if (n <= 0 || n > 32) return emptyList()
            return if (n == 1L && typeSize(type) <= 4) {
                listOf(if (type == 3) u16(entry + 8, little).toLong() else u32(entry + 8, little))
            } else {
                val abs = base + u32(entry + 8, little).toInt()
                val step = if (type == 3) 2 else 4
                if (abs < 0 || abs + n * step > d.size) return emptyList()
                (0 until n.toInt()).map { idx ->
                    val p = abs + idx * step
                    if (type == 3) u16(p, little).toLong() else u32(p, little)
                }
            }
        }

        private fun typeSize(type: Int): Int = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11, 13 -> 4
            5, 10, 12 -> 8
            else -> 1
        }

        private fun u16(o: Int, little: Boolean): Int {
            if (o < 0 || o + 2 > d.size) return 0
            val a = d[o].toInt() and 0xFF
            val b = d[o + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }

        private fun u32(o: Int, little: Boolean): Long {
            if (o < 0 || o + 4 > d.size) return 0
            val b0 = d[o].toLong() and 0xFF
            val b1 = d[o + 1].toLong() and 0xFF
            val b2 = d[o + 2].toLong() and 0xFF
            val b3 = d[o + 3].toLong() and 0xFF
            return if (little) b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
            else (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }
}
