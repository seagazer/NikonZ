package com.nikonst.app.protocol

import java.util.Locale

open class PtpException(message: String, cause: Throwable? = null) : Exception(message, cause)
class PtpProtocolException(message: String, cause: Throwable? = null) : PtpException(message, cause)
class PtpLinkException(message: String, cause: Throwable? = null) : PtpException(message, cause)
class PtpTimeoutException(message: String) : PtpException(message)

class PtpInitFailException(val reason: Int) : PtpException(
    when (reason) {
        1 -> "相机拒绝了本机（该连接配置已绑定其他设备）"
        2 -> "相机拒绝连接（连接数已满或未进入配对状态）"
        3 -> "本机已连接到相机"
        else -> "相机拒绝连接（InitFail $reason）"
    }
)

class PtpSessionOpenException(val code: Int) : PtpException("无法打开相机会话：${PtpRc.describe(code)}（0x%04X）".format(code))

class PtpSinkException(message: String, cause: Throwable? = null) : PtpException(message, cause)

class CameraAccessException(val code: Int, message: String) : PtpException(message)

data class PtpResponse(val code: Int, val txId: Int = 0, val params: List<Long> = emptyList()) {
    val isOk: Boolean get() = code == PtpRc.OK
}

data class PtpDataResult(
    val code: Int,
    val txId: Int = 0,
    val params: List<Long> = emptyList(),
    val bytes: Long = 0,
    val hadDataPhase: Boolean = false,
) {
    val isOk: Boolean get() = code == PtpRc.OK
}

data class PtpEvent(val code: Int, val txId: Int, val params: List<Long>)

enum class AccessMode { UNKNOWN, STANDARD, DIRECT }

enum class MediaKind { PHOTO, RAW, VIDEO, OTHER }

data class CameraMedia(
    val handle: Long,
    val storageId: Long,
    val fileName: String,
    val size: Long,
    val formatCode: Int,
    val kind: MediaKind,
    val captureTimeMillis: Long?,
    val width: Int = 0,
    val height: Int = 0,
    val protectionStatus: Int = 0,
    val directPlaceholder: Boolean = false,
) {
    val extension: String
        get() {
            val fromName = fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
            if (fromName.isNotEmpty() && fromName.length <= 5) return fromName
            return when (kind) {
                MediaKind.RAW -> "NEF"
                MediaKind.VIDEO -> if (formatCode == PtpFormat.MP4) "MP4" else "MOV"
                MediaKind.PHOTO -> if (formatCode == PtpFormat.HEIF) "HEIC" else "JPG"
                MediaKind.OTHER -> "BIN"
            }
        }
    val mimeType: String
        get() = when (kind) {
            MediaKind.PHOTO -> if (extension == "HEIC" || extension == "HEIF") "image/heic" else "image/jpeg"
            MediaKind.RAW -> "image/x-nikon-nef"
            MediaKind.VIDEO -> if (extension == "MP4") "video/mp4" else "video/quicktime"
            MediaKind.OTHER -> "application/octet-stream"
        }
    val isPlayablePhotoPreview: Boolean get() = kind == MediaKind.PHOTO || kind == MediaKind.RAW
}

data class MediaListing(
    val mode: AccessMode,
    val items: List<CameraMedia>,
    val bulkMetadata: Boolean = false,
    val notes: List<String> = emptyList(),
) {
    val totalBytes: Long get() = items.sumOf { it.size.coerceAtLeast(0) }
}

sealed interface PairingPrompt {
    /** The camera returned a short numeric code; the user retypes the code shown on the camera screen. */
    data class EnterCode(val code: String) : PairingPrompt
    /** No numeric code was returned; the camera expects on-body confirmation (vendor text may be shown). */
    data class CameraConfirm(val text: String?) : PairingPrompt
}

data class PairingProbe(val available: Boolean, val prompt: PairingPrompt? = null, val code: Int = PtpRc.OK)

data class RangeReadResult(val bytes: Long, val code: Int) {
    val isOk: Boolean get() = code == PtpRc.OK
}

sealed interface RangeOutcome {
    data class Ok(val bytes: Long, val code: Int) : RangeOutcome
    data class PtpError(val code: Int) : RangeOutcome
    data class LinkFailure(val error: Throwable) : RangeOutcome
}

/** Media-like handle prefixes used by Nikon's body firmware in PC-connection (STA) mode. */
object DirectHandles {
    fun kindFor(handle: Long): MediaKind? = when (((handle ushr 24) and 0xFF).toInt()) {
        0x09, 0x0A -> MediaKind.RAW
        0x29, 0x2A -> MediaKind.PHOTO
        0x59, 0x5A, 0x61, 0x62, 0x65, 0x75 -> MediaKind.VIDEO
        else -> null
    }

    fun formatFor(handle: Long): Int = when ((handle ushr 24) and 0xFF) {
        0x09L, 0x0AL -> PtpFormat.NEF
        0x29L, 0x2AL -> PtpFormat.JPEG
        0x61L, 0x62L -> PtpFormat.MP4
        else -> PtpFormat.MOV
    }

    fun extensionFor(handle: Long): String = when ((handle ushr 24) and 0xFF) {
        0x09L, 0x0AL -> "NEF"
        0x29L, 0x2AL -> "JPG"
        0x61L, 0x62L -> "MP4"
        else -> "MOV"
    }

    fun placeholderName(handle: Long): String =
        String.format(Locale.ROOT, "DSC_%04d.%s", handle and 0xFFFF, extensionFor(handle))
}
