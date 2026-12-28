package com.seagazer.nikz.protocol

import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** PTP/USB wire constants (PIMA 15740 still-image capture bulk containers). */
object PtpUsb {
    const val CONTAINER_COMMAND = 1
    const val CONTAINER_DATA = 2
    const val CONTAINER_RESPONSE = 3
    const val CONTAINER_EVENT = 4
    const val HEADER_SIZE = 12

    /** Android's UsbDeviceConnection.bulkTransfer safe limit per call (bytes). */
    const val MAX_TRANSFER = 16_384
}

/**
 * Blocking PTP/USB transport: 12-byte little-endian containers (length, type, code, transactionId) over the
 * still-image bulk OUT/IN endpoints. Unlike PTP/IP there is no InitCommand handshake, event channel or host
 * pairing: opening the transport simply starts the PTP session (OpenSession with transaction id 0). Higher
 * layers run this on Dispatchers.IO.
 */
class PtpUsbConnection(
    private val pipe: PtpUsbPipe,
    guid: ByteArray,
    cameraName: String = "Nikon 相机",
    /** USB device path shown in logs, e.g. /dev/bus/usb/001/002. */
    override val host: String = "usb",
    private val readTimeoutMs: Int = 20_000,
    private val writeTimeoutMs: Int = 10_000,
    private val random: SecureRandom = SecureRandom(),
    private val log: (String) -> Unit = {},
    private val onLinkLost: (Throwable) -> Unit = {},
) : PtpTransport {
    override val port: Int = 0
    override val cameraGuid: ByteArray = guid.copyOf()
    override var cameraName: String = cameraName
        private set

    private val commandLock = ReentrantLock()
    private val openFlag = AtomicBoolean(false)
    private val closingFlag = AtomicBoolean(false)
    private val lostNotified = AtomicBoolean(false)

    @Volatile private var nextTxId = 1

    // Single-producer buffered reader over bulk IN: a container may span several USB transfers (short packets),
    // and one bulk read may already contain bytes belonging to the next container.
    private val inBuf = ByteArray(PtpUsb.MAX_TRANSFER)
    private var inPos = 0
    private var inLen = 0

    override val isOpen: Boolean get() = openFlag.get() && !closingFlag.get()

    companion object {
        private const val MAX_CONTAINER_BYTES = 0x7FFF_FFFFL
        private const val MAX_RESPONSE_PARAMS_BYTES = 64 * 1024

        fun randomSessionId(random: SecureRandom = SecureRandom()): Int {
            var v = random.nextInt() and 0x7FFFFFFF
            if (v == 0) v = 1
            return v
        }
    }

    /** Opens the PTP/USB session. Handles a stale camera session (0x201E) by closing and retrying once. */
    override fun open(): PtpResponse = commandLock.withLock {
        check(!closingFlag.get()) { "连接已关闭" }
        val sessionId = randomSessionId(random)
        openFlag.set(true)
        inPos = 0
        inLen = 0
        try {
            var resp = simpleCommand(PtpOp.OPEN_SESSION, listOf(sessionId.toLong() and 0xFFFFFFFFL), txId = 0, timeoutMs = readTimeoutMs)
            if (resp.code == PtpRc.SESSION_ALREADY_OPEN) {
                log("相机已有残留会话（0x201E），先关闭再重新打开会话")
                runCatching { simpleCommand(PtpOp.CLOSE_SESSION, emptyList(), nextTxId, 2_000) }
                resp = simpleCommand(PtpOp.OPEN_SESSION, listOf(sessionId.toLong() and 0xFFFFFFFFL), txId = 0, timeoutMs = readTimeoutMs)
            }
            if (!resp.isOk) throw PtpSessionOpenException(resp.code)
            nextTxId = 1
            log("USB 会话已打开（session=$sessionId）")
            return resp
        } catch (e: Throwable) {
            openFlag.set(false)
            closingFlag.set(true)
            runCatching { pipe.close() }
            throw mapError(e, "连接相机")
        }
    }

    override fun command(opcode: Int, params: List<Long>, timeoutMs: Int): PtpResponse = commandLock.withLock {
        ensureUsable()
        val tid = nextTxId++
        val timeout = effectiveTimeout(timeoutMs)
        try {
            sendCommand(opcode, tid, params, timeout)
            while (true) {
                val header = readHeader(timeout)
                if (header.txId != tid) throw PtpProtocolException("事务编号不匹配：期望 $tid，收到 ${header.txId}")
                when (header.type) {
                    PtpUsb.CONTAINER_RESPONSE -> {
                        val resp = readResponse(header, timeout)
                        log("${PtpOp.name(opcode)} -> 0x%04X".format(resp.code))
                        return@withLock resp
                    }
                    PtpUsb.CONTAINER_DATA -> {
                        // Unexpected data phase for a command-only operation: drain it and keep waiting for the response.
                        drainPayload(header, timeout)
                    }
                    else -> throw PtpProtocolException("等待响应时收到意外的容器类型 ${header.type}")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            PtpResponse(PtpRc.GENERAL_ERROR, tid)
        } catch (e: Throwable) {
            throw failTransaction(opcode, e)
        }
    }

    override fun dataIn(
        opcode: Int,
        params: List<Long>,
        maxBytes: Long,
        timeoutMs: Int,
        onData: (ByteArray, Int, Int) -> Unit,
    ): PtpDataResult = commandLock.withLock {
        ensureUsable()
        val tid = nextTxId++
        val timeout = effectiveTimeout(timeoutMs)
        try {
            sendCommand(opcode, tid, params, timeout)
            var received = 0L
            var hadData = false
            while (true) {
                val header = readHeader(timeout)
                if (header.txId != tid) throw PtpProtocolException("事务编号不匹配：期望 $tid，收到 ${header.txId}")
                when (header.type) {
                    PtpUsb.CONTAINER_DATA -> {
                        if (hadData) throw PtpProtocolException("重复的数据容器")
                        hadData = true
                        val declared = header.length - PtpUsb.HEADER_SIZE
                        if (declared < 0 || declared > maxBytes) throw PtpProtocolException("相机声明的数据长度超限：$declared > $maxBytes")
                        var remaining = declared
                        while (remaining > 0) {
                            if (inPos >= inLen) fillIn(timeout)
                            val n = minOf(remaining, (inLen - inPos).toLong()).toInt()
                            try {
                                onData(inBuf, inPos, n)
                            } catch (e: IOException) {
                                throw PtpSinkException("写入本地文件失败：${e.message}", e)
                            }
                            inPos += n
                            remaining -= n
                            received += n
                        }
                    }
                    PtpUsb.CONTAINER_RESPONSE -> {
                        val resp = readResponse(header, timeout)
                        log("${PtpOp.name(opcode)} -> 0x%04X ($received 字节)".format(resp.code))
                        return@withLock PtpDataResult(resp.code, tid, resp.params, received, hadData)
                    }
                    else -> throw PtpProtocolException("数据阶段收到意外的容器类型 ${header.type}")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            PtpDataResult(PtpRc.GENERAL_ERROR, tid, emptyList(), received, hadData)
        } catch (e: Throwable) {
            throw failTransaction(opcode, e)
        }
    }

    /** Data-out transaction: command container, one data container carrying [data], then the response. */
    override fun dataOut(
        opcode: Int,
        params: List<Long>,
        data: ByteArray,
        timeoutMs: Int,
    ): PtpResponse = commandLock.withLock {
        ensureUsable()
        val tid = nextTxId++
        val timeout = effectiveTimeout(timeoutMs)
        try {
            sendCommand(opcode, tid, params, timeout)
            sendDataContainer(opcode, tid, data, timeout)
            while (true) {
                val header = readHeader(timeout)
                if (header.txId != tid) throw PtpProtocolException("事务编号不匹配：期望 $tid，收到 ${header.txId}")
                when (header.type) {
                    PtpUsb.CONTAINER_RESPONSE -> {
                        val resp = readResponse(header, timeout)
                        log("${PtpOp.name(opcode)} -> 0x%04X".format(resp.code))
                        return@withLock resp
                    }
                    PtpUsb.CONTAINER_DATA -> drainPayload(header, timeout)
                    else -> throw PtpProtocolException("等待响应时收到意外的容器类型 ${header.type}")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            PtpResponse(PtpRc.GENERAL_ERROR, tid)
        } catch (e: Throwable) {
            throw failTransaction(opcode, e)
        }
    }

    override fun close(closeSession: Boolean) {
        if (!closingFlag.compareAndSet(false, true)) return
        if (closeSession && openFlag.get()) {
            try {
                if (commandLock.tryLock(150, TimeUnit.MILLISECONDS)) {
                    try {
                        if (openFlag.get()) simpleCommand(PtpOp.CLOSE_SESSION, emptyList(), nextTxId, 800)
                    } finally {
                        commandLock.unlock()
                    }
                }
            } catch (_: Throwable) {
                // Best effort only; the USB pipe is closed below regardless.
            }
        }
        openFlag.set(false)
        runCatching { pipe.close() }
        log("USB 连接已关闭")
    }

    /** Called by the USB monitor when the device is physically detached while idle. */
    fun notifyExternalLinkLost(reason: String) {
        failLink(PtpLinkException(reason))
    }

    private fun ensureUsable() {
        if (!openFlag.get() || closingFlag.get()) throw PtpLinkException("相机连接不可用")
    }

    /** Command-only exchange used by OpenSession/CloseSession (no transaction id sequencing side effects). */
    private fun simpleCommand(opcode: Int, params: List<Long>, txId: Int, timeoutMs: Int): PtpResponse {
        sendCommand(opcode, txId, params, timeoutMs)
        while (true) {
            val header = readHeader(timeoutMs)
            if (header.txId != txId) throw PtpProtocolException("事务编号不匹配：期望 $txId，收到 ${header.txId}")
            when (header.type) {
                PtpUsb.CONTAINER_RESPONSE -> return readResponse(header, timeoutMs)
                PtpUsb.CONTAINER_DATA -> drainPayload(header, timeoutMs)
                else -> throw PtpProtocolException("等待响应时收到意外的容器类型 ${header.type}")
            }
        }
    }

    private fun sendCommand(opcode: Int, txId: Int, params: List<Long>, timeoutMs: Int) {
        if (params.size > 5) throw PtpProtocolException("PTP 参数过多：${params.size}")
        val container = ByteArray(PtpUsb.HEADER_SIZE + params.size * 4)
        Le.put32(container, 0, container.size.toLong())
        Le.put16(container, 4, PtpUsb.CONTAINER_COMMAND)
        Le.put16(container, 6, opcode)
        Le.put32(container, 8, txId)
        params.forEachIndexed { i, p -> Le.put32(container, 12 + i * 4, p and 0xFFFFFFFFL) }
        writeContainer(container, timeoutMs, "USB 命令发送失败")
    }

    private fun sendDataContainer(opcode: Int, txId: Int, data: ByteArray, timeoutMs: Int) {
        val container = ByteArray(PtpUsb.HEADER_SIZE + data.size)
        Le.put32(container, 0, container.size.toLong())
        Le.put16(container, 4, PtpUsb.CONTAINER_DATA)
        Le.put16(container, 6, opcode)
        Le.put32(container, 8, txId)
        System.arraycopy(data, 0, container, PtpUsb.HEADER_SIZE, data.size)
        writeContainer(container, timeoutMs, "USB 数据发送失败")
    }

    private fun writeContainer(container: ByteArray, timeoutMs: Int, errorPrefix: String) {
        var written = 0
        val outTimeout = minOf(timeoutMs, writeTimeoutMs)
        while (written < container.size) {
            val n = try {
                pipe.bulkOut(container, written, container.size - written, outTimeout)
            } catch (e: IOException) {
                throw PtpLinkException("$errorPrefix：${e.message ?: e.javaClass.simpleName}", e)
            }
            if (n <= 0) throw PtpLinkException("$errorPrefix（$n）")
            written += n
        }
    }

    private fun readHeader(timeoutMs: Int): ContainerHeader {
        val header = ByteArray(PtpUsb.HEADER_SIZE)
        readExact(header, 0, header.size, timeoutMs)
        val length = Le.u32(header, 0)
        val type = Le.u16(header, 4)
        val code = Le.u16(header, 6)
        val txId = Le.u32i(header, 8)
        if (length < PtpUsb.HEADER_SIZE.toLong() || length > MAX_CONTAINER_BYTES) {
            throw PtpProtocolException("USB 容器长度异常：$length")
        }
        return ContainerHeader(length, type, code, txId)
    }

    private fun readResponse(header: ContainerHeader, timeoutMs: Int): PtpResponse {
        val bodyLen = (header.length - PtpUsb.HEADER_SIZE).toInt()
        if (bodyLen < 0 || bodyLen > MAX_RESPONSE_PARAMS_BYTES) throw PtpProtocolException("响应容器过长：${header.length}")
        val body = ByteArray(bodyLen)
        readExact(body, 0, bodyLen, timeoutMs)
        val params = ArrayList<Long>(bodyLen / 4)
        var o = 0
        while (o + 4 <= bodyLen) {
            params.add(Le.u32(body, o))
            o += 4
        }
        return PtpResponse(header.code, header.txId, params)
    }

    private fun drainPayload(header: ContainerHeader, timeoutMs: Int) {
        var remaining = header.length - PtpUsb.HEADER_SIZE
        while (remaining > 0) {
            if (inPos >= inLen) fillIn(timeoutMs)
            val n = minOf(remaining, (inLen - inPos).toLong()).toInt()
            inPos += n
            remaining -= n
        }
    }

    private fun readExact(target: ByteArray, offset: Int, length: Int, timeoutMs: Int) {
        var got = 0
        while (got < length) {
            if (inPos >= inLen) fillIn(timeoutMs)
            val n = minOf(length - got, inLen - inPos)
            System.arraycopy(inBuf, inPos, target, offset + got, n)
            inPos += n
            got += n
        }
    }

    private fun fillIn(timeoutMs: Int) {
        val n = try {
            pipe.bulkIn(inBuf, 0, inBuf.size, timeoutMs)
        } catch (e: IOException) {
            throw PtpLinkException("USB 传输中断：${e.message ?: e.javaClass.simpleName}", e)
        }
        if (n <= 0) throw PtpLinkException("USB 读取失败或超时（$n）")
        inPos = 0
        inLen = n
    }

    private fun effectiveTimeout(timeoutMs: Int): Int = if (timeoutMs > 0) timeoutMs else readTimeoutMs

    private fun mapError(e: Throwable, action: String): Throwable = when (e) {
        is PtpException -> e
        is IOException -> PtpLinkException("无法$action：${e.message ?: e.javaClass.simpleName}", e)
        else -> e
    }

    private fun failTransaction(opcode: Int, e: Throwable): Throwable {
        val mapped: Throwable = when (e) {
            is PtpException -> e
            is IOException -> PtpLinkException("${PtpOp.name(opcode)} 传输失败：${e.message ?: e.javaClass.simpleName}", e)
            else -> PtpLinkException("${PtpOp.name(opcode)} 失败：${e.message}", e)
        }
        if (mapped is PtpProtocolException || mapped is PtpLinkException || mapped is PtpTimeoutException || mapped is PtpSinkException) {
            failLink(mapped)
        }
        return mapped
    }

    private fun failLink(error: Throwable) {
        if (closingFlag.get()) return
        if (!lostNotified.compareAndSet(false, true)) return
        openFlag.set(false)
        runCatching { pipe.close() }
        log("USB 链路中断：${error.message}")
        onLinkLost(error)
    }

    private data class ContainerHeader(val length: Long, val type: Int, val code: Int, val txId: Int)
}
