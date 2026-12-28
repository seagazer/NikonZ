package com.seagazer.nikz.ui

import com.seagazer.nikz.protocol.parsePtpDate
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.ROOT, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return if (mb >= 100) String.format(Locale.ROOT, "%.0f MB", mb) else String.format(Locale.ROOT, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.ROOT, "%.2f GB", gb)
}

fun formatSpeed(bytesPerSecond: Double): String {
    if (bytesPerSecond <= 0 || bytesPerSecond.isNaN() || bytesPerSecond.isInfinite()) return "0 MB/s"
    val mb = bytesPerSecond / (1024.0 * 1024.0)
    return if (mb >= 100) String.format(Locale.ROOT, "%.0f MB/s", mb) else String.format(Locale.ROOT, "%.1f MB/s", mb)
}

fun formatEta(seconds: Double): String {
    if (seconds.isNaN() || seconds.isInfinite() || seconds <= 0) return "—"
    val s = seconds.roundToInt()
    return if (s < 60) "$s 秒" else "${s / 60} 分 ${s % 60} 秒"
}

private val monthDayDateFormat = ThreadLocal.withInitial { SimpleDateFormat("M月d日 EEEE", Locale.CHINA) }
private val fullDateFormat = ThreadLocal.withInitial { SimpleDateFormat("yyyy年M月d日", Locale.CHINA) }
private val dateTimeFormat = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA) }
private val memoryShortFormat = ThreadLocal.withInitial { SimpleDateFormat("M月d日 HH:mm", Locale.CHINA) }

/**
 * Reusable date-group labeler for photo grids. Keeps "today"/"yesterday" keys and reuses one Calendar plus
 * a one-day label cache, so grouping a thousand-file gallery costs a single Calendar allocation instead of
 * three Calendars and a SimpleDateFormat per item.
 */
class DateLabeler(private val nowMillis: Long = System.currentTimeMillis()) {
    private val cal = Calendar.getInstance()
    private val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
    private val yesterdayCal = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    private var cachedYear = Int.MIN_VALUE
    private var cachedDay = Int.MIN_VALUE
    private var cachedLabel: String? = null

    fun label(millis: Long?): String {
        if (millis == null || millis <= 0) return "未知日期"
        cal.timeInMillis = millis
        val year = cal.get(Calendar.YEAR)
        val day = cal.get(Calendar.DAY_OF_YEAR)
        if (year == cachedYear && day == cachedDay) cachedLabel?.let { return it }
        val label = when {
            year == nowCal.get(Calendar.YEAR) && day == nowCal.get(Calendar.DAY_OF_YEAR) -> "今天"
            year == yesterdayCal.get(Calendar.YEAR) && day == yesterdayCal.get(Calendar.DAY_OF_YEAR) -> "昨天"
            year == nowCal.get(Calendar.YEAR) -> monthDayDateFormat.get()!!.format(Date(millis))
            else -> fullDateFormat.get()!!.format(Date(millis))
        }
        cachedYear = year
        cachedDay = day
        cachedLabel = label
        return label
    }
}

fun formatDateLabel(millis: Long?): String = DateLabeler().label(millis)

fun formatDateTime(millis: Long?): String {
    if (millis == null || millis <= 0) return "时间未知"
    return dateTimeFormat.get()!!.format(Date(millis))
}

fun formatMemoryShort(millis: Long?): String {
    if (millis == null || millis <= 0) return "未知时间"
    return memoryShortFormat.get()!!.format(Date(millis))
}

fun formatDimensions(width: Int, height: Int): String = if (width > 0 && height > 0) "$width × $height" else ""

fun formatVideoTime(millis: Int): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

fun formatMegapixels(width: Int, height: Int): String? {
    if (width <= 0 || height <= 0) return null
    val mp = width.toLong() * height / 1_000_000.0
    return String.format(Locale.ROOT, "%.1f MP", mp)
}

fun formatExifDateTime(raw: String?, offset: String? = null): String? {
    val text = raw?.trim()?.takeIf { it.length >= 19 }
    if (text != null && text[4] == ':' && text[7] == ':' && text[10] == ' ' && text[13] == ':' && text[16] == ':') {
        val date = "${text.substring(0, 4)}-${text.substring(5, 7)}-${text.substring(8, 10)}"
        val time = text.substring(11, 19)
        val tz = offset?.trim()?.takeIf { it.isNotEmpty() }
        return if (tz != null) "$date $time ($tz)" else "$date $time"
    }
    return parsePtpDate(raw)?.let { formatDateTime(it) }
}

/** +0.3 EV, -1.0 EV, 0 EV … from EXIF ExposureBiasValue (already in EV). */
fun formatExposureBias(ev: Double?): String? {
    val v = ev?.takeIf { it.isFinite() } ?: return null
    val rounded = (v * 10).roundToInt() / 10.0
    if (abs(rounded) < 0.05) return "0 EV"
    return String.format(Locale.ROOT, "%+.1f EV", rounded)
}

fun formatExposureProgram(value: Int?): String? = when (value) {
    0 -> "未定义"
    1 -> "手动（M）"
    2 -> "程序自动（P）"
    3 -> "光圈优先（A）"
    4 -> "快门优先（S）"
    5 -> "创意程序"
    6 -> "运动程序"
    7 -> "人像模式"
    8 -> "风景模式"
    else -> null
}

fun formatMeteringMode(value: Int?): String? = when (value) {
    0 -> "未知"
    1 -> "平均测光"
    2 -> "中央重点测光"
    3 -> "点测光"
    4 -> "多点测光"
    5 -> "矩阵测光"
    6 -> "局部测光"
    255 -> "其他"
    else -> null
}

fun formatFlash(value: Int?): String? {
    if (value == null) return null
    val redEye = (value and 0x40) != 0
    val fired = (value and 0x01) != 0
    val base = when (value) {
        0x00 -> "未闪光"
        0x01 -> "已闪光"
        0x05 -> "已闪光（未检测到反射光）"
        0x07 -> "已闪光（检测到反射光）"
        0x08 -> "强制，未闪光"
        0x09 -> "强制闪光"
        0x0D -> "强制闪光（未检测到反射光）"
        0x0F -> "强制闪光（检测到反射光）"
        0x10, 0x14 -> "已关闭"
        0x18 -> "自动，未闪光"
        0x19 -> "自动，已闪光"
        0x1D -> "自动，已闪光（未检测到反射光）"
        0x1F -> "自动，已闪光（检测到反射光）"
        0x20 -> "无闪光灯"
        else -> if (fired) "已闪光" else "未闪光"
    }
    return if (redEye && value !in 0x20..0x3F) "防红眼 · $base" else base
}

fun formatWhiteBalance(value: Int?): String? = when (value) {
    0 -> "自动"
    1 -> "手动"
    else -> null
}

fun formatColorSpace(value: Int?): String? = when (value) {
    1 -> "sRGB"
    2 -> "Adobe RGB"
    0xFFFF -> "未校准"
    else -> null
}

fun formatGps(lat: Double?, lon: Double?, alt: Double?): String? {
    if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) return null
    val ns = if (lat >= 0) "N" else "S"
    val ew = if (lon >= 0) "E" else "W"
    val base = String.format(Locale.ROOT, "%.5f°%s, %.5f°%s", abs(lat), ns, abs(lon), ew)
    return if (alt != null && alt.isFinite()) String.format(Locale.ROOT, "%s · 海拔 %.0f m", base, alt) else base
}

/** 1/250 s, 0.8 s, 2 s … from EXIF ExposureTime seconds. */
fun formatExposureTime(seconds: Double?): String? {
    val s = seconds?.takeIf { it > 0.0 && it.isFinite() } ?: return null
    return if (s >= 0.999) {
        val rounded = s.roundToInt()
        if (abs(s - rounded) < 0.05) "$rounded s" else String.format(Locale.ROOT, "%.1f s", s)
    } else {
        val inv = 1.0 / s
        val rounded = inv.roundToLong()
        if (rounded > 0 && abs(inv - rounded) / inv < 0.05) "1/$rounded s" else String.format(Locale.ROOT, "%.1f s", s)
    }
}

/** f/4, f/2.8 … from EXIF FNumber. */
fun formatAperture(fNumber: Double?): String? {
    val f = fNumber?.takeIf { it > 0.0 && it.isFinite() } ?: return null
    val rounded = f.roundToInt()
    val text = if (abs(f - rounded) < 0.05) rounded.toString() else String.format(Locale.ROOT, "%.1f", f)
    return "f/$text"
}

/** 70 mm, 24.5 mm … from EXIF FocalLength (mm). */
fun formatFocalLength(mm: Double?): String? {
    val v = mm?.takeIf { it > 0.0 && it.isFinite() } ?: return null
    val rounded = v.roundToInt()
    val text = if (abs(v - rounded) < 0.05) rounded.toString() else String.format(Locale.ROOT, "%.1f", v)
    return "$text mm"
}
