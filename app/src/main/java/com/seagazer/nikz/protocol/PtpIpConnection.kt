package com.seagazer.nikz.protocol

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory
import kotlin.concurrent.withLock

/**
 * Blocking PTP/IP transport: command + event TCP channels, PTP transactions with streamed data-in phases,
 * probe heartbeat and link-loss notification. Higher layers run this on Dispatchers.IO.
 */
class PtpIpConnection(
    override val host: String,
    override val port: Int = PtpIp.DEFAULT_PORT,
    private val localAddress: InetAddress? = null,
    guid: ByteArray,
    hostName: String,
    private val eventSettleMs: Long = 0L,
    private val connectTimeoutMs: Int = 5_000,
    private val handshakeTimeoutMs: Int = 12_000,
    private val readTimeoutMs: Int = 20_000,
    private val heartbeatsEnabled: Boolean = true,
    private val random: SecureRandom = SecureRandom(),
    /** Bound to the camera's Wi-Fi network when set, so an unvalidated camera AP never falls back to cellular. */
    private val socketFactory: SocketFactory? = null,
    private val log: (String) -> Unit = {},
    private val onEvent: (PtpEvent) -> Unit = {},
    private val onLinkLost: (Throwable) -> Unit = {},
) : PtpTransport {
    private val hostGuid: ByteArray = guid.copyOf()
    private val initiatorName: String = hostName

    private var cmdSocket: Socket? = null
    private var evtSocket: Socket? = null
    private var cmdIn: InputStream? = null
    private var cmdOut: OutputStream? = null
    private var evtOut: OutputStream? = null

    private val cmdWriteLock = Any()
    private val evtWriteLock = Any()
    private val commandLock = ReentrantLock()
    private val eventLock = Any()

    private val openFlag = AtomicBoolean(false)
    private val closingFlag = AtomicBoolean(false)
    private val lostNotified = AtomicBoolean(false)
    private val lastEventRxAt = AtomicLong(0)

    @Volatile private var nextTxId = 1
    @Volatile private var eventReader: Thread? = null
    @Volatile private var heartbeat: Thread? = null

    var connectionId: Int = -1
        private set
    override var cameraGuid: ByteArray = ByteArray(0)
        private set
    override var cameraName: String = ""
        private set
    override val isOpen: Boolean get() = openFlag.get() && !closingFlag.get()

    companion object {
        private const val MAX_CONTROL_PAYLOAD = 64 * 1024 * 1024
        private const val MAX_SINGLE_FRAME = 0x7FFF_FFFFL
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val HEARTBEAT_SILENCE_LIMIT_MS = 16_000L
        private const val INIT_PROBE_PONG_TIMEOUT_MS = 1_500
        private const val STREAM_BUFFER = 64 * 1024

        fun randomSessionId(random: SecureRandom = SecureRandom()): Int {
            var v = random.nextInt() and 0x7FFFFFFF
            if (v == 0) v = 1
            return v
        }
    }

    override fun open(): PtpResponse {
        val sessionId = randomSessionId(random)
        check(!closingFlag.get()) { "连接已关闭" }
        try {
            val cmd = createSocket()
            cmd.soTimeout = handshakeTimeoutMs
            cmdSocket = cmd
            cmdIn = BufferedInputStream(cmd.getInputStream(), 128 * 1024)
            cmdOut = BufferedOutputStream(cmd.getOutputStream(), 16 * 1024)
            log("命令通道已连接 ${cmd.localAddress?.hostAddress}:${cmd.localPort} -> $host:$port (wifiNetworkBound=${socketFactory != null})")

            val initPayload = buildInitCommandPayload(hostGuid, initiatorName)
            log("发送 InitCommandRequest 主机名=$initiatorName")
            sendPacket(cmdOut!!, PtpIp.INIT_COMMAND_REQUEST, initPayload)
            val ack = readControlPacket(cmdIn!!, MAX_CONTROL_PAYLOAD)
                ?: throw PtpLinkException("相机在握手时关闭了连接")
            when (ack.type) {
                PtpIp.INIT_FAIL -> throw PtpInitFailException(Le.u32i(ack.payload, 0))
                PtpIp.INIT_COMMAND_ACK -> {
                    if (ack.payload.size < 20) throw PtpProtocolException("InitCommandAck 数据过短")
                    connectionId = Le.u32i(ack.payload, 0)
                    cameraGuid = ack.payload.copyOfRange(4, 20)
                    cameraName = decodeUtf16Z(ack.payload, 20).ifBlank { "Nikon 相机" }
                    log("InitCommandAck connection=$connectionId camera=$cameraName")
                }
                else -> throw PtpProtocolException("初始化响应类型无效：${ack.type}")
            }

            if (eventSettleMs > 0) Thread.sleep(eventSettleMs)

            val evt = createSocket()
            evt.soTimeout = handshakeTimeoutMs
            evtSocket = evt
            val evtOutStream = BufferedOutputStream(evt.getOutputStream(), 4 * 1024)
            evtOut = evtOutStream
            sendPacket(evtOutStream, PtpIp.INIT_EVENT_REQUEST, buildInitEventPayload(connectionId))
            val evtIn = BufferedInputStream(evt.getInputStream(), 16 * 1024)
            while (true) {
                val pkt = readControlPacket(evtIn, 1024 * 1024) ?: throw PtpLinkException("相机在事件握手时关闭了连接")
                when (pkt.type) {
                    PtpIp.INIT_EVENT_ACK -> break
                    PtpIp.INIT_FAIL -> throw PtpInitFailException(if (pkt.payload.size >= 4) Le.u32i(pkt.payload, 0) else 2)
                    PtpIp.PROBE_REQUEST -> sendEventPacket(PtpIp.PROBE_RESPONSE, ByteArray(0))
                    PtpIp.PROBE_RESPONSE -> Unit
                    else -> throw PtpProtocolException("事件通道响应无效：${pkt.type}")
                }
            }
            cmd.soTimeout = readTimeoutMs
            openFlag.set(true)
            lastEventRxAt.set(System.nanoTime())
            // Some Nikon bodies expect an initiator probe right after InitEventAck and drop the session a few
            // seconds later without it; a missing Pong is tolerated because not every firmware answers it.
            val pong = awaitInitPong(evt, evtIn)
            // Blocking event reads: heartbeats/failLink decide liveness, an idle channel must not time out.
            evt.soTimeout = 0
            eventReader = Thread({ readEventLoop(evtIn) }, "ptpip-event-${host}").apply {
                isDaemon = true
                start()
            }
            if (heartbeatsEnabled) {
                heartbeat = Thread({ heartbeatLoop() }, "ptpip-heartbeat-${host}").apply {
                    isDaemon = true
                    start()
                }
            }
            log("事件通道已建立 (initPong=$pong)")
        } catch (e: Throwable) {
            openFlag.set(false)
            closingFlag.set(true)
            closeSockets()
            eventReader?.interrupt()
            heartbeat?.interrupt()
            throw mapHandshakeError(e)
        }
        return try {
            openSession(sessionId)
        } catch (e: Throwable) {
            close(closeSession = false)
            throw e
        }
    }

    /** Opens the PTP session. Uses transaction id 0 as required by the PTP/IP session state machine. */
    fun openSession(sessionId: Int = randomSessionId(random)): PtpResponse {
        val response = commandRaw(PtpOp.OPEN_SESSION, listOf(sessionId.toLong() and 0xFFFFFFFFL), txId = 0, timeoutMs = handshakeTimeoutMs)
        if (!response.isOk) throw PtpSessionOpenException(response.code)
        commandLock.withLock { nextTxId = 1 }
        log("OpenSession($sessionId) 成功")
        return response
    }

    /** Sends a command-only transaction and returns the camera response. PTP error codes are not exceptions. */
    override fun command(opcode: Int, params: List<Long>, timeoutMs: Int): PtpResponse =
        commandRaw(opcode, params, txId = -1, timeoutMs = timeoutMs)

    private fun commandRaw(opcode: Int, params: List<Long>, txId: Int, timeoutMs: Int = 0): PtpResponse =
        commandLock.withLock {
            ensureUsable()
            val tid = if (txId >= 0) txId else nextTxId++
            try {
                if (timeoutMs > 0) setCommandTimeout(timeoutMs)
                val payload = buildOperationRequest(opcode, tid, params)
                synchronized(cmdWriteLock) { sendPacket(cmdOut!!, PtpIp.OPERATION_REQUEST, payload) }
                while (true) {
                    val pkt = readControlPacket(cmdIn!!, MAX_CONTROL_PAYLOAD)
                        ?: throw EOFException("命令通道已被相机关闭")
                    when (pkt.type) {
                        PtpIp.OPERATION_RESPONSE -> {
                            val response = parseOperationResponse(pkt.payload)
                            if (response.txId != tid) throw PtpProtocolException("事务编号不匹配：期望 $tid，收到 ${response.txId}")
                            log("${PtpOp.name(opcode)} -> 0x%04X".format(response.code))
                            return@withLock response
                        }
                        PtpIp.PROBE_REQUEST -> replyPongOnCommand()
                        PtpIp.PROBE_RESPONSE -> Unit
                        PtpIp.EVENT -> dispatchEvent(pkt.payload)
                        else -> throw PtpProtocolException("等待响应时收到意外的包类型 ${pkt.type}")
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                PtpResponse(PtpRc.GENERAL_ERROR, tid)
            } catch (e: Throwable) {
                throw failTransaction(opcode, e)
            } finally {
                if (timeoutMs > 0) runCatching { setCommandTimeout(readTimeoutMs) }
            }
        }

    /**
     * Runs a data-in transaction, streaming payload bytes into [onData] (which may write to disk).
     * PTP error responses are returned in [PtpDataResult.code]; transport/protocol errors are thrown.
     */
    override fun dataIn(
        opcode: Int,
        params: List<Long>,
        maxBytes: Long,
        timeoutMs: Int,
        onData: (ByteArray, Int, Int) -> Unit,
    ): PtpDataResult = commandLock.withLock {
        ensureUsable()
        val tid = nextTxId++
        try {
            if (timeoutMs > 0) setCommandTimeout(timeoutMs)
            val request = buildOperationRequest(opcode, tid, params)
            synchronized(cmdWriteLock) { sendPacket(cmdOut!!, PtpIp.OPERATION_REQUEST, request) }
            val input = cmdIn!!
            var expected = -2L // -2: no StartData yet; -1: unknown length
            var received = 0L
            var ended = false
            var response: PtpResponse? = null
            val buffer = ByteArray(STREAM_BUFFER)

            while (response == null) {
                val header = readHeader(input) ?: throw EOFException("命令通道已被相机关闭")
                if (header.length < 8 || header.length > MAX_SINGLE_FRAME) {
                    throw PtpProtocolException("包长度异常：${header.length}")
                }
                val payloadLen = header.length - 8
                when (header.type) {
                    PtpIp.OPERATION_RESPONSE -> {
                        val payload = readPayload(input, payloadLen, MAX_CONTROL_PAYLOAD)
                        val resp = parseOperationResponse(payload)
                        if (resp.txId != tid) throw PtpProtocolException("事务编号不匹配：期望 $tid，收到 ${resp.txId}")
                        if (expected != -2L) {
                            if (resp.isOk && (!ended || (expected >= 0 && received != expected))) {
                                throw PtpProtocolException("PTP 数据不完整：已收 $received / 声明 $expected，end=$ended")
                            }
                        }
                        response = resp
                    }
                    PtpIp.START_DATA -> {
                        if (expected != -2L) throw PtpProtocolException("重复的 StartData")
                        val payload = readPayload(input, payloadLen, 1024)
                        val dataTx = if (payload.size >= 4) Le.u32i(payload, 0) else throw PtpProtocolException("StartData 数据过短")
                        if (dataTx != tid) throw PtpProtocolException("StartData 事务编号不匹配")
                        val declared = when {
                            payload.size >= 12 -> Le.i64(payload, 4)
                            payload.size >= 8 -> Le.u32(payload, 4)
                            else -> throw PtpProtocolException("StartData 长度字段缺失")
                        }
                        expected = if (declared == -1L || declared == 0xFFFF_FFFFL) -1L else declared
                        if (expected >= 0 && expected > maxBytes) throw PtpProtocolException("相机声明的数据长度超限：$expected > $maxBytes")
                    }
                    PtpIp.DATA, PtpIp.END_DATA -> {
                        if (expected == -2L || ended) throw PtpProtocolException("数据阶段顺序错误")
                        if (payloadLen < 4) throw PtpProtocolException("数据包缺少事务编号")
                        val tx = ByteArray(4)
                        readFully(input, tx, 0, 4)
                        val dataTx = Le.u32i(tx, 0)
                        if (dataTx != tid) throw PtpProtocolException("数据包事务编号不匹配")
                        var left = payloadLen - 4
                        if (received + left > maxBytes || (expected >= 0 && received + left > expected)) {
                            throw PtpProtocolException("PTP 数据超过声明长度（$received + $left / $expected）")
                        }
                        while (left > 0) {
                            val n = minOf(left, buffer.size.toLong()).toInt()
                            readFully(input, buffer, 0, n)
                            try {
                                onData(buffer, 0, n)
                            } catch (e: IOException) {
                                throw PtpSinkException("写入本地文件失败：${e.message}", e)
                            }
                            left -= n
                            received += n
                        }
                        if (header.type == PtpIp.END_DATA) ended = true
                    }
                    PtpIp.PROBE_REQUEST -> replyPongOnCommand()
                    PtpIp.PROBE_RESPONSE -> Unit
                    PtpIp.EVENT -> {
                        val payload = readPayload(input, payloadLen, 1024 * 1024)
                        dispatchEvent(payload)
                    }
                    else -> throw PtpProtocolException("数据阶段收到意外的包类型 ${header.type}")
                }
            }
            val resp = response!!
            if (expected >= 0 && resp.isOk && expected != received) {
                throw PtpProtocolException("PTP 数据长度不一致：$received / $expected")
            }
            log("${PtpOp.name(opcode)} -> 0x%04X ($received 字节)".format(resp.code))
            PtpDataResult(resp.code, tid, resp.params, received, expected != -2L)
        } catch (e: Throwable) {
            throw failTransaction(opcode, e)
        } finally {
            if (timeoutMs > 0) runCatching { setCommandTimeout(readTimeoutMs) }
        }
    }

    /**
     * Runs a data-out transaction (OperationRequest with DataPhaseInfo=Out, then StartData/Data/EndData on the
     * command channel, then OperationResponse). Mirrors [dataIn] for occasional writes such as SetDevicePropValue.
     */
    override fun dataOut(
        opcode: Int,
        params: List<Long>,
        data: ByteArray,
        timeoutMs: Int,
    ): PtpResponse = commandLock.withLock {
        ensureUsable()
        val tid = nextTxId++
        try {
            if (timeoutMs > 0) setCommandTimeout(timeoutMs)
            val request = buildOperationRequest(opcode, tid, params, PtpIp.DATA_PHASE_OUT)
            synchronized(cmdWriteLock) {
                val out = cmdOut!!
                sendPacket(out, PtpIp.OPERATION_REQUEST, request)
                val start = ByteArray(12)
                Le.put32(start, 0, tid)
                Le.put64(start, 4, data.size.toLong())
                sendPacket(out, PtpIp.START_DATA, start)
                var offset = 0
                if (data.isEmpty()) {
                    val end = ByteArray(4)
                    Le.put32(end, 0, tid)
                    sendPacket(out, PtpIp.END_DATA, end)
                }
                while (offset < data.size) {
                    val n = minOf(STREAM_BUFFER, data.size - offset)
                    val last = offset + n >= data.size
                    val payload = ByteArray(4 + n)
                    Le.put32(payload, 0, tid)
                    System.arraycopy(data, offset, payload, 4, n)
                    sendPacket(out, if (last) PtpIp.END_DATA else PtpIp.DATA, payload)
                    offset += n
                }
            }
            val input = cmdIn!!
            while (true) {
                val pkt = readControlPacket(input, MAX_CONTROL_PAYLOAD)
                    ?: throw EOFException("命令通道已被相机关闭")
                when (pkt.type) {
                    PtpIp.OPERATION_RESPONSE -> {
                        val response = parseOperationResponse(pkt.payload)
                        if (response.txId != tid) throw PtpProtocolException("事务编号不匹配：期望 $tid，收到 ${response.txId}")
                        log("${PtpOp.name(opcode)} -> 0x%04X".format(response.code))
                        return@withLock response
                    }
                    PtpIp.PROBE_REQUEST -> replyPongOnCommand()
                    PtpIp.PROBE_RESPONSE -> Unit
                    PtpIp.EVENT -> dispatchEvent(pkt.payload)
                    else -> throw PtpProtocolException("等待响应时收到意外的包类型 ${pkt.type}")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            PtpResponse(PtpRc.GENERAL_ERROR, tid)
        } catch (e: Throwable) {
            throw failTransaction(opcode, e)
        } finally {
            if (timeoutMs > 0) runCatching { setCommandTimeout(readTimeoutMs) }
        }
    }

    /** Closes the connection. When [closeSession] is true a best-effort CloseSession is sent first. */
    override fun close(closeSession: Boolean) {
        if (!closingFlag.compareAndSet(false, true)) return
        if (closeSession && openFlag.get()) {
            try {
                if (commandLock.tryLock(150, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    try {
                        if (openFlag.get()) {
                            val tid = nextTxId
                            val req = buildOperationRequest(PtpOp.CLOSE_SESSION, tid, emptyList())
                            setCommandTimeout(800)
                            synchronized(cmdWriteLock) { sendPacket(cmdOut!!, PtpIp.OPERATION_REQUEST, req) }
                            readControlPacket(cmdIn!!, 1024 * 1024)
                        }
                    } finally {
                        commandLock.unlock()
                    }
                }
            } catch (_: Throwable) {
                // Best effort only; sockets are closed below regardless.
            }
        }
        openFlag.set(false)
        closeSockets()
        eventReader?.interrupt()
        heartbeat?.interrupt()
        log("连接已关闭")
    }

    private fun ensureUsable() {
        if (!openFlag.get() || closingFlag.get()) throw PtpLinkException("相机连接不可用")
    }

    private fun createSocket(): Socket {
        val socket = socketFactory?.createSocket() ?: Socket()
        runCatching { socket.receiveBufferSize = 2 * 1024 * 1024 }
        runCatching { socket.sendBufferSize = 1024 * 1024 }
        socket.tcpNoDelay = true
        socket.keepAlive = true
        // A socket from the camera Wi-Fi network's factory is already bound to that network.
        if (socketFactory == null && localAddress != null) socket.bind(InetSocketAddress(localAddress, 0))
        socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
        return socket
    }

    /** Sends Probe(type 13) on the event channel and waits briefly for Pong(type 14); returns false on timeout. */
    private fun awaitInitPong(evt: Socket, evtIn: InputStream): Boolean {
        val previousTimeout = evt.soTimeout
        return try {
            evt.soTimeout = INIT_PROBE_PONG_TIMEOUT_MS
            sendEventPacket(PtpIp.PROBE_REQUEST, ByteArray(0))
            while (true) {
                val pkt = readControlPacket(evtIn, 1024 * 1024)
                    ?: throw PtpLinkException("相机在事件握手时关闭了连接")
                when (pkt.type) {
                    PtpIp.PROBE_RESPONSE -> return true
                    PtpIp.PROBE_REQUEST -> sendEventPacket(PtpIp.PROBE_RESPONSE, ByteArray(0))
                    PtpIp.EVENT -> dispatchEvent(pkt.payload)
                    PtpIp.INIT_FAIL -> throw PtpInitFailException(if (pkt.payload.size >= 4) Le.u32i(pkt.payload, 0) else 2)
                    else -> log("事件通道收到未知包类型 ${pkt.type}")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            false
        } catch (_: SocketTimeoutException) {
            false
        } finally {
            runCatching { evt.soTimeout = previousTimeout }
        }
    }

    private fun closeSockets() {
        runCatching { cmdSocket?.close() }
        runCatching { evtSocket?.close() }
        cmdIn = null
        cmdOut = null
        evtOut = null
    }

    private fun mapHandshakeError(e: Throwable): Throwable = when (e) {
        is PtpException -> e
        is SocketTimeoutException -> PtpTimeoutException("连接相机超时：${e.message}")
        is InterruptedException -> PtpLinkException("连接被中断", e)
        is IOException -> PtpLinkException("无法连接相机：${e.message ?: e.javaClass.simpleName}", e)
        else -> e
    }

    private fun failTransaction(opcode: Int, e: Throwable): Throwable {
        val mapped: Throwable = when (e) {
            is PtpException -> e
            is SocketTimeoutException -> PtpTimeoutException("${PtpOp.name(opcode)} 超时")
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
        runCatching { cmdSocket?.close() }
        runCatching { evtSocket?.close() }
        log("链路中断：${error.message}")
        onLinkLost(error)
    }

    private fun setCommandTimeout(ms: Int) {
        runCatching { cmdSocket?.soTimeout = ms }
    }

    private fun replyPongOnCommand() {
        runCatching { synchronized(cmdWriteLock) { sendPacket(cmdOut!!, PtpIp.PROBE_RESPONSE, ByteArray(0)) } }
    }

    private fun sendEventPacket(type: Int, payload: ByteArray) {
        synchronized(evtWriteLock) {
            val out = evtOut ?: throw PtpLinkException("事件通道不可用")
            sendPacketRaw(out, type, payload)
        }
    }

    private fun readEventLoop(input: InputStream) {
        try {
            while (!closingFlag.get() && openFlag.get()) {
                val pkt = readControlPacket(input, 16 * 1024 * 1024) ?: break
                lastEventRxAt.set(System.nanoTime())
                when (pkt.type) {
                    PtpIp.EVENT -> runCatching { dispatchEvent(pkt.payload) }
                    PtpIp.PROBE_REQUEST -> sendEventPacket(PtpIp.PROBE_RESPONSE, ByteArray(0))
                    PtpIp.PROBE_RESPONSE -> Unit
                    else -> log("事件通道收到未知包类型 ${pkt.type}")
                }
            }
            if (!closingFlag.get()) failLink(PtpLinkException("相机事件通道已断开"))
        } catch (e: Throwable) {
            if (!closingFlag.get()) failLink(PtpLinkException("相机事件通道异常：${e.message}", e))
        }
    }

    private fun heartbeatLoop() {
        try {
            while (!closingFlag.get() && openFlag.get()) {
                Thread.sleep(HEARTBEAT_INTERVAL_MS)
                if (closingFlag.get() || !openFlag.get()) break
                val silentMs = (System.nanoTime() - lastEventRxAt.get()) / 1_000_000L
                if (silentMs > HEARTBEAT_SILENCE_LIMIT_MS) {
                    failLink(PtpTimeoutException("相机心跳超时（${silentMs}ms 无响应）"))
                    break
                }
                sendEventPacket(PtpIp.PROBE_REQUEST, ByteArray(0))
            }
        } catch (_: InterruptedException) {
            // closing
        } catch (e: Throwable) {
            if (!closingFlag.get()) failLink(PtpLinkException("心跳发送失败：${e.message}", e))
        }
    }

    private fun dispatchEvent(payload: ByteArray) {
        if (payload.size < 6) return
        val params = ArrayList<Long>()
        var o = 6
        while (o + 4 <= payload.size) {
            params.add(Le.u32(payload, o))
            o += 4
        }
        val event = PtpEvent(Le.u16(payload, 0), Le.u32i(payload, 2), params)
        runCatching { onEvent(event) }
    }

    private fun parseOperationResponse(payload: ByteArray): PtpResponse {
        if (payload.size < 6) throw PtpProtocolException("OperationResponse 数据过短")
        val code = Le.u16(payload, 0)
        val txId = Le.u32i(payload, 2)
        val params = ArrayList<Long>()
        var o = 6
        while (o + 4 <= payload.size) {
            params.add(Le.u32(payload, o))
            o += 4
        }
        return PtpResponse(code, txId, params)
    }

    private fun sendPacket(out: OutputStream, type: Int, payload: ByteArray) {
        val header = ByteArray(8)
        Le.put32(header, 0, 8 + payload.size)
        Le.put32(header, 4, type)
        out.write(header)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    private fun sendPacketRaw(out: OutputStream, type: Int, payload: ByteArray) = sendPacket(out, type, payload)

    private fun readHeader(input: InputStream): FrameHeader? {
        val first = input.read()
        if (first < 0) return null
        val header = ByteArray(8)
        header[0] = first.toByte()
        readFully(input, header, 1, 7)
        val length = Le.u32(header, 0)
        val type = Le.u32i(header, 4)
        return FrameHeader(length, type)
    }

    private fun readPayload(input: InputStream, length: Long, limit: Int): ByteArray {
        if (length < 0 || length > limit) throw PtpProtocolException("控制包长度超限：$length")
        val out = ByteArray(length.toInt())
        readFully(input, out, 0, out.size)
        return out
    }

    private fun readControlPacket(input: InputStream, limit: Int): ControlPacket? {
        val header = readHeader(input) ?: return null
        if (header.length < 8 || header.length > MAX_SINGLE_FRAME) throw PtpProtocolException("包长度异常：${header.length}")
        val payloadLen = header.length - 8
        if (payloadLen > limit) throw PtpProtocolException("控制包过长：$payloadLen")
        val payload = ByteArray(payloadLen.toInt())
        readFully(input, payload, 0, payload.size)
        return ControlPacket(header.type, payload)
    }

    private fun readFully(input: InputStream, buf: ByteArray, off: Int, len: Int) {
        var read = 0
        while (read < len) {
            val n = input.read(buf, off + read, len - read)
            if (n < 0) throw EOFException("连接被提前关闭")
            read += n
        }
    }

    private data class FrameHeader(val length: Long, val type: Int)
    private data class ControlPacket(val type: Int, val payload: ByteArray)

    private fun buildInitCommandPayload(guid: ByteArray, name: String): ByteArray {
        val nameBytes = (name + "\u0000").toByteArray(Charsets.UTF_16LE)
        val out = ByteArray(16 + nameBytes.size + 4)
        System.arraycopy(guid, 0, out, 0, 16)
        System.arraycopy(nameBytes, 0, out, 16, nameBytes.size)
        Le.put32(out, 16 + nameBytes.size, PtpIp.PROTOCOL_VERSION)
        return out
    }

    private fun buildInitEventPayload(connectionId: Int): ByteArray {
        val out = ByteArray(4)
        Le.put32(out, 0, connectionId)
        return out
    }

    private fun buildOperationRequest(opcode: Int, txId: Int, params: List<Long>, dataPhase: Int = PtpIp.DATA_PHASE_NONE_OR_IN): ByteArray {
        val out = ByteArray(10 + params.size * 4)
        Le.put32(out, 0, dataPhase)
        Le.put16(out, 4, opcode)
        Le.put32(out, 6, txId)
        params.forEachIndexed { i, p -> Le.put32(out, 10 + i * 4, p and 0xFFFFFFFFL) }
        return out
    }
}

private fun decodeUtf16Z(bytes: ByteArray, offset: Int): String {
    if (offset >= bytes.size) return ""
    val sb = StringBuilder()
    var i = offset
    while (i + 1 < bytes.size) {
        val c = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
        if (c == 0) break
        sb.append(c.toChar())
        i += 2
    }
    return sb.toString()
}
