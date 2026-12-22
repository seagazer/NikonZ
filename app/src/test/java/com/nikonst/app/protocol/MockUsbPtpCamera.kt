package com.nikonst.app.protocol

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
        if (length < PtpUsb.HEADER_SIZE) throw IOException("short command container")
        val totalLen = Le.u32(buffer, offset)
        if (totalLen != length.toLong()) throw IOException("command container length mismatch $totalLen != $length")
        val type = Le.u16(buffer, offset + 4)
        if (type != PtpUsb.CONTAINER_COMMAND) throw IOException("unexpected container type $type")
        val opcode = Le.u16(buffer, offset + 6)
        val txId = Le.u32i(buffer, offset + 8)
        val params = ArrayList<Long>()
        var p = offset + 12
        while (p + 4 <= offset + length) {
            params.add(Le.u32(buffer, p))
            p += 4
        }
        synchronized(lock) {
            opLog.add(opcode)
            txIdLog.add(txId)
            handleCommand(opcode, txId, params)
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

    private fun handleCommand(opcode: Int, txId: Int, params: List<Long>) {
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
            else -> enqueueResponse(txId, PtpRc.OPERATION_NOT_SUPPORTED)
        }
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
        u16Array(listOf(0x5001, 0x5013))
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
