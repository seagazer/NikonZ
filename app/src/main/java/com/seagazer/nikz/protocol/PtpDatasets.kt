package com.seagazer.nikz.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** Little-endian helpers shared by PTP/IP framing and PTP datasets. */
internal object Le {
    fun u16(d: ByteArray, o: Int): Int {
        if (o < 0 || o + 2 > d.size) throw PtpProtocolException("数据过短：u16 @$o / ${d.size}")
        return (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)
    }

    fun u32(d: ByteArray, o: Int): Long = u32OrNull(d, o) ?: throw PtpProtocolException("数据过短：u32 @$o / ${d.size}")

    fun u32i(d: ByteArray, o: Int): Int {
        if (o < 0 || o + 4 > d.size) throw PtpProtocolException("数据过短：u32 @$o / ${d.size}")
        return (d[o].toInt() and 0xFF) or
            ((d[o + 1].toInt() and 0xFF) shl 8) or
            ((d[o + 2].toInt() and 0xFF) shl 16) or
            ((d[o + 3].toInt() and 0xFF) shl 24)
    }

    fun u32OrNull(d: ByteArray, o: Int): Long? {
        if (o < 0 || o + 4 > d.size) return null
        return (d[o].toLong() and 0xFF) or
            ((d[o + 1].toLong() and 0xFF) shl 8) or
            ((d[o + 2].toLong() and 0xFF) shl 16) or
            ((d[o + 3].toLong() and 0xFF) shl 24)
    }

    fun i64(d: ByteArray, o: Int): Long {
        if (o < 0 || o + 8 > d.size) throw PtpProtocolException("数据过短：u64 @$o / ${d.size}")
        val lo = u32(d, o)
        val hi = u32(d, o + 4)
        return lo or (hi shl 32)
    }

    fun put16(d: ByteArray, o: Int, v: Int) {
        d[o] = (v and 0xFF).toByte()
        d[o + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    fun put32(d: ByteArray, o: Int, v: Int) {
        d[o] = (v and 0xFF).toByte()
        d[o + 1] = ((v ushr 8) and 0xFF).toByte()
        d[o + 2] = ((v ushr 16) and 0xFF).toByte()
        d[o + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    fun put32(d: ByteArray, o: Int, v: Long) = put32(d, o, v.toInt())

    fun put64(d: ByteArray, o: Int, v: Long) {
        put32(d, o, (v and 0xFFFFFFFFL).toInt())
        put32(d, o + 4, ((v ushr 32) and 0xFFFFFFFFL).toInt())
    }
}

internal class Cursor(private val d: ByteArray, var pos: Int = 0) {
    val remaining: Int get() = d.size - pos
    fun u8(): Int = if (pos < d.size) d[pos++].toInt() and 0xFF else throw PtpProtocolException("PTP 数据截断")
    fun u16(): Int {
        val v = Le.u16(d, pos)
        pos += 2
        return v
    }
    fun u32(): Long {
        val v = Le.u32(d, pos)
        pos += 4
        return v
    }
    fun u64(): Long {
        val v = Le.i64(d, pos)
        pos += 8
        return v
    }
    fun skip(n: Int) {
        if (n < 0 || pos + n > d.size) throw PtpProtocolException("PTP 数据截断")
        pos += n
    }
    fun bytes(n: Int): ByteArray {
        if (n < 0 || pos + n > d.size) throw PtpProtocolException("PTP 数据截断")
        val out = d.copyOfRange(pos, pos + n)
        pos += n
        return out
    }
    fun ptpString(): String {
        if (pos >= d.size) throw PtpProtocolException("PTP 字符串缺失")
        val count = d[pos++].toInt() and 0xFF
        if (count == 0) return ""
        val byteCount = count * 2
        if (pos + byteCount > d.size) throw PtpProtocolException("PTP 字符串不完整")
        val raw = String(d, pos, byteCount, StandardCharsets.UTF_16LE)
        pos += byteCount
        return raw.trimEnd('\u0000')
    }
}

fun readPtpString(d: ByteArray, offset: Int): Pair<String, Int>? {
    if (offset < 0 || offset >= d.size) return null
    val count = d[offset].toInt() and 0xFF
    val end = offset + 1 + count * 2
    if (end > d.size) return null
    val value = if (count == 0) "" else String(d, offset + 1, count * 2, StandardCharsets.UTF_16LE).trimEnd('\u0000')
    return value to end
}

fun readU32Array(d: ByteArray, offset: Int = 0): List<Long> {
    val count = Le.u32(d, offset)
    if (count < 0 || count > (d.size - offset - 4) / 4) throw PtpProtocolException("PTP 数组不完整")
    return List(count.toInt()) { Le.u32(d, offset + 4 + it * 4) }
}

fun readU64Array(d: ByteArray, offset: Int = 0): List<Long> {
    val count = Le.u32(d, offset)
    if (count < 0 || count > (d.size - offset - 4) / 8) throw PtpProtocolException("PTP 数组不完整")
    return List(count.toInt()) { Le.i64(d, offset + 4 + it * 8) }
}

data class CameraDeviceInfo(
    val manufacturer: String = "",
    val model: String = "",
    val deviceVersion: String = "",
    val serialNumber: String = "",
    val operations: Set<Int> = emptySet(),
    val events: Set<Int> = emptySet(),
    val properties: Set<Int> = emptySet(),
) {
    val displayModel: String
        get() = model.ifBlank { manufacturer }.ifBlank { "Nikon 相机" }
}

/** Parses the GetDeviceInfo dataset (ISO 15740 §5.1). Returns null if the layout is unusable. */
fun parseDeviceInfo(d: ByteArray): CameraDeviceInfo? {
    if (d.size < 12) return null
    return try {
        val c = Cursor(d)
        c.u16() // StandardVersion
        c.u32() // VendorExtensionID
        c.u16() // VendorExtensionVersion
        c.ptpString() // VendorExtensionDesc
        c.u16() // FunctionalMode
        fun u16Array(): Set<Int> {
            val n = c.u32()
            if (n > 4096 || n * 2 > c.remaining) return emptySet()
            return (0 until n.toInt()).map { c.u16() }.toSet()
        }
        val ops = u16Array()
        val events = u16Array()
        val props = u16Array()
        u16Array() // CaptureFormats
        u16Array() // ImageFormats
        val manufacturer = c.ptpString()
        val model = c.ptpString()
        val version = c.ptpString()
        val serial = if (c.remaining >= 1) c.ptpString() else ""
        CameraDeviceInfo(manufacturer, model, version, serial, ops, events, props)
    } catch (_: Exception) {
        null
    }
}

data class PtpObjectInfo(
    val storageId: Long,
    val formatCode: Int,
    val protectionStatus: Int,
    val compressedSize: Long,
    val thumbFormat: Int,
    val thumbSize: Long,
    val thumbWidth: Long,
    val thumbHeight: Long,
    val imageWidth: Long,
    val imageHeight: Long,
    val parentObject: Long,
    val associationType: Int,
    val associationDesc: Long,
    val sequenceNumber: Long,
    val filename: String,
    val captureDateRaw: String,
    val modificationDateRaw: String,
) {
    val isAssociation: Boolean
        get() = associationType != 0 || PtpFormat.isAssociation(formatCode)
}

/** Parses an ObjectInfo dataset. The fixed part is 52 bytes including ImageBitDepth. */
fun parseObjectInfo(d: ByteArray): PtpObjectInfo? {
    if (d.size < 53) return null
    return try {
        val storageId = Le.u32(d, 0)
        val format = Le.u16(d, 4)
        val protection = Le.u16(d, 6)
        val size = Le.u32(d, 8)
        val thumbFormat = Le.u16(d, 12)
        val thumbSize = Le.u32(d, 14)
        val thumbW = Le.u32(d, 18)
        val thumbH = Le.u32(d, 22)
        val width = Le.u32(d, 26)
        val height = Le.u32(d, 30)
        val parent = Le.u32(d, 38)
        val associationType = Le.u16(d, 42)
        val associationDesc = Le.u32(d, 44)
        val sequence = Le.u32(d, 48)
        val (name, o1) = readPtpString(d, 52) ?: return null
        val (capture, o2) = readPtpString(d, o1) ?: ("" to o1)
        val (modified, _) = readPtpString(d, o2) ?: ("" to o2)
        PtpObjectInfo(
            storageId, format, protection, size, thumbFormat, thumbSize, thumbW, thumbH,
            width, height, parent, associationType, associationDesc, sequence, name, capture, modified,
        )
    } catch (_: Exception) {
        null
    }
}

data class MtpProps(
    val handle: Long,
    val storageId: Long? = null,
    val formatCode: Int? = null,
    val protectionStatus: Int? = null,
    val size: Long? = null,
    val fileName: String? = null,
    val dateCreated: String? = null,
    val dateModified: String? = null,
    val parentObject: Long? = null,
)

/**
 * Parser for 0x9805 GetObjectPropList responses. Some bodies send a leading u32 count, some do not;
 * both layouts are tried and the more plausible one is kept.
 */
object MtpPropListParser {
    fun parse(payload: ByteArray, knownHandles: Set<Long> = emptySet()): List<MtpProps>? {
        val plain = parseBody(payload, 0)
        val prefixed = if (payload.size >= 12) parseBody(payload, 4) else null
        if (plain == null) return prefixed
        if (prefixed == null) return plain
        fun score(list: List<MtpProps>): Int {
            if (knownHandles.isEmpty()) return list.size
            return 10_000 + list.count { it.handle in knownHandles } * 10
        }
        return if (score(prefixed) > score(plain)) prefixed else plain
    }

    private fun parseBody(payload: ByteArray, start: Int): List<MtpProps>? {
        if (payload.size - start < 8) return null
        return try {
            val c = Cursor(payload, start)
            val acc = LinkedHashMap<Long, MutableProps>()
            var entries = 0
            var recognized = 0
            while (c.remaining >= 8) {
                val handle = c.u32()
                val prop = c.u16()
                val type = c.u16()
                val value = readValue(c, type) ?: return null
                val b = acc.getOrPut(handle) { MutableProps(handle) }
                when (prop) {
                    MtpProp.STORAGE_ID -> (value as? Number)?.let { b.storageId = it.toLong() }
                    MtpProp.OBJECT_FORMAT -> (value as? Number)?.let { b.formatCode = it.toInt() }
                    MtpProp.PROTECTION_STATUS -> (value as? Number)?.let { b.protectionStatus = it.toInt() }
                    MtpProp.OBJECT_SIZE -> (value as? Number)?.let { b.size = it.toLong() }
                    MtpProp.OBJECT_FILE_NAME -> (value as? String)?.let { b.fileName = it }
                    MtpProp.DATE_CREATED -> (value as? String)?.let { b.dateCreated = it }
                    MtpProp.DATE_MODIFIED -> (value as? String)?.let { b.dateModified = it }
                    MtpProp.PARENT_OBJECT -> (value as? Number)?.let { b.parentObject = it.toLong() }
                    else -> Unit
                }
                if (prop in KNOWN_PROPS) recognized++
                entries++
                if (entries > 300_000) return null
            }
            // At most 3 bytes of alignment padding may remain; trailing non-zero junk invalidates.
            while (c.remaining > 0 && c.remaining <= 3) {
                if (c.u8() != 0) return null
            }
            if (c.remaining != 0 || acc.isEmpty() || recognized == 0) null else acc.values.map { it.build() }
        } catch (_: Exception) {
            null
        }
    }

    private val KNOWN_PROPS = setOf(
        MtpProp.STORAGE_ID, MtpProp.OBJECT_FORMAT, MtpProp.PROTECTION_STATUS, MtpProp.OBJECT_SIZE,
        MtpProp.OBJECT_FILE_NAME, MtpProp.DATE_CREATED, MtpProp.DATE_MODIFIED, MtpProp.PARENT_OBJECT,
    )

    private fun readValue(c: Cursor, type: Int): Any? = try {
        when (type) {
            0x0001, 0x0002 -> c.u8().toLong() // INT8 / UINT8
            0x0003, 0x0004 -> c.u16().toLong() // INT16 / UINT16
            0x0005, 0x0006 -> c.u32() // INT32 / UINT32
            0x0007, 0x0008 -> c.u64() // INT64 / UINT64
            0x0009, 0x000A -> {
                c.skip(16)
                0L
            }
            0xFFFF -> readMtpString(c)
            else -> {
                if (type and 0x4000 != 0) skipArray(c, type and 0x0FFF) else null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun skipArray(c: Cursor, base: Int): Any? {
        val count = c.u32()
        if (count < 0 || count > 1_000_000) return null
        val unit = when (base) {
            0x0001, 0x0002 -> 1
            0x0003, 0x0004 -> 2
            0x0005, 0x0006 -> 4
            0x0007, 0x0008 -> 8
            else -> return null
        }
        val bytes = count * unit
        if (bytes > c.remaining) return null
        c.skip(bytes.toInt())
        return 0L
    }

    private fun readMtpString(c: Cursor): String? {
        val count = c.u8()
        if (count == 0) return ""
        if (c.remaining < count * 2) return null
        val raw = String(c.bytes(count * 2), StandardCharsets.UTF_16LE)
        return raw.trimEnd('\u0000')
    }

    private class MutableProps(val handle: Long) {
        var storageId: Long? = null
        var formatCode: Int? = null
        var protectionStatus: Int? = null
        var size: Long? = null
        var fileName: String? = null
        var dateCreated: String? = null
        var dateModified: String? = null
        var parentObject: Long? = null
        fun build() = MtpProps(handle, storageId, formatCode, protectionStatus, size, fileName, dateCreated, dateModified, parentObject)
    }
}

/** 0x9434 GetObjectsMetaData: u32 version, u32 count, count × 16-byte entries. */
data class DirectMetaEntry(val handle: Long, val size: Long, val captureTimeMillis: Long?)

fun parseObjectsMetaData(payload: ByteArray, zone: ZoneId = ZoneId.systemDefault()): List<DirectMetaEntry>? {
    if (payload.size < 8) return null
    return try {
        val version = Le.u32(payload, 0)
        val count = Le.u32(payload, 4)
        if (count < 0 || count > 1_000_000 || count * 16 > payload.size - 8) return null
        val out = ArrayList<DirectMetaEntry>(count.toInt())
        for (i in 0 until count.toInt()) {
            val o = 8 + i * 16
            val handle = Le.u32(payload, o)
            val size = Le.u32(payload, o + 4)
            val sec = payload[o + 9].toInt() and 0xFF
            val min = payload[o + 10].toInt() and 0xFF
            val hour = payload[o + 11].toInt() and 0xFF
            val day = payload[o + 12].toInt() and 0xFF
            val month = payload[o + 13].toInt() and 0xFF
            val year = Le.u16(payload, o + 14)
            val time = localTimeMillis(year, month, day, hour, min, sec, zone)
            out.add(DirectMetaEntry(handle, size, time))
        }
        if (version > 0xFFFF) null else out
    } catch (_: Exception) {
        null
    }
}

fun decodePairingDigits(data: ByteArray): String? {
    if (data.size < 5) return null
    val count = Le.u32OrNull(data, 0) ?: return null
    if (count < 1 || count > 8) return null
    if (data.size < 4 + count) return null
    val sb = StringBuilder()
    for (i in 0 until count.toInt()) {
        val digit = data[4 + i].toInt() and 0xFF
        if (digit > 9) return null
        sb.append(digit)
    }
    return sb.toString()
}

/** Extracts a printable UTF-16LE prompt from a vendor payload, skipping the 8-byte header if present. */
fun decodePairingText(data: ByteArray): String? {
    fun decodeFrom(offset: Int): String? {
        if (offset < 0 || offset + 2 > data.size) return null
        val sb = StringBuilder()
        var i = offset
        while (i + 1 < data.size) {
            val code = (data[i].toInt() and 0xFF) or ((data[i + 1].toInt() and 0xFF) shl 8)
            if (code == 0) break
            if (code < 0x20 && code != '\n'.code && code != '\t'.code) return null
            sb.append(code.toChar())
            i += 2
        }
        val text = sb.toString().trim()
        if (text.isEmpty()) return null
        val printable = text.count { it.isPromptCharacter() }
        return if (printable == text.length) text else null
    }
    return decodeFrom(8) ?: decodeFrom(0)
}

private fun Char.isPromptCharacter(): Boolean =
    code in 0x20..0x7E || code == '\n'.code || code == '\t'.code ||
        code in 0x3000..0x303F || code in 0x4E00..0x9FFF || code in 0xFF01..0xFF5E || code in 0x2010..0x2027

fun localTimeMillis(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int, zone: ZoneId = ZoneId.systemDefault()): Long? {
    if (y !in 1970..2200 || mo !in 1..12 || d !in 1..31 || h !in 0..23 || mi !in 0..59 || s !in 0..59) return null
    return try {
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()
    } catch (_: Exception) {
        null
    }
}

/** Parses PTP capture dates such as 20261013T120000, 20261013T120000.0+08:00 or 2026:10:13 12:00:00. */
fun parsePtpDate(raw: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val s = raw?.trim().orEmpty()
    if (s.length < 8) return null
    return try {
        when {
            s.length >= 15 && s[8] == 'T' -> {
                val y = s.substring(0, 4).toInt()
                val mo = s.substring(4, 6).toInt()
                val d = s.substring(6, 8).toInt()
                val h = s.substring(9, 11).toInt()
                val mi = s.substring(11, 13).toInt()
                val sec = s.substring(13, 15).toInt()
                localTimeMillis(y, mo, d, h, mi, sec, zone)
            }
            s.length >= 19 && (s[4] == ':' || s[7] == ':') -> {
                val y = s.substring(0, 4).toInt()
                val mo = s.substring(5, 7).toInt()
                val d = s.substring(8, 10).toInt()
                val h = s.substring(11, 13).toInt()
                val mi = s.substring(14, 16).toInt()
                val sec = s.substring(17, 19).toInt()
                localTimeMillis(y, mo, d, h, mi, sec, zone)
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}

fun isJpeg(bytes: ByteArray): Boolean =
    bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8 &&
        (bytes[2].toInt() and 0xFF) == 0xFF

/** Returns the first complete JPEG stream (SOI..EOI) found in [bytes]. */
fun extractJpeg(bytes: ByteArray): ByteArray? {
    var start = -1
    var i = 0
    while (i + 2 < bytes.size) {
        if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xFF) == 0xD8 &&
            (bytes[i + 2].toInt() and 0xFF) == 0xFF
        ) {
            start = i
            break
        }
        i++
    }
    if (start < 0) return null
    var end = bytes.size - 2
    while (end >= start + 2) {
        if ((bytes[end].toInt() and 0xFF) == 0xFF && (bytes[end + 1].toInt() and 0xFF) == 0xD9) {
            // Already a standalone JPEG stream: avoid copying the whole preview/thumbnail buffer again.
            if (start == 0 && end == bytes.size - 2) return bytes
            return bytes.copyOfRange(start, end + 2)
        }
        end--
    }
    return null
}

/** Width/height from the JPEG SOFn marker, without decoding pixels. */
fun jpegDimensions(bytes: ByteArray): Pair<Int, Int>? {
    if (!isJpeg(bytes)) return null
    var i = 2
    while (i + 4 <= bytes.size) {
        if ((bytes[i].toInt() and 0xFF) != 0xFF) return null
        var marker = bytes[i + 1].toInt() and 0xFF
        while (marker == 0xFF && i + 3 < bytes.size) {
            i++
            marker = bytes[i + 1].toInt() and 0xFF
        }
        if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
            i += 2
            continue
        }
        if (marker == 0xD9 || marker == 0xDA) return null
        val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
        if (len < 2) return null
        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
            if (i + 9 > bytes.size) return null
            val h = ((bytes[i + 5].toInt() and 0xFF) shl 8) or (bytes[i + 6].toInt() and 0xFF)
            val w = ((bytes[i + 7].toInt() and 0xFF) shl 8) or (bytes[i + 8].toInt() and 0xFF)
            return if (w > 0 && h > 0) w to h else null
        }
        i += 2 + len
    }
    return null
}

fun buildPtpString(text: String): ByteArray {
    val out = ByteArrayOutputStream()
    val chars = text + "\u0000"
    out.write(chars.length and 0xFF)
    out.write(chars.toByteArray(StandardCharsets.UTF_16LE))
    return out.toByteArray()
}

fun mediaKindFor(fileName: String, formatCode: Int): MediaKind {
    val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    when (ext) {
        "jpg", "jpeg", "heic", "heif", "tif", "tiff", "png", "webp" -> return MediaKind.PHOTO
        "nef", "nrw", "dng", "cr2", "cr3", "arw", "raf", "orf", "rw2" -> return MediaKind.RAW
        "mov", "mp4", "m4v", "avi", "mkv" -> return MediaKind.VIDEO
    }
    return when (formatCode) {
        PtpFormat.JPEG, PtpFormat.HEIF, 0x3800, 0x380B, 0x380C -> MediaKind.PHOTO
        PtpFormat.NEF, 0xB101, 0xB102, 0xB104, 0xB105 -> MediaKind.RAW
        PtpFormat.MOV, PtpFormat.MP4, 0x300B -> MediaKind.VIDEO
        else -> MediaKind.OTHER
    }
}
