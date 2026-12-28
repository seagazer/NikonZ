package com.seagazer.nikz.protocol

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** PTP data type codes (ISO 15740 Table 13) restricted to the scalar types used by device properties. */
object PtpDataTypes {
    const val INT8 = 0x0001
    const val UINT8 = 0x0002
    const val INT16 = 0x0003
    const val UINT16 = 0x0004
    const val INT32 = 0x0005
    const val UINT32 = 0x0006

    fun width(type: Int): Int = when (type) {
        INT8, UINT8 -> 1
        INT16, UINT16 -> 2
        INT32, UINT32 -> 4
        else -> 0
    }

    fun isSigned(type: Int): Boolean = type % 2 == 1
}

/**
 * Standard PTP DevicePropDesc dataset (ISO 15740 §5.5) with the subset of types Nikon uses for exposure
 * properties. [writable] follows PTP_DPGS_GetSet (GetSet=1 means Get/Set, 0 means Get-only), matching how
 * libgphoto2 and reference Nikon remote-control implementations read the flag.
 */
data class DevicePropDesc(
    val code: Int,
    val dataType: Int,
    val writable: Boolean,
    val factory: Long,
    val current: Long,
    val form: Int,
    val min: Long? = null,
    val max: Long? = null,
    val step: Long? = null,
    val values: List<Long> = emptyList(),
) {
    /** Enumeration values, or the range expanded when it is small enough for a picker. */
    fun choices(): List<Long> {
        if (form == 2) return values
        if (form == 1) {
            val lo = min ?: return emptyList()
            val hi = max ?: return emptyList()
            val inc = step ?: return emptyList()
            if (inc <= 0 || hi < lo) return emptyList()
            val count = (hi - lo) / inc + 1
            if (count in 1..MAX_RANGE_CHOICES) return List(count.toInt()) { lo + it * inc }
        }
        return emptyList()
    }

    /** Encodes [value] in the property's PTP scalar type; null when not encodable or out of range. */
    fun encode(value: Long): ByteArray? {
        if (!writable) return null
        if (form == 2 && value !in values) return null
        if (form == 1) {
            val lo = min ?: return null
            val hi = max ?: return null
            val inc = step ?: return null
            if (value !in lo..hi || inc <= 0 || (value - lo) % inc != 0L) return null
        }
        return encodeScalar(value, dataType)
    }

    companion object {
        private const val MAX_RANGE_CHOICES = 512

        fun parse(code: Int, data: ByteArray): DevicePropDesc? {
            if (data.size < 6) return null
            val propCode = Le.u16(data, 0).let { if (it == 0) code else it }
            val type = Le.u16(data, 2)
            val width = PtpDataTypes.width(type)
            if (width == 0) return null
            val writable = (data[4].toInt() and 0xFF) == 1
            var offset = 5
            fun scalar(): Long? {
                val v = scalarAt(data, offset, type) ?: return null
                offset += width
                return v
            }
            val factory = scalar() ?: return null
            val current = scalar() ?: return null
            if (offset >= data.size) return null
            val form = data[offset++].toInt() and 0xFF
            return when (form) {
                0 -> DevicePropDesc(propCode, type, writable, factory, current, form)
                1 -> {
                    val min = scalar() ?: return null
                    val max = scalar() ?: return null
                    val step = scalar() ?: return null
                    DevicePropDesc(propCode, type, writable, factory, current, form, min = min, max = max, step = step)
                }
                2 -> {
                    if (offset + 2 > data.size) return null
                    val count = Le.u16(data, offset)
                    offset += 2
                    if (count > 1024 || offset + count * width > data.size) return null
                    val values = ArrayList<Long>(count)
                    repeat(count) {
                        values.add(scalar() ?: return null)
                    }
                    DevicePropDesc(propCode, type, writable, factory, current, form, values = values)
                }
                else -> null
            }
        }

        /** Reads one scalar of [type] from [data] at [offset] (sign-extended when signed). */
        fun scalarAt(data: ByteArray, offset: Int, type: Int): Long? {
            val width = PtpDataTypes.width(type)
            if (width == 0 || offset < 0 || offset + width > data.size) return null
            val raw = when (width) {
                1 -> data[offset].toLong() and 0xFF
                2 -> Le.u16(data, offset).toLong() and 0xFFFF
                else -> Le.u32(data, offset)
            }
            val bits = width * 8
            if (PtpDataTypes.isSigned(type) && raw and (1L shl (bits - 1)) != 0L) return raw - (1L shl bits)
            return raw
        }

        /** Encodes [value] as a little-endian scalar of [type]; null for unsupported types or overflow. */
        fun encodeScalar(value: Long, type: Int): ByteArray? {
            val width = PtpDataTypes.width(type)
            if (width == 0) return null
            val bits = width * 8
            val signed = PtpDataTypes.isSigned(type)
            val lo = if (signed) -(1L shl (bits - 1)) else 0L
            val hi = if (signed) (1L shl (bits - 1)) - 1 else (1L shl bits) - 1
            if (value < lo || value > hi) return null
            return ByteArray(width) { i -> ((value ushr (8 * i)) and 0xFF).toByte() }
        }
    }
}

/** Rectangle normalized to the displayed live-view image content (0..1, origin top-left). */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/**
 * One JPEG frame returned by Nikon's GetLiveViewImage (0x9203). The data phase carries a Nikon frame
 * header (big-endian versioned LiveViewObject) followed by the JPEG stream:
 * - 0/2 major/minor; 8/12 header bytes / JPEG bytes
 * - 16/18 whole pixel domain (the ChangeAfArea coordinate space)
 * - 20/22 display width/height and 24/26 display center: the sub-rectangle of the whole domain that the
 *   JPEG actually shows
 * - 28/30 JPEG width/height
 * - 43 AF mode, 44 AF area count, 45 selected index, 46 tracking state, 48+ per-area 4×u16
 *   (width, height, centerX, centerY) in whole-domain pixels
 *
 * [afLeft]/[afTop]/[afWidth]/[afHeight] describe the displayed image domain inside the whole domain so
 * [afCoord] maps a tap normalized to the displayed image into ChangeAfArea coordinates. [cameraAfArea] is the
 * camera-reported active AF area normalized to the same displayed image (null when the header has no usable
 * AF block). When the header is absent or implausible the AF domain falls back to 4000×3000.
 */
data class LiveViewFrame(
    val jpeg: ByteArray,
    val afLeft: Int,
    val afTop: Int,
    val afWidth: Int,
    val afHeight: Int,
    val wholeWidth: Int,
    val wholeHeight: Int,
    val jpegWidth: Int = 0,
    val jpegHeight: Int = 0,
    val cameraAfArea: NormalizedRect? = null,
) {
    /** Maps a tap normalized to the displayed live view (0..1) into ChangeAfArea (0x9205) coordinates. */
    fun afCoord(normalizedX: Float, normalizedY: Float): Pair<Int, Int> {
        val nx = normalizedX.coerceIn(0f, 1f)
        val ny = normalizedY.coerceIn(0f, 1f)
        val x = (afLeft + nx * afWidth).toInt().coerceIn(0, (wholeWidth - 1).coerceAtLeast(0))
        val y = (afTop + ny * afHeight).toInt().coerceIn(0, (wholeHeight - 1).coerceAtLeast(0))
        return x to y
    }

    companion object {
        const val DEFAULT_AF_WIDTH = 4000
        const val DEFAULT_AF_HEIGHT = 3000

        fun defaultDomain(jpeg: ByteArray = ByteArray(0)): LiveViewFrame =
            LiveViewFrame(jpeg, 0, 0, DEFAULT_AF_WIDTH, DEFAULT_AF_HEIGHT, DEFAULT_AF_WIDTH, DEFAULT_AF_HEIGHT)
    }
}

private const val AF_AREA_OFFSET = 48
private const val AF_AREA_BYTES = 8

private enum class AfAreaRole { PRIMARY_CONTROL, SECONDARY_CONTROL, SUBJECT_DETECTION, TRACKING, UNKNOWN }

private data class AfAreaRecord(
    val width: Int,
    val height: Int,
    val centerX: Int,
    val centerY: Int,
    val role: AfAreaRole,
    val index: Int,
)

/** Extracts the JPEG stream from a live view data phase and derives the AF coordinate / camera AF domain. */
fun parseLiveViewFrame(raw: ByteArray): LiveViewFrame? {
    val jpeg = extractJpeg(raw) ?: return null
    fun be16(offset: Int): Int =
        if (offset >= 0 && offset + 2 <= raw.size) {
            ((raw[offset].toInt() and 0xFF) shl 8) or (raw[offset + 1].toInt() and 0xFF)
        } else 0
    val major = be16(0)
    if (major in 1..2) {
        val wholeW = be16(16)
        val wholeH = be16(18)
        val dispW = be16(20)
        val dispH = be16(22)
        val centerX = be16(24)
        val centerY = be16(26)
        val jpegW = be16(28)
        val jpegH = be16(30)
        if (wholeW in 1..20000 && wholeH in 1..20000) {
            val dispLeft = centerX - dispW / 2
            val dispTop = centerY - dispH / 2
            val displayUsable = dispW in 1..wholeW && dispH in 1..wholeH &&
                dispLeft >= 0 && dispTop >= 0 && dispLeft + dispW <= wholeW && dispTop + dispH <= wholeH
            val jpegUsable = jpegW in 1..wholeW && jpegH in 1..wholeH
            val left: Int
            val top: Int
            val width: Int
            val height: Int
            when {
                displayUsable -> {
                    left = dispLeft
                    top = dispTop
                    width = dispW
                    height = dispH
                }
                jpegUsable -> {
                    // Headers without a display rect: the JPEG is centered inside the whole domain.
                    left = (wholeW - jpegW) / 2
                    top = (wholeH - jpegH) / 2
                    width = jpegW
                    height = jpegH
                }
                else -> {
                    left = 0
                    top = 0
                    width = wholeW
                    height = wholeH
                }
            }
            val cameraAf = parseActiveAfArea(raw, major, wholeW, wholeH, left, top, width, height)
            return LiveViewFrame(jpeg, left, top, width, height, wholeW, wholeH, jpegW, jpegH, cameraAf)
        }
    }
    return LiveViewFrame.defaultDomain(jpeg)
}

/**
 * Picks the camera's active AF area from the frame header (tracking > selected subject > subject > primary
 * control > secondary control > first plausible) and converts it from whole-domain pixels into the displayed
 * image domain. Stale slots whose boxes fall outside the whole domain are ignored.
 */
private fun parseActiveAfArea(
    raw: ByteArray,
    major: Int,
    wholeW: Int,
    wholeH: Int,
    domainLeft: Int,
    domainTop: Int,
    domainW: Int,
    domainH: Int,
): NormalizedRect? {
    if (raw.size < AF_AREA_OFFSET + AF_AREA_BYTES) return null
    fun u8(offset: Int): Int = raw[offset].toInt() and 0xFF
    fun u16(offset: Int): Int = ((raw[offset].toInt() and 0xFF) shl 8) or (raw[offset + 1].toInt() and 0xFF)
    val maxAreas = if (major == 2) 64 else 42
    val count = u8(44)
    if (count !in 1..maxAreas) return null
    val selected = u8(45)
    val tracking = u8(46)
    val afMode = u8(43)
    val reliable = selected in 0 until count && selected <= 34 && tracking in 0..2
    val areas = ArrayList<AfAreaRecord>(count)
    for (i in 0 until count) {
        val off = AF_AREA_OFFSET + i * AF_AREA_BYTES
        if (off + AF_AREA_BYTES > raw.size) break
        val w = u16(off)
        val h = u16(off + 2)
        val cx = u16(off + 4)
        val cy = u16(off + 6)
        if (w <= 0 || h <= 0) continue
        if (cx - w / 2 < 0 || cy - h / 2 < 0 || cx + w / 2 > wholeW || cy + h / 2 > wholeH) continue
        val role = if (!reliable) {
            AfAreaRole.UNKNOWN
        } else when (afMode) {
            1 -> AfAreaRole.SUBJECT_DETECTION
            2 -> if (i == selected && tracking == 2) AfAreaRole.TRACKING else AfAreaRole.SUBJECT_DETECTION
            else -> if (i == selected) AfAreaRole.PRIMARY_CONTROL else AfAreaRole.SECONDARY_CONTROL
        }
        areas.add(AfAreaRecord(w, h, cx, cy, role, i))
    }
    if (areas.isEmpty()) return null
    val active = areas.firstOrNull { it.role == AfAreaRole.TRACKING }
        ?: areas.firstOrNull { it.role == AfAreaRole.SUBJECT_DETECTION && it.index == selected }
        ?: areas.firstOrNull { it.role == AfAreaRole.SUBJECT_DETECTION }
        ?: areas.firstOrNull { it.role == AfAreaRole.PRIMARY_CONTROL }
        ?: areas.firstOrNull { it.role == AfAreaRole.SECONDARY_CONTROL }
        ?: areas.first()
    fun norm(value: Int, origin: Int, size: Int): Float = ((value - origin).toFloat() / size).coerceIn(0f, 1f)
    val l = norm(active.centerX - active.width / 2, domainLeft, domainW)
    val t = norm(active.centerY - active.height / 2, domainTop, domainH)
    val r = norm(active.centerX + active.width / 2, domainLeft, domainW)
    val b = norm(active.centerY + active.height / 2, domainTop, domainH)
    if (r <= l || b <= t) return null
    return NormalizedRect(l, t, r, b)
}

/**
 * Shutter-speed catalog and conversions for Nikon bodies: 0x500D ExposureTime uses 1/10000 s units
 * (0xFFFFFFFF Bulb, 0xFFFFFFFE Time) while vendor 0xD100 ShutterSpeed packs a fraction as
 * (numerator << 16) | denominator. The stop list follows the rounded values Nikon actually reports
 * (1/3-stop steps, two significant digits) as documented by the N-link community project.
 */
object ShutterValues {
    private val FRACTION_STOPS: List<Pair<Long, String>> = listOf(
        2L to "1/4000", 3L to "1/3200", 4L to "1/2500",
        5L to "1/2000", 6L to "1/1600", 8L to "1/1250",
        10L to "1/1000", 13L to "1/800", 15L to "1/640", 20L to "1/500",
        25L to "1/400", 30L to "1/320", 40L to "1/250", 50L to "1/200",
        60L to "1/160", 80L to "1/125", 100L to "1/100", 125L to "1/80",
        160L to "1/60", 200L to "1/50", 250L to "1/40", 320L to "1/30",
        400L to "1/25", 500L to "1/20", 640L to "1/15", 800L to "1/13",
        1000L to "1/10", 1250L to "1/8", 1600L to "1/6", 2000L to "1/5",
        2500L to "1/4", 3200L to "1/3", 4000L to "1/2.5",
    )

    private val LONG_EXPOSURE_RAW: List<Long> = listOf(
        5000, 6250, 8000, 10000, 13000, 16000, 20000, 25000, 32000, 40000,
        50000, 64000, 80000, 100000, 130000, 160000, 200000, 250000, 300000,
    )

    val STOPS: List<Pair<Long, String>> = FRACTION_STOPS + LONG_EXPOSURE_RAW.map { it to formatSeconds(it / 10000.0) }

    private val LABEL_BY_RAW: Map<Long, String> = FRACTION_STOPS.toMap()

    private val TRUE_SECONDS: List<Pair<Long, Double>> = STOPS.map { (raw, label) ->
        raw to (labelSeconds(label) ?: (raw / 10000.0))
    }

    fun stopsRaw(): List<Long> = STOPS.map { it.first }

    fun formatStd(rawX10000: Long): String {
        if (rawX10000 == 0xFFFFFFFFL || rawX10000 == -1L) return "B门"
        if (rawX10000 == 0xFFFFFFFEL || rawX10000 == -2L) return "T门"
        if (rawX10000 <= 0L) return "自动"
        LABEL_BY_RAW[rawX10000]?.let { return it }
        return formatSeconds(rawX10000 / 10000.0)
    }

    fun formatSeconds(seconds: Double): String {
        if (seconds >= 1.0) {
            return String.format(Locale.US, "%.1f", seconds).removeSuffix(".0") + "s"
        }
        val denominator = 1.0 / seconds
        return "1/" + if (denominator >= 10.0) {
            denominator.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", denominator).removeSuffix(".0")
        }
    }

    fun secondsFromStd(rawX10000: Long): Double? =
        if (rawX10000 in 1..600_000L) rawX10000 / 10000.0 else null

    /** Maps exposure seconds (e.g. read from 0xD100) to the closest catalog stop raw (1/10000 s units). */
    fun matchStd(seconds: Double): Long {
        if (seconds <= 0.0) return STOPS.first().first
        val target = ln(seconds)
        return TRUE_SECONDS.minByOrNull { (_, sec) -> abs(ln(sec) - target) }?.first
            ?: (seconds * 10000.0).roundToLong().coerceAtLeast(1L)
    }

    /** Nikon 0xD100 packed fraction → seconds; null for 0/sentinels/out-of-range values. */
    fun parseNikonPacked(raw: Long): Double? {
        val u = raw and 0xFFFFFFFFL
        if (u == 0L || u == 0xFFFFFFFFL) return null
        val numerator = (u ushr 16) and 0xFFFFL
        val denominator = u and 0xFFFFL
        if (numerator == 0L || denominator == 0L) return null
        val seconds = numerator.toDouble() / denominator.toDouble()
        return if (seconds >= 1.0 / 8000.0 && seconds <= 64.0) seconds else null
    }

    /** Catalog stop (1/10000 s units) → Nikon 0xD100 packed fraction; null when not representable. */
    fun packNikon(rawX10000: Long): Long? {
        val label = LABEL_BY_RAW[rawX10000] ?: formatStd(rawX10000)
        val seconds = labelSeconds(label) ?: return null
        if (seconds <= 0.0) return null
        val (numerator, denominator) = fractionOf(seconds) ?: return null
        if (numerator <= 0L || numerator > 0xFFFFL || denominator <= 0L || denominator > 0xFFFFL) return null
        return (numerator shl 16) or denominator
    }

    private fun labelSeconds(label: String): Double? = when {
        label.startsWith("1/") -> label.removePrefix("1/").toDoubleOrNull()?.let { 1.0 / it }
        label.endsWith("s") -> label.removeSuffix("s").toDoubleOrNull()
        else -> null
    }

    private fun fractionOf(seconds: Double): Pair<Long, Long>? {
        var best: Pair<Long, Long>? = null
        var bestError = Double.MAX_VALUE
        for (denominator in 1..0xFFFFL) {
            val numerator = Math.round(seconds * denominator)
            if (numerator <= 0L || numerator > 0xFFFFL) continue
            val error = abs(numerator.toDouble() / denominator - seconds) / seconds
            if (error < bestError) {
                bestError = error
                best = numerator to denominator
            }
            if (error < 1e-9) break
        }
        return best?.takeIf { bestError < 0.001 }
    }
}

/** Human-readable labels for the exposure properties exposed by the remote-control screen. */
object RemoteValues {
    fun formatAperture(raw: Long): String =
        "f/" + String.format(Locale.US, "%.1f", raw / 100.0).removeSuffix(".0")

    fun formatShutter(raw: Long): String = ShutterValues.formatStd(raw)

    fun formatIso(raw: Long): String = when (raw) {
        0xFFFFL, 0xFFL -> "自动"
        0xFFFEL -> "Lo"
        else -> "ISO $raw"
    }

    fun formatExposureComp(raw: Long): String {
        val signed = if (raw in 0x8000L..0xFFFFL) raw - 0x10000L else raw
        return String.format(Locale.US, "%+.1f EV", signed / 1000.0)
    }

    fun formatExposureProgram(raw: Long): String = when (raw) {
        1L -> "M 手动"
        2L -> "P 程序自动"
        3L -> "A 光圈优先"
        4L -> "S 快门优先"
        0x8010L -> "AUTO 自动"
        else -> "模式 $raw"
    }

    fun formatWhiteBalance(raw: Long): String = when (raw) {
        1L -> "手动"
        2L -> "自动"
        3L -> "一键自动"
        4L -> "日光"
        5L -> "荧光灯"
        6L -> "白炽灯"
        7L -> "闪光灯"
        0x8010L -> "阴天"
        0x8011L -> "背阴"
        0x8012L -> "色温"
        0x8013L -> "预设"
        else -> "白平衡 $raw"
    }
}

/** Result of a remote-control operation; [message] is a user-facing Chinese explanation on failure. */
data class RemoteOpResult(
    val ok: Boolean,
    val code: Int = PtpRc.OK,
    val message: String? = null,
)

data class RemoteChoice(val value: Long, val label: String)

data class RemotePropertyState(
    val code: Int,
    val title: String,
    val valueRaw: Long,
    val valueText: String,
    val choices: List<RemoteChoice>,
    val writable: Boolean,
    /** Why the current shooting mode locks this property (e.g. shutter speed in A), or null when not mode-locked. */
    val lockReason: String? = null,
)

/**
 * Which exposure properties the camera body controls automatically in each shooting mode. Writing a
 * mode-controlled slot is rejected by Nikon bodies with AccessDenied (0x200F), so the remote UI locks
 * it and the client refuses the write up front. ISO, exposure compensation and white balance stay
 * governed by the camera's own DevicePropDesc writable flag.
 */
object ExposureModeRules {
    const val PROGRAM_M = 1L
    const val PROGRAM_P = 2L
    const val PROGRAM_A = 3L
    const val PROGRAM_S = 4L
    const val PROGRAM_AUTO = 0x8010L

    /** Property codes whose write can be locked by the current shooting mode (shutter 0x500D/0xD100, aperture 0x5007). */
    fun isModeGated(code: Int): Boolean =
        code == PtpProp.EXPOSURE_TIME || code == PtpProp.NIKON_SHUTTER_SPEED || code == PtpProp.F_NUMBER

    /** User-facing lock reason when [programMode] auto-controls [code]; null when the mode allows manual control. */
    fun lockReason(code: Int, programMode: Long?): String? {
        if (programMode == null) return null
        val shutterSlot = code == PtpProp.EXPOSURE_TIME || code == PtpProp.NIKON_SHUTTER_SPEED
        val apertureSlot = code == PtpProp.F_NUMBER
        val locked = when (programMode) {
            PROGRAM_P, PROGRAM_AUTO -> shutterSlot || apertureSlot
            PROGRAM_A -> shutterSlot
            PROGRAM_S -> apertureSlot
            else -> false
        }
        if (!locked) return null
        return when (programMode) {
            PROGRAM_P -> "P 档自动控制"
            PROGRAM_A -> "A 档自动控制"
            PROGRAM_S -> "S 档自动控制"
            PROGRAM_AUTO -> "AUTO 档自动控制"
            else -> "当前模式自动控制"
        }
    }
}

data class LiveFrameResult(
    val code: Int,
    val frame: LiveViewFrame? = null,
    val message: String? = null,
) {
    val ok: Boolean get() = code == PtpRc.OK && frame != null
}

fun remoteErrorText(code: Int): String = when (code) {
    PtpRc.OK -> "OK"
    PtpRc.OPERATION_NOT_SUPPORTED -> "相机在当前连接模式下不支持该操作（0x2005）"
    PtpRc.PARAMETER_NOT_SUPPORTED -> "相机不接受这组参数（0x2006）"
    PtpRc.ACCESS_DENIED -> "相机拒绝了操作（0x200F），请检查拍摄模式或拨盘位置"
    PtpRc.DEVICE_BUSY -> "相机忙，请稍后重试（0x2019）"
    PtpRc.DEVICE_PROP_NOT_SUPPORTED -> "相机不支持该设置项（0x200A）"
    PtpRc.INVALID_DEVICE_PROP_VALUE -> "相机不接受该设置值（0x201C）"
    PtpRc.NIKON_OUT_OF_FOCUS -> "相机未能合焦（0xA002）"
    PtpRc.NIKON_INVALID_STATUS -> "相机当前状态不允许该操作（0xA004），请检查实时取景与拍摄模式"
    PtpRc.NIKON_NOT_LIVE_VIEW -> "相机尚未进入实时取景（0xA00B）"
    PtpRc.SESSION_NOT_OPEN -> "相机会话未打开"
    else -> "相机错误 0x%04X".format(code)
}

/**
 * Pure-JVM Nikon remote-control facade over [NikonCameraClient]: live view (0x9201/0x9202/0x9203),
 * touch AF (0x9205 + 0x90C1), shutter (0x9207 → 0x100E fallback), movie (0x920A/0x920B) and exposure
 * properties (0x1014/0x1015/0x1016 with the dual 0x500D + 0xD100 shutter path). All calls are blocking and
 * must run on IO; [NikonCameraClient]'s transport serializes them with the rest of the session.
 */
class RemoteControlClient(
    private val cam: NikonCameraClient,
    private val log: (String) -> Unit = {},
    private val afSettleMs: Long = 1_200L,
    private val afAreaSettleMs: Long = 150L,
) {
    companion object {
        const val TITLE_PROGRAM = "拍摄模式"
        const val TITLE_SHUTTER = "快门速度"
        const val TITLE_APERTURE = "光圈"
        const val TITLE_ISO = "ISO"
        const val TITLE_EXPOSURE_COMP = "曝光补偿"
        const val TITLE_WHITE_BALANCE = "白平衡"

        private fun ok() = RemoteOpResult(true)

        private fun fail(code: Int, prefix: String? = null): RemoteOpResult {
            val detail = remoteErrorText(code)
            return RemoteOpResult(false, code, if (prefix.isNullOrBlank()) detail else "$prefix：$detail")
        }
    }

    // ---------------------------------------------------------------- exposure properties

    fun loadProperties(): List<RemotePropertyState> {
        val programDesc = cam.getDevicePropDesc(PtpProp.EXPOSURE_PROGRAM_MODE)
        val programMode = programDesc?.current
        val out = ArrayList<RemotePropertyState>(6)
        if (programDesc != null) {
            out.add(stateOf(programDesc, TITLE_PROGRAM, RemoteValues::formatExposureProgram, null))
        }
        addShutter(out, programMode)
        addStandard(out, PtpProp.F_NUMBER, TITLE_APERTURE, RemoteValues::formatAperture, programMode)
        addStandard(out, PtpProp.EXPOSURE_INDEX, TITLE_ISO, RemoteValues::formatIso, programMode)
        addStandard(out, PtpProp.EXPOSURE_BIAS_COMPENSATION, TITLE_EXPOSURE_COMP, RemoteValues::formatExposureComp, programMode)
        addStandard(out, PtpProp.WHITE_BALANCE, TITLE_WHITE_BALANCE, RemoteValues::formatWhiteBalance, programMode)
        return out
    }

    private fun addStandard(
        out: MutableList<RemotePropertyState>,
        code: Int,
        title: String,
        format: (Long) -> String,
        programMode: Long?,
    ) {
        val desc = cam.getDevicePropDesc(code) ?: return
        out.add(stateOf(desc, title, format, ExposureModeRules.lockReason(code, programMode)))
    }

    private fun stateOf(
        desc: DevicePropDesc,
        title: String,
        format: (Long) -> String,
        lockReason: String?,
    ): RemotePropertyState {
        val choices = desc.choices().distinct().map { RemoteChoice(it, format(it)) }
        return RemotePropertyState(
            code = desc.code,
            title = title,
            valueRaw = desc.current,
            valueText = format(desc.current),
            choices = choices,
            writable = desc.writable && lockReason == null,
            lockReason = lockReason,
        )
    }

    private fun addShutter(out: MutableList<RemotePropertyState>, programMode: Long?) {
        val std = cam.getDevicePropDesc(PtpProp.EXPOSURE_TIME)
        val d100 = readD100Raw()
        val d100Seconds = d100?.let { ShutterValues.parseNikonPacked(it) }
        if (std == null && d100Seconds == null) return
        val raw: Long
        if (d100Seconds != null) {
            raw = ShutterValues.matchStd(d100Seconds)
            log("快门回读 0xD100=%.5fs -> 档位 raw=$raw".format(d100Seconds))
        } else {
            raw = std!!.current
        }
        val base = std?.choices()?.takeIf { it.isNotEmpty() } ?: ShutterValues.stopsRaw()
        val choices = base.distinct().map { RemoteChoice(it, ShutterValues.formatStd(it)) }
        val lockReason = ExposureModeRules.lockReason(PtpProp.EXPOSURE_TIME, programMode)
        out.add(
            RemotePropertyState(
                code = PtpProp.EXPOSURE_TIME,
                title = TITLE_SHUTTER,
                valueRaw = raw,
                valueText = ShutterValues.formatStd(raw),
                choices = choices,
                writable = lockReason == null && (std?.writable == true || d100 != null),
                lockReason = lockReason,
            )
        )
    }

    private fun readD100Raw(): Long? {
        val bytes = cam.getDevicePropValue(PtpProp.NIKON_SHUTTER_SPEED) ?: return null
        if (bytes.size < 4) return null
        return Le.u32(bytes, 0)
    }

    fun setProperty(code: Int, value: Long): RemoteOpResult =
        if (code == PtpProp.EXPOSURE_TIME) setShutter(value) else setStandard(code, value)

    /** Refuses mode-controlled writes up front (the body would reject them with 0x200F). */
    private fun modeLockMessage(code: Int): String? {
        if (!ExposureModeRules.isModeGated(code)) return null
        val reason = ExposureModeRules.lockReason(code, cam.getDevicePropDesc(PtpProp.EXPOSURE_PROGRAM_MODE)?.current)
            ?: return null
        return "当前拍摄模式下不可调整：$reason"
    }

    private fun setStandard(code: Int, value: Long): RemoteOpResult {
        val desc = cam.getDevicePropDesc(code) ?: return fail(PtpRc.DEVICE_PROP_NOT_SUPPORTED, "读取设置失败")
        if (!desc.writable) return fail(PtpRc.ACCESS_DENIED, "当前拍摄模式下不可调整")
        modeLockMessage(code)?.let { return RemoteOpResult(false, PtpRc.ACCESS_DENIED, it) }
        val choices = desc.choices()
        if (choices.isNotEmpty() && value !in choices) {
            return RemoteOpResult(false, PtpRc.INVALID_DEVICE_PROP_VALUE, "该数值不在相机允许范围内")
        }
        val encoded = desc.encode(value)
            ?: return RemoteOpResult(false, PtpRc.INVALID_DEVICE_PROP_VALUE, "该数值无效或超出相机参数范围")
        val res = cam.setDevicePropValue(code, encoded)
        if (!res.isOk) return fail(res.code, "相机未接受该设置")
        return ok()
    }

    /**
     * Dual-source shutter write: standard 0x500D (1/10000 s u32) plus Nikon vendor 0xD100 (packed fraction),
     * because on Z-series remote sessions 0x500D may be read-only/ignored while 0xD100 takes effect (and
     * vice versa on other firmwares). Confirmed by readback when the camera exposes either channel.
     */
    private fun setShutter(value: Long): RemoteOpResult {
        modeLockMessage(PtpProp.EXPOSURE_TIME)?.let { return RemoteOpResult(false, PtpRc.ACCESS_DENIED, it) }
        val std = cam.getDevicePropDesc(PtpProp.EXPOSURE_TIME)
        val d100Before = readD100Raw()
        if (std == null && d100Before == null) return fail(PtpRc.DEVICE_PROP_NOT_SUPPORTED, "调整快门失败")
        if ((std == null || !std.writable) && d100Before == null) {
            return RemoteOpResult(false, PtpRc.ACCESS_DENIED, "当前拍摄模式下快门速度不可调（只读）")
        }
        val choices = std?.choices().orEmpty()
        if (choices.isNotEmpty() && value !in choices) {
            return RemoteOpResult(false, PtpRc.INVALID_DEVICE_PROP_VALUE, "该快门速度不在相机允许范围内")
        }
        var anyAccepted = false
        var lastCode = PtpRc.OK
        if (std != null && std.writable) {
            val encoded = std.encode(value)
            if (encoded != null) {
                val r = cam.setDevicePropValue(PtpProp.EXPOSURE_TIME, encoded)
                if (r.isOk) anyAccepted = true else lastCode = r.code
            }
        }
        val packed = ShutterValues.packNikon(value)
        if (packed != null) {
            val bytes = DevicePropDesc.encodeScalar(packed, PtpDataTypes.UINT32)
            if (bytes != null) {
                val r = cam.setDevicePropValue(PtpProp.NIKON_SHUTTER_SPEED, bytes)
                if (r.isOk) anyAccepted = true else if (!anyAccepted) lastCode = r.code
            }
        }
        if (!anyAccepted) return fail(lastCode, "调整快门失败")
        val targetSeconds = ShutterValues.secondsFromStd(value)
        var readbackSeen = false
        var confirmed = false
        repeat(2) { attempt ->
            val measured = ArrayList<Double>(2)
            readD100Raw()?.let { raw -> ShutterValues.parseNikonPacked(raw)?.let { measured.add(it) } }
            if (std != null) {
                cam.getDevicePropDesc(PtpProp.EXPOSURE_TIME)?.let { after ->
                    ShutterValues.secondsFromStd(after.current)?.let { measured.add(it) }
                }
            }
            if (measured.isNotEmpty()) {
                readbackSeen = true
                if (targetSeconds != null && measured.any { closeEnough(it, targetSeconds) }) confirmed = true
            }
            if (confirmed || !readbackSeen) return ok()
            if (attempt == 0) Thread.sleep(120)
        }
        return RemoteOpResult(
            false,
            PtpRc.GENERAL_ERROR,
            "相机未应用该快门速度：请确认相机拨盘在 M 或 S 档，且当前拍摄模式允许调整快门",
        )
    }

    private fun closeEnough(a: Double, b: Double): Boolean {
        val diff = abs(a - b)
        return diff <= 1e-5 || diff / maxOf(a, b) <= 0.05
    }

    // ---------------------------------------------------------------- live view

    fun startLiveView(): RemoteOpResult {
        val res = cam.startLiveView()
        if (res.isOk || res.code == PtpRc.DEVICE_BUSY) return ok()
        return fail(res.code, "开启实时取景失败")
    }

    fun endLiveView() {
        runCatching { cam.endLiveView() }
    }

    fun fetchLiveView(): LiveFrameResult {
        val (res, data) = cam.getLiveViewImage()
        if (!res.isOk) return LiveFrameResult(res.code, null, remoteErrorText(res.code))
        val frame = parseLiveViewFrame(data)
            ?: return LiveFrameResult(PtpRc.GENERAL_ERROR, null, "相机返回的实时取景数据不包含 JPEG 画面")
        return LiveFrameResult(PtpRc.OK, frame)
    }

    // ---------------------------------------------------------------- focus / capture / movie

    fun afDrive(): RemoteOpResult {
        val res = cam.afDrive()
        return if (res.isOk) ok() else fail(res.code, "自动对焦失败")
    }

    fun touchFocus(normalizedX: Float, normalizedY: Float, frame: LiveViewFrame?): RemoteOpResult {
        val domain = frame ?: LiveViewFrame.defaultDomain()
        val (x, y) = domain.afCoord(normalizedX, normalizedY)
        val res = cam.changeAfArea(x, y)
        if (!res.isOk) return fail(res.code, "移动对焦点失败")
        Thread.sleep(afAreaSettleMs)
        val af = cam.afDrive()
        if (!af.isOk) return fail(af.code, "自动对焦失败")
        return ok()
    }

    fun capture(autofocus: Boolean): RemoteOpResult {
        if (autofocus) {
            val af = cam.afDrive()
            if (!af.isOk) log("afDrive before capture returned 0x%04X; still releasing shutter".format(af.code))
            Thread.sleep(afSettleMs)
        }
        var res = cam.capture()
        var tries = 0
        while ((res.code == PtpRc.DEVICE_BUSY || res.code == PtpRc.NIKON_INVALID_STATUS) && tries < 5) {
            Thread.sleep(350)
            tries++
            res = cam.capture()
        }
        return if (res.isOk) ok() else fail(res.code, "拍摄失败")
    }

    fun startMovie(): RemoteOpResult {
        runCatching { cam.changeApplicationMode(true) }
        val res = cam.startMovieRecording()
        if (!res.isOk) return fail(res.code, "开始录制失败")
        return ok()
    }

    fun stopMovie(): RemoteOpResult {
        val res = cam.endMovieRecording()
        runCatching { cam.changeApplicationMode(false) }
        if (!res.isOk) return fail(res.code, "停止录制失败")
        return ok()
    }
}
