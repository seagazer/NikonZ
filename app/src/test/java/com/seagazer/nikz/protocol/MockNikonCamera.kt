package com.seagazer.nikz.protocol

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * In-process mock Nikon camera speaking PTP/IP. It emulates both the standard object model
 * and the locked "Connect to PC" STA direct-read path, plus host pairing and fault injection.
 */
class MockNikonCamera(
    val cameraName: String = "NIKON Z 8 MOCK",
    val model: String = "Z 8",
    val manufacturer: String = "Nikon Corporation",
    val directMode: Boolean = false,
    val bulkPropsEnabled: Boolean = true,
    val propListHasCountPrefix: Boolean = false,
    val pairingMode: PairingMode = PairingMode.DISABLED,
    val pairingCode: String = "4821",
    val generatedPreviewFor: Long? = null,
    val clampRangeTo: Int? = null,
    val rejectRangesOver: Int? = null,
    val standardPartialEnabled: Boolean = true,
    val standardNikonExEnabled: Boolean = false,
    val advertisedOperations: Set<Int>? = null,
    val liveViewSupported: Boolean = true,
    val captureMediaSupported: Boolean = true,
    val captureSingleParamOnly: Boolean = false,
    val movieSupported: Boolean = true,
) : Closeable {

    enum class PairingMode { DISABLED, DIGITS, TEXT }

    data class MockProp(
        val code: Int,
        val type: Int,
        val writable: Boolean,
        var current: Long,
        val values: List<Long> = emptyList(),
        val min: Long? = null,
        val max: Long? = null,
        val step: Long? = null,
    )

    data class Obj(
        val handle: Long,
        val formatCode: Int,
        val fileName: String,
        val data: ByteArray,
        val captureDate: String,
        val thumb: ByteArray,
        val largeThumb: ByteArray? = null,
        val generatedPreview: ByteArray? = null,
    )

    val objects: MutableList<Obj> = mutableListOf()
    val dirHandle: Long = 0x11004000L
    val storageId: Long = 0x00010001L

    // ---- remote control mock state ----
    val props = LinkedHashMap<Int, MockProp>()
    val commands = CopyOnWriteArrayList<Int>()
    @Volatile var liveViewOn = false
    @Volatile var liveViewRequests = 0
    @Volatile var lastAfArea: Pair<Int, Int>? = null
    @Volatile var afDriveCount = 0
    @Volatile var captures = 0
    @Volatile var movieRecording = false
    @Volatile var applicationMode = 0

    init {
        props[PtpProp.EXPOSURE_PROGRAM_MODE] = MockProp(PtpProp.EXPOSURE_PROGRAM_MODE, PtpDataTypes.UINT16, true, 3, values = listOf(1, 2, 3, 4, 0x8010))
        props[PtpProp.EXPOSURE_TIME] = MockProp(PtpProp.EXPOSURE_TIME, PtpDataTypes.UINT32, true, 80, values = ShutterValues.stopsRaw())
        props[PtpProp.F_NUMBER] = MockProp(PtpProp.F_NUMBER, PtpDataTypes.UINT16, true, 400, values = listOf(140, 200, 280, 400, 560, 800, 1100, 1600, 2200))
        props[PtpProp.EXPOSURE_INDEX] = MockProp(PtpProp.EXPOSURE_INDEX, PtpDataTypes.UINT16, true, 800, values = listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200, 0xFFFF))
        props[PtpProp.EXPOSURE_BIAS_COMPENSATION] = MockProp(
            PtpProp.EXPOSURE_BIAS_COMPENSATION, PtpDataTypes.INT16, true, 0,
            values = listOf(-3000, -2000, -1667, -1333, -1000, -667, -333, 0, 333, 667, 1000, 1333, 1667, 2000, 3000),
        )
        props[PtpProp.WHITE_BALANCE] = MockProp(PtpProp.WHITE_BALANCE, PtpDataTypes.UINT16, true, 2, values = listOf(1, 2, 4, 5, 6, 7, 0x8010, 0x8011, 0x8012))
        props[PtpProp.NIKON_SHUTTER_SPEED] = MockProp(
            PtpProp.NIKON_SHUTTER_SPEED, PtpDataTypes.UINT32, true,
            ShutterValues.packNikon(80) ?: 0x0001_007DL,
        )
    }

    fun propCurrent(code: Int): Long? = props[code]?.current

    @Volatile var pairedGuid: ByteArray? = null
        private set

    /** If >= 0, the next GetObject call drops the command connection after this many payload bytes. */
    val failNextGetObjectAfter = AtomicLong(-1)

    /** If >= 0, the next large (>=512 KiB) ranged read drops the command connection after this many bytes. */
    val failNextLargeRangeAfter = AtomicLong(-1)

    @Volatile var closed = false
        private set

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    private val connections = ConcurrentHashMap<Int, Conn>()
    private val allSockets = CopyOnWriteArrayList<Socket>()
    private val nextConnId = java.util.concurrent.atomic.AtomicInteger(100)

    private class Conn(val id: Int, val guid: ByteArray, var paired: Boolean) {
        @Volatile var cmdSocket: Socket? = null
        @Volatile var evtSocket: Socket? = null
        @Volatile var evtOut: OutputStream? = null
        @Volatile var evtLock: Any = Any()
        @Volatile var cmdOut: OutputStream? = null
        @Volatile var cmdLock: Any = Any()
        @Volatile var pendingPair = false
    }

    fun addJpeg(index: Int, size: Int = 180_000, captureDate: String = "20261220T103000", withGeneratedPreview: Boolean = false): Obj {
        val handle = 0x29000000L + index
        val data = fakeJpeg(size, "jpg-$index")
        val thumb = fakeJpeg(9000, "thumb-$index")
        val large = fakeJpeg(120_000, "large-$index")
        val gen = if (withGeneratedPreview) fakeJpeg(60_000, "gen-$index") else null
        val obj = Obj(handle, PtpFormat.JPEG, String.format("DSC_%04d.JPG", index), data, captureDate, thumb, large, gen)
        objects.add(obj)
        return obj
    }

    fun addNef(index: Int, size: Int = 260_000, captureDate: String = "20261219T154500", generatedPreview: ByteArray? = null): Obj {
        val handle = 0x09000000L + index
        val preview = fakeJpeg(60_000, "nef-preview-$index")
        val data = buildTiffWithEmbeddedPreview(maxOf(size, 1024 + preview.size + 256), preview)
        val obj = Obj(handle, PtpFormat.NEF, String.format("DSC_%04d.NEF", index), data, captureDate, fakeJpeg(8000, "nef-thumb"), null, generatedPreview)
        objects.add(obj)
        return obj
    }

    fun start(): MockNikonCamera {
        thread(isDaemon = true, name = "mock-nikon-accept") { acceptLoop() }
        return this
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        allSockets.forEach { runCatching { it.close() } }
        allSockets.clear()
    }

    private fun acceptLoop() {
        while (!closed) {
            val socket = try {
                server.accept()
            } catch (_: Exception) {
                break
            }
            allSockets.add(socket)
            thread(isDaemon = true, name = "mock-nikon-conn") { handleSocket(socket) }
        }
    }

    private fun handleSocket(socket: Socket) {
        try {
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val out = BufferedOutputStream(socket.getOutputStream())
            val (type, payload) = readFrame(input) ?: return
            when (type) {
                PtpIp.INIT_COMMAND_REQUEST -> handleCommandHandshake(socket, input, out, payload)
                PtpIp.INIT_EVENT_REQUEST -> handleEventHandshake(socket, input, out, payload)
                else -> socket.close()
            }
        } catch (_: Exception) {
            runCatching { socket.close() }
        }
    }

    private fun handleCommandHandshake(socket: Socket, input: DataInputStream, out: OutputStream, payload: ByteArray) {
        if (payload.size < 16) {
            socket.close()
            return
        }
        val guid = payload.copyOfRange(0, 16)
        val promised = pairedGuid
        if (pairingMode != PairingMode.DISABLED && promised != null && !promised.contentEquals(guid)) {
            sendFrame(out, PtpIp.INIT_FAIL, le32(1))
            socket.close()
            return
        }
        val id = nextConnId.incrementAndGet()
        val conn = Conn(id, guid, paired = promised != null && promised.contentEquals(guid))
        conn.cmdSocket = socket
        conn.cmdOut = out
        connections[id] = conn
        val ack = ByteArrayOutputStream()
        ack.write(le32(id))
        ack.write(ByteArray(16) { (0xA0 + it).toByte() })
        ack.write((cameraName + "\u0000").toByteArray(StandardCharsets.UTF_16LE))
        sendFrame(out, PtpIp.INIT_COMMAND_ACK, ack.toByteArray())
        commandLoop(conn, input, out)
    }

    private fun handleEventHandshake(socket: Socket, input: DataInputStream, out: OutputStream, payload: ByteArray) {
        if (payload.size < 4) {
            socket.close()
            return
        }
        val id = Le.u32i(payload, 0)
        val conn = connections[id] ?: run {
            socket.close()
            return
        }
        conn.evtSocket = socket
        conn.evtOut = out
        synchronized(conn.evtLock) { sendFrame(out, PtpIp.INIT_EVENT_ACK, ByteArray(0)) }
        while (!closed) {
            val (type, _) = readFrame(input) ?: break
            if (type == PtpIp.PROBE_REQUEST) {
                synchronized(conn.evtLock) { sendFrame(out, PtpIp.PROBE_RESPONSE, ByteArray(0)) }
            }
        }
    }

    private fun commandLoop(conn: Conn, input: DataInputStream, out: OutputStream) {
        while (!closed) {
            val (type, payload) = readFrame(input) ?: break
            when (type) {
                PtpIp.OPERATION_REQUEST -> {
                    val phase = if (payload.size >= 4) Le.u32i(payload, 0) else PtpIp.DATA_PHASE_NONE_OR_IN
                    var dataOut: ByteArray? = null
                    if (phase == PtpIp.DATA_PHASE_OUT) {
                        dataOut = readDataOut(input, payload) ?: break
                    }
                    handleOperation(conn, input, out, payload, dataOut)
                }
                PtpIp.PROBE_REQUEST -> synchronized(conn.cmdLock) { sendFrame(out, PtpIp.PROBE_RESPONSE, ByteArray(0)) }
                PtpIp.PROBE_RESPONSE -> Unit
                else -> Unit
            }
        }
    }

    /** Reads the StartData/Data/EndData frames of a PTP/IP data-out phase and returns the payload bytes. */
    private fun readDataOut(input: InputStream, payload: ByteArray): ByteArray? {
        val txId = Le.u32i(payload, 6)
        val out = ByteArrayOutputStream()
        while (true) {
            val (type, body) = readFrame(input) ?: return null
            when (type) {
                PtpIp.START_DATA -> {
                    if (body.size >= 4 && Le.u32i(body, 0) != txId) return null
                }
                PtpIp.DATA, PtpIp.END_DATA -> {
                    if (body.size < 4) return null
                    if (Le.u32i(body, 0) != txId) return null
                    out.write(body, 4, body.size - 4)
                    if (type == PtpIp.END_DATA) return out.toByteArray()
                }
                PtpIp.PROBE_REQUEST -> Unit
                else -> return null
            }
        }
    }

    private fun handleOperation(conn: Conn, input: DataInputStream, out: OutputStream, payload: ByteArray, dataOut: ByteArray? = null) {
        if (payload.size < 10) return
        val opcode = Le.u16(payload, 4)
        val txId = Le.u32i(payload, 6)
        commands.add(opcode)
        val params = (0 until (payload.size - 10) / 4).map { Le.u32(payload, 10 + it * 4) }
        val lockedForPairing = pairingMode != PairingMode.DISABLED && pairedGuid == null
        val lockedForDirect = directMode
        var closeAfter = false
        var dropGetObjectAfter: Long? = null
        var dropRangeAfter: Long? = null

        when (opcode) {
            PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION -> respond(out, conn, txId, PtpRc.OK)
            PtpOp.GET_DEVICE_INFO -> dataIn(conn, out, txId, deviceInfoDataset())
            PtpOp.GET_STORAGE_IDS -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                else dataIn(conn, out, txId, u32Array(listOf(storageId)))
            }
            PtpOp.GET_OBJECT_HANDLES -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                val sid = params.getOrElse(0) { 0 }
                val assoc = params.getOrElse(2) { 0 }
                val validSid = sid == 0xFFFFFFFFL || sid == 0L || sid == storageId
                if (!validSid) {
                    respond(out, conn, txId, PtpRc.INVALID_STORAGE_ID)
                    return
                }
                val handles: List<Long> = if (assoc == dirHandle) {
                    objects.map { it.handle }
                } else {
                    listOf(dirHandle) + objects.map { it.handle }
                }
                dataIn(conn, out, txId, u32Array(handles))
            }
            PtpOp.GET_OBJECT_INFO -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                if (lockedForDirect) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                val h = params.getOrElse(0) { 0 }
                val bytes = if (h == dirHandle) {
                    objectInfoDataset(dirHandle, PtpFormat.ASSOCIATION, 0, "DCIM", "20261220T103000", 0, 0, 0, dir = true)
                } else {
                    objects.firstOrNull { it.handle == h }?.let {
                        objectInfoDataset(it.handle, it.formatCode, it.data.size.toLong(), it.fileName, it.captureDate, 6000, 4000, 0, dir = false)
                    }
                }
                if (bytes == null) respond(out, conn, txId, PtpRc.INVALID_OBJECT_HANDLE) else dataIn(conn, out, txId, bytes)
            }
            PtpOp.MTP_GET_OBJECT_PROP_LIST -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                if (lockedForDirect || !bulkPropsEnabled) {
                    respond(out, conn, txId, if (lockedForDirect) PtpRc.ACCESS_DENIED else PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                dataIn(conn, out, txId, propListDataset(params.getOrElse(2) { 0xFFFFFFFFL }))
            }
            PtpOp.GET_THUMB -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                if (lockedForDirect) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                if (obj == null) respond(out, conn, txId, PtpRc.INVALID_OBJECT_HANDLE) else dataIn(conn, out, txId, obj.thumb)
            }
            PtpOp.NIKON_GET_LARGE_THUMB -> {
                if (lockedForPairing || lockedForDirect) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                val large = obj?.largeThumb
                if (large == null) respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED) else dataIn(conn, out, txId, large)
            }
            PtpOp.GET_OBJECT -> {
                if (lockedForPairing || lockedForDirect) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                if (obj == null) {
                    respond(out, conn, txId, PtpRc.INVALID_OBJECT_HANDLE)
                    return
                }
                val drop = failNextGetObjectAfter.getAndSet(-1)
                if (drop >= 0 && drop < obj.data.size) {
                    dropGetObjectAfter = drop
                } else {
                    dataIn(conn, out, txId, obj.data, chunk = 64 * 1024)
                }
            }
            PtpOp.GET_PARTIAL_OBJECT -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                if (lockedForDirect || !standardPartialEnabled) {
                    respond(out, conn, txId, if (lockedForDirect) PtpRc.ACCESS_DENIED else PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                if (obj == null) {
                    respond(out, conn, txId, PtpRc.INVALID_OBJECT_HANDLE)
                    return
                }
                val offset = params.getOrElse(1) { 0 }
                val length = params.getOrElse(2) { 0 }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val slice = slice(obj.data, offset, length)
                val drop = if (length >= 512 * 1024) failNextLargeRangeAfter.getAndSet(-1) else -1
                if (drop >= 0 && drop < slice.size) dropRangeAfter = drop else dataIn(conn, out, txId, slice, chunk = 64 * 1024)
            }
            PtpOp.NIKON_GET_OBJECT_SIZE -> {
                if (!lockedForDirect) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                if (obj == null) respond(out, conn, txId, PtpRc.INVALID_OBJECT_HANDLE) else dataIn(conn, out, txId, le64(obj.data.size.toLong()))
            }
            PtpOp.NIKON_GET_OBJECTS_METADATA -> {
                if (!lockedForDirect) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                dataIn(conn, out, txId, directMetaDataset())
            }
            PtpOp.NIKON_GET_PARTIAL_OBJECT_EX -> {
                if (!lockedForDirect && !standardNikonExEnabled) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                if (obj == null) {
                    respond(out, conn, txId, PtpRc.INVALID_OBJECT_HANDLE)
                    return
                }
                val offset = params.getOrElse(1) { 0 } or (params.getOrElse(2) { 0 } shl 32)
                val requested = params.getOrElse(3) { 0 } or (params.getOrElse(4) { 0 } shl 32)
                if (rejectRangesOver != null && requested > rejectRangesOver) {
                    respond(out, conn, txId, 0x201D)
                    return
                }
                val cap = clampRangeTo?.toLong() ?: requested
                val length = minOf(requested, cap).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val slice = slice(obj.data, offset, length)
                val drop = if (length >= 512 * 1024) failNextLargeRangeAfter.getAndSet(-1) else -1
                if (drop >= 0 && drop < slice.size) dropRangeAfter = drop else dataIn(conn, out, txId, slice, chunk = 64 * 1024)
            }
            PtpOp.NIKON_GET_PARTIAL_IMAGE -> {
                if (!lockedForDirect) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val obj = objects.firstOrNull { it.handle == params.getOrElse(0) { 0 } }
                val preview = obj?.generatedPreview
                if (preview == null) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val type = params.getOrElse(1) { 0 }
                if (type != 0L) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                val offset = params.getOrElse(2) { 0 }.toInt()
                val maxBytes = params.getOrElse(3) { 10240 }.toInt()
                val slice = if (offset >= preview.size) ByteArray(0) else preview.copyOfRange(offset, minOf(preview.size, offset + maxBytes))
                dataIn(conn, out, txId, slice, responseParams = listOf(0L, preview.size.toLong()))
            }
            PtpOp.NIKON_HOST_REG_PREPARE -> {
                if (pairingMode == PairingMode.DISABLED) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    return
                }
                if (conn.paired) {
                    respond(out, conn, txId, PtpRc.TRANSACTION_CANCELLED)
                    return
                }
                conn.pendingPair = true
                when (pairingMode) {
                    PairingMode.DIGITS -> {
                        val code = pairingCode.filter { it.isDigit() }
                        val bytes = ByteArray(4 + code.length)
                        Le.put32(bytes, 0, code.length)
                        code.forEachIndexed { i, c -> bytes[4 + i] = (c - '0').toByte() }
                        dataIn(conn, out, txId, bytes)
                    }
                    PairingMode.TEXT -> {
                        val text = ("Confirm on camera\u0000").toByteArray(StandardCharsets.UTF_16LE)
                        val bytes = ByteArray(8 + text.size)
                        System.arraycopy(text, 0, bytes, 8, text.size)
                        dataIn(conn, out, txId, bytes)
                    }
                    PairingMode.DISABLED -> Unit
                }
            }
            PtpOp.NIKON_HOST_REG_CONFIRM -> {
                if (pairingMode == PairingMode.DISABLED || !conn.pendingPair || params.firstOrNull() != PtpRc.OK.toLong()) {
                    respond(out, conn, txId, PtpRc.TRANSACTION_CANCELLED)
                    return
                }
                conn.pendingPair = false
                pairedGuid = conn.guid.copyOf()
                respond(out, conn, txId, PtpRc.OK)
                sendEvent(conn, 0x4008)
                closeAfter = true
            }
            // ---- remote control ----
            PtpOp.GET_DEVICE_PROP_DESC, PtpOp.GET_DEVICE_PROP_VALUE, PtpOp.SET_DEVICE_PROP_VALUE -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                val code = params.getOrElse(0) { 0 }.toInt()
                val prop = props[code]
                when {
                    prop == null -> respond(out, conn, txId, PtpRc.DEVICE_PROP_NOT_SUPPORTED)
                    opcode == PtpOp.GET_DEVICE_PROP_DESC -> dataIn(conn, out, txId, propDescDataset(prop))
                    opcode == PtpOp.GET_DEVICE_PROP_VALUE -> {
                        val bytes = DevicePropDesc.encodeScalar(prop.current, prop.type)
                        if (bytes == null) respond(out, conn, txId, PtpRc.DEVICE_PROP_NOT_SUPPORTED) else dataIn(conn, out, txId, bytes)
                    }
                    else -> {
                        val code2 = if (dataOut == null) PtpRc.INVALID_DEVICE_PROP_VALUE else setMockProp(prop, dataOut)
                        respond(out, conn, txId, code2)
                    }
                }
            }
            PtpOp.INITIATE_CAPTURE -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                addCapturedObject()
                respond(out, conn, txId, PtpRc.OK)
            }
            PtpOp.NIKON_AF_DRIVE -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED) else {
                    afDriveCount++
                    respond(out, conn, txId, PtpRc.OK)
                }
            }
            PtpOp.NIKON_AF_DRIVE_CANCEL -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED) else respond(out, conn, txId, PtpRc.OK)
            }
            PtpOp.NIKON_START_LIVE_VIEW -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED) else if (!liveViewSupported) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                } else {
                    liveViewOn = true
                    respond(out, conn, txId, PtpRc.OK)
                }
            }
            PtpOp.NIKON_END_LIVE_VIEW -> {
                liveViewOn = false
                respond(out, conn, txId, if (lockedForPairing) PtpRc.ACCESS_DENIED else PtpRc.OK)
            }
            PtpOp.NIKON_GET_LIVE_VIEW_IMAGE -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED) else if (!liveViewOn) {
                    respond(out, conn, txId, PtpRc.NIKON_NOT_LIVE_VIEW)
                } else {
                    liveViewRequests++
                    dataIn(conn, out, txId, liveViewDataset())
                }
            }
            PtpOp.NIKON_CHANGE_AF_AREA -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED) else if (params.size < 2) {
                    respond(out, conn, txId, PtpRc.PARAMETER_NOT_SUPPORTED)
                } else {
                    lastAfArea = params[0].toInt() to params[1].toInt()
                    respond(out, conn, txId, PtpRc.OK)
                }
            }
            PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA -> {
                if (lockedForPairing) {
                    respond(out, conn, txId, PtpRc.ACCESS_DENIED)
                    return
                }
                when {
                    !captureMediaSupported -> respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                    captureSingleParamOnly && params.size > 1 -> respond(out, conn, txId, PtpRc.PARAMETER_NOT_SUPPORTED)
                    params.isEmpty() -> respond(out, conn, txId, PtpRc.PARAMETER_NOT_SUPPORTED)
                    else -> {
                        addCapturedObject()
                        respond(out, conn, txId, PtpRc.OK)
                    }
                }
            }
            PtpOp.NIKON_START_MOVIE_REC_IN_CARD -> {
                if (lockedForPairing) respond(out, conn, txId, PtpRc.ACCESS_DENIED) else if (!movieSupported) {
                    respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
                } else {
                    movieRecording = true
                    respond(out, conn, txId, PtpRc.OK)
                }
            }
            PtpOp.NIKON_END_MOVIE_REC -> {
                movieRecording = false
                respond(out, conn, txId, PtpRc.OK)
            }
            PtpOp.NIKON_CHANGE_APPLICATION_MODE -> {
                applicationMode = params.getOrElse(0) { 0 }.toInt()
                respond(out, conn, txId, PtpRc.OK)
            }
            else -> respond(out, conn, txId, PtpRc.OPERATION_NOT_SUPPORTED)
        }

        if (dropGetObjectAfter != null) {
            dropMidStream(conn, out, txId, objects.first { it.handle == params[0] }.data, dropGetObjectAfter)
            return
        }
        if (dropRangeAfter != null) {
            val obj = objects.first { it.handle == params[0] }
            val offset = params.getOrElse(1) { 0 } or (params.getOrElse(2) { 0 } shl 32)
            dropMidStream(conn, out, txId, slice(obj.data, offset, obj.data.size), dropRangeAfter)
            return
        }
        if (closeAfter) {
            // Camera reconfigures its network after pairing: drop the sockets shortly after confirming.
            thread(isDaemon = true) {
                Thread.sleep(120)
                runCatching { conn.cmdSocket?.close() }
                runCatching { conn.evtSocket?.close() }
            }
        }
    }

    private fun propDescDataset(p: MockProp): ByteArray {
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

    private fun setMockProp(prop: MockProp, data: ByteArray): Int {
        if (!prop.writable) return PtpRc.ACCESS_DENIED
        // Like a real body: writing a slot the current shooting mode auto-controls answers 0x200F.
        val programMode = props[PtpProp.EXPOSURE_PROGRAM_MODE]?.current
        if (ExposureModeRules.lockReason(prop.code, programMode) != null) return PtpRc.ACCESS_DENIED
        val value = DevicePropDesc.scalarAt(data, 0, prop.type) ?: return PtpRc.INVALID_DEVICE_PROP_VALUE
        if (prop.values.isNotEmpty() && value !in prop.values) return PtpRc.INVALID_DEVICE_PROP_VALUE
        if (prop.min != null && prop.max != null && (value < prop.min || value > prop.max)) {
            return PtpRc.INVALID_DEVICE_PROP_VALUE
        }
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
        val handle = 0x29000000L + next
        objects.add(
            Obj(
                handle = handle,
                formatCode = PtpFormat.JPEG,
                fileName = String.format("DSC_%04d.JPG", next),
                data = fakeJpeg(64_000, "capture-$next"),
                captureDate = "20261222T120000",
                thumb = fakeJpeg(9_000, "capture-thumb-$next"),
                largeThumb = fakeJpeg(48_000, "capture-large-$next"),
            )
        )
    }

    private fun liveViewDataset(): ByteArray {
        val jpeg = fakeJpeg(24_000, "liveview-$liveViewRequests")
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
        // Echo the last ChangeAfArea as the camera's active AF area (v1 header: 43 mode, 44 count,
        // 45 selected, 46 tracking, 48+ width/height/centerX/centerY in whole pixels).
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

    private fun sendEvent(conn: Conn, code: Int) {
        val out = conn.evtOut ?: return
        val payload = ByteArray(6)
        Le.put16(payload, 0, code)
        Le.put32(payload, 2, 0)
        runCatching { synchronized(conn.evtLock) { sendFrame(out, PtpIp.EVENT, payload) } }
    }

    private fun respond(out: OutputStream, conn: Conn, txId: Int, code: Int) {
        val p = ByteArray(6)
        Le.put16(p, 0, code)
        Le.put32(p, 2, txId)
        synchronized(conn.cmdLock) { sendFrame(out, PtpIp.OPERATION_RESPONSE, p) }
    }

    private fun dataIn(conn: Conn, out: OutputStream, txId: Int, data: ByteArray, chunk: Int = 64 * 1024, responseParams: List<Long> = emptyList()) {
        synchronized(conn.cmdLock) {
            val start = ByteArray(12)
            Le.put32(start, 0, txId)
            Le.put64(start, 4, data.size.toLong())
            sendFrame(out, PtpIp.START_DATA, start)
            var offset = 0
            if (data.isEmpty()) {
                sendFrame(out, PtpIp.END_DATA, le32(txId))
            } else {
                while (offset < data.size) {
                    val n = minOf(chunk, data.size - offset)
                    val isLast = offset + n >= data.size
                    val payload = ByteArray(4 + n)
                    Le.put32(payload, 0, txId)
                    System.arraycopy(data, offset, payload, 4, n)
                    sendFrame(out, if (isLast) PtpIp.END_DATA else PtpIp.DATA, payload)
                    offset += n
                }
            }
            val resp = ByteArray(6 + responseParams.size * 4)
            Le.put16(resp, 0, PtpRc.OK)
            Le.put32(resp, 2, txId)
            responseParams.forEachIndexed { i, v -> Le.put32(resp, 6 + i * 4, v) }
            sendFrame(out, PtpIp.OPERATION_RESPONSE, resp)
        }
    }

    private fun dropMidStream(conn: Conn, out: OutputStream, txId: Int, data: ByteArray, sendBytes: Long) {
        synchronized(conn.cmdLock) {
            val start = ByteArray(12)
            Le.put32(start, 0, txId)
            Le.put64(start, 4, data.size.toLong())
            sendFrame(out, PtpIp.START_DATA, start)
            var offset = 0
            val limit = sendBytes.coerceAtMost(data.size.toLong()).toInt()
            while (offset < limit) {
                val n = minOf(64 * 1024, limit - offset)
                val payload = ByteArray(4 + n)
                Le.put32(payload, 0, txId)
                System.arraycopy(data, offset, payload, 4, n)
                sendFrame(out, PtpIp.DATA, payload)
                offset += n
            }
            out.flush()
        }
        runCatching { conn.cmdSocket?.close() }
        runCatching { conn.evtSocket?.close() }
    }

    private fun deviceInfoDataset(): ByteArray {
        val ops = advertisedOperations ?: if (directMode) {
            setOf(
                PtpOp.GET_DEVICE_INFO, PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION, PtpOp.GET_OBJECT_HANDLES,
                PtpOp.NIKON_HOST_REG_CONFIRM, PtpOp.NIKON_GET_OBJECT_SIZE, PtpOp.NIKON_GET_PARTIAL_OBJECT_EX,
                PtpOp.NIKON_GET_OBJECTS_METADATA, PtpOp.NIKON_HOST_REG_PREPARE, PtpOp.NIKON_GET_PARTIAL_IMAGE,
            )
        } else {
            setOf(
                PtpOp.GET_DEVICE_INFO, PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION, PtpOp.GET_STORAGE_IDS,
                PtpOp.GET_OBJECT_HANDLES, PtpOp.GET_OBJECT_INFO, PtpOp.GET_OBJECT, PtpOp.GET_THUMB,
                PtpOp.GET_PARTIAL_OBJECT, PtpOp.MTP_GET_OBJECT_PROP_LIST, PtpOp.NIKON_GET_LARGE_THUMB,
                PtpOp.GET_DEVICE_PROP_DESC, PtpOp.GET_DEVICE_PROP_VALUE, PtpOp.SET_DEVICE_PROP_VALUE,
                PtpOp.INITIATE_CAPTURE, PtpOp.NIKON_AF_DRIVE, PtpOp.NIKON_AF_DRIVE_CANCEL,
                PtpOp.NIKON_START_LIVE_VIEW, PtpOp.NIKON_END_LIVE_VIEW, PtpOp.NIKON_GET_LIVE_VIEW_IMAGE,
                PtpOp.NIKON_CHANGE_AF_AREA, PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA,
                PtpOp.NIKON_START_MOVIE_REC_IN_CARD, PtpOp.NIKON_END_MOVIE_REC,
                PtpOp.NIKON_CHANGE_APPLICATION_MODE,
            )
        }
        val out = ByteArrayOutputStream()
        out.write(le16(100))
        out.write(le32(0x00000006))
        out.write(le16(100))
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
        u16Array(listOf(PtpFormat.JPEG, PtpFormat.NEF, PtpFormat.MOV))
        out.write(buildPtpString(manufacturer))
        out.write(buildPtpString(model))
        out.write(buildPtpString("V1.00"))
        out.write(buildPtpString("00000000000000000000000000000001"))
        return out.toByteArray()
    }

    private fun objectInfoDataset(
        handle: Long, format: Int, size: Long, name: String, capture: String,
        width: Int, height: Int, protection: Int, dir: Boolean,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le32(storageId))
        out.write(le16(format))
        out.write(le16(protection))
        out.write(le32(size))
        out.write(le16(if (dir) 0 else PtpFormat.JPEG)) // ThumbFormat
        out.write(le32(if (dir) 0 else 8000L)) // ThumbCompressedSize
        out.write(le32(if (dir) 0 else 160L)) // ThumbPixWidth
        out.write(le32(if (dir) 0 else 120L)) // ThumbPixHeight
        out.write(le32(width.toLong()))
        out.write(le32(height.toLong()))
        out.write(le32(24)) // ImageBitDepth
        out.write(le32(if (dir) 0L else dirHandle)) // ParentObject
        out.write(le16(if (dir) 1 else 0)) // AssociationType (1 = generic folder)
        out.write(le32(0)) // AssociationDesc
        out.write(le32(handle and 0xFFFF)) // SequenceNumber
        out.write(buildPtpString(name))
        out.write(buildPtpString(capture))
        out.write(buildPtpString(capture))
        out.write(buildPtpString(""))
        check(out.size() >= 53)
        return out.toByteArray()
    }

    private fun propListDataset(propFilter: Long): ByteArray {
        val out = ByteArrayOutputStream()
        fun entry(handle: Long, prop: Int, type: Int, writeValue: () -> Unit) {
            out.write(le32(handle))
            out.write(le16(prop))
            out.write(le16(type))
            writeValue()
        }
        fun stringValue(s: String) {
            val chars = s + "\u0000"
            out.write(chars.length and 0xFF)
            out.write(chars.toByteArray(StandardCharsets.UTF_16LE))
        }
        data class Row(val handle: Long, val format: Int, val size: Long, val name: String, val date: String, val parent: Long, val protection: Int)
        val rows = mutableListOf(Row(dirHandle, PtpFormat.ASSOCIATION, 0, "DCIM", "20261220T103000", 0, 0))
        objects.forEach { rows.add(Row(it.handle, it.formatCode, it.data.size.toLong(), it.fileName, it.captureDate, dirHandle, 0)) }
        for (row in rows) {
            fun want(prop: Int) = propFilter == 0xFFFFFFFFL || propFilter == 0L || propFilter.toInt() == prop
            if (want(MtpProp.OBJECT_FORMAT)) entry(row.handle, MtpProp.OBJECT_FORMAT, 0x0004) { out.write(le16(row.format)) }
            if (want(MtpProp.OBJECT_SIZE)) entry(row.handle, MtpProp.OBJECT_SIZE, 0x0006) { out.write(le32(row.size)) }
            if (want(MtpProp.OBJECT_FILE_NAME)) entry(row.handle, MtpProp.OBJECT_FILE_NAME, 0xFFFF) { stringValue(row.name) }
            if (want(MtpProp.DATE_CREATED)) entry(row.handle, MtpProp.DATE_CREATED, 0xFFFF) { stringValue(row.date) }
            if (want(MtpProp.PROTECTION_STATUS)) entry(row.handle, MtpProp.PROTECTION_STATUS, 0x0004) { out.write(le16(row.protection)) }
            if (want(MtpProp.PARENT_OBJECT)) entry(row.handle, MtpProp.PARENT_OBJECT, 0x0006) { out.write(le32(row.parent)) }
            if (want(MtpProp.STORAGE_ID)) entry(row.handle, MtpProp.STORAGE_ID, 0x0006) { out.write(le32(storageId)) }
        }
        val body = out.toByteArray()
        return if (propListHasCountPrefix) {
            val rowsCount = rows.size * 7
            le32(rowsCount.toLong()) + body
        } else body
    }

    private fun directMetaDataset(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le32(1))
        out.write(le32(objects.size.toLong()))
        for (obj in objects) {
            val date = obj.captureDate // yyyymmddThhmmss
            val y = date.substring(0, 4).toInt()
            val mo = date.substring(4, 6).toInt()
            val d = date.substring(6, 8).toInt()
            val h = date.substring(9, 11).toInt()
            val mi = date.substring(11, 13).toInt()
            val sec = date.substring(13, 15).toInt()
            val entry = ByteArray(16)
            Le.put32(entry, 0, obj.handle)
            Le.put32(entry, 4, obj.data.size.toLong())
            entry[8] = 0
            entry[9] = sec.toByte()
            entry[10] = mi.toByte()
            entry[11] = h.toByte()
            entry[12] = d.toByte()
            entry[13] = mo.toByte()
            Le.put16(entry, 14, y)
            out.write(entry)
        }
        return out.toByteArray()
    }

    private fun slice(data: ByteArray, offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= data.size || length <= 0) return ByteArray(0)
        val start = offset.toInt()
        val end = minOf(data.size, start + length)
        return data.copyOfRange(start, end)
    }

    private fun readFrame(input: InputStream): Pair<Int, ByteArray>? {
        val header = ByteArray(8)
        val first = input.read()
        if (first < 0) return null
        header[0] = first.toByte()
        readFully(input, header, 1, 7)
        val len = Le.u32(header, 0)
        val type = Le.u32i(header, 4)
        if (len < 8 || len > 256L * 1024 * 1024) throw EOFException("bad frame length $len")
        val payload = ByteArray((len - 8).toInt())
        readFully(input, payload, 0, payload.size)
        return type to payload
    }

    private fun readFully(input: InputStream, buf: ByteArray, off: Int, len: Int) {
        var read = 0
        while (read < len) {
            val n = input.read(buf, off + read, len - read)
            if (n < 0) throw EOFException("eof")
            read += n
        }
    }

    private fun sendFrame(out: OutputStream, type: Int, payload: ByteArray) {
        val header = ByteArray(8)
        Le.put32(header, 0, 8 + payload.size)
        Le.put32(header, 4, type)
        out.write(header)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    private fun le16(v: Int) = ByteArray(2).also { Le.put16(it, 0, v) }
    private fun le32(v: Int) = le32(v.toLong())
    private fun le32(v: Long) = ByteArray(4).also { Le.put32(it, 0, v) }
    private fun le64(v: Long) = ByteArray(8).also { Le.put64(it, 0, v) }
    private fun u32Array(values: List<Long>): ByteArray {
        val out = ByteArray(4 + values.size * 4)
        Le.put32(out, 0, values.size.toLong())
        values.forEachIndexed { i, v -> Le.put32(out, 4 + i * 4, v) }
        return out
    }

    companion object {
        /** Builds a structurally valid minimal JPEG (SOI, APP0, SOS, entropy bytes, EOI) of the requested size. */
        fun fakeJpeg(size: Int, tag: String): ByteArray {
            require(size >= 64)
            val out = ByteArray(size)
            val header = byteArrayOf(
                0xFF.toByte(), 0xD8.toByte(), // SOI
                0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, // APP0, length 16
                'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
                0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, // SOS, length 8
                0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
            )
            System.arraycopy(header, 0, out, 0, header.size)
            val marker = tag.toByteArray(StandardCharsets.US_ASCII).map { ch ->
                // Keep entropy bytes away from 0xFF so EOI scanning is unambiguous.
                if (ch.toInt() and 0xFF == 0xFF) 'x'.code.toByte() else ch
            }.toByteArray()
            for (i in header.size until size - 2) out[i] = marker[(i - header.size) % marker.size]
            out[size - 2] = 0xFF.toByte()
            out[size - 1] = 0xD9.toByte()
            return out
        }

        /** Builds a little-endian TIFF (NEF-like) file containing a MakerNote PreviewIFD pointing at [preview]. */
        fun buildTiffWithEmbeddedPreview(totalSize: Int, preview: ByteArray, previewOffset: Int = 512): ByteArray {
            val data = ByteArray(maxOf(totalSize, 1024 + preview.size + 256))
            // Header
            data[0] = 'I'.code.toByte(); data[1] = 'I'.code.toByte(); data[2] = 42; data[3] = 0
            Le.put32(data, 4, 8) // IFD0 at 8
            // IFD0: 2 entries: ExifIFD (0x8769) -> 64, MakerNote (0x927C) -> 128
            Le.put16(data, 8, 2)
            putIfdEntry(data, 8 + 2, 0x8769, 4, 1, 64L)
            putIfdEntry(data, 8 + 2 + 12, 0x927C, 7, 64, 128L)
            Le.put32(data, 8 + 2 + 24, 0)
            // Exif IFD at 64: 1 entry, DateTimeOriginal not needed
            Le.put16(data, 64, 0)
            Le.put32(data, 66, 0)
            // MakerNote at 128: "Nikon\0" + version 4 bytes + TIFF at +10 = 138
            val magic = "Nikon\u0000\u0002\u0010\u0000\u0000".toByteArray(Charsets.US_ASCII)
            System.arraycopy(magic, 0, data, 128, 10)
            val mn = 138
            data[mn] = 'I'.code.toByte(); data[mn + 1] = 'I'.code.toByte(); data[mn + 2] = 42; data[mn + 3] = 0
            Le.put32(data, mn + 4, 8) // MakerNote IFD0 at mn+8
            // MakerNote IFD0 at mn+8: 1 entry, tag 0x0011 PreviewIFD -> offset 48 relative to mn
            Le.put16(data, mn + 8, 1)
            putIfdEntry(data, mn + 10, 0x0011, 4, 1, 48L)
            Le.put32(data, mn + 10 + 12, 0)
            // Preview IFD at mn+48: 2 entries: JPEGInterchangeFormat / Length relative to mn
            val pv = mn + 48
            Le.put16(data, pv, 2)
            putIfdEntry(data, pv + 2, 0x0201, 4, 1, (previewOffset - mn).toLong())
            putIfdEntry(data, pv + 14, 0x0202, 4, 1, preview.size.toLong())
            Le.put32(data, pv + 26, 0)
            if (previewOffset + preview.size <= data.size) System.arraycopy(preview, 0, data, previewOffset, preview.size)
            return data
        }

        private fun putIfdEntry(d: ByteArray, at: Int, tag: Int, type: Int, count: Long, value: Long) {
            Le.put16(d, at, tag)
            Le.put16(d, at + 2, type)
            Le.put32(d, at + 4, count)
            Le.put32(d, at + 8, value)
        }
    }
}
