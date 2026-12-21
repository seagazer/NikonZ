package com.nikonst.app.ui

import com.nikonst.app.protocol.parsePtpDate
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

fun formatDateLabel(millis: Long?): String {
    if (millis == null || millis <= 0) return "未知日期"
    val cal = Calendar.getInstance()
    cal.timeInMillis = millis
    val now = Calendar.getInstance()
    val sameYear = cal.get(Calendar.YEAR) == now.get(Calendar.YEAR)
    val sameDay = sameYear && cal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    val yesterday = now.clone() as Calendar
    yesterday.add(Calendar.DAY_OF_YEAR, -1)
    val isYesterday = cal.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR) &&
        cal.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR)
    return when {
        sameDay -> "今天"
        isYesterday -> "昨天"
        sameYear -> SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date(millis))
        else -> SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(millis))
    }
}

fun formatDateTime(millis: Long?): String {
    if (millis == null || millis <= 0) return "时间未知"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(millis))
}

fun formatMemoryShort(millis: Long?): String {
    if (millis == null || millis <= 0) return "未知时间"
    return SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(millis))
}

fun formatDimensions(width: Int, height: Int): String = if (width > 0 && height > 0) "$width × $height" else ""

fun formatExifDateTime(raw: String?): String? = parsePtpDate(raw)?.let { formatDateTime(it) }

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
