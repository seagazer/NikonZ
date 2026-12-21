package com.nikonst.app.protocol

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
    const val GET_DEVICE_PROP_DESC = 0x1014
    const val GET_DEVICE_PROP_VALUE = 0x1015
    const val SET_DEVICE_PROP_VALUE = 0x1016
    const val GET_PARTIAL_OBJECT = 0x101B

    // MTP / PTP extension used for bulk metadata
    const val MTP_GET_OBJECT_PROP_LIST = 0x9805

    // Nikon vendor operations
    const val NIKON_GET_LARGE_THUMB = 0x90C4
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
        GET_DEVICE_PROP_DESC -> "GetDevicePropDesc"
        GET_DEVICE_PROP_VALUE -> "GetDevicePropValue"
        SET_DEVICE_PROP_VALUE -> "SetDevicePropValue"
        GET_PARTIAL_OBJECT -> "GetPartialObject"
        MTP_GET_OBJECT_PROP_LIST -> "GetObjectPropList"
        NIKON_GET_LARGE_THUMB -> "NikonGetLargeThumb"
        NIKON_GET_OBJECT_SIZE -> "NikonGetObjectSize"
        NIKON_GET_PARTIAL_OBJECT_EX -> "NikonGetPartialObjectEx"
        NIKON_GET_OBJECTS_METADATA -> "NikonGetObjectsMetaData"
        NIKON_HOST_REG_PREPARE -> "NikonHostRegPrepare"
        NIKON_HOST_REG_CONFIRM -> "NikonHostRegConfirm"
        NIKON_GET_PARTIAL_IMAGE -> "NikonGetPartialImage"
        else -> "0x%04X".format(opcode)
    }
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
    const val DEVICE_BUSY = 0x2019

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
