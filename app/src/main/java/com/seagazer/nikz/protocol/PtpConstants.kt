package com.seagazer.nikz.protocol

/** PTP/IP wire constants (CIPA DC-X005) and the Nikon operations used by NikonST. */
object PtpIp {
    const val DEFAULT_PORT = 15740

    // Packet types
    const val INIT_COMMAND_REQUEST = 1
    const val INIT_COMMAND_ACK = 2
    const val INIT_EVENT_REQUEST = 3
    const val INIT_EVENT_ACK = 4
    const val INIT_FAIL = 5
    const val OPERATION_REQUEST = 6
    const val OPERATION_RESPONSE = 7
    const val EVENT = 8
    const val START_DATA = 9
    const val DATA = 10
    const val CANCEL = 11
    const val END_DATA = 12
    const val PROBE_REQUEST = 13
    const val PROBE_RESPONSE = 14

    const val PROTOCOL_VERSION = 0x00010000

    // Data phase info
    const val DATA_PHASE_NONE_OR_IN = 1
    const val DATA_PHASE_OUT = 2
}

object PtpOp {
    // ISO 15740 standard operations
    const val GET_DEVICE_INFO = 0x1001
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val GET_STORAGE_IDS = 0x1004
    const val GET_STORAGE_INFO = 0x1005
    const val GET_NUM_OBJECTS = 0x1006
    const val GET_OBJECT_HANDLES = 0x1007
    const val GET_OBJECT_INFO = 0x1008
    const val GET_OBJECT = 0x1009
    const val GET_THUMB = 0x100A
    const val DELETE_OBJECT = 0x100B
    const val INITIATE_CAPTURE = 0x100E
    const val GET_DEVICE_PROP_DESC = 0x1014
    const val GET_DEVICE_PROP_VALUE = 0x1015
    const val SET_DEVICE_PROP_VALUE = 0x1016
    const val GET_PARTIAL_OBJECT = 0x101B

    // MTP / PTP extension used for bulk metadata
    const val MTP_GET_OBJECT_PROP_LIST = 0x9805

    // Nikon vendor operations
    const val NIKON_GET_LARGE_THUMB = 0x90C4
    const val NIKON_AF_DRIVE = 0x90C1
    const val NIKON_START_LIVE_VIEW = 0x9201
    const val NIKON_END_LIVE_VIEW = 0x9202
    const val NIKON_GET_LIVE_VIEW_IMAGE = 0x9203
    const val NIKON_CHANGE_AF_AREA = 0x9205
    const val NIKON_AF_DRIVE_CANCEL = 0x9206
    const val NIKON_INITIATE_CAPTURE_REC_IN_MEDIA = 0x9207
    const val NIKON_START_MOVIE_REC_IN_CARD = 0x920A
    const val NIKON_END_MOVIE_REC = 0x920B
    const val NIKON_CHANGE_APPLICATION_MODE = 0x9435
    const val NIKON_GET_OBJECT_SIZE = 0x9421
    const val NIKON_GET_PARTIAL_OBJECT_EX = 0x9431
    const val NIKON_GET_OBJECTS_METADATA = 0x9434
    const val NIKON_HOST_REG_PREPARE = 0x952B
    const val NIKON_HOST_REG_CONFIRM = 0x935A
    const val NIKON_GET_PARTIAL_IMAGE = 0x9530

    fun name(opcode: Int): String = when (opcode) {
        GET_DEVICE_INFO -> "GetDeviceInfo"
        OPEN_SESSION -> "OpenSession"
        CLOSE_SESSION -> "CloseSession"
        GET_STORAGE_IDS -> "GetStorageIDs"
        GET_STORAGE_INFO -> "GetStorageInfo"
        GET_OBJECT_HANDLES -> "GetObjectHandles"
        GET_OBJECT_INFO -> "GetObjectInfo"
        GET_OBJECT -> "GetObject"
        GET_THUMB -> "GetThumb"
        DELETE_OBJECT -> "DeleteObject"
        INITIATE_CAPTURE -> "InitiateCapture"
        GET_DEVICE_PROP_DESC -> "GetDevicePropDesc"
        GET_DEVICE_PROP_VALUE -> "GetDevicePropValue"
        SET_DEVICE_PROP_VALUE -> "SetDevicePropValue"
        GET_PARTIAL_OBJECT -> "GetPartialObject"
        MTP_GET_OBJECT_PROP_LIST -> "GetObjectPropList"
        NIKON_GET_LARGE_THUMB -> "NikonGetLargeThumb"
        NIKON_AF_DRIVE -> "NikonAfDrive"
        NIKON_START_LIVE_VIEW -> "NikonStartLiveView"
        NIKON_END_LIVE_VIEW -> "NikonEndLiveView"
        NIKON_GET_LIVE_VIEW_IMAGE -> "NikonGetLiveViewImage"
        NIKON_CHANGE_AF_AREA -> "NikonChangeAfArea"
        NIKON_AF_DRIVE_CANCEL -> "NikonAfDriveCancel"
        NIKON_INITIATE_CAPTURE_REC_IN_MEDIA -> "NikonInitiateCaptureRecInMedia"
        NIKON_START_MOVIE_REC_IN_CARD -> "NikonStartMovieRecInCard"
        NIKON_END_MOVIE_REC -> "NikonEndMovieRec"
        NIKON_CHANGE_APPLICATION_MODE -> "NikonChangeApplicationMode"
        NIKON_GET_OBJECT_SIZE -> "NikonGetObjectSize"
        NIKON_GET_PARTIAL_OBJECT_EX -> "NikonGetPartialObjectEx"
        NIKON_GET_OBJECTS_METADATA -> "NikonGetObjectsMetaData"
        NIKON_HOST_REG_PREPARE -> "NikonHostRegPrepare"
        NIKON_HOST_REG_CONFIRM -> "NikonHostRegConfirm"
        NIKON_GET_PARTIAL_IMAGE -> "NikonGetPartialImage"
        else -> "0x%04X".format(opcode)
    }
}

/** Standard PTP device properties and the Nikon vendor codes used by the remote-control module. */
object PtpProp {
    const val WHITE_BALANCE = 0x5005
    const val F_NUMBER = 0x5007
    const val FOCUS_MODE = 0x500A
    const val EXPOSURE_TIME = 0x500D
    const val EXPOSURE_PROGRAM_MODE = 0x500E
    const val EXPOSURE_INDEX = 0x500F
    const val EXPOSURE_BIAS_COMPENSATION = 0x5010
    const val STILL_CAPTURE_MODE = 0x5013

    /** Nikon vendor shutter speed: u32 packed fraction (high u16 numerator, low u16 denominator). */
    const val NIKON_SHUTTER_SPEED = 0xD100
    const val NIKON_LIVE_VIEW_STATUS = 0xD1A2
    const val NIKON_LIVE_VIEW_SELECTOR = 0xD1A6
}

object PtpRc {
    const val OK = 0x2001
    const val GENERAL_ERROR = 0x2002
    const val SESSION_NOT_OPEN = 0x2003
    const val INVALID_TRANSACTION_ID = 0x2004
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val PARAMETER_NOT_SUPPORTED = 0x2006
    const val INCOMPLETE_TRANSFER = 0x2007
    const val INVALID_STORAGE_ID = 0x2008
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val DEVICE_PROP_NOT_SUPPORTED = 0x200A
    const val INVALID_OBJECT_FORMAT = 0x200B
    const val STORE_FULL = 0x200C
    const val OBJECT_WRITE_PROTECTED = 0x200D
    const val STORE_READ_ONLY = 0x200E
    const val ACCESS_DENIED = 0x200F
    const val NO_THUMBNAIL_PRESENT = 0x2010
    const val SESSION_ALREADY_OPEN = 0x201E
    const val TRANSACTION_CANCELLED = 0x201F
    const val STORE_NOT_AVAILABLE = 0x2013
    const val INVALID_DEVICE_PROP_VALUE = 0x201C
    const val DEVICE_BUSY = 0x2019
    const val NIKON_OUT_OF_FOCUS = 0xA002
    const val NIKON_INVALID_STATUS = 0xA004
    const val NIKON_NOT_LIVE_VIEW = 0xA00B

    fun describe(code: Int): String = when (code) {
        OK -> "OK"
        GENERAL_ERROR -> "常规错误"
        SESSION_NOT_OPEN -> "会话未打开"
        INVALID_TRANSACTION_ID -> "事务编号无效"
        OPERATION_NOT_SUPPORTED -> "相机不支持该操作"
        PARAMETER_NOT_SUPPORTED -> "参数不被支持"
        INCOMPLETE_TRANSFER -> "传输不完整"
        INVALID_STORAGE_ID -> "存储卡无效"
        INVALID_OBJECT_HANDLE -> "文件句柄无效"
        ACCESS_DENIED -> "访问被拒绝（可能尚未配对或连接模式受限）"
        NO_THUMBNAIL_PRESENT -> "没有缩略图"
        STORE_NOT_AVAILABLE -> "存储卡不可用（未插卡或尚未就绪）"
        DEVICE_BUSY -> "相机忙"
        SESSION_ALREADY_OPEN -> "会话已打开"
        TRANSACTION_CANCELLED -> "事务被取消"
        INVALID_DEVICE_PROP_VALUE -> "参数值不被相机接受"
        NIKON_OUT_OF_FOCUS -> "相机未能合焦"
        NIKON_INVALID_STATUS -> "相机当前状态不允许该操作"
        NIKON_NOT_LIVE_VIEW -> "相机尚未进入实时取景"
        else -> "相机错误 0x%04X".format(code)
    }
}

object PtpFormat {
    const val ASSOCIATION = 0x3001
    const val ASSOCIATION_GENERIC = 0x3000
    const val JPEG = 0x3801
    const val NEF = 0xB103
    const val MOV = 0x300D
    const val MP4 = 0x300C
    const val HEIF = 0x380D

    fun isAssociation(code: Int): Boolean = code == ASSOCIATION || code == ASSOCIATION_GENERIC
}

object MtpProp {
    const val PROTECTION_STATUS = 0xDC03
    const val OBJECT_SIZE = 0xDC04
    const val OBJECT_FILE_NAME = 0xDC07
    const val DATE_CREATED = 0xDC08
    const val DATE_MODIFIED = 0xDC09
    const val PARENT_OBJECT = 0xDC0B
    const val OBJECT_FORMAT = 0xDC02
    const val STORAGE_ID = 0xDC01
    const val ALL = 0xFFFFFFFFL
}
