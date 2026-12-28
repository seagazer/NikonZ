package com.seagazer.nikz.protocol

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * In-memory PTP/USB camera speaking PIMA 15740 bulk containers over a fake [PtpUsbPipe]. Defaults mirror
 * the Nikon Z 6_2 V1.50 USB interface reported by gphoto (no 0x9805 GetObjectPropList; standard object
 * info, 0x90C4 large thumbnail, 0x101B partial reads, 0x9431/0x9434/0x9421 vendor reads; no host pairing).
 */
class MockUsbPtpCamera(
    val model: String = "Z 6_2",
    val manufacturer: String = "Nikon Corporation",
    val deviceVersion: String = "V1.50",
    val serial: String = "00000000000000000000000006066971",
    var propListSupported: Boolean = false,
    var standardPartialEnabled: Boolean = true,
    var inChunkSize: Int = 4096,
    var failNextDataAfter: Int = -1,
) : PtpUsbPipe {

    data class Obj(
        val handle: Long,
        val formatCode: Int,
        val fileName: String,
        val data: ByteArray,
        val captureDate: String,
        val thumb: ByteArray,
        val largeThumb: ByteArray? = null,
    )

    val objects = mutableListOf<Obj>()
    val dirHandle = 0x11004000L
    val storageId = 0x00010001L
    val opLog = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val txIdLog = java.util.concurrent.CopyOnWriteArrayList<Int>()

    @Volatile var sessionOpen = false
    @Volatile var forceNextSessionAlreadyOpen = false
    @Volatile var closeSessionCount = 0
    @Volatile var detached = false
    @Volatile var totalBytesIn = 0L
    @Volatile var maxOutContainer = 0

    private val lock = Any()
    private val inbound = ArrayDeque<ByteArray>()
    private var pendingDisconnect = false

    // ---- remote control mock state ----
    val props = LinkedHashMap<Int, MockNikonCamera.MockProp>()
    @Volatile var liveViewOn = false
    @Volatile var liveViewRequests = 0
    @Volatile var lastAfArea: Pair<Int, Int>? = null
    @Volatile var afDriveCount = 0
    @Volatile var captures = 0
    @Volatile var movieRecording = false
    private var pendingDataOut: Triple<Int, Int, List<Long>>? = null

    init {
        props[PtpProp.EXPOSURE_PROGRAM_MODE] = MockNikonCamera.MockProp(PtpProp.EXPOSURE_PROGRAM_MODE, PtpDataTypes.UINT16, true, 3, values = listOf(1, 2, 3, 4, 0x8010))
        props[PtpProp.EXPOSURE_TIME] = MockNikonCamera.MockProp(PtpProp.EXPOSURE_TIME, PtpDataTypes.UINT32, true, 80, values = ShutterValues.stopsRaw())
        props[PtpProp.F_NUMBER] = MockNikonCamera.MockProp(PtpProp.F_NUMBER, PtpDataTypes.UINT16, true, 400, values = listOf(140, 200, 280, 400, 560, 800, 1100, 1600, 2200))
        props[PtpProp.EXPOSURE_INDEX] = MockNikonCamera.MockProp(PtpProp.EXPOSURE_INDEX, PtpDataTypes.UINT16, true, 800, values = listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200, 0xFFFF))
        props[PtpProp.EXPOSURE_BIAS_COMPENSATION] = MockNikonCamera.MockProp(
            PtpProp.EXPOSURE_BIAS_COMPENSATION, PtpDataTypes.INT16, true, 0,
            values = listOf(-3000, -2000, -1667, -1333, -1000, -667, -333, 0, 333, 667, 1000, 1333, 1667, 2000, 3000),
        )
        props[PtpProp.WHITE_BALANCE] = MockNikonCamera.MockProp(PtpProp.WHITE_BALANCE, PtpDataTypes.UINT16, true, 2, values = listOf(1, 2, 4, 5, 6, 7, 0x8010, 0x8011, 0x8012))
        props[PtpProp.NIKON_SHUTTER_SPEED] = MockNikonCamera.MockProp(
            PtpProp.NIKON_SHUTTER_SPEED, PtpDataTypes.UINT32, true,
            ShutterValues.packNikon(80) ?: 0x0001_007DL,
        )
    }

    fun propCurrent(code: Int): Long? = props[code]?.current

    fun addJpeg(index: Int, size: Int = 180_000, captureDate: String = "20261220T103000"): Obj {
        val handle = 0x29000000L + index
        val obj = Obj(
            handle = handle,
            formatCode = PtpFormat.JPEG,
            fileName = String.format("DSC_%04d.JPG", index),
            data = MockNikonCamera.fakeJpeg(size, "jpg-$index"),
            captureDate = captureDate,
            thumb = MockNikonCamera.fakeJpeg(9000, "thumb-$index"),
            largeThumb = MockNikonCamera.fakeJpeg(40_000, "large-$index"),
        )
        objects.add(obj)
        return obj
    }

    fun addNef(index: Int, size: Int = 260_000, captureDate: String = "20261219T154500"): Obj {
        val handle = 0x09000000L + index
        val preview = MockNikonCamera.fakeJpeg(60_000, "nef-preview-$index")
        val obj = Obj(
            handle = handle,
            formatCode = PtpFormat.NEF,
            fileName = String.format("DSC_%04d.NEF", index),
            data = MockNikonCamera.buildTiffWithEmbeddedPreview(maxOf(size, 1024 + preview.size + 256), preview),
            captureDate = captureDate,
            thumb = MockNikonCamera.fakeJpeg(8000, "nef-thumb"),
            largeThumb = MockNikonCamera.fakeJpeg(38_000, "nef-large"),
        )
        objects.add(obj)
        return obj
    }

    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (detached) throw IOException("device detached")
        maxOutContainer = maxOf(maxOutContainer, length)
        if (length < PtpUsb.HEADER_SIZE) throw IOException("short container")
        val totalLen = Le.u32(buffer, offset)
        if (totalLen != length.toLong()) throw IOException("container length mismatch $totalLen != $length")
        val type = Le.u16(buffer, offset + 4)
        val code = Le.u16(buffer, offset + 6)
        val txId = Le.u32i(buffer, offset + 8)
        synchronized(lock) {
            when (type) {
                PtpUsb.CONTAINER_COMMAND -> {
                    val params = ArrayList<Long>()
                    var p = offset + 12
                    while (p + 4 <= offset + length) {
                        params.add(Le.u32(buffer, p))
                        p += 4
                    }
                    opLog.add(code)
                    txIdLog.add(txId)
                    if (code == PtpOp.SET_DEVICE_PROP_VALUE) {
                        // Data-out transaction: the Data container with the value follows before any response.
                        pendingDataOut = Triple(code, txId, params)
                    } else {
                        handleCommand(code, txId, params)
                    }
                }
                PtpUsb.CONTAINER_DATA -> {
                    val pending = pendingDataOut
                    if (pending == null || pending.first != code || pending.second != txId) {
                        throw IOException("unexpected data container code=$code tx=$txId")
                    }
                    pendingDataOut = null
                    val payload = buffer.copyOfRange(offset + PtpUsb.HEADER_SIZE, offset + length)
                    handleCommand(code, txId, pending.third, payload)
                }
                else -> throw IOException("unexpected container type $type")
            }
        }
        return length
    }

    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        synchronized(lock) {
            if (detached) throw IOException("device detached")
            val head = inbound.firstOrNull()
            if (head == null) {
                if (pendingDisconnect) {
                    pendingDisconnect = false
                    throw IOException("USB disconnected mid-transfer")
                }
                return -1
            }
            val n = minOf(length, inChunkSize, head.size)
            System.arraycopy(head, 0, buffer, offset, n)
            if (n == head.size) inbound.removeFirst() else inbound[0] = head.copyOfRange(n, head.size)
            totalBytesIn += n
            return n
        }
    }

    override fun close() {
        // Simulate the camera dropping its session when the USB pipe is closed without CloseSession only if needed.
    }

    private fun handleCommand(opcode: Int, txId: Int, params: List<Long>, dataOut: ByteArray? = null) {
        when (opcode) {
            PtpOp.OPEN_SESSION -> {
                if (sessionOpen || forceNextSessionAlreadyOpen) {
                    forceNextSessionAlreadyOpen = false
                    enqueueResponse(txId, PtpRc.SESSION_ALREADY_OPEN)
                } else {
                    sessionOpen = true
                    enqueueResponse(txId, PtpRc.OK)
                }
                return
            }
            PtpOp.CLOSE_SESSION -> {
                sessionOpen = false
                closeSessionCount++
                enqueueResponse(txId, PtpRc.OK)
                return
            }
        }
        if (!sessionOpen) {
            enqueueResponse(txId, PtpRc.SESSION_NOT_OPEN)
            return
        }
        when (opcode) {
            PtpOp.GET_DEVICE_INFO -> enqueueData(opcode, txId, deviceInfoDataset())
            PtpOp.GET_STORAGE_IDS -> enqueueData(opcode, txId, u32Array(listOf(storageId)))
            PtpOp.GET_OBJECT_HANDLES -> {
                val assoc = params.getOrElse(2) { 0L }
                val handles = if (assoc == dirHandle) objects.map { it.handle } else listOf(dirHandle) + objects.map { it.handle }
                enqueueData(opcode, txId, u32Array(handles))
            }
            PtpOp.GET_OBJECT_INFO -> {
                val handle = params.getOrElse(0) { 0L }
                if (handle == dirHandle) {
                    enqueueData(opcode, txId, objectInfoDataset(null))
                } else {
                    val obj = objects.firstOrNull { it.handle == handle }
                    if (obj == null) enqueueResponse(txId, PtpRc.INVALID_OBJECT_HANDLE) else enqueueData(opcode, txId, objectInfoDataset(obj))
                }
            }
            PtpOp.MTP_GET_OBJECT_PROP_LIST -> {
                if (propListSupported) enqueueData(opcode, txId, propListDataset()) else enqueueResponse(txId, PtpRc.OPERATION_NOT_SUPPORTED)
            }
            PtpOp.GET_THUMB -> {
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0L } }
                if (obj == null) enqueueResponse(txId, PtpRc.INVALID_OBJECT_HANDLE) else enqueueData(opcode, txId, obj.thumb)
            }
            PtpOp.NIKON_GET_LARGE_THUMB -> {
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0L } }
                val thumb = obj?.largeThumb
                if (thumb == null) enqueueResponse(txId, PtpRc.OPERATION_NOT_SUPPORTED) else enqueueData(opcode, txId, thumb)
            }
            PtpOp.GET_PARTIAL_OBJECT -> {
                if (!standardPartialEnabled) {
                    enqueueResponse(txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0L } }
                if (obj == null) {
                    enqueueResponse(txId, PtpRc.INVALID_OBJECT_HANDLE)
                    return
                }
                val offset = params.getOrElse(1) { 0L }
                val reqLen = params.getOrElse(2) { 0L }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                enqueueData(opcode, txId, slice(obj.data, offset, reqLen))
            }
            PtpOp.GET_OBJECT -> {
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0L } }
                if (obj == null) enqueueResponse(txId, PtpRc.INVALID_OBJECT_HANDLE) else enqueueData(opcode, txId, obj.data)
            }
            PtpOp.NIKON_GET_PARTIAL_OBJECT_EX -> {
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0L } }
                if (obj == null) {
                    enqueueResponse(txId, PtpRc.INVALID_OBJECT_HANDLE)
                    return
                }
                val offset = params.getOrElse(1) { 0L } or (params.getOrElse(2) { 0L } shl 32)
                val reqLen = (params.getOrElse(3) { 0L } or (params.getOrElse(4) { 0L } shl 32))
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                enqueueData(opcode, txId, slice(obj.data, offset, reqLen))
            }
            PtpOp.NIKON_GET_OBJECTS_METADATA -> enqueueData(opcode, txId, directMetaDataset())
            PtpOp.NIKON_GET_OBJECT_SIZE -> {
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0L } }
                if (obj == null) enqueueResponse(txId, PtpRc.INVALID_OBJECT_HANDLE) else {
                    val out = ByteArray(8)
                    Le.put64(out, 0, obj.data.size.toLong())
                    enqueueData(opcode, txId, out)
                }
            }
            PtpOp.NIKON_HOST_REG_PREPARE, PtpOp.NIKON_HOST_REG_CONFIRM -> enqueueResponse(txId, PtpRc.OPERATION_NOT_SUPPORTED)
            // ---- remote control ----
            PtpOp.GET_DEVICE_PROP_DESC, PtpOp.GET_DEVICE_PROP_VALUE, PtpOp.SET_DEVICE_PROP_VALUE -> {
                val code = params.getOrElse(0) { 0L }.toInt()
                val prop = props[code]
                when {
                    prop == null -> enqueueResponse(txId, PtpRc.DEVICE_PROP_NOT_SUPPORTED)
                    opcode == PtpOp.GET_DEVICE_PROP_DESC -> enqueueData(opcode, txId, propDescDataset(prop))
                    opcode == PtpOp.GET_DEVICE_PROP_VALUE -> {
                        val bytes = DevicePropDesc.encodeScalar(prop.current, prop.type)
                        if (bytes == null) enqueueResponse(txId, PtpRc.DEVICE_PROP_NOT_SUPPORTED) else enqueueData(opcode, txId, bytes)
                    }
                    else -> enqueueResponse(txId, if (dataOut == null) PtpRc.INVALID_DEVICE_PROP_VALUE else setMockProp(prop, dataOut))
                }
            }
            PtpOp.INITIATE_CAPTURE -> {
                addCapturedObject()
                enqueueResponse(txId, PtpRc.OK)
            }
            PtpOp.NIKON_AF_DRIVE -> {
                afDriveCount++
                enqueueResponse(txId, PtpRc.OK)
            }
            PtpOp.NIKON_AF_DRIVE_CANCEL -> enqueueResponse(txId, PtpRc.OK)
            PtpOp.NIKON_START_LIVE_VIEW -> {
                liveViewOn = true
                enqueueResponse(txId, PtpRc.OK)
            }
            PtpOp.NIKON_END_LIVE_VIEW -> {
                liveViewOn = false
                enqueueResponse(txId, PtpRc.OK)
            }
            PtpOp.NIKON_GET_LIVE_VIEW_IMAGE -> {
                if (!liveViewOn) {
                    enqueueResponse(txId, PtpRc.NIKON_NOT_LIVE_VIEW)
                } else {
                    liveViewRequests++
                    enqueueData(opcode, txId, liveViewDataset())
                }
            }
            PtpOp.NIKON_CHANGE_AF_AREA -> {
                if (params.size < 2) enqueueResponse(txId, PtpRc.PARAMETER_NOT_SUPPORTED) else {
                    lastAfArea = params[0].toInt() to params[1].toInt()
                    enqueueResponse(txId, PtpRc.OK)
                }
            }
            PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA -> {
                if (params.isEmpty()) enqueueResponse(txId, PtpRc.PARAMETER_NOT_SUPPORTED) else {
                    addCapturedObject()
                    enqueueResponse(txId, PtpRc.OK)
                }
            }
            PtpOp.NIKON_START_MOVIE_REC_IN_CARD -> {
                movieRecording = true
                enqueueResponse(txId, PtpRc.OK)
            }
            PtpOp.NIKON_END_MOVIE_REC -> {
                movieRecording = false
                enqueueResponse(txId, PtpRc.OK)
            }
            PtpOp.NIKON_CHANGE_APPLICATION_MODE -> enqueueResponse(txId, PtpRc.OK)
            else -> enqueueResponse(txId, PtpRc.OPERATION_NOT_SUPPORTED)
        }
    }

    private fun propDescDataset(p: MockNikonCamera.MockProp): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le16(p.code))
        out.write(le16(p.type))
        out.write(if (p.writable) 1 else 0)
        val factory = p.values.firstOrNull() ?: p.current
        out.write(DevicePropDesc.encodeScalar(factory, p.type) ?: ByteArray(0))
        out.write(DevicePropDesc.encodeScalar(p.current, p.type) ?: ByteArray(0))
        when {
            p.values.isNotEmpty() -> {
                out.write(2)
                out.write(le16(p.values.size))
                for (v in p.values) out.write(DevicePropDesc.encodeScalar(v, p.type) ?: ByteArray(0))
            }
            p.min != null && p.max != null && p.step != null -> {
                out.write(1)
                out.write(DevicePropDesc.encodeScalar(p.min, p.type) ?: ByteArray(0))
                out.write(DevicePropDesc.encodeScalar(p.max, p.type) ?: ByteArray(0))
                out.write(DevicePropDesc.encodeScalar(p.step, p.type) ?: ByteArray(0))
            }
            else -> out.write(0)
        }
        return out.toByteArray()
    }

    private fun setMockProp(prop: MockNikonCamera.MockProp, data: ByteArray): Int {
        if (!prop.writable) return PtpRc.ACCESS_DENIED
        // Like a real body: writing a slot the current shooting mode auto-controls answers 0x200F.
        val programMode = props[PtpProp.EXPOSURE_PROGRAM_MODE]?.current
        if (ExposureModeRules.lockReason(prop.code, programMode) != null) return PtpRc.ACCESS_DENIED
        val value = DevicePropDesc.scalarAt(data, 0, prop.type) ?: return PtpRc.INVALID_DEVICE_PROP_VALUE
        if (prop.values.isNotEmpty() && value !in prop.values) return PtpRc.INVALID_DEVICE_PROP_VALUE
        when (prop.code) {
            PtpProp.EXPOSURE_TIME -> {
                val packed = ShutterValues.packNikon(value) ?: return PtpRc.INVALID_DEVICE_PROP_VALUE
                prop.current = value
                props[PtpProp.NIKON_SHUTTER_SPEED]?.current = packed
            }
            PtpProp.NIKON_SHUTTER_SPEED -> {
                val seconds = ShutterValues.parseNikonPacked(value) ?: return PtpRc.INVALID_DEVICE_PROP_VALUE
                prop.current = value
                props[PtpProp.EXPOSURE_TIME]?.current = ShutterValues.matchStd(seconds)
            }
            else -> prop.current = value
        }
        return PtpRc.OK
    }

    private fun addCapturedObject() {
        captures++
        val next = (objects.filter { (it.handle ushr 24) == 0x29L }.maxOfOrNull { (it.handle and 0xFFFF).toInt() } ?: 0) + 1
        objects.add(
            Obj(
                handle = 0x29000000L + next,
                formatCode = PtpFormat.JPEG,
                fileName = String.format("DSC_%04d.JPG", next),
                data = MockNikonCamera.fakeJpeg(64_000, "capture-$next"),
                captureDate = "20261222T120000",
                thumb = MockNikonCamera.fakeJpeg(9_000, "capture-thumb-$next"),
                largeThumb = MockNikonCamera.fakeJpeg(48_000, "capture-large-$next"),
            )
        )
    }

    private fun liveViewDataset(): ByteArray {
        val jpeg = MockNikonCamera.fakeJpeg(24_000, "liveview-$liveViewRequests")
        val header = ByteArray(512)
        fun be16(off: Int, v: Int) {
            header[off] = ((v ushr 8) and 0xFF).toByte()
            header[off + 1] = (v and 0xFF).toByte()
        }
        fun be32(off: Int, v: Int) {
            header[off] = ((v ushr 24) and 0xFF).toByte()
            header[off + 1] = ((v ushr 16) and 0xFF).toByte()
            header[off + 2] = ((v ushr 8) and 0xFF).toByte()
            header[off + 3] = (v and 0xFF).toByte()
        }
        be16(0, 1); be16(2, 0)
        be32(8, 512); be32(12, jpeg.size)
        be16(16, 4000); be16(18, 3000)
        be16(20, 4000); be16(22, 3000); be16(24, 2000); be16(26, 1500)
        be16(28, 1024); be16(30, 768)
        lastAfArea?.let { (ax, ay) ->
            header[42] = 2
            header[43] = 0
            header[44] = 1
            header[45] = 0
            header[46] = 0
            be16(48, 300); be16(50, 240); be16(52, ax); be16(54, ay)
        }
        return header + jpeg
    }

    private fun enqueueResponse(txId: Int, code: Int, params: List<Long> = emptyList()) {
        val out = ByteArrayOutputStream()
        val length = 12 + params.size * 4
        val header = ByteArray(length)
        Le.put32(header, 0, length.toLong())
        Le.put16(header, 4, PtpUsb.CONTAINER_RESPONSE)
        Le.put16(header, 6, code)
        Le.put32(header, 8, txId)
        params.forEachIndexed { i, v -> Le.put32(header, 12 + i * 4, v) }
        out.write(header)
        inbound.add(out.toByteArray())
    }

    private fun enqueueData(opcode: Int, txId: Int, data: ByteArray, responseParams: List<Long> = emptyList()) {
        val header = ByteArray(12)
        Le.put32(header, 0, 12L + data.size)
        Le.put16(header, 4, PtpUsb.CONTAINER_DATA)
        Le.put16(header, 6, opcode)
        Le.put32(header, 8, txId)
        val dropAfter = failNextDataAfter
        failNextDataAfter = -1
        if (dropAfter >= 0 && dropAfter < data.size) {
            // Emit a data container that declares the full length but drops the pipe after dropAfter payload bytes.
            // No response follows: the transfer is severed mid-container.
            inbound.add(header + data.copyOfRange(0, dropAfter))
            pendingDisconnect = true
            return
        }
        inbound.add(header + data)
        enqueueResponse(txId, PtpRc.OK, responseParams)
    }

    private fun slice(data: ByteArray, offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= data.size || length <= 0) return ByteArray(0)
        val start = offset.toInt()
        val end = minOf(data.size, start + length)
        return data.copyOfRange(start, end)
    }

    private fun deviceInfoDataset(): ByteArray {
        val ops = setOf(
            PtpOp.GET_DEVICE_INFO, PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION, PtpOp.GET_STORAGE_IDS,
            PtpOp.GET_STORAGE_INFO, PtpOp.GET_NUM_OBJECTS, PtpOp.GET_OBJECT_HANDLES, PtpOp.GET_OBJECT_INFO,
            PtpOp.GET_OBJECT, PtpOp.GET_THUMB, PtpOp.GET_PARTIAL_OBJECT, PtpOp.NIKON_GET_LARGE_THUMB,
            PtpOp.NIKON_GET_OBJECT_SIZE, PtpOp.NIKON_GET_PARTIAL_OBJECT_EX, PtpOp.NIKON_GET_OBJECTS_METADATA,
            PtpOp.NIKON_GET_PARTIAL_IMAGE,
            PtpOp.GET_DEVICE_PROP_DESC, PtpOp.GET_DEVICE_PROP_VALUE, PtpOp.SET_DEVICE_PROP_VALUE,
            PtpOp.INITIATE_CAPTURE, PtpOp.NIKON_AF_DRIVE, PtpOp.NIKON_AF_DRIVE_CANCEL,
            PtpOp.NIKON_START_LIVE_VIEW, PtpOp.NIKON_END_LIVE_VIEW, PtpOp.NIKON_GET_LIVE_VIEW_IMAGE,
            PtpOp.NIKON_CHANGE_AF_AREA, PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA,
            PtpOp.NIKON_START_MOVIE_REC_IN_CARD, PtpOp.NIKON_END_MOVIE_REC,
            PtpOp.NIKON_CHANGE_APPLICATION_MODE,
        ).let { if (propListSupported) it + PtpOp.MTP_GET_OBJECT_PROP_LIST else it }
        val out = ByteArrayOutputStream()
        out.write(le16(100))
        out.write(le32(0x00000006))
        out.write(le16(110))
        out.write(buildPtpString("microsoft.com: 1.0"))
        out.write(le16(0))
        fun u16Array(values: Collection<Int>) {
            out.write(le32(values.size.toLong()))
            values.forEach { out.write(le16(it)) }
        }
        u16Array(ops)
        u16Array(listOf(0x4002, 0x4006, 0x4008, 0x400D))
        u16Array(listOf(0x5001, 0x5005, 0x5007, 0x500D, 0x500E, 0x500F, 0x5010, 0x5013))
        u16Array(emptyList())
        u16Array(listOf(PtpFormat.JPEG, PtpFormat.NEF))
        out.write(buildPtpString(manufacturer))
        out.write(buildPtpString(model))
        out.write(buildPtpString(deviceVersion))
        out.write(buildPtpString(serial))
        return out.toByteArray()
    }

    private fun objectInfoDataset(obj: Obj?): ByteArray {
        val dir = obj == null
        val out = ByteArrayOutputStream()
        out.write(le32(storageId))
        out.write(le16(if (dir) PtpFormat.ASSOCIATION else obj!!.formatCode))
        out.write(le16(0))
        out.write(le32(if (dir) 0L else obj!!.data.size.toLong()))
        out.write(le16(if (dir) 0 else PtpFormat.JPEG))
        out.write(le32(if (dir) 0 else obj!!.thumb.size.toLong()))
        out.write(le32(if (dir) 0 else 160L))
        out.write(le32(if (dir) 0 else 120L))
        out.write(le32(0))
        out.write(le32(0))
        out.write(le32(24))
        out.write(le32(if (dir) 0L else dirHandle))
        out.write(le16(if (dir) 1 else 0))
        out.write(le32(0))
        out.write(le32(if (dir) 1L else (obj!!.handle and 0xFFFF)))
        out.write(buildPtpString(if (dir) "DCIM" else obj!!.fileName))
        out.write(buildPtpString(if (dir) "20261220T103000" else obj!!.captureDate))
        out.write(buildPtpString(if (dir) "20261220T103000" else obj!!.captureDate))
        out.write(buildPtpString(""))
        return out.toByteArray()
    }

    private fun propListDataset(): ByteArray {
        val out = ByteArrayOutputStream()
        fun entry(handle: Long, prop: Int, type: Int, writeValue: () -> Unit) {
            out.write(le32(handle))
            out.write(le16(prop))
            out.write(le16(type))
            writeValue()
        }
        for (obj in objects) {
            entry(obj.handle, MtpProp.OBJECT_FORMAT, 0x0004) { out.write(le16(obj.formatCode)) }
            entry(obj.handle, MtpProp.OBJECT_SIZE, 0x0006) { out.write(le32(obj.data.size.toLong())) }
            entry(obj.handle, MtpProp.OBJECT_FILE_NAME, 0xFFFF) { out.write(buildPtpString(obj.fileName)) }
            entry(obj.handle, MtpProp.DATE_CREATED, 0xFFFF) { out.write(buildPtpString(obj.captureDate)) }
        }
        return out.toByteArray()
    }

    private fun directMetaDataset(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le32(1))
        out.write(le32(objects.size.toLong()))
        for (obj in objects) {
            val date = obj.captureDate
            val entry = ByteArray(16)
            Le.put32(entry, 0, obj.handle)
            Le.put32(entry, 4, obj.data.size.toLong())
            entry[8] = 0
            entry[9] = date.substring(13, 15).toInt().toByte()
            entry[10] = date.substring(11, 13).toInt().toByte()
            entry[11] = date.substring(9, 11).toInt().toByte()
            entry[12] = date.substring(6, 8).toInt().toByte()
            entry[13] = date.substring(4, 6).toInt().toByte()
            Le.put16(entry, 14, date.substring(0, 4).toInt())
            out.write(entry)
        }
        return out.toByteArray()
    }

    private fun u32Array(values: List<Long>): ByteArray {
        val out = ByteArray(4 + values.size * 4)
        Le.put32(out, 0, values.size.toLong())
        values.forEachIndexed { i, v -> Le.put32(out, 4 + i * 4, v) }
        return out
    }

    private fun buildPtpString(text: String): ByteArray {
        val chars = text + "\u0000"
        val out = ByteArray(1 + chars.length * 2)
        out[0] = (chars.length and 0xFF).toByte()
        System.arraycopy(chars.toByteArray(StandardCharsets.UTF_16LE), 0, out, 1, chars.length * 2)
        return out
    }

    private fun le16(v: Int) = ByteArray(2).also { Le.put16(it, 0, v) }
    private fun le32(v: Int) = le32(v.toLong())
    private fun le32(v: Long) = ByteArray(4).also { Le.put32(it, 0, v) }
}
